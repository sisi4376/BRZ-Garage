const {test}=require('node:test'),assert=require('node:assert/strict'),fs=require('node:fs'),path=require('node:path'),vm=require('node:vm'),crypto=require('node:crypto');
const ts=require('C:/Program Files/Huawei/DevEco Studio/sdk/default/openharmony/ets/build-tools/ets-loader/node_modules/typescript');
const raw=path.join(__dirname,'../entry/src/main/resources/rawfile');
function loadView(){
 let source=fs.readFileSync(path.join(__dirname,'../entry/src/main/ets/components/Vehicle3D.ets'),'utf8').split('  build()')[0]+'\n}';
 source=source.replace('@Component','').replace('export struct Vehicle3D','export class Vehicle3D').replace(/@Prop @Watch\('\w+'\) /g,'').replace(/@State /g,'').replace(/@StorageProp\('garage_foreground'\) @Watch\('updateVisibility'\) /g,'');
 class Response{setResponseCode(n){this.code=n;}setReasonMessage(){}setResponseData(b){this.data=b;}setResponseIsReady(b){this.ready=b;}setResponseMimeType(m){this.mime=m;}setResponseEncoding(){}}
 const compile=code=>ts.transpileModule(code,{compilerOptions:{module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2020}}).outputText;
 const layout={};
 vm.runInNewContext(compile(fs.readFileSync(path.join(__dirname,'../entry/src/main/ets/core/PlateLayout.ts'),'utf8')),{exports:layout});
 const imports={
   '@kit.ArkWeb':{webview:{WebviewController:class{}}},
   '@kit.ArkTS':{util:{Base64Helper:class{encodeToStringSync(bytes){return Buffer.from(bytes).toString('base64');}}}},
   '../core/Archive':{utf8Encode:s=>Buffer.from(s),utf8Decode:b=>Buffer.from(b).toString('utf8')},
   '../core/AppVersion':{APP_VERSION:'test'},
   '../core/VehicleAngles':require('../test-output/core/VehicleAngles'),
   '../core/TpmsArtwork':require('../test-output/core/TpmsArtwork'),
   '../platform/TpmsCache':{readArtwork:()=>'',saveArtwork:()=>{}},
   '../platform/VehiclePreview':{readPreview:async()=>'',writePreview:async()=>{}},
   '../core/PlateLayout':layout
 };
 const exports={};vm.runInNewContext(compile(source),{exports,require:id=>imports[id]||{},WebResourceResponse:Response,setTimeout,clearTimeout});
 const view=new exports.Vehicle3D();view.getUIContext=()=>({getHostContext:()=>({resourceManager:{getRawFileContent:async name=>new Uint8Array(fs.readFileSync(path.join(raw,name)))}})});
 return view;
}
test('3D SVG reuses the plate preview, including the dot, slots and centred glyphs',async()=>{
 const view=loadView();
 view.ready=true;view.alive=true;view.plate='粤B·BR086';
 view.trimJson=JSON.stringify({caliper:'#f2af17',front:'on',rear:'off',fin:'off',wheel:'black'});
 let payload;
 view.run=script=>{payload=JSON.parse(script.slice(script.indexOf('(')+1,-1));};
 await view.sendState();
 assert.ok(payload.visible);
 assert.deepEqual(payload.trim,JSON.parse(view.trimJson));
 const svg=Buffer.from(payload.plateUrl.split(',')[1],'base64').toString('utf8');
 assert.ok(svg.includes('width="2640" height="840"'));
 assert.ok(svg.includes('stroke-width="2.4"'));
 assert.ok(svg.includes('cx="134.5"'));
 for(const x of [15.5,72.5,151.5,208.5,265.5,322.5,379.5])assert.ok(svg.includes('translate('+x+',25)'));
 const glyphs=JSON.parse(fs.readFileSync(raw+'/plate/glyphs.json','utf8')).glyphs;
 for(const layer of glyphs.R)assert.ok(svg.includes('d="'+layer.path+'"'));
 view.plate='';await view.sendState();
 assert.equal(payload.visible,false);assert.equal(payload.plateUrl,'');
});
test('stage accepts the first measurement before model load and ignores updates after leaving',()=>{
 const view=loadView();
 view.aboutToAppear();
 try{
  view.ready=true;
  assert.equal(view.loaded,false);
  view.host.expand(36);
  assert.equal(view.extra,36);
  view.host.expand(500);assert.equal(view.extra,520 - 188);
  view.host.expand(0);assert.equal(view.extra,0);
 }finally{view.ready=false;view.aboutToDisappear();}
 view.host.expand(36);assert.equal(view.extra,0);
});
test('the stage starts light and switching colors preserves the car without a gesture row',async()=>{
 const view=loadView();
 view.ready=true;view.alive=true;view.model='ZC6';view.color='#141a22';
 const updates=[];
 view.run=script=>updates.push(JSON.parse(script.slice(script.indexOf('(')+1,-1)));
 view.headerSpace=120;await view.sendState();
 view.lightStage=false;view.headerSpace=0;await view.sendState();
 view.lightStage=true;view.headerSpace=120;await view.sendState();
 assert.equal(updates[0].lightStage,true);
 assert.equal(updates[0].stageHeight,188);
 assert.equal(updates[0].headerSpace,120);
 assert.deepEqual(updates.map(r=>r.previewKey),['1','2','3']);
 assert.deepEqual(updates[1],{...updates[0],lightStage:false,headerSpace:0,previewKey:'2'});
 assert.deepEqual(updates[2],{...updates[0],previewKey:'3'});
 const html=fs.readFileSync(raw+'/vehicle-3d/app.html','utf8');
 assert.doesNotMatch(html,/id="(guide|pose|hint|focus)"/);
 assert.match(html,/id="viewport" role="img" aria-label=/);
});
test('3D interceptor serves bundled modules and denies remote URLs, traversal and unknown resources',async()=>{
 const view=loadView();
 for(const url of ['https://example.com/a','https://brz.local/vehicle-3d/../secret','file:///data/private','https://brz.local/vehicle-3d/%2e%2e/secret'])assert.equal(view.intercept(url).code,403);
 const ok=view.intercept('https://brz.local/vehicle-3d/real-models.js?v=4.1.3'),missing=view.intercept('https://brz.local/vehicle-3d/missing.js');await new Promise(r=>setImmediate(r));
 assert.equal(ok.code,200);assert.equal(ok.mime,'text/javascript');assert.equal(ok.ready,true);assert.ok(ok.data.byteLength>1000);assert.equal(missing.code,404);assert.equal(missing.ready,true);
});
const main=process.env.BRZ_ANDROID_REFERENCE_ROOT||path.resolve(__dirname,'../..');
const hash=p=>crypto.createHash('sha256').update(fs.readFileSync(p)).digest('hex');
test('bundled licensed 3D renderer and plate glyphs match Android',()=>{
 const names=['app.html','real-models.js','vehicle-top.mjs','vehicle-camera.mjs','vehicle-plate.mjs','vehicle-trim.mjs','vehicle-tyres.mjs','vehicle-brakes.mjs','vehicle-finish.mjs','vehicle-cn.mjs','vendor/three.module.js','vendor/GLTFLoader.js','vendor/BufferGeometryUtils.js','vendor/THREE-LICENSE.txt',...['zd8','zc6'].flatMap(m=>['vehicle.glb','source.json','original/license.txt'].map(n=>'models/'+m+'/'+n))];
 assert.equal(hash(raw+'/plate/glyphs.json'),hash(main+'/android_app/app/src/main/assets/license_plate_vector/glyphs.json'));
 for(const name of names)assert.equal(hash(raw+'/vehicle-3d/'+name),hash(main+'/preview/vehicle-3d/'+name),name);
});
test('firmware matches its declared version',()=>{
 const manifest=JSON.parse(fs.readFileSync(raw+'/firmware/latest.json','utf8'));
 const android=main+'/android_app/app/src/main/assets/firmware';
 const current=JSON.parse(fs.readFileSync(android+'/latest.json','utf8'));
 const reference=manifest.firmware.version===current.firmware.version?android:android+'/history/'+manifest.firmware.version;
 assert.deepEqual(manifest,JSON.parse(fs.readFileSync(reference+'/latest.json','utf8')));
 const info=manifest.files.firmware,bytes=fs.readFileSync(raw+'/firmware/'+info.path);
 assert.equal(bytes.length,info.size);assert.equal(hash(raw+'/firmware/'+info.path),info.sha256);
 assert.equal(hash(raw+'/firmware/'+info.path),hash(reference+'/'+info.path));
});

