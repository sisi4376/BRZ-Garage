import {test} from 'node:test';
import assert from 'node:assert/strict';
import {finishModel} from '../preview/vehicle-3d/vehicle-finish.mjs';
import {installTrim,trimOptions} from '../preview/vehicle-3d/vehicle-trim.mjs';
const stock={edition:'stock',caliper:'stock',mirror:'body',fin:'body',badge:'none',wheel:'stock'};
import fs from 'node:fs';
import * as T from '../preview/vehicle-3d/vendor/three.module.js';
import {GLTFLoader} from '../preview/vehicle-3d/vendor/GLTFLoader.js';
import {plateMount} from '../preview/vehicle-3d/vehicle-plate.mjs';
// Drop textures only. Keep the actual index buffers and transforms in this headless test.
async function get(key){
const glb=fs.readFileSync(new URL('../preview/vehicle-3d/models/'+key+'/vehicle.glb',import.meta.url)), len=glb.readUInt32LE(12);
const meta=JSON.parse(glb.subarray(20,20+len));
meta.materials=meta.materials.map(m=>({name:m.name,alphaMode:m.alphaMode}));
const json=Buffer.from(JSON.stringify(meta));glb.fill(32,20,20+len);json.copy(glb,20);
globalThis.self=globalThis;
const {scene:root}=await new GLTFLoader().parseAsync(glb.buffer.slice(glb.byteOffset,glb.byteOffset+glb.length),'');
const bounds=new T.Box3().setFromObject(root),size=bounds.getSize(new T.Vector3());
const wrapper=new T.Group();wrapper.add(root);wrapper.scale.setScalar((key==='zd8'?4.265:4.24)/size.z);
root.position.sub(new T.Vector3((bounds.min.x+bounds.max.x)/2,bounds.min.y,(bounds.min.z+bounds.max.z)/2));
wrapper.updateMatrixWorld(true);
return wrapper;}

for(const key of ['zd8','zc6'])test(key+' cached plate positions match the licensed bumper surfaces',async()=>{
  const source=fs.readFileSync(new URL('../preview/vehicle-3d/real-models.js',import.meta.url),'utf8');
  const config=source.split(key+':{length:')[1].split('hubs:')[0];
  const root=await get(key),targets=[];
  root.traverse(m=>{
    if(!m.isMesh || m.material.transparent)return;
    if(['2022_Subaru_BRZ_WR_Blue_Pearl','body'].includes(m.material.name))m.material.side=T.DoubleSide;
    targets.push(m);
  });
  for(const [end,sign] of [['front',1],['rear',-1]]){
    const y=Number(config.split(end+'Y:')[1].split(',')[0]);
    const z=Number(config.split(end+'Z:')[1].split(',')[0]);
    const points=[];
    for(const x of [-plateMount.width/2,0,plateMount.width/2])for(const dy of [-plateMount.height/2,0,plateMount.height/2]){
      const ray=new T.Raycaster(new T.Vector3(x,y+dy,sign*4),new T.Vector3(0,0,-sign));
      const hit=ray.intersectObjects(targets,false)[0];if(hit)points.push(hit.point.z*sign);
    }
    assert.ok(Math.abs(z-sign*Math.max(...points))<1e-6);
  }
});

