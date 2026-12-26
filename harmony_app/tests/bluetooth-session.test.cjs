const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs'), path = require('node:path'), vm = require('node:vm');
const ts = require((process.env.DEVECO_HOME || 'C:/Program Files/Huawei/DevEco Studio') +
  '/sdk/default/openharmony/ets/build-tools/ets-loader/node_modules/typescript');
const {INFO_SERVICE, characteristic} = require('../test-output/core/Protocol');
const gauge = 'AA:BB:CC:DD:EE:01';

function harness() {
  const callbacks = [], observed = [], cached = [];
  const manifest = fs.readFileSync(path.join(__dirname, '../entry/src/main/resources/rawfile/firmware/latest.json'));
  const ble = {createGattClientDevice: () => ({
    on: (_, handler) => callbacks.push(handler),
    connect: () => callbacks.at(-1)({state:2}),
    getServices: async () => [{serviceUuid: INFO_SERVICE,
      characteristics:[1,2].map(id => ({characteristicUuid:characteristic(id)}))}],
    readCharacteristicValue: item => {
      if (item.characteristicUuid === characteristic(1)) {
        return Promise.resolve({characteristicValue: Uint8Array.from(manifest).buffer});
      }
      return new Promise(() => {}); // The stack never responds after a link loss.
    },
    off() {}, disconnect() {}, close() {}
  })};
  const modules = {
    '@kit.ConnectivityKit': {ble, constant:{ProfileConnectionState:{STATE_CONNECTED:2,STATE_DISCONNECTED:0}}},
    './Repository': {repository:{binding:()=>gauge,radioAddress:()=>gauge,cacheDevice:async(address,data)=>cached.push({address,data})}},
    './FirmwareVerification': {firmwareVerification:{observe:async(_,address,version)=>observed.push({address,version})}}
  };
  const exports = {};
  const source = fs.readFileSync(path.join(__dirname, '../entry/src/main/ets/platform/Bluetooth.ets'), 'utf8');
  const js = ts.transpileModule(source, {compilerOptions:{module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2020}}).outputText;
  vm.runInNewContext(js,{exports,Uint8Array,ArrayBuffer,Error,Number,clearTimeout,setTimeout,
    require:id=>modules[id] || (id.startsWith('../core/') ? require('../test-output/core/' + path.basename(id)) : {})});
  const bt = new exports.Bluetooth();
  bt.permission = async () => {};
  return {bt, callbacks, observed, cached, repo:modules['./Repository'].repository, version:JSON.parse(manifest).firmware.version,
    session:action=>bt.session({},gauge,()=>{},action)};
}

test('link loss cancels an unanswered GATT read and a delayed callback cannot invalidate a new connection', {timeout:1500}, async () => {
  const h = harness();
  await assert.rejects(h.session(async () => {
    const read = h.bt.read(2);
    setImmediate(() => h.callbacks[0]({state:0}));
    return read;
  }), /已断开/);
  assert.equal(h.bt.isConnected(),false);
  await h.session(async () => {
    h.callbacks[0]({state:0});
    assert.equal(h.bt.isConnected(),true);
    await h.bt.cacheGaugeInfo(gauge);
  });
  assert.deepEqual(h.observed,[{address:gauge,version:h.version}]);
  assert.equal(h.cached[0].data.firmware_version,h.version);
  assert.equal(h.bt.isConnected(),false);
});

test('manual cancellation immediately releases a pending GATT operation', {timeout:1500}, async () => {
  const h = harness();
  await assert.rejects(h.session(async () => {
    const read = h.bt.read(2);
    setImmediate(() => h.bt.close());
    return read;
  }),/已取消/);
  assert.equal(h.bt.isConnected(),false);
  assert.equal(h.bt.isBusy(),false);
});

