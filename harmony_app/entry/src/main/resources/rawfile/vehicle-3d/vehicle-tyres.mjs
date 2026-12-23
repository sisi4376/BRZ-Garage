// One shared, indexed tyre per car. Local +Z faces out of the wheel arch.
// Positions in metres, measured at the bead on each of the bundled meshes.
import { brakeSet } from './vehicle-brakes.mjs';
import * as T from './vendor/three.module.js';

const cars={
  zd8:{tire:'2022_Subaru_BRZ_Tires',radius:.3197,bead:.249,axles:[[.865,1.249],[.882,-1.288]]},
  zc6:{tire:'tires',radius:.3124,bead:.220,steps:128,axles:[[.884,1.272],[.886,-1.301]]}
};
export const caliperColors=['#bc1513','#f2af17','#ed6017','#165cc7','#a4adb6','#25292f'];

// Unwrap the cross-section onto 512 rows. The outer sidewall occupies rows
// 0–106, the tread spans 106–406 and the inner wall closes at the bead.
function tyreGeometry({bead,radius,steps=144}){
  const wall=[
    [0,bead,-.008],[6,bead+.003,.001],[10,bead+.006,.003],
    [14,bead+.008,.002],[18,bead+.009,.0005],[24,bead+.014,.0003],
    [42,radius-.039,.001],[63,radius-.028,0],[76,radius-.020,-.003],
    [88,radius-.011,-.008],[98,radius-.006,-.014],[106,radius-.003,-.022]
  ];
  const profile=wall.slice();
  // Rounded edges, four recessed longitudinal grooves and a slight crown.
  for(const center of [162,221,291,350]){
    for(const [offset,depth] of [[-11,0],[-8,.0004],[-6,.002],[-5,.006],[5,.006],[6,.002],[8,.0004],[11,0]]){
      const row=center+offset;
      profile.push([row,radius-.0028*((row-256)/150)**2-depth,-.112-(row-256)*.0006]);
    }
  }
  for(const [row,r,z] of wall.slice().reverse())profile.push([512-row,r,-.224-z]);
  const points=[],uv=[],indices=[];
  for(let j=0;j<profile.length;j++){
    const [v,r,z]=profile[j];
    for(let i=0;i<=steps;i++){
      const a=Math.PI-2*Math.PI*i/steps;
      points.push(r*Math.cos(a),r*Math.sin(a),z);
      uv.push(i/steps,v/512);
      if(i<steps && j>0){
        const k=j*(steps+1)+i,b=k-steps-1;
        indices.push(b,b+1,k,k,b+1,k+1);
      }
    }
  }
  const geometry=new T.BufferGeometry();
  geometry.setAttribute('position',new T.Float32BufferAttribute(points,3));
  geometry.setAttribute('uv',new T.Float32BufferAttribute(uv,2));
  geometry.setIndex(indices);
  geometry.computeVertexNormals();
  const normals=geometry.attributes.normal;
  for(let j=0;j<profile.length;j++){
    const start=j*(steps+1),end=start+steps;
    const n=new T.Vector3().fromBufferAttribute(normals,start)
      .add(new T.Vector3().fromBufferAttribute(normals,end)).normalize();
    normals.setXYZ(start,n.x,n.y,n.z);normals.setXYZ(end,n.x,n.y,n.z);
  }
  return geometry;
}

