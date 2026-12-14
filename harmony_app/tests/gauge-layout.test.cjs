const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs'), path = require('node:path'), vm = require('node:vm');
const {GaugeLayout,FACTORY_LAYOUT} = require('../test-output/core/GaugeLayout');
const {crc16} = require('../test-output/core/Protocol');
const ts = require((process.env.DEVECO_HOME||'C:/Program Files/Huawei/DevEco Studio')+'/sdk/default/openharmony/ets/build-tools/ets-loader/node_modules/typescript');
const defaults = GaugeLayout.decode(FACTORY_LAYOUT);
const quad = GaugeLayout.decode('86,5/'+defaults.items.join(','));

test('editor and every preview resource match the working Android application',()=>{
  const android = path.resolve(__dirname,'../../android_app/app/src/main/assets/gauge-pages');
  const native = path.resolve(__dirname,'../entry/src/main/resources/rawfile/gauge-pages');
  for (const name of fs.readdirSync(android)) assert.deepEqual(fs.readFileSync(path.join(native,name)),fs.readFileSync(path.join(android,name)),name);
});
test('layout codecs enforce canonical fields, CRC, page slot ownership and GPS positions',()=>{
  for(const legacy of [true,false]) {
    const b=defaults.packet(legacy);
    const fixture=path.resolve(__dirname,'../test-output',legacy?'android-legacy-layout.bin':'android-layout.bin');
    assert.deepEqual(Buffer.from(b),fs.readFileSync(fixture));
    assert.equal(GaugeLayout.parse(b).encode(),defaults.encode());
    b[b.length-1]^=1; assert.equal(GaugeLayout.parse(b),null);
  }
  fs.writeFileSync(path.resolve(__dirname,'../test-output/harmony-layout.bin'),quad.packet(false));
  assert.equal(quad.packet(true),null);
  assert.equal(GaugeLayout.decode('9,86/'+defaults.items.join(',')),null);
  const items=defaults.items.slice();items[10]=13;
  assert.equal(GaugeLayout.decode('86/'+items.join(',')),null);
  assert.ok(GaugeLayout.decode('9/'+items.join(',')).threeGps);
});
function mockLink(flags,id,layout,boot,corrupt=false) {
  const pending = {4:layout.encode(),2:String(boot)}, writes=[];
  let page=5, packets=new Uint8Array(id===16?19:128);
  const repo={displayValue:(_,cmd)=>pending[cmd],confirmDisplay:async(_,cmd,value)=>{if(value===pending[cmd]) delete pending[cmd];}};
  const exports={};
  const file=fs.readFileSync(path.resolve(__dirname,'../entry/src/main/ets/platform/Bluetooth.ets'),'utf8');
  const mock=name=>name==='./Repository'?{repository:repo}:name.startsWith('../core/')?require('../test-output/core/'+name.split('/').pop()):{};
  vm.runInNewContext(ts.transpileModule(file,{compilerOptions:{module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2020}}).outputText,{exports,require:mock,Uint8Array,Error,setTimeout:f=>setImmediate(f)});
  const bt=new exports.Bluetooth();
  bt.has=i=>[id,8,18].includes(i);
  bt.write=async(i,b)=>{writes.push([i,...b]);if(i===17)packets.set(b.slice(2),16*b[1]);else if(i===16)packets=b.slice();else page=b[2];};
  bt.read=async()=>{const b=packets.slice();if(corrupt)b[0]^=1;return b;};
  bt.readSettingsCached=async()=>{
    const b=new Uint8Array(108), d=new DataView(b.buffer);b.set([3,flags,108,0]);b[6]=page;d.setUint16(106,crc16(b,106),true);return b;
  };
  return {run:()=>bt.syncDisplay('gauge',{flags,defaultOrientation:0}),pending,writes};
}
test('extended layouts finish all chunks and verify before the startup page is sent',async()=>{
  const h=mockLink(57,17,quad,86);await h.run();
  assert.deepEqual(h.writes.slice(0,8).map(a=>a.slice(0,3)),Array.from({length:8},(_,i)=>[17,2,i]));
  assert.equal(h.writes.at(-1)[0],8);assert.deepEqual(h.pending,{});
  const bad=mockLink(57,17,quad,86,true);await assert.rejects(bad.run());assert.equal(bad.writes.length,8);assert.equal(bad.pending[2],'86');assert.equal(bad.pending[4],quad.encode());
});
test('older devices defer unsupported layouts and accept supported legacy writes',async()=>{
  const limited=mockLink(1,16,quad,86);await limited.run();assert.equal(limited.writes.length,0);
  const legacy=mockLink(1,16,defaults,4);await legacy.run();assert.equal(legacy.writes[0].length,20);assert.deepEqual(legacy.pending,{});
});