test('display and calibration are sent and acknowledged independently, with a required calibrated bit',async()=>{
 const {bt,repo}=harness(),writes=[],confirmed=[],observed=[];
 const protocol=require('../test-output/core/Protocol');
 let display=false,mileage=123450,calibrated=false;
 repo.pendingDisplay=()=>display;repo.pendingMileage=()=>mileage;
 repo.confirmSetting=async(address,kind,value)=>{
  assert.equal(address,gauge);confirmed.push([kind,value]);if(kind==='display')display=null;else mileage=null;
 };
 repo.adoptOdometerDisplay=async(_,shown)=>observed.push(shown);
 bt.write=async(id,bytes)=>{assert.equal(id,10);writes.push(Array.from(bytes.slice(0,4)));};
 bt.read=async id=>{
  assert.equal(id,10);
  const b=Uint8Array.from([1,calibrated?2:0,12,0,0,0,0,0,0,0,0,0]);
  const d=new DataView(b.buffer);d.setUint32(4,1235,true);d.setUint16(10,protocol.crc16(b,10),true);
  return b;
 };
 await assert.rejects(bt.syncOdometer(gauge),/里程校准/);
 assert.deepEqual(writes,[[1,1,0,12],[1,2,0,12]]);assert.deepEqual(confirmed,[['display',false]]);
 calibrated=true;await bt.syncOdometer(gauge);await bt.syncOdometer(gauge);
 assert.deepEqual(confirmed,[['display',false],['mileage',123450]]);assert.deepEqual(observed,[false]);
 assert.equal(writes.length,3);
});

test('real sync coordinator reads only due characteristics and rechecks the cursor on a trip end',async()=>{
 const h=harness(), b=h.bt, P=require('../test-output/core/Protocol');
 const packet=(n,v)=>{
   const p=new Uint8Array(n);p[0]=v;p[2]=n;return p;
 };
 const crc=p=>{new DataView(p.buffer).setUint16(p.length-2,P.crc16(p,p.length-2),true);return p;};
 const meta=Uint8Array.of(4,64,0,0,1,0,0,0,64,0,0,0,0,0,0,0,64,0,56,0);
 let cursor=0,asked=0,clock,vehicle=null,active=true,show=false,ops=[],timeSaves=0;
 Object.assign(h.repo,{
   cursor:()=>cursor,commitTrips:async(_,rows,c)=>{cursor=c;},
   vehicle:()=>vehicle,cacheVehicle:async v=>{vehicle=v;},cacheDevice:async()=>timeSaves++,
   customGeneration:()=>'',ensureCustom:async()=>{},pendingRefuel:()=>null,showSinceRefuel:()=>show,
   pendingProfile:()=>null,displayValue:()=>undefined,pendingDisplay:()=>null,pendingMileage:()=>null,
   verifiedWindow:()=>({meta:{version:2,oldest:0,newest:0,count:0,revision:0},rows:[]}),
   cacheRefuelLive:async()=>{}
 });
 b.has=id=>[2,3,4,5,6,11,12,13].includes(id);b.readable=id=>id===2;
 b.read=async id=>{
   ops.push('r'+id);
   if(id===2)return clock;
   if(id===3)return meta;
   if(id===5){const p=packet(56,3);p[4]=asked;return crc(p);}
   if(id===6){const p=packet(84,2);p[20]=active?100:0;return crc(p);}
   if(id===11)return crc(packet(36,2));
   throw Error('unexpected read: '+id);
 };
 b.write=async(id,bytes)=>{
   ops.push('w'+id);
   if(id===2)clock=bytes;
   else if(id===4&&bytes[0]===1)asked=bytes[1]+1;
   else if(id===4&&bytes[0]===2){assert.equal(bytes[1],cursor);meta[12]=cursor;meta[1]=0;}
   else throw Error('unexpected write');
 };
 b.cacheGaugeInfo=async()=>ops.push('settings');
 const cycle=async()=>{ops=[];return b.syncConnected(gauge,()=>{});};
 await h.session(async()=>{
   assert.equal((await cycle()).saved,64);
   assert.equal(ops.length,135);
   assert.equal(ops.filter(op=>op==='r5').length,64);
   assert.deepEqual(ops.slice(-4),['w4','r6','r11','settings']);
   await cycle();assert.deepEqual(ops,['r6']);
   b.schedule.historyAt-=60000;await cycle();assert.deepEqual(ops,['r3','r6']);
   b.schedule.clockAt-=600000;await cycle();assert.deepEqual(ops,['w2','r2','r3','r6']);
   active=false;await cycle();assert.deepEqual(ops,['r6','r3']);
   show=true;await cycle();assert.deepEqual(ops,['r6','r11']);assert.equal(timeSaves,2);
 });
 await h.session(async()=>{await cycle();assert.deepEqual(ops,['w2','r2','r3','r6','r11','settings']);});
});
