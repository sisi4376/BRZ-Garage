import {test} from 'node:test';
import assert from 'node:assert/strict';
import {installTrim,trimOptions} from '../preview/vehicle-3d/vehicle-trim.mjs';
const stock={caliper:'stock',mirror:'body',fin:'body',badge:'none',wheel:'stock'};
import fs from 'node:fs';
import * as T from '../preview/vehicle-3d/vendor/three.module.js';
import {GLTFLoader} from '../preview/vehicle-3d/vendor/GLTFLoader.js';
// Drop textures only. Keep the actual index buffers and transforms in this headless test.
async function get(key){
const glb=fs.readFileSync(new URL('../preview/vehicle-3d/models/'+key+'/vehicle.glb',import.meta.url)), len=glb.readUInt32LE(12);
const meta=JSON.parse(glb.subarray(20,20+len));
meta.materials=meta.materials.map(m=>({name:m.name}));
const json=Buffer.from(JSON.stringify(meta));glb.fill(32,20,20+len);json.copy(glb,20);
globalThis.self=globalThis;
const {scene:root}=await new GLTFLoader().parseAsync(glb.buffer.slice(glb.byteOffset,glb.byteOffset+glb.length),'');
const bounds=new T.Box3().setFromObject(root),size=bounds.getSize(new T.Vector3());
const wrapper=new T.Group();wrapper.add(root);wrapper.scale.setScalar((key==='zd8'?4.265:4.24)/size.z);
root.position.sub(new T.Vector3((bounds.min.x+bounds.max.x)/2,bounds.min.y,(bounds.min.z+bounds.max.z)/2));
wrapper.updateMatrixWorld(true);
return wrapper;}

test('validate accessory values and limit fitment to compatible models',()=>{
  assert.deepEqual(trimOptions('zd8',null),stock);
  assert.deepEqual(trimOptions('zd8',{caliper:'#ffffff',mirror:'constructor',wheel:'__proto__',fin:'x',badge:'?' }),stock);
  assert.deepEqual(trimOptions('zc6',{mirror:'red',fin:'off',wheel:'black',front:'on',rear:'on'}),{...stock,mirror:'red'});
  for(const [front,rear,badge] of [['on','on','both'],['off','on','rear'],['on','off','front'],['off','off','none']]){
    assert.equal(trimOptions('zd8',{front,rear}).badge,badge);
  }
});

for(const key of ['zd8','zc6'])test(key+' accessories are independent and reversible on the bundled GLB',async()=>{
  const root=await get(key);
  const paint=new T.MeshPhysicalMaterial({color:'#2277bb'});
  const stockRims=[];
  root.traverse(m=>{if(m.isMesh&&/^2022_Subaru_BRZ_Rims[12]$/.test(m.material.name))stockRims.push(m);});
  const count=()=>{
    let sum=0;
    root.traverseVisible(m=>{if(m.isMesh)sum+=m.geometry.index?.count??m.geometry.attributes.position.count;});
    return sum;
  };
  const initial=count();
  const update=installTrim(root,key,paint);
  const detailed=count();
  const part=name=>root.getObjectByName(name);
  const visible=name=>!!part(name)?.visible;
  update({});
  assert.equal(count(),detailed);
  assert.ok(detailed>initial);
  const gear=part('running-gear');
  assert.equal(gear.children.length,4);
  const geometry=part('tyre').geometry;
  geometry.computeBoundingBox();
  for(const corner of gear.children){
    assert.equal(corner.getObjectByName('tyre').geometry,geometry);
    assert.ok(Math.abs(corner.position.y+geometry.boundingBox.min.y)<.0001,'tyre meets floor');
  }
  // Sample a single radial section, counting deep channels between shoulders.
  const position=geometry.attributes.position,uv=geometry.attributes.uv;
  const radii=[];
  for(let i=0;i<position.count;i++){
    if(uv.getX(i)===0 && Math.abs(uv.getY(i)-.5)<.25)radii.push(-position.getX(i));
  }
  assert.equal(radii.filter((r,i)=>radii[i-1]-r>.0035).length,4);
  const brakeMaterials=new Set();
  root.traverse(m=>{if(m.material?.name?.endsWith('_Calipers'))brakeMaterials.add(m.material);});
  assert.equal(brakeMaterials.size,1);
  const [caliper]=brakeMaterials;
  const originalColor=caliper.color.getHexString();
  for(const color of ['#bc1513','#f2af17','#ed6017','#165cc7','#a4adb6','#25292f']){
    update({caliper:color,wheel:'black',front:'on'});
    assert.equal(caliper.color.getHexString(),color.slice(1));
    assert.equal(part('tyre').geometry,geometry);
  }
  update({});
  assert.equal(caliper.color.getHexString(),originalColor);
  assert.equal(part('mirror').material.color.getHexString(),'2277bb');
  update({mirror:'black',fin:'off'});
  assert.equal(part('mirror').material.color.getHexString(),'10141a');
  assert.equal(paint.color.getHexString(),'2277bb');
  assert.ok(!visible('fin')&&!visible('mount'));
  if(key==='zc6'){
    update({front:'on',rear:'on',wheel:'silver'});
    assert.equal(part('exterior').children.length,0);
    assert.equal(count(),detailed);
    return;
  }
  assert.ok(part('fin')&&part('mount'));
  assert.equal(stockRims.length,3);
  update({front:'on',fin:'red'});
  assert.ok(visible('sti-front')&&!visible('sti-rear')&&visible('letters'));
  const badge=part('sti-front');
  assert.ok(!part('carrier'));
  const face=badge.getObjectByName('sti').geometry;
  face.computeBoundingBox();
  assert.ok(face.boundingBox.getSize(new T.Vector3()).x<.081);
  assert.equal(badge.children.filter(m=>m.name==='clip').length,2);
  root.updateMatrixWorld(true);
  for(const clip of badge.children.filter(m=>m.name==='clip')){
    const box=new T.Box3().setFromObject(clip);
    const point=box.getCenter(new T.Vector3());
    const ray=new T.Raycaster(new T.Vector3(point.x,box.min.y+.001,3),new T.Vector3(0,0,-1));
    const hit=ray.intersectObject(root,true).find(h=>h.object.material.name==='2022_Subaru_BRZ_BlackGrille1');
    assert.ok(hit&&hit.point.z>=box.min.z&&hit.point.z<box.max.z,'clip reaches grille bar');
  }
  assert.ok(visible('mount')&&visible('fin'));
  assert.equal(part('fin').material.color.getHexString(),'c61240');
  update({rear:'on',wheel:'gunmetal'});
  assert.ok(!visible('sti-front')&&visible('sti-rear')&&!visible('letters'));
  const wheels=part('sti-wheels');
  assert.equal(wheels.children.length,4);
  assert.equal(part('15 spokes').material.color.getHexString(),'585d65');
  assert.ok(stockRims.every(m=>!m.visible));
  assert.ok(!visible('caps'));
  for(let n=0;n<10;n++){
    update({front:'on',rear:'on',wheel:'silver',fin:'off'});
    assert.ok(visible('sti-front')&&visible('sti-rear')&&visible('sti-wheels')&&!visible('mount'));
    assert.equal(part('sti-wheels'),wheels);
    assert.equal(part('15 spokes').material.color.getHexString(),'acb3bc');
    update({});
    assert.equal(part('exterior').children.length,3);
    assert.ok(visible('letters')&&visible('caps')&&visible('mount')&&visible('fin'));
    assert.ok(stockRims.every(m=>m.visible));
    assert.equal(count(),detailed);
  }
});
