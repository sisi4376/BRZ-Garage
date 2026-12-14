const {test} = require('node:test');
const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const path = require('node:path');
const fs = require('node:fs');
const vm = require('node:vm');
const ts = require((process.env.DEVECO_HOME || 'C:/Program Files/Huawei/DevEco Studio') +
  '/sdk/default/openharmony/ets/build-tools/ets-loader/node_modules/typescript');
const B = require('../test-output/core/BootClip');

// JPEG marker fixture. Image decompression is done by ImageKit and the firmware decoder.
function frame(n = 96) {
  const bytes = new Uint8Array(n);
  bytes.set([255,216,255,224,0,4,0,0,255,192,0,17,8,1,64,1,64,3,1,34,0,2,17,1,3,17,1,255,218]);
  bytes.set([255,217], n - 2);
  return bytes;
}
const still = {still:true,duration:2000,frames:[frame()]};
const movie = {still:false,duration:10000,frames:Array.from({length:100}, () => frame(512))};

test('boot media samples single-loop GIFs by frame delay and enforces the 10 second boundary', () => {
  assert.deepEqual(B.gifPlan([50,150,220,80]), {duration:500,indices:[0,1,2,2,2]});
  assert.deepEqual(B.gifPlan([0,0,0]), {duration:300,indices:[0,1,2]});
  assert.equal(B.sampleCount(1),1);
  assert.equal(B.sampleCount(101),2);
  assert.equal(B.sampleCount(10000),100);
  for (const duration of [NaN,Infinity,0,-1,10001,1.5]) assert.throws(() => B.sampleCount(duration));
  for (const delays of [[],[-1],[5000,5001],[undefined]]) assert.throws(() => B.gifPlan(delays));
});

test('BRZJ encodes exact little-endian still and animation layouts and rejects malformed files', () => {
  for (const clip of [still,movie]) {
    const bytes = B.encodeBootClip(clip);
    assert.deepEqual(B.decodeBootClip(bytes),clip);
    assert.equal(Buffer.from(bytes.subarray(0,4)).toString(),'BRZJ');
    const view = new DataView(bytes.buffer);
    assert.deepEqual([4,8,12,16,20].map(i => view.getUint32(i,true)),
      [clip.still ? 1 : 2,clip.duration,clip.frames.length,320,clip.frames[0].length]);
    for (const offset of [0,4,8,12,16,20,24,24+9,24+14,bytes.length-1]) {
      const bad = bytes.slice(); bad[offset] ^= 255;
      assert.throws(() => B.decodeBootClip(bad));
    }
    assert.throws(() => B.decodeBootClip(bytes.slice(0,-1)));
    assert.throws(() => B.decodeBootClip(new Uint8Array(bytes.length+1).map((v,i) => bytes[i])));
  }
  assert.throws(() => B.encodeBootClip({...still,frames:[frame(131073)]}));
  assert.throws(() => B.encodeBootClip({...movie,frames:Array(100).fill(frame(26214))}));
  assert.throws(() => B.encodeBootClip({...movie,duration:10001}));
});

