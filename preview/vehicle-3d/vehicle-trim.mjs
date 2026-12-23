// Calibrated for the two licensed GLBs listed in models/*/audit.json.
// Index offsets are half-open triangle runs of welded, disconnected parts.
// Keep stock rendering as the fallback if a new export changes the layout.
import { chinaEditions, createChinaExterior, chinaWheel } from './vehicle-cn.mjs';
import { caliperColors, installRunningGear } from './vehicle-tyres.mjs';
import * as T from './vendor/three.module.js';
import { mergeGeometries } from './vendor/BufferGeometryUtils.js';

const sections={
  zd8:{
    159816:{mount:[55764,60372]},
    269604:{mirror:[56922,62520,73968,79620],fin:[102228,113784]},
    160629:{caps:[6150,9438,12342,15690,22698,27258,66186,72798,115764,120342,121236,143532],
      letters:[63804,66186,74190,76332,82050,85512,97008,99804]},
    180171:{script:[2619,6783,8763,15363],caps:[15363,26463,54168,65025,68565,68808,71058,77634,83160,87774,138909,150009]},
    69552:{caps:[0,11592,23184,34776,46368,69552]}
  },
  zc6:{
    35844:{mirror:[747,990,34764,35007],fender:[147,321,5502,5676],lip:[21951,22119,31731,34335]},
    1530:{lip:[924,1092]},
    3105:{script:[237,357,645,870,1158,1506,1536,1656,1740,2004,2064,2148,2232,2421,2856,3105]},
    163434:{aerial:[76332,76644]},
    24726:{aerial:[21192,21504],script:[11706,11955,15705,15825,15831,16155,16440,16809,17094,17358,17436,17520,19779,19968]}
  }
};
const finishes={black:'#10141a',silver:'#b4bdc6',red:'#c61240'};
const wheels={black:'#272b31',gunmetal:'#585d65',silver:'#acb3bc'};
const has=(map,key)=>Object.prototype.hasOwnProperty.call(map,key);
export function trimOptions(key,value={}){
  const zd=key==='zd8';
  value=value||{};
  const badges=value.front==='on'?(value.rear==='on'?'both':'front'):(value.rear==='on'?'rear':'none');
  return {
    edition:zd?(value.edition==='cn26yellow'?'cn26yellow':'stock')
      :(chinaEditions.includes(value.edition)?value.edition:'cn13'),
    caliper:caliperColors.includes(value.caliper)?value.caliper:'stock',
    mirror:has(finishes,value.mirror)?value.mirror:'body',
    fin:zd&&(value.fin==='off'||has(finishes,value.fin))?value.fin:'body',
    badge:zd?(['both','front','rear'].includes(value.badge)?value.badge:badges):'none',
    wheel:zd&&has(wheels,value.wheel)?value.wheel:'stock'
  };
}

// Reuse attributes. Only the index buffers change, once per loaded car.
function split(mesh,ranges,parts){
  const base=mesh.geometry,index=base.index.array;
  const keep=new Uint8Array(index.length).fill(1);
  for(const [part,edges] of Object.entries(ranges)){
    const indices=[];
    for(let i=0;i<edges.length;i+=2){
      const end=edges[i+1];
      for(let n=edges[i];n<end;n++)indices.push(index[n]);
      keep.fill(0,edges[i],end);
    }
    const geometry=new T.BufferGeometry();
    for(const [name,attribute] of Object.entries(base.attributes))geometry.setAttribute(name,attribute);
    geometry.setIndex(indices);
    const shell=part==='mirror'||part==='fin'||part==='fender'||part==='script';
    const detail=new T.Mesh(geometry,shell?mesh.material.clone():mesh.material);
    detail.name=part;
    mesh.add(detail);
    parts[part].push(detail);
  }
  base.setIndex(new T.BufferAttribute(index.filter((_,i)=>keep[i]),1));
}

function metal(color,metalness=.75,roughness=.28){
  return new T.MeshStandardMaterial({color,metalness,roughness});
}
function add(parent,geometry,material,name){
  const m=new T.Mesh(geometry,material);
  m.name=name;parent.add(m);return m;
}