// A single height field supplies the curved transverse slots, sipes and cast
// sidewall markings. Bake it once to albedo and tangent normals for all 4 wheels.
function rubber(key,ts=false){
  const material=new T.MeshStandardMaterial({color:'#303338',roughness:.81});
  if(typeof document==='undefined')return material;
  const w=2048,h=512,canvas=document.createElement('canvas');
  canvas.width=w;canvas.height=h;
  const c=canvas.getContext('2d',{willReadFrequently:true});
  if(!c)return material;
  c.fillStyle='#808080';c.fillRect(0,0,w,h);
  function band(y,height,color){
    c.fillStyle=color;c.fillRect(0,y,w,height);
  }
  for(const row of [162,221,291,350]){
    band(row-8,16,'#555555');band(row-6,12,'#252525');
  }
  for(const y of [13,18,26,58,64,72]){
    band(y,2,'#bdbdbd');band(y+2,1,'#525252');
  }
  for(let i=0;i<512;i++){
    const x=4*i;
    c.fillStyle='#a0a0a0';c.fillRect(x,66,1.6,6);
    if(i%4===0)c.fillRect(x,20,2,5);
  }
  function cut(x,y,dx,dy,bend,width,shade){
    c.strokeStyle=shade;c.lineWidth=width;
    c.beginPath();c.moveTo(x,y);
    c.quadraticCurveTo(x+dx*.4+bend,y+dy*.5,x+dx,y+dy);c.stroke();
  }
  c.lineCap='round';
  for(let i=-2;i<66;i++){
    const x=i*32+Math.sin(i*Math.PI/4)*2;
    for(const inside of [false,true]){
      c.save();
      if(inside){c.translate(9,512);c.scale(1,-1);}
      cut(x,82,13,78,-8,6,'#282828');
      cut(x+15,93,7,44,-3,2.2,'#505050');
      cut(x+14,166,15,42,4,4.5,'#323232');
      cut(x+27,187,7,30,1,2,'#555555');
      c.restore();
    }
    cut(x+9,228,15,36,4,3,'#444444');
    cut(x+4,283,-4,-14,-1,2,'#505050');
  }
  // Raised lettering remains black rubber, including in direct light.
  function lettering(x,label,size){
    c.save();c.translate(x,42);c.scale(1,-1);
    c.fillStyle='#c8c8c8';c.font='bold '+size+'px Arial, sans-serif';
    c.textAlign='center';c.textBaseline='middle';c.fillText(label,0,0);c.restore();
  }
  for(const x of [0,1024]){
    lettering(x+508,ts?'225/40 ZR18':key==='zd8'?'215/40 R18':'205/55 R16',24);
    lettering(x+807,'TUBELESS',14);
    lettering(x+212,'RADIAL',15);
    for(let j=0;j<14;j++)cut(x+45+j*5,36,5,13,0,2,'#ababab');
    for(let j=0;j<14;j++)cut(x+916+j*5,36,5,13,0,2,'#ababab');
  }
  const depth=c.getImageData(0,0,w,h).data;
  const normal=new Uint8Array(w*h*4),color=new Uint8Array(w*h*4);
  let seed=123;
  for(let y=0;y<h;y++)for(let x=0;x<w;x++){
    const p=(y*w+x)*4;
    seed=(Math.imul(seed,1664525)+1013904223)>>>0;
    const grain=(seed>>>28)-7;
    const nx=(depth[x===0?p+4*w-4:p-4]-depth[x===w-1?p-4*w+4:p+4])*.015+grain*.007;
    const ny=(depth[y===0?p:p-4*w]-depth[y===h-1?p:p+4*w])*.012+grain*.005;
    const scale=127/Math.sqrt(1+nx*nx+ny*ny);
    normal[p]=128+nx*scale;normal[p+1]=128+ny*scale;normal[p+2]=128+scale;normal[p+3]=255;
    const level=46+(depth[p]-128)*.29+grain*.46+(y>105&&y<407?4:0);
    color[p]=level;color[p+1]=level+2;color[p+2]=level+5;color[p+3]=255;
  }
  function atlas(bytes){
    const map=new T.DataTexture(bytes,w,h);
    map.generateMipmaps=true;map.minFilter=T.LinearMipmapLinearFilter;
    map.magFilter=T.LinearFilter;map.wrapS=T.RepeatWrapping;map.anisotropy=4;
    map.needsUpdate=true;return map;
  }
  material.color.set(0xffffff);
  material.map=atlas(color);material.map.colorSpace=T.SRGBColorSpace;
  material.normalMap=atlas(normal);
  return material;
}

export function installRunningGear(root,key){
  const car=cars[key];
  let original;
  const replaced=[];
  root.traverse(m=>{
    if(m.material?.name===car.tire)original=m;
    if(/^2022_Subaru_BRZ_(Calipers|BrakeRotors[12])$/.test(m.material?.name))replaced.push(m);
  });
  if(!original)return ()=>{};
  const group=new T.Group();
  group.name='running-gear';
  group.scale.setScalar(1/root.scale.x);
  const tyreMesh=new T.Mesh(tyreGeometry(car),rubber(key));
  tyreMesh.name='tyre';
  const brakes=brakeSet(key);
  for(const sign of [-1,1])for(const [x,z] of car.axles){
    const wheel=new T.Group();
    wheel.position.set(sign*x,car.radius,z);
    wheel.rotation.y=sign*Math.PI/2;
    wheel.add(tyreMesh.clone());
    brakes.add(wheel,sign,z);
    group.add(wheel);
  }
  for(const mesh of [original,...replaced])mesh.visible=false;
  root.add(group);
  // A second, shared tyre set keeps the same contact patch and axle heights
  // while the larger rim needs a lower shoulder and its own sidewall markings.
  let lowProfile;
  return (color,edition='stock')=>{
    const ts=['ts13','gt13','ts15'].includes(edition);
    brakes.paint(color,ts?edition:'stock');
    if(key!=='zc6')return;
    if(ts&&!lowProfile){
      lowProfile=new T.Mesh(tyreGeometry({...car,bead:.249,steps:144}),rubber(key,true));
      lowProfile.name='ts-tyre';
      for(const corner of group.children)corner.add(lowProfile.clone());
    }
    if(lowProfile)for(const corner of group.children){
      corner.getObjectByName('tyre').visible=!ts;
      corner.getObjectByName('ts-tyre').visible=ts;
    }
  };
}
