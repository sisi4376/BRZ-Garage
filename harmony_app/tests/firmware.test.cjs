const {test}=require('node:test'),assert=require('node:assert/strict');
const fs=require('node:fs'),path=require('node:path'),vm=require('node:vm'),crypto=require('node:crypto');
const root=path.join(__dirname,'../test-output/core'),raw=path.join(__dirname,'../entry/src/main/resources/rawfile');
const ts=require((process.env.DEVECO_HOME||'C:/Program Files/Huawei/DevEco Studio')+'/sdk/default/openharmony/ets/build-tools/ets-loader/node_modules/typescript');
function harness({wrongHardware=false,badHash=false,failChunk=false,cancelAtChunk=false,failFinal=false,remoteVersion='3.0.0',store=new Map()}={}){
 const calls=[];let received=0,failed=false,firmware;
 const original=JSON.parse(fs.readFileSync(raw+'/firmware/latest.json'));const remote=JSON.parse(JSON.stringify(original));remote.firmware.version=remoteVersion;if(wrongHardware)remote.device.board='other';
 const http={RequestMethod:{POST:'POST',GET:'GET'},HttpDataType:{STRING:0},createHttp:()=>({destroy:()=>{},request:async(url,options)=>{
  calls.push({url,options});let result={};
  if(url.endsWith('/ota/discover'))result={ip:'192.168.4.1',port:80,ssid:'OBD-Gauge-OTA-TEST',password:'12345678',token:'test'};
  else if(url.endsWith('/ota/info'))result=remote;
  else if(url.endsWith('/ota/status'))result={state:'receiving',received,expected:received?original.files.firmware.size:0};
  else if(url.endsWith('/ota/firmware')){
   if(cancelAtChunk){await firmware.cancel();throw Error('cancelled request');}
   if(failChunk&&!failed){failed=true;throw Error('temporary network failure');}
   assert.equal(Number(options.header['X-Offset']),received);assert.ok(options.extraData.byteLength<=16384);
   received+=options.extraData.byteLength;result={ok:!(failFinal&&options.header['X-Last']==='1'),nextOffset:received};
  }
  return{responseCode:200,result:JSON.stringify(result)};
 }})};
 const exports={};const js=ts.transpileModule(fs.readFileSync(path.join(__dirname,'../entry/src/main/ets/platform/Firmware.ets'),'utf8'),{compilerOptions:{module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2020}}).outputText;
 const gauge='AA:BB:CC:DD:EE:01',verify={};
 const prefs={getPreferences:async()=>({get:async(k,d)=>store.get(k)??d,put:async(k,v)=>store.set(k,v),flush:async()=>{}})};
 const bluetooth={session:async(_ctx,_addr,_progress,run)=>run(),read:async()=>Buffer.from(JSON.stringify(remote)),
  startOta:async()=>{},readOta:async()=>Buffer.from(JSON.stringify({state:'error',message:'trip checkpoint failed'}))};
 const mock=id=>id==='./Bluetooth'?{bluetooth}:id==='@kit.NetworkKit'?{http}:id==='@kit.ArkData'?{preferences:prefs}:id==='./FirmwareVerification'?verify:id==='./Repository'?{repository:{binding:()=>gauge,archive:{sha256:async b=>badHash?'bad':crypto.createHash('sha256').update(b).digest('hex')}}}:id.startsWith('../core/')?require(root+'/'+id.split('/').pop()):{};
 const verificationJs=ts.transpileModule(fs.readFileSync(path.join(__dirname,'../entry/src/main/ets/platform/FirmwareVerification.ets'),'utf8'),{compilerOptions:{module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2020}}).outputText;
 vm.runInNewContext(verificationJs,{exports:verify,require:mock});
 vm.runInNewContext(js,{exports,require:mock,Uint8Array,ArrayBuffer,JSON,Error,Number,setTimeout:f=>setTimeout(f,0)});firmware=new exports.Firmware();
 return {firmware,calls,gauge,verify:verify.firmwareVerification,context:{resourceManager:{getRawFileContent:async p=>new Uint8Array(fs.readFileSync(raw+'/'+p))}},received:()=>received};
}
test('a rejected trip checkpoint cancels OTA before connecting to Wi-Fi',async()=>{
 const h=harness();
 await h.firmware.select(h.context,(await h.firmware.catalog(h.context))[0]);
 await assert.rejects(h.firmware.prepare(h.context,h.gauge,()=>{}),/仪表未确认行程保存/);
 assert.equal(h.calls.length,0);
});
test('OTA validates bundled bytes and hardware before any flash request',async()=>{
 for(const options of [{badHash:true},{wrongHardware:true}]){const h=harness(options),entry=(await h.firmware.catalog(h.context))[0];
  if(options.badHash)await assert.rejects(h.firmware.select(h.context,entry));else{await h.firmware.select(h.context,entry);await h.firmware.recover();await assert.rejects(h.firmware.upload(()=>{}));}
  assert.equal(h.calls.filter(c=>c.url.endsWith('/ota/firmware')).length,0);
 }
});
test('OTA chunk upload retries from confirmed offset and completes exact size',async()=>{
 const h=harness({failChunk:true}),percent=[];await h.firmware.select(h.context,(await h.firmware.catalog(h.context))[0]);await h.firmware.recover();await h.firmware.upload(()=>{},h.context,n=>percent.push(n));
 assert.equal(percent.at(-1),100);assert.ok(percent.every((n,i)=>n>=0&&n<=100&&(!i||n>=percent[i-1])));
 assert.equal(h.received(),JSON.parse(fs.readFileSync(raw+'/firmware/latest.json')).files.firmware.size);assert.ok(h.calls.filter(c=>c.url.endsWith('/ota/status')).length>=2);
});
test('firmware page uses the embedded manifest to assess the last recorded gauge without starting OTA',async()=>{
 const h=harness();await h.firmware.catalog(h.context);
 const {device:d,firmware:f}=JSON.parse(fs.readFileSync(raw+'/firmware/latest.json'));
 const cached={firmware_version:f.version,firmware_project:f.project,firmware_board:d.board,firmware_variant:d.variant,
  firmware_lcd:d.lcd,firmware_screen_w:d.screen.w,firmware_screen_h:d.screen.h,firmware_bpp:d.screen.bpp,
  firmware_flash_mb:d.flash_mb,firmware_ota_slots:d.ota_slots};
 assert.match(h.firmware.assessment(undefined),/请连接仪表/);
 assert.match(h.firmware.assessment(cached),/已是当前版本/);
 assert.match(h.firmware.assessment({...cached,firmware_version:'3.0.0'}),/发现新固件/);
 assert.match(h.firmware.assessment({...cached,firmware_board:'other'}),/不匹配/);
 assert.equal(h.calls.length,0);
});
test('OTA cancellation cannot restart upload or commit another chunk',async()=>{
 const h=harness({cancelAtChunk:true});await h.firmware.select(h.context,(await h.firmware.catalog(h.context))[0]);await h.firmware.recover();await assert.rejects(h.firmware.upload(()=>{}));
 assert.equal(h.calls.filter(c=>c.url.endsWith('/ota/firmware')).length,1);assert.equal(h.received(),0);
 assert.equal(h.firmware.wifi,null);await assert.rejects(h.firmware.upload(()=>{},h.context));
 assert.equal(await h.firmware.verification(h.context),'');
});
test('OTA requires final acknowledgement and clears stale hotspot credentials on package change',async()=>{
 const h=harness({failFinal:true}),catalog=await h.firmware.catalog(h.context);
 await h.firmware.select(h.context,catalog[0]);await h.firmware.recover();
 await assert.rejects(h.firmware.upload(()=>{},h.context),/尚未确认安装/);
 assert.equal(await h.firmware.verification(h.context),'');
 await h.firmware.select(h.context,catalog[1]);assert.equal(h.firmware.wifi,null);
 await assert.rejects(h.firmware.upload(()=>{},h.context),/热点/);
});
test('firmware verification survives restart, ignores a different gauge, and reports rollback or the confirmed release',async()=>{
 for(const rollback of [true,false]){
  const store=new Map(),h=harness({store});
  await h.firmware.select(h.context,(await h.firmware.catalog(h.context))[0]);await h.firmware.recover();
  const target=h.firmware.target.version;
  await h.firmware.upload(()=>{},h.context);
  assert.equal(h.firmware.wifi,null);
  const r=harness({store});await r.verify.observe(r.context,'AA:BB:CC:DD:EE:02',target);
  assert.match(await r.firmware.verification(r.context),/等待重新连接/);
  await r.verify.observe(r.context,r.gauge,rollback?'3.0.0':target);
  const result=await r.firmware.verification(r.context);
  assert.ok(result.includes(target));assert.match(result,rollback?/已回滚.*3\.0\.0/:/更新完成/);
  await r.verify.observe(r.context,r.gauge,'8.0.0');
  assert.equal(await r.firmware.verification(r.context),result);
 }
});
test('bundled rollback entries validate real bytes and reject non-downgrades',async()=>{
 for(const version of ['4.0.6','4.0.7']) {
  const h=harness({remoteVersion:'4.1.2'}),entry=(await h.firmware.catalog(h.context)).find(e=>e.id===version);
  assert.ok(entry && entry.rollback);await h.firmware.select(h.context,entry);assert.equal(h.firmware.target.version,version);
  await h.firmware.recover();await h.firmware.upload(()=>{});
  assert.equal(h.received(),JSON.parse(fs.readFileSync(raw+'/'+entry.manifest)).files.firmware.size);
  const same=harness({remoteVersion:version});await same.firmware.select(same.context,entry);await same.firmware.recover();
  await assert.rejects(same.firmware.upload(()=>{}));assert.equal(same.calls.filter(c=>c.url.endsWith('/ota/firmware')).length,0);
 }
});