// Draw the lettering in its own local plane. Red faces, a narrow bright bevel
// and dark side faces give a legible silhouette under the real studio lights.
function emblem(width,depth){
  const paths=[];
  const outline=(points)=>{
    const path=new T.Shape();
    for(let i=0;i<points.length;i++){
      const xy=points[i];
      if(i===0)path.moveTo(...xy);
      else if(xy.length===2)path.lineTo(...xy);
      else path.bezierCurveTo(...xy);
    }
    path.closePath();paths.push(path);
  };
  outline([[100,129],[178,129],[178,110],[100,110],[63,110,63,54,100,54],
    [414,54],[433,20],[460,20],[441,54],[463,54],[494,0],[423,0],
    [403,35],[100,35],[37,35,37,129,100,129]]);
  outline([[30,170],[182,170],[221,170,245,126,219,91],[251,91],[251,170],
    [270,170],[270,72],[100,72],[100,91],[182,91],[222,91,222,151,182,151],[40,151]]);
  outline([[297,170],[297,72],[404,72],[347,170],[325,170],[371,91],[317,91],[317,170]]);
  outline([[374,170],[431,72],[453,72],[396,170]]);
  for(const shape of paths){
    // Coordinates above are measured in the reference's downward Y direction.
    const points=shape.getPoints(9);
    shape.curves.length=0;
    shape.setFromPoints(points.map(p=>new T.Vector2((p.x-262)*width/464,(85-p.y)*width/464)));
  }
  return new T.ExtrudeGeometry(paths,{depth,bevelThickness:width*.006,
    bevelSize:width*.008,bevelSegments:2,curveSegments:8});
}

function badge(rear){
  const g=new T.Group();
  g.name=rear?'sti-rear':'sti-front';
  const width=rear ? .095 : .078;
  const ink=metal('#ed114c',.28,.27);
  ink.emissive.set('#920323');ink.emissiveIntensity=.42;
  if(!rear){
    // The emblem clips to the lower grille bar. Leave the gaps between
    // the letters open, so the grille remains visible at oblique angles.
    g.position.set(.343,.346,2.057);g.rotation.y=.246;
    const clip=metal('#15191e',.08,.55);
    for(const x of [-.018,.0075]){
      add(g,new T.BoxGeometry(.003,.006,.009),clip,'clip').position.set(x,-.014,-.0045);
    }
  }else{
    g.position.set(.255,.708,-2.020);
    g.rotation.order='YXZ';g.rotation.y=Math.PI-.197;g.rotation.x=-.10;
  }
  add(g,emblem(width,.003),[ink,metal('#d6dae0',.74,.25)],'sti');
  return g;
}

function turned(profile,segments=72){
  return new T.LatheGeometry(profile.map(([r,z])=>new T.Vector2(r,z)),segments).rotateX(Math.PI/2);
}
function flatten(geometries){
  const list=geometries.map(g=>g.index?g.toNonIndexed():g);
  const out=mergeGeometries(list);
  new Set([...geometries,...list]).forEach(g=>g.dispose());
  return out;
}