test('home and settings use the actual heights requested by the Android host',async()=>{
 const android=fs.readFileSync(main+'/android_app/app/src/main/java/com/brz/gauge/trips/MainActivity.kt','utf8');
 const ark=fs.readFileSync(path.join(__dirname,'../entry/src/main/ets/pages/Index.ets'),'utf8');
 const [,home,image]=android.match(/dp\(if \(state.show3DVehicle\) (\d+) else (\d+)\)/);
 const [,preview]=android.match(/stage.addView\(preview, LinearLayout.LayoutParams\(-1, dp\((\d+)\)/);
 assert.equal(preview,home);
 assert.ok(ark.includes('stageHeight:'+home+','));
 assert.match(ark,/vehicleArtwork\(true\)[^\n]*left:this.lightStage\?0:18,right:this.lightStage\?0:18/);
 const fallback=fs.readFileSync(path.join(__dirname,'../entry/src/main/ets/components/VehicleArtwork.ets'),'utf8');
 assert.ok(fallback.includes('stageHeight: number = '+image));
 const view=loadView();view.ready=true;view.alive=true;
 const frames=[];view.run=s=>frames.push(JSON.parse(s.slice(s.indexOf('(')+1,-1)));
 await view.sendState();view.stageHeight=+preview;await view.sendState();
 assert.deepEqual(frames.map(f=>f.stageHeight),[+home,+preview]);
});

test('3D picker, detail names and default-angle bridge match the Android host without feedback loops', async()=>{
 const host=fs.readFileSync(main+'/android_app/app/src/main/java/com/brz/gauge/trips/Vehicle3DView.kt','utf8');
 const angles=require('../test-output/core/VehicleAngles');
 const pairs=part=>[...part.matchAll(/"([a-zA-Z:]+)" to "([^"]+)"/g)].map(m=>[m[1],m[2]]);
 const source=host.split('val OVERVIEWS = linkedMapOf(')[1].split('private const val ORIGIN')[0];
 assert.deepEqual(angles.OVERVIEW_ANGLES,pairs(source.split('val ANGLES')[0]).map(([key])=>key));
 assert.deepEqual(angles.ANGLE_LABELS,Object.fromEntries(pairs(source)));
 assert.equal(angles.vehicleAngle('__proto__'),'front');
 const view=loadView(),events=[],scripts=[];
 view.onAngleChanged=(body,angle)=>events.push([body,angle]);view.run=s=>scripts.push(s);
 view.defaultAngle='side';view.angle='tail';view.aboutToAppear();
 try{
  assert.ok(view.startUrl.endsWith('/app.html?model=zd8'));
  view.host.ready();const payload=JSON.parse(scripts[0].slice(scripts[0].indexOf('(')+1,-1));
  assert.equal(payload.defaultAngle,'side');assert.equal(payload.initialAngle,'tail');
  view.host.angleChanged('zc6','rear');view.host.angleChanged('zd8','bad');assert.equal(events.length,0);
  view.host.angleChanged('zd8','rightFront');assert.deepEqual(events,[['ZD8','rightFront']]);
  view.angle='rightFront';view.chooseAngle();assert.equal(scripts.length,1);
  view.angle='left';view.chooseAngle();assert.ok(scripts[1].endsWith('chooseAngle("left")'));
  view.foreground=false;view.updateVisibility();assert.ok(scripts.at(-1).endsWith('setActive(false)'));
  view.onScreen=false;view.foreground=true;view.updateVisibility();assert.ok(scripts.at(-1).endsWith('setActive(false)'));
  view.onScreen=true;view.updateVisibility();assert.ok(scripts.at(-1).endsWith('setActive(true)'));
 }finally{view.aboutToDisappear();}
 view.host.angleChanged('zd8','nose');assert.equal(events.length,1);
});

test('a cached startup frame is scoped to car, plate, angle and stage, and corrupt previews are ignored',async()=>{
 const files=new Map();
 const io={OpenMode:{},stat:async p=>({size:files.get(p)?.length||0}),readText:async p=>files.get(p),
 open:async p=>({fd:p}),write:async(p,b)=>{files.set(p,Buffer.from(b).toString());return b.byteLength;},
 close:async()=>{},rename:async(p,q)=>{files.set(q,files.get(p));files.delete(p);},unlink:async p=>files.delete(p)};
 const source=fs.readFileSync(path.join(__dirname,'../entry/src/main/ets/platform/VehiclePreview.ets'),'utf8');
 const code=ts.transpileModule(source,{compilerOptions:{module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2020}}).outputText;
 const api={};vm.runInNewContext(code,{exports:api,require:id=>id==='@kit.CoreFileKit'?{fileIo:io}:{utf8Encode:v=>new TextEncoder().encode(v)}});
 const v=loadView();v.plate='京A·12345';
 const key=v.appearanceKey(),png='iVBORw0KGgo=';
 await api.writePreview('cache','ZD8',188,key,png);
 assert.equal(await api.readPreview('cache','ZD8',188,key),'data:image/png;base64,'+png);
 for(const [model,stage] of [['ZC6',188],['ZD8',180]])assert.equal(await api.readPreview('cache',model,stage,key),'');
 v.plate='';assert.equal(await api.readPreview('cache','ZD8',188,v.appearanceKey()),'');
 v.plate='京A·12345';v.defaultAngle='rear';
 assert.equal(await api.readPreview('cache','ZD8',188,v.appearanceKey()),'');
 await api.writePreview('cache','ZD8',188,v.appearanceKey(),'invalid');
 assert.equal(await api.readPreview('cache','ZD8',188,v.appearanceKey()),'');
 assert.equal(files.size,1);
});