test('validate accessory values and limit fitment to compatible models',()=>{
  assert.deepEqual(trimOptions('zd8',null),stock);
  assert.deepEqual(trimOptions('zd8',{caliper:'#ffffff',mirror:'constructor',wheel:'__proto__',fin:'x',badge:'?' }),stock);
  assert.deepEqual(trimOptions('zc6',{mirror:'red',fin:'off',wheel:'black',front:'on',rear:'on'}),{...stock,mirror:'red',edition:'cn13'});
  assert.deepEqual(trimOptions('zd8',{edition:'gt13'}),stock);
  assert.deepEqual(trimOptions('zc6',{edition:'constructor'}),{...stock,edition:'cn13'});
  assert.equal(trimOptions('zc6',{edition:'stock'}).edition,'cn13');
  assert.deepEqual(trimOptions('zd8',{edition:'cn17yellow'}),stock);
  assert.deepEqual(trimOptions('zd8',{edition:'cn26yellow'}),{...stock,edition:'cn26yellow'});
  for(const edition of ['ts13','gt13','ts15','cn26yellow']){
    assert.deepEqual(trimOptions('zc6',{edition}),{...stock,edition:'cn13'});
  }
  for(const edition of ['cn13','cn15','cn17s','cn17rs','cn17yellow','cn20rs']){
    const trimmed=trimOptions('zc6',{edition,caliper:'#bc1513',mirror:'red'});
    assert.equal(trimmed.edition,edition);
    assert.deepEqual(trimOptions('zc6',trimmed),trimmed);
  }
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
  const source=root.children[0];
  const panels=[];
  source.traverse(m=>{
    if(m.material?.name===(key==='zd8'?'2022_Subaru_BRZ_WR_Blue_Pearl':'body')){
      m.material=paint;panels.push(m);
    }
  });
  assert.ok(panels.length);
  const update=installTrim(root,key,paint);
  const oldPanels=panels.map(m=>m.geometry.index.count);
  finishModel(root,source,key,paint);
  root.updateMatrixWorld(true);
  update({});
  const detailed=count();
  const part=name=>root.getObjectByName(name);
  const visible=name=>!!part(name)?.visible;
  update({});
  assert.equal(count(),detailed);
  assert.ok(detailed<(key==='zd8' ? .7 : 1.7)*initial,'bound the visible geometry budget');
  for(const [i,m] of panels.entries()){
    const count=m.geometry.index.count;
    if(key==='zd8')assert.ok(count<oldPanels[i]*.6,'opposite faces merged');
    else assert.equal(count,oldPanels[i]*4,'early body curved once');
  }
  for(const name of ['projectors','radiator-fins','bezels-and-tailpipes']){
    const obj=part(name);
    assert.ok(obj?.isMesh);
    const box=new T.Box3().setFromObject(obj);
    assert.ok(box.min.x<0&&box.max.x>0&&box.max.z<2.12);
  }
  assert.equal(visible('tail-light-rings'),key==='zc6');
  const gear=part('running-gear');
  assert.equal(gear.children.length,4);
  // Check the actual GLB surface, including the ZC6 fog lamp housing.
  const covers=[];
  source.traverseVisible(m=>{
    if(/HeadLightsGlass|^lamp0$/.test(m.material?.name))covers.push(m);
  });
  const lens=part('projectors'),v=new T.Vector3(),ray=new T.Raycaster();
  ray.ray.direction.set(0,0,-1);
  for(let i=0;i<lens.geometry.attributes.position.count;i+=11){
    v.fromBufferAttribute(lens.geometry.attributes.position,i).applyMatrix4(lens.matrixWorld);
    ray.ray.origin.set(v.x,v.y,3);
    const cover=ray.intersectObjects(covers,false)[0];
    assert.ok(cover&&cover.point.z>v.z,'projector sits behind the headlamp cover');
  }
  function checkSpokes(){
    root.updateMatrixWorld(true);
    const rims=[];
    root.traverseVisible(m=>{
      const mat=Array.isArray(m.material)?m.material[0]:m.material;
      if(/Rims1|^wheel1$/.test(mat?.name)||m.name==='15 spokes'||m.name==='cn-alloy')rims.push(m);
    });
    for(const corner of gear.children){
      const shell=corner.getObjectByName('cast-caliper'),side=Math.sign(corner.position.x);
      ray.ray.direction.set(side,0,0);
      let hits=0;
      for(let i=0;i<shell.geometry.attributes.position.count;i+=97){
        v.fromBufferAttribute(shell.geometry.attributes.position,i).applyMatrix4(shell.matrixWorld);
        ray.ray.origin.set(.67*side,v.y,v.z);
        const spoke=ray.intersectObjects(rims,false)[0];
        if(!spoke)continue;
        assert.ok((spoke.point.x-v.x)*side>0,'caliper clears the back of the spoke');
        hits++;
      }
      assert.ok(hits>0);
    }
  }
  checkSpokes();
  const castings=new Map();
  for(const corner of gear.children){
    const axle=corner.position.z>0?'front-brake':'rear-brake';
    const assembly=corner.getObjectByName(axle);
    assert.ok(assembly.getObjectByName('disc-hat-and-fasteners'));
    const shell=assembly.getObjectByName('cast-caliper').geometry;
    const disc=assembly.getObjectByName('friction-track').geometry;
    shell.computeBoundingBox();disc.computeBoundingBox();
    assert.ok(shell.boundingBox.min.z<disc.boundingBox.min.z);
    assert.ok(shell.boundingBox.max.z>disc.boundingBox.max.z);
    if(castings.has(axle))assert.equal(castings.get(axle),shell);
    castings.set(axle,shell);
  }
  assert.equal(castings.size,2);
  assert.ok(castings.get('front-brake').boundingBox.max.y>castings.get('rear-brake').boundingBox.max.y);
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
  root.traverseVisible(m=>{if(m.material?.name?.endsWith('_Calipers'))brakeMaterials.add(m.material);});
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
    assert.equal(part('exterior').children.length,2);
    assert.equal(count(),detailed);
    const rims=[],aerial=[];
    source.traverse(m=>{
      const mat=Array.isArray(m.material)?m.material[0]:m.material;
      if(/^(wheel1|Color_A08)$/.test(mat?.name))rims.push(m);
      if(m.name==='aerial')aerial.push(m);
    });
    assert.equal(rims.length,2);
    assert.equal(aerial.length,2);
    const displayed=name=>{
      let n=0;
      root.traverseVisible(m=>{if(m.name===name)n++;});
      return n;
    };
    const script=part('script').material.color.getHexString();
    const cn=part('cn-wheels');
    for(const edition of ['cn13','cn15','cn17s','cn17rs','cn17yellow','cn20rs','cn17s','cn13']){
      update({edition,mirror:'silver',caliper:'#bc1513'});
      const revised=!['cn13','cn15'].includes(edition);
      const wing=revised&&edition!=='cn17s';
      const yellow=edition==='cn17yellow';
      const dark=yellow||edition==='cn17rs';
      assert.equal(part('cn-wheels'),cn);
      assert.equal(displayed('cn-alloy'),4);
      assert.equal(displayed('turned-face'),edition==='cn20rs'?4:0);
      assert.equal(part('cn-alloy').material.color.getHexString(),dark?'292d34':edition==='cn20rs'?'505660':'adb4bc');
      assert.equal(displayed('body-fin'),edition==='cn13'?0:1);
      assert.equal(part('body-fin').material.color.getHexString(),yellow?'10141a':'2277bb');
      assert.equal(displayed('aerial'),edition==='cn13'?2:0);
      assert.equal(displayed('cn-floating-wing'),wing?1:0);
      assert.equal(displayed('central-mount'),wing?2:0);
      assert.equal(displayed('lip'),0);
      assert.equal(displayed('rear-arch-deflectors'),edition==='cn20rs'?1:0);
      assert.equal(displayed('tail-light-rings'),revised?0:1);
      assert.equal(displayed('front-light-guide'),revised?2:0);
      assert.equal(displayed('rear-light-guide'),revised?2:0);
      assert.equal(displayed('tyre'),4);
      for(const name of ['sti-wheels','carbon-blade','sti-trunk','ts-trunk','ts-tyre','drilled-face'])assert.equal(displayed(name),0);
      assert.equal(caliper.color.getHexString(),'bc1513');
      assert.equal(part('script').material.color.getHexString(),yellow?'13161b':script);
      assert.equal(part('mirror').material.color.getHexString(),yellow?'10141a':'b4bdc6');
      assert.ok(rims.every(m=>!m.visible));
      if(wing){
        root.updateMatrixWorld(true);
        const bounds=new T.Box3().setFromObject(part('cn-floating-wing'));
        assert.ok(bounds.max.y<1.07&&bounds.min.y<.95&&bounds.max.x>.65);
      }
      checkSpokes();
    }
    for(const edition of ['gt13','ts15','ts13']){
      update({edition,mirror:'red',caliper:'#bc1513'});
      assert.equal(part('mirror').material.color.getHexString(),'c61240');
      assert.equal(caliper.color.getHexString(),'bc1513');
      assert.equal(displayed('cn-alloy'),4);
      assert.equal(displayed('cn-floating-wing'),0);
      assert.equal(displayed('aerial'),2);
    }
    update({});
    assert.equal(part('exterior').children.length,2);
    assert.equal(displayed('tyre'),4);
    assert.equal(displayed('aerial'),2);
    assert.equal(part('fender').material.color.getHexString(),'2277bb');
    assert.ok(rims.every(m=>!m.visible));
    assert.equal(displayed('cn-alloy'),4);
    assert.equal(count(),detailed);
    checkSpokes();
    return;
  }
  assert.ok(part('fin')&&part('mount'));
  assert.equal(stockRims.length,3);
  const brz=part('script'),chrome=brz.material.color.getHexString();
  // Split meshes share positions with the body. Measure only the referenced vertices.
  const badgeBounds=new T.Box3(),point=new T.Vector3();
  for(const index of brz.geometry.index.array){
    badgeBounds.expandByPoint(point.fromBufferAttribute(brz.geometry.attributes.position,index).applyMatrix4(brz.matrixWorld));
  }
  assert.ok(badgeBounds.max.x<-.21&&badgeBounds.min.x>-.32&&badgeBounds.max.z<-1.99);
  const alloy=stockRims.map(m=>[m.material.color.getHexString(),m.material.roughness]);
  const saved={fin:'off',mirror:'red',wheel:'silver',caliper:'#f2af17'};
  for(let n=0;n<3;n++){
    update({...saved,edition:'cn26yellow'});
    assert.ok(visible('sti-front')&&visible('sti-rear')&&!visible('letters'));
    assert.ok(!visible('sti-wheels')&&stockRims.every(m=>m.visible));
    assert.ok(stockRims.every(m=>m.material.color.getHexString()==='22262c'));
    assert.ok(visible('fin')&&visible('mount'));
    for(const key of ['fin','mirror'])assert.equal(part(key).material.color.getHexString(),'10141a');
    assert.equal(brz.material.color.getHexString(),'13161b');
    assert.equal(caliper.color.getHexString(),'f2af17');
    update(saved);
    assert.ok(!visible('sti-front')&&!visible('sti-rear')&&visible('letters'));
    assert.ok(!visible('fin')&&!visible('mount')&&visible('sti-wheels'));
    assert.equal(part('mirror').material.color.getHexString(),'c61240');
    assert.equal(brz.material.color.getHexString(),chrome);
    assert.deepEqual(stockRims.map(m=>[m.material.color.getHexString(),m.material.roughness]),alloy);
  }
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
  checkSpokes();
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