// 18 inch STI straight-spoke wheel, around local +Z. Match the GLB's measured
// bead and axle positions.
function stiWheel(alloy){
  const g=new T.Group();
  const face=[
    turned([[.224,-.146],[.232,-.146],[.235,-.010],[.244,-.009],[.245,-.002],
      [.243,.000],[.234,.001],[.230,-.002],[.227,-.012],[.224,-.146]]),
    turned([[.028,-.039],[.081,-.039],[.085,-.029],[.079,-.024],[.065,-.021],
      [.036,-.019],[.031,-.018],[.028,-.020],[.028,-.039]])];
  // Tapered, slightly bowed spokes with a rolled highlight on each edge.
  const spoke=new T.Shape();
  spoke.moveTo(-.009,.064);
  spoke.lineTo(-.007,.104);spoke.lineTo(-.005,.216);spoke.lineTo(-.007,.234);
  spoke.lineTo(.007,.234);spoke.lineTo(.005,.216);spoke.lineTo(.007,.104);spoke.lineTo(.009,.064);
  spoke.closePath();
  const single=new T.ExtrudeGeometry(spoke,{depth:.019,bevelThickness:.0017,bevelSize:.0018,bevelSegments:2});
  const pos=single.attributes.position;
  for(let i=0;i<pos.count;i++){
    const t=T.MathUtils.clamp((pos.getY(i)-.063)/.172,0,1);
    pos.setZ(i,pos.getZ(i)-.042+.022*t+.012*Math.sin(t*Math.PI));
  }
  const normal=single.attributes.normal,dir=new T.Vector3();
  for(let i=0;i<normal.count;i++){
    const t=T.MathUtils.clamp((pos.getY(i)-.063)/.172,0,1);
    const slope=(.022+.012*Math.PI*Math.cos(t*Math.PI))/.172;
    dir.fromBufferAttribute(normal,i);
    dir.y-=slope*dir.z;
    dir.normalize();normal.setXYZ(i,dir.x,dir.y,dir.z);
  }
  for(let i=0;i<15;i++)face.push(single.clone().rotateZ(i*2*Math.PI/15));
  single.dispose();
  add(g,flatten(face),alloy,'15 spokes');
  const dark=[
    turned([[.239,-.023],[.253,-.023],[.253,-.006],[.250,-.003],[.242,-.003],[.239,-.023]]),
    turned([[0,-.022],[.029,-.022],[.029,-.018],[.026,-.016],[0,-.016]],40)];
  hardware(g,dark);
  add(g,emblem(.038,.0006),metal('#f01246',.25,.32),'centre mark').position.z=-.0158;
  return g;
}

function hardware(g,dark){
  const nuts=[];
  for(let n=0;n<5;n++){
    const a=n*2*Math.PI/5,x=Math.sin(a)*.050,y=Math.cos(a)*.050;
    dark.push(turned([[0,-.024],[.014,-.024],[.014,-.020],[.012,-.018],[0,-.018]],20).translate(x,y,0));
    nuts.push(
      turned([[.009,-.020],[.012,-.018],[.011,-.016],[.008,-.016]],24).translate(x,y,0),
      turned([[.010,-.017],[.010,-.010],[.009,-.009],[.005,-.009],[.004,-.010],[.004,-.016]],6).translate(x,y,0)
    );
  }
  add(g,flatten(dark),metal('#15181d',.27,.39),'bead and cap');
  add(g,flatten(nuts),metal('#b5bbc1',.71,.27),'lug nuts');
}

function wheelSet(key,cn=false){
  const group=new T.Group(),alloy=metal(wheels.black,.76,.25);
  group.name=cn?'cn-wheels':'sti-wheels';
  const master=cn?chinaWheel(alloy,turned,flatten,hardware):stiWheel(alloy);
  for(const sign of [-1,1])for(const front of [true,false]){
    const wheel=master.clone();
    wheel.rotation.y=sign*Math.PI/2;
    if(key==='zc6')wheel.position.set(sign*(front?.884:.886),.3124,front?1.272:-1.301);
    else wheel.position.set(sign*(front?.865:.882),.3197,front?1.249:-1.288);
    group.add(wheel);
  }
  return {group,alloy};
}

