// Run from the repository root with Node and a Chromium executable. The same
// renderer and bridge as the two apps supply the indexed bytes (see NOTICE.md).
// node tools/generators/render_tpms_car.mjs [path-to-chrome] [--check]
import fs from 'node:fs';
import http from 'node:http';
import os from 'node:os';
import path from 'node:path';
import {spawn} from 'node:child_process';
import {randomUUID} from 'node:crypto';

const chrome = process.argv.slice(2).find(x=>x!=='--check') || process.env.CHROME ||
  (process.platform==='win32'?'C:/Program Files/Google/Chrome/Application/chrome.exe':'chromium');
if (!process.env.BRZ_VEHICLE_ASSETS || !fs.existsSync(process.env.BRZ_VEHICLE_ASSETS)) {
  throw new Error('Set BRZ_VEHICLE_ASSETS to a local vehicle-3d source directory to regenerate the TPMS artwork.');
}
const root=path.join(process.env.BRZ_VEHICLE_ASSETS, '/'), profile=fs.mkdtempSync(path.join(os.tmpdir(),'brz-top-'));
const token=randomUUID(), images=new Map(), pending=[];
const bridge=`
const model=new URLSearchParams(location.search).get('model');
document.getElementById('viewport').style.width='400px';
window.BrzHost={
  ready(){window.BrzVehicle.apply({model,artKey:model,color:'#155dcc',finish:'gloss',trim:{},
    defaultAngle:'front',initialAngle:'front',lightStage:true,stageHeight:188,visible:false})},
  loaded(){},expand(){},angleChanged(){},failed(){throw Error('Model load failed')},
  async art(key,data){
    await fetch('${token}/'+key,{method:'POST',body:Uint8Array.from(atob(data),c=>c.charCodeAt(0))});
    if(model==='zd8')location.replace('app.html?model=zc6');
  }
};`;
const server=http.createServer((req,res)=>{
  const file=new URL(req.url,'http://localhost').pathname.slice(1);
  if(file==='pending.png'){pending.push(res);return;}
  if(file==='bridge.js'){res.setHeader('Content-Type','text/javascript');res.end(bridge);return;}
  if(req.method==='POST' && [token+'/zc6',token+'/zd8'].includes(file)){
    if(Number(req.headers['content-length'])!==37456){res.writeHead(400).end();return;}
    const chunks=[];
    req.on('data',b=>chunks.push(b)).on('end',()=>{
      const data=Buffer.concat(chunks);
      if(data.length===37456 && data.subarray(1024).some(b=>b))images.set(file.slice(-3),data);
      res.end('ok');
      if(images.size===2)pending.forEach(r=>r.end());
    });
    return;
  }
  if(!/^[\w/-]+(?:\.module)?\.(?:html|mjs|js|glb)$/.test(file)||!fs.existsSync(root+file)){
    res.writeHead(404).end();return;
  }
  if(file==='app.html'){
    // Hold the screenshot until the asynchronously loaded GLBs have both rendered.
    res.setHeader('Content-Type','text/html');
    res.end(fs.readFileSync(root+file,'utf8').replace('<script type="module"',
      '<img hidden src="pending.png"><script src="bridge.js"></script><script type="module"'));
    return;
  }
  res.setHeader('Content-Type',file.endsWith('.glb')?'model/gltf-binary':'text/javascript');
  fs.createReadStream(root+file).pipe(res);
});
try{
  await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));
  const proc=spawn(chrome,['--headless','--use-angle=swiftshader','--enable-unsafe-swiftshader',
    '--disable-extensions','--disable-background-networking','--no-first-run','--window-size=600,740',
    '--force-device-scale-factor=2.5','--screenshot='+path.join(profile,'check.png'),
    '--user-data-dir='+profile,'http://127.0.0.1:'+server.address().port+'/app.html?model=zd8'],
    {windowsHide:true,stdio:'inherit',timeout:90000});
  await new Promise((resolve,reject)=>proc.on('error',reject).on('close',resolve));
  if(images.size!==2)throw Error('No complete pair of vehicle images');
  for(const [model,data] of images){
    const name='ui_img_tpms_'+(model==='zc6'?'zc6':'car');
    const output='firmware/main/export_path/images/'+name+'.c';
    let source=`// App orthographic render of Subaru BRZ (${model.toUpperCase()}), Mona x Supercars, CC BY 4.0. See NOTICE.md.
#include "lvgl.h"
static const uint8_t data[] = {
`;
    for(let i=0;i<data.length;i+=32)source+='    '+data.subarray(i,i+32).join(',')+',\n';
    source+=`};
const lv_img_dsc_t ${name} = {
    .header = {.cf = LV_IMG_CF_INDEXED_8BIT, .w = 132, .h = 276},
    .data_size = sizeof(data), .data = data,
};
`;
    if(process.argv.includes('--check')){
      if(fs.readFileSync(output,'utf8').replaceAll('\r\n','\n')!==source)throw Error('Different render: '+model);
    }else fs.writeFileSync(output,source);
    console.log(model,data.length);
  }
}finally{
  server.close();
  if(path.dirname(path.resolve(profile))===path.resolve(os.tmpdir()) && path.basename(profile).startsWith('brz-top-'))
    fs.rmSync(profile,{recursive:true,force:true,maxRetries:3});
}
