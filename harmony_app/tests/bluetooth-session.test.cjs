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