export function installTrim(root,key,paint){
  const parts={lip:[],script:[],mirror:[],fender:[],aerial:[],fin:[],mount:[],caps:[],letters:[],rims:[]};
  const meshes=[];
  root.traverse(m=>{if(m.isMesh)meshes.push(m);});
  for(const m of meshes){
    const ranges=sections[key][m.geometry.index?.count];
    if(ranges)split(m,ranges,parts);
    if(key==='zc6'&&/^(wheel1|Color_A08)$/.test(m.material.name))parts.rims.push(m);
    if(key==='zd8'&&/^2022_Subaru_BRZ_Rims[12]$/.test(m.material.name))parts.rims.push(m);
  }
  const extras=new T.Group();
  extras.name='exterior';
  extras.scale.setScalar(1/root.scale.x);
  root.add(extras);
  const updateGear=installRunningGear(root,key);
  const early=key==='zc6'&&parts.rims.length===2&&parts.aerial.length===2&&parts.fender.length===1;
  const scripts=parts.script.map(m=>({mesh:m,original:m.material.color.clone()}));
  // The 18-inch ten-spoke wheels stay on the car. Only the alloy finish
  // changes on the STI Sport limited edition, leaving caps and tyres alone.
  const stockAlloys=[...new Set(parts.rims.map(mesh=>mesh.material))].map(material=>({
    material,color:material.color.clone(),roughness:material.roughness
  }));
  let front,rear,rims,china,standard;
  function render(value){
    const t=trimOptions(key,value);
    const edition=t.edition;
    const cn=early&&chinaEditions.includes(edition);
    const limited=key==='zd8'&&edition==='cn26yellow';
    const yellow=limited||edition==='cn17yellow';
    const revised=cn&&edition!=='cn13'&&edition!=='cn15';
    // Apply the package to a normalized copy so deselecting it restores
    // personal wheels, badges and antenna even after reloading the page.
    if(limited){
      t.fin='black';t.badge='both';t.wheel='stock';
    }
    for(const {material,color,roughness} of stockAlloys){
      if(limited)material.color.set('#22262c');
      else material.color.copy(color);
      material.roughness=limited ? .40 : roughness;
    }
    if(cn&&!china){
      china=createChinaExterior(extras,paint);
      standard=wheelSet(key,true);
      extras.add(standard.group);
    }
    if(china){
      china(edition,cn,revised);
      standard.group.visible=cn;
      const dark=edition==='cn17rs'||yellow;
      standard.alloy.color.set(dark?'#292d34':edition==='cn20rs'?'#505660':'#adb4bc');
      for(const wheel of standard.group.children)wheel.getObjectByName('turned-face').visible=edition==='cn20rs';
    }
    const rings=root.getObjectByName('tail-light-rings');
    if(rings)rings.visible=!revised;
    for(const m of parts.lip)m.visible=!cn;
    for(const {mesh,original} of scripts){
      if(yellow)mesh.material.color.set('#13161b');
      else mesh.material.color.copy(original);
    }
    for(const m of parts.aerial)m.visible=!cn||edition==='cn13';
    updateGear(t.caliper);
    if(yellow)t.mirror='black';
    t.fender=revised?'black':'body';
    for(const part of ['mirror','fin','fender'])for(const mesh of parts[part]){
      mesh.visible=t[part]!=='off';
      if(!mesh.visible)continue;
      const material=mesh.material;
      material.copy(paint);
      if(t[part]!=='body'){
        material.color.set(finishes[t[part]]);
        material.metalness=t[part]==='silver' ? .67 : .40;
        material.roughness=.29;material.clearcoat=.92;material.clearcoatRoughness=.12;
      }
    }
    for(const mesh of parts.mount)mesh.visible=t.fin!=='off';
    const wheelColor=t.wheel;
    const useWheel=wheelColor!=='stock'&&parts.rims.length===3&&parts.caps.length===3;
    if(useWheel&&!rims){rims=wheelSet(key);extras.add(rims.group);}
    if(rims){
      rims.group.visible=useWheel;
      if(useWheel)rims.alloy.color.set(wheels[wheelColor]);
    }
    for(const m of [...parts.caps,...parts.rims])m.visible=!useWheel&&!cn;
    const showFront=t.badge==='front'||t.badge==='both';
    const showRear=(t.badge==='rear'||t.badge==='both')&&parts.letters.length===1;
    if(showFront&&!front){front=badge(false);extras.add(front);}
    if(showRear&&!rear){rear=badge(true);extras.add(rear);}
    if(front)front.visible=showFront;
    if(rear)rear.visible=showRear;
    for(const m of parts.letters)m.visible=!showRear;
  }
  return render;
}
