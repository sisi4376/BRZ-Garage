import test from 'node:test';
import assert from 'node:assert/strict';
import { Matrix4 } from '../preview/vehicle-3d/vendor/three.module.js';
import { makePlateMount, createPlates, plateMount } from '../preview/vehicle-3d/vehicle-plate.mjs';

const close=(a,b)=>assert.ok(Math.abs(a-b)<1e-6,`${a} != ${b}`);

test('rounded mount keeps the 440 × 140 face, complete UVs and four clear fixings',()=>{
  const [back,panel,screws]=makePlateMount().children;
  back.geometry.computeBoundingBox();
  const {min,max}=back.geometry.boundingBox;
  close(max.x-min.x, .446);
  close(max.y-min.y, .142);
  close(max.z-min.z, plateMount.depth);
  const {position,uv}=panel.geometry.attributes;
  const cap=panel.geometry.groups.find(g=>g.materialIndex===0);
  const xs=[],ys=[];
  for(let i=cap.start;i<cap.start+cap.count;i++){
    xs.push(position.getX(i)); ys.push(position.getY(i));
    close(uv.getX(i),position.getX(i)/.440+.5);
    close(uv.getY(i),position.getY(i)/.140+.5);
  }
  close(Math.max(...xs)-Math.min(...xs), .44);
  close(Math.max(...ys)-Math.min(...ys), .14);
  screws.geometry.computeBoundingBox();
  const radius=screws.geometry.boundingBox.max.y;
  const holes=[];
  for(let i=0;i<screws.count;i++){
    const m=new Matrix4();
    screws.getMatrixAt(i,m);
    const [x,y]=m.elements.slice(12,14);
    assert.ok(Math.abs(y)+radius < .070-.005-.0012);
    holes.push([Math.round(220+x*1000),Math.round(140-y*2000)/2]);
  }
  assert.deepEqual(holes,[[115,127.5],[115,12.5],[325,127.5],[325,12.5]]);
});

test('both plates share one texture and ignore stale artwork on edits, hide and repaint',t=>{
  const images=[],draws=[];
  const ctx={scale(){},clearRect(){},beginPath(){},arc(){},fill(){},drawImage(img){draws.push(img.src);}};
  globalThis.document={createElement:()=>({getContext:()=>ctx})};
  globalThis.Image=class { constructor(){images.push(this);} };
  t.after(()=>{delete globalThis.document;delete globalThis.Image;});
  const renderer={capabilities:{maxTextureSize:4096,getMaxAnisotropy:()=>8}};
  const plates=createPlates(renderer,()=>{},()=>assert.fail('stale image triggered fallback'));
  const [front,rear]=plates.group.children;
  const face=front.children[1].material[0];
  assert.equal(face,rear.children[1].material[0]);
  assert.equal(face.bumpMap,face.map);
  const show={visible:true};
  plates.update(show,'a');
  plates.update(show,'b');
  images[0].onload();images[0].onerror();
  assert.equal(plates.group.visible,false);
  images[1].onload();
  assert.equal(plates.group.visible,true);
  plates.update({...show,color:'#155dcc'},'b');
  plates.update(show,'c');
  plates.update({visible:false},'c');
  images[2].onload();
  assert.equal(plates.group.visible,false);
  plates.update(show,'b');
  assert.equal(plates.group.visible,true);
  assert.equal(images.length,3);
  assert.deepEqual(draws,['b']);
  plates.setView({detail:1,yaw:0,pitch:0});
  const bright=face.emissiveIntensity;
  plates.setView({detail:1,yaw:Math.PI,pitch:0});
  close(face.emissiveIntensity,bright);
  plates.setView({detail:0,yaw:Math.PI/2,pitch:0});
  assert.ok(face.emissiveIntensity<bright);
});