function harness(options = {}) {
  const address = 'AA:BB:CC:DD:EE:01';
  const manifest = JSON.parse(fs.readFileSync(path.join(__dirname,'../entry/src/main/resources/rawfile/firmware/latest.json')));
  Object.assign(manifest.device,{boot_overlay:options.old ? 0 : 1,boot_id:'001122334455'});
  const wifi = {ip:'192.168.4.1',port:80,ssid:options.ssid || 'OBD-Gauge-OTA-4455',password:'88888888',token:'token'};
  const requests = [], modules = {};
  let starts = 0, binding = address;
  const bluetooth = {
    session:async (_,a,p,f) => { assert.equal(a,address); return f(); },
    read:async id => { assert.equal(id,1); return Buffer.from(JSON.stringify(manifest)); },
    startOta:async () => { starts++; }, readOta:async () => { throw Error('BLE was released by the gauge'); }
  };
  const sha256 = b => crypto.createHash('sha256').update(b).digest('hex');
  const repository = {binding:()=>binding,archive:{sha256:async b => sha256(b)}};
  const http = {RequestMethod:{GET:'GET',POST:'POST'},HttpDataType:{STRING:0},createHttp:()=>({
    destroy:()=>{}, request: async (url,opts) => {
      const headers = {...opts.header};
      requests.push({url,headers,data:opts.extraData,timeout:opts.readTimeout});
      let result;
      if (url.endsWith('/ota/info')) result = {...manifest,device:{...manifest.device,...options.remote}};
      else if (url.endsWith('/ota/discover')) result = wifi;
      else if (headers['X-Last']==='0') result = {ok:true,
        nextOffset:options.badOffset ? 1 : Number(headers['X-Offset'])+opts.extraData.byteLength};
      else result = {ok:true,installed:!options.noAck};
      return {responseCode:200,result:JSON.stringify(result)};
    }
  })};
  const mock = id => id==='@kit.NetworkKit' ? {http} : id==='./Bluetooth' ? {bluetooth} :
    id==='./Repository' ? {repository} : id.startsWith('../core/') ? require('../test-output/core/'+id.split('/').pop()) : modules[id] || {};
  for (const name of ['Firmware','BootUpload']) {
    const js = ts.transpileModule(fs.readFileSync(path.join(__dirname,'../entry/src/main/ets/platform/'+name+'.ets'),'utf8'),
      {compilerOptions:{target:ts.ScriptTarget.ES2020,module:ts.ModuleKind.CommonJS}}).outputText;
    const exports = {};
    vm.runInNewContext(js,{exports,require:mock,Uint8Array,ArrayBuffer,JSON,Error,Number,setTimeout:f=>setTimeout(f,0)});
    modules['./'+name] = exports;
  }
  const host = new modules['./BootUpload'].BootUpload();
  return {host,requests,starts:()=>starts,sha256,switchGauge:()=>{binding='other';},
    prepare:clip=>host.prepare({},address,clip,()=>{}),send:()=>host.upload(()=>{})};
}

test('OTA writes only the selected BRZJ package with confirmed chunks and SHA, then clears credentials', async () => {
  const h = harness(), bytes = B.encodeBootClip(movie);
  assert.match(await h.prepare(movie),/OBD-Gauge-OTA-4455/); await h.send();
  assert.ok(h.requests[0].url.endsWith('/ota/info'));
  assert.ok(h.requests[1].url.endsWith('/ota/discover'));
  const posts = h.requests.slice(2);
  assert.ok(posts.length > 1);
  const received = Buffer.concat(posts.map(p => Buffer.from(p.data)));
  assert.deepEqual(received,Buffer.from(bytes));
  posts.forEach(({url,headers},i) => {
    assert.ok(url.endsWith('/ota/bootmedia'));
    assert.equal(headers['X-Offset'],String(i*16384));
    assert.equal(headers['X-Last'],i===posts.length-1?'1':'0');
    assert.equal(headers['X-OTA-Manifest-Size'],'20');
    assert.equal(headers['X-OTA-SHA256'],h.sha256(bytes));
    assert.equal(headers['X-OTA-Size'],String(bytes.length));
    assert.equal(headers['X-OTA-Token'],'token');
  });
  assert.equal(posts.at(-1).timeout,90000);
  assert.equal(h.host.wifi,null);
  await assert.rejects(h.send());
});

test('restore posts an empty body, and both media operations require final installation confirmation', async () => {
  const h = harness();
  await h.prepare(null); await h.send();
  assert.equal(h.requests.length,3);
  assert.ok(h.requests[2].url.endsWith('/ota/bootmedia/default'));
  assert.equal(h.requests[2].data.byteLength,0);
  for (const clip of [null,still,movie]) {
    const no = harness({noAck:true}); await no.prepare(clip); await assert.rejects(no.send(),/写入确认/);
    await assert.rejects(no.send());
    assert.equal(no.host.wifi,null);
  }
  const bad = harness({badOffset:true}); await bad.prepare(movie); await assert.rejects(bad.send(),/接收位置/);
  assert.equal(bad.requests.length,3);
});

