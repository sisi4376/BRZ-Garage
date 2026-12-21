import test from 'node:test';
import assert from 'node:assert/strict';
import { Matrix4, Mesh, MeshBasicMaterial, Raycaster, Vector3 } from '../preview/vehicle-3d/vendor/three.module.js';
import { makePlateMount, createPlates, plateMount, traceInk, buildLettering } from '../preview/vehicle-3d/vehicle-plate.mjs';
import { VehicleCamera } from '../preview/vehicle-3d/vehicle-camera.mjs';

const close=(a,b)=>assert.ok(Math.abs(a-b)<1e-6,`${a} != ${b}`);

test('plate swipe alternates full and angled views on the same bumper, including mid-flight',()=>{
  for(const rear of [false,true])for(const reduced of [false,true]){
    const camera=new VehicleCamera(true);
    camera.frontPlateZ=2.165;camera.rearPlateZ=-2.04;
    camera.preset(rear?'tail':'nose');
    const end=rear?'rearPlate':'plate';
    for(const name of [end,end+'Angle',end]){
      const choice=camera.releaseDrag(camera.startDrag(),camera.plateActive?72:0,camera.plateActive?0:-70,150,true);
      assert.equal(choice.name,name);
      camera.transitionTo(choice.name,0,reduced);
      assert.equal(camera.plateAngled,name.endsWith('Angle'));
      assert.equal(camera.plateActive,true);
      if(reduced)assert.equal(camera.flight,null);
      for(let t=0;t<=1200;t+=30){
        camera.advance(t);
        assert.ok(camera.position(1.7)[2]*(rear?-1:1)>2.2);
      }
      close(camera.target[2],rear?camera.rearPlateZ:camera.frontPlateZ);
    }
    camera.transitionTo(camera.releaseDrag(camera.startDrag(),72,0,130,true).name,1300,false);
    camera.advance(1500);
    const eye=camera.position(1.7);
    camera.transitionTo(camera.releaseDrag(camera.startDrag(),72,0,130,true).name,1500,false);
    camera.advance(1500);
    assert.deepEqual(camera.position(1.7),eye);
    assert.equal(camera.mode,end);
    camera.setActive(false);
    assert.equal(camera.plateActive,false);
  }
});

function counterMask() {
  const data=new Uint8Array(64*96*4);
  for(let y=3;y<93;y++)for(let x=10;x<55;x++){
    if(x>20 && x<45 && ((y>12 && y<42)||(y>53 && y<83)))continue;
    data[(y*64+x)*4]=255;
  }
  return {width:64,height:96,data};
}

test('caps and walls are real surfaces, with two holes open down to the backing',()=>{
  const shapes=traceInk(counterMask(),1,1,188,22);
  assert.equal(shapes.length,1);
  assert.equal(shapes[0].holes.length,2);
  const geometry=buildLettering(shapes);
  geometry.computeBoundingBox();
  close(geometry.boundingBox.max.z,.0022);
  assert.ok(geometry.boundingBox.min.z<=0);
  const material=new MeshBasicMaterial();
  const mesh=new Mesh(geometry,[material,material]);
  const shoot=(x,y,z,dx,dz)=>new Raycaster(new Vector3(x,y,z),new Vector3(dx,0,dz)).intersectObject(mesh);
  for(const y of [-.02,.02]){
    assert.equal(shoot(0,y,.01,0,-1).length,0);
    assert.equal(shoot(0,y,.001,1,0)[0].face.materialIndex,1);
  }
  close(shoot(0,0,.01,0,-1)[0].point.z,.0022);
  assert.equal(shoot(-.04,0,.001,1,0)[0].face.materialIndex,1);
  assert.equal(shoot(-.04,0,.003,1,0).length,0);
});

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
  const ctx={scale(){},clearRect(){},beginPath(){},arc(){},fill(){},drawImage(img){draws.push(img.src);},
    getImageData:counterMask,save(){},restore(){},fillRect(){},moveTo(){},lineTo(){},closePath(){}};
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
  const geo=front.getObjectByName('raised-plate-letters').geometry;
  assert.equal(geo,rear.getObjectByName('raised-plate-letters').geometry);
  let disposals=0;
  geo.addEventListener('dispose',()=>disposals++);
  plates.update({...show,color:'#155dcc'},'b');
  plates.update(show,'c');
  plates.update({visible:false},'c');
  images[2].onload();
  assert.equal(plates.group.visible,false);
  plates.update(show,'b');
  assert.equal(plates.group.visible,true);
  assert.equal(images.length,3);
  assert.deepEqual(draws,['b']);
  assert.equal(disposals,0);
  plates.update(show,'d');
  images[3].onload();
  assert.equal(disposals,1);
  assert.notEqual(geo,front.getObjectByName('raised-plate-letters').geometry);
  assert.equal(front.children.length,4);
  plates.setView({detail:1,yaw:0,pitch:0});
  const bright=face.emissiveIntensity;
  plates.setView({detail:1,yaw:Math.PI,pitch:0});
  close(face.emissiveIntensity,bright);
  plates.setView({detail:0,yaw:Math.PI/2,pitch:0});
  assert.ok(face.emissiveIntensity<bright);
});