test('old firmware, a different hotspot, or a switched binding cannot be written', async () => {
  const old = harness({old:true});
  await assert.rejects(old.prepare(still),/暂不支持/);
  assert.equal(old.starts(),0);
  for (const remote of [{boot_overlay:0},{boot_id:'FFEEDDCCBBAA'},{board:'unknown'}]) {
    const wrong = harness({remote}); await wrong.prepare(null); await assert.rejects(wrong.send());
    assert.equal(wrong.requests.length,1);
    assert.equal(wrong.requests[0].headers['X-OTA-Token'],undefined);
  }
  const switched = harness(); await switched.prepare(movie); switched.switchGauge(); await assert.rejects(switched.send());
  assert.equal(switched.requests.length,0);
  const wrongSsid = harness({ssid:'OBD-Gauge-OTA-5566'});
  await wrongSsid.prepare(movie); await assert.rejects(wrongSsid.send());
  assert.equal(wrongSsid.requests.length,2);
});

test('hotspot cancellation also verifies identity before sending the session token', async () => {
  const h = harness();
  await h.prepare(movie); await h.host.cancel();
  assert.ok(h.requests[2].url.endsWith('/ota/cancel'));
  assert.equal(h.requests[2].headers['X-OTA-Token'],'token');
  await assert.rejects(h.send());
  const wrong = harness({remote:{boot_id:'CCCCCCCC4455'}});
  await wrong.prepare(null); await assert.rejects(wrong.host.cancel());
  assert.equal(wrong.requests.length,1);
});

function libraryHarness(kind, duration=220) {
  const files = new Map(), times = [], crop = [], origins = [], released = [];
  const size = {width:640,height:320};
  const pixels = () => ({getImageInfo:async()=>({size}),release:async()=>released.push('pixel')});
  const image = {
    createImageSource:()=>({
      getImageInfo:async()=>({size,mimeType:'image/'+kind}),getFrameCount:async()=>3,
      getDelayTimeList:async()=>[60,150,90],getImageProperty:async()=>'Top-left',
      createPixelMap:async opts=>{times.push(opts.index);return pixels();},release:async()=>released.push('source')
    }),
    PropertyKey:{ORIENTATION:1},
    createImagePacker:()=>({packing:async()=>frame().buffer,release:async()=>released.push('packer')})
  };
  const media = {
    createAVMetadataExtractor:async()=>({fetchMetadata:async()=>({duration:String(duration),videoWidth:'640',videoHeight:'320'}),
      release:async()=>released.push('metadata')}),
    createAVImageGenerator:async()=>({fetchFrameByTime:async(us,query,params)=>{
      assert.equal(query,3);assert.equal(params.width,640);assert.equal(params.height,320);times.push(us);return pixels();
    },release:async()=>released.push('generator')}),
    AVImageQueryOptions:{AV_IMAGE_QUERY_CLOSEST:3}
  };
  const fileIo = {
    OpenMode:{READ_ONLY:1},open:async()=>({fd:1}),close:async()=>released.push('fd'),accessSync:p=>files.has(p),
    listFileSync:()=>Array.from(files.keys()).map(p=>p.split('/').pop()),mkdirSync:()=>{},
    renameSync:(a,b)=>{files.set(b,files.get(a));files.delete(a);},unlinkSync:p=>files.delete(p),
    statSync:p=>({size:files.get(p).length})
  };
  const modules = {
    '@kit.ArkUI':{LengthMetricsUnit:{PX:1}},'@kit.ImageKit':{image},'@kit.MediaKit':{media},
    '@kit.CoreFileKit':{fileIo,fileUri:{getUriFromPath:p=>p}},
    '@kit.MediaLibraryKit':{photoAccessHelper:{PhotoSelectOptions:class{},PhotoViewMIMETypes:{VIDEO_TYPE:1,IMAGE_TYPE:2},
      PhotoViewPicker:class {async select(){return {photoUris:['picked']};}}}},
    './Repository':{repository:{archive:{sha256:async b=>crypto.createHash('sha256').update(b).digest('hex')}}},
    './ArchiveRuntime':{writeFile:(p,b)=>files.set(p,b),readFile:p=>files.get(p)}
  };
  const js=ts.transpileModule(fs.readFileSync(path.join(__dirname,'../entry/src/main/ets/platform/BootLibrary.ets'),'utf8'),
    {compilerOptions:{target:ts.ScriptTarget.ES2020,module:ts.ModuleKind.CommonJS}}).outputText;
  const exports = {};
  vm.runInNewContext(js,{exports,require:id=>modules[id] || require('../test-output/core/'+id.split('/').pop()),
    Uint8Array,ArrayBuffer,Error,Number,RenderingContextSettings:class{},
    OffscreenCanvasRenderingContext2D:class {
      save(){} restore(){} translate(...args){origins.push(args);} rotate(){} fillRect(){} drawImage(_, ...args){crop.push(args);} getPixelMap(){return pixels();}
    }});
  const library=new exports.BootLibrary('local');
  return {library,files,times,crop,origins,released,pick:async (view=new B.BootFraming())=>
    library.save(await library.pick(kind==='video'),view,()=>{})};
}

test('Harmony media adapters sample microseconds, center-crop, and keep only verified clips and covers', async () => {
  for (const kind of ['video','gif','jpeg']) {
    const h=libraryHarness(kind);
    const path=await h.pick();
    assert.deepEqual(h.times,kind==='video'?[0,100000,200000]:kind==='gif'?[0,1,1]:[undefined]);
    assert.deepEqual(h.crop[0],[-320,-160,640,320]);
    assert.deepEqual(h.origins[0],[160,160]);
    assert.equal(h.released.filter(i=>i==='pixel').length,h.times.length*2);
    const item=h.library.list()[0];
    assert.equal(item.path,path);assert.equal(h.files.size,2);
    assert.equal((await h.library.read(item)).duration,kind==='video'?220:kind==='gif'?300:2000);
    assert.equal(await h.pick(),path);assert.equal(h.files.size,2);
    h.files.get(path)[24]^=1;
    await assert.rejects(h.library.read(item),/损坏/);
    h.library.remove(item);assert.equal(h.files.size,0);
  }
  const long=libraryHarness('video',10001);
  await assert.rejects(long.pick(),/10 秒/);
  assert.deepEqual(long.released,['metadata','fd']);assert.equal(long.times.length,0);
});

test('circle fit preserves corners, focus stays anchored and pan is bounded after rotation', () => {
  for(const [w,h,rotation] of [[1,1,1],[1920,1080,1],[480,800,1],[800,480,6],[500,240,8]]){
    const b = new B.BootBounds(w,h,rotation);
    assert.ok(Math.abs(Math.hypot(w,h)*b.fit/Math.min(w,h)-1)<1e-9);
    assert.equal(b.width,(rotation>=5?h:w)/Math.min(w,h));
    const origin = new B.BootFraming();
    const pan = b.adjust(origin,2,.12,-.17);
    const zoom = b.adjust(pan,8);
    assert.equal(zoom.x,.48); assert.equal(zoom.y,-.68);
    const tiny = b.adjust(origin,0,100,-100);
    assert.equal(tiny.zoom,b.fit/4);
    assert.ok(Math.hypot(Math.max(0,Math.abs(tiny.x)-tiny.zoom*b.width/2),
      Math.max(0,Math.abs(tiny.y)-tiny.zoom*b.height/2))<.5);
    const edge = b.adjust(origin,100,-500,200);
    assert.equal(edge.zoom,8);
    assert.equal(edge.x,-4*b.width);assert.equal(edge.y,4*b.height);
  }
});

test('poster does not save a file, all frames receive the same pan and zoom, empty space is retained', async () => {
  for(const kind of ['video','gif','jpeg']){
    const h=libraryHarness(kind);
    const input=await h.library.pick(kind==='video');
    const poster=await h.library.poster(input);
    assert.equal(h.files.size,0);
    assert.equal(poster.bounds.fit,1/Math.sqrt(5));
    await poster.pixels.release();
    await h.library.save(input,new B.BootFraming(4,-1,.25),()=>{});
    assert.equal(h.crop.length,kind==='jpeg'?1:3);
    for(let i=0;i<h.crop.length;i++){
      assert.deepEqual(h.crop[i],[-1280,-640,2560,1280]);
      assert.deepEqual(h.origins[i],[-160,240]);
    }
    const small=libraryHarness(kind);
    await small.pick(new B.BootFraming(.25));
    assert.deepEqual(small.crop[0],[-80,-40,160,80]);
  }
});
