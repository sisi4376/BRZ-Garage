// Local +Z points out of the wheel, dimensions here are millimetres.
// One casting per axle, shared by the left and right wheels.
import * as T from './vendor/three.module.js';
import { mergeGeometries } from './vendor/BufferGeometryUtils.js';

function turn(profile,steps=64){
  return new T.LatheGeometry(profile.map(([r,z])=>new T.Vector2(r,z)),steps).rotateX(Math.PI/2);
}

// Sweep a rounded section around the disc. Roll the edges down at both
// ends so the highlights flow continuously around the casting.
function bridge(section,span,round,angle=0){
  const points=[],indices=[];
  const ends=[[0,.03],[.08,.38],[.26,.67],[.55,.89],[1,1]];
  const rows=ends.map(([d,s])=>[-span+d*round,s]);
  const steps=Math.ceil(span*29);
  for(let j=1;j<steps;j++)rows.push([(2*j/steps-1)*(span-round),1]);
  rows.push(...ends.slice().reverse().map(([d,s])=>[span-d*round,s]));
  const count=section.length;
  const cr=section.reduce((sum,v)=>sum+v[0],0)/count;
  const cz=section.reduce((sum,v)=>sum+v[1],0)/count;
  rows.forEach(([a,s],j)=>{
    for(let i=0;i<count;i++){
      const [r,z]=section[i],radius=cr+(r-cr)*s;
      points.push(radius*Math.cos(a+angle),radius*Math.sin(a+angle),cz+(z-cz)*s);
      if(!j)continue;
      const u=j*count+i,v=j*count+(i+1)%count;
      indices.push(u-count,u,v-count,u,v,v-count);
    }
  });
  const last=(rows.length-1)*count;
  for(let i=1;i<count-1;i++)indices.push(0,i,i+1,last,last+i+1,last+i);
  const result=new T.BufferGeometry();
  result.setAttribute('position',new T.Float32BufferAttribute(points,3));
  result.setIndex(indices);result.computeVertexNormals();
  return result;
}

function batch(parent,name,items,material){
  const buffers=items.map(([g,tint])=>{
    const geo=g.index?g.toNonIndexed():g;
    geo.deleteAttribute('uv');
    const p=geo.attributes.position;
    const colors=new Float32Array(p.count*3);
    const c=new T.Color(tint);
    for(let i=0;i<p.count;i++){
      const ao=.66+.34*T.MathUtils.smoothstep(p.getZ(i),-112,-48);
      colors[3*i]=c.r*ao;colors[3*i+1]=c.g*ao;colors[3*i+2]=c.b*ao;
    }
    geo.setAttribute('color',new T.BufferAttribute(colors,3));
    return geo;
  });
  const m=new T.Mesh(mergeGeometries(buffers),material);
  m.name=name;parent.add(m);
}

// Circumferential tool marks follow the friction track, independent of
// wheel angle. The unpolished hat and the vent slot are separate surfaces.
function rotorMaterial(){
  const size=128,pixels=new Uint8Array(size*size*4);
  for(let y=0;y<size;y++)for(let x=0;x<size;x++){
    const i=4*(y*size+x),a=2*Math.PI*x/size;
    const brush=28*Math.sin(y*42.4)+18*Math.cos(y*15.7)+4*Math.sin(103*y+.1*x);
    const band=68*Math.cos(2*a+.8)+16*Math.cos(4*a-.3);
    const value=158+brush+band;
    pixels[i]=Math.min(value,255);pixels[i+1]=pixels[i];pixels[i+2]=pixels[i];pixels[i+3]=255;
  }
  const map=new T.DataTexture(pixels,size,size);
  map.wrapS=T.RepeatWrapping;map.generateMipmaps=true;
  map.minFilter=T.LinearMipmapLinearFilter;map.magFilter=T.LinearFilter;map.needsUpdate=true;
  return new T.MeshStandardMaterial({color:'#b8bfc6',map,metalness:.47,roughness:.31});
}

function assembly(front,materials){
  const g=new T.Group();
  g.name=front?'front-brake':'rear-brake';
  const mechanical=[],painted=[];
  const arc=front ? .66 : .51;
  const disc=turn([[83,-118],[161,-118],[163,-116],[163,-111],[160,-109],[160,-101],
    [163,-99],[163,-94],[161,-92],[85,-92],[83,-94],[83,-118]],96);
  const uv=disc.attributes.uv,position=disc.attributes.position;
  for(let i=0;i<uv.count;i++){
    const radius=Math.hypot(position.getX(i),position.getY(i));
    uv.setY(i,T.MathUtils.clamp((radius-85)/76,0,1));
  }
  const rotor=new T.Mesh(disc,materials.steel);
  rotor.name='friction-track';g.add(rotor);
  mechanical.push(
    [turn([[28,-119],[85,-119],[86,-94],[85,-91],[78,-86],[74,-84],[72,-50],[70,-48],[28,-48]]),'#535b62'],
    [turn([[148,-135],[170,-135],[171,-133],[170,-131],[148,-131]]),'#292c31'],
    [turn([[161,-110],[161,-100]]),'#15181c'],
    [bridge([[101,-92],[159,-92],[163,-88],[160,-82],[101,-82]],arc-.05,.05),'#36373a'],
    [bridge([[104,-141],[163,-141],[163,-119],[104,-119]],arc-.07,.065),'#333840']
  );
  for(const r of [86,91,157,161]){
    mechanical.push([turn([[r+1,-91.8],[r,-91.8]]),'#5b6065']);
  }
  // Pad backing plate, cast body, raised face and two curved outer ribs.
  painted.push(
    [bridge([[104,-85],[164,-85],[174,-80],[178,-74],[178,-65],[175,-59],[169,-55],
      [155,-53],[123,-54],[112,-57],[105,-63],[102,-70],[102,-80]],arc,.124),'#f4f4f4'],
    [bridge([[117,-60],[159,-60],[161,-55],[159,-51],[154,-48],[127,-48],[120,-50],[117,-54]],
      arc-.13,.08),'#ffffff'],
    [bridge([[163,-80],[175,-79],[180,-74],[182,-64],[181,-61],[178,-59],[171,-60],[168,-63]],
      arc-.15,.064),'#e3e3e3']
  );
  for(const side of [-1,1]){
    const a=side*(arc-.19);
    // Wrap the bridge over the rim of the ventilated disc, leaving a clear
    // central window. Mill a narrow relief and counterbore for the hardware.
    painted.push([bridge([[165,-140],[176,-140],[181,-136],[184,-118],[184,-80],
      [181,-65],[176,-60],[166,-63]],.124,.046,a),'#f9f9f9']);
    const theta=side*(arc-.096);
    const at=(shape,r,t,z=0)=>shape.translate(r*Math.cos(t),r*Math.sin(t),z);
    mechanical.push(
      [at(turn([[0,-65],[9,-65],[8,-57],[7,-55],[0,-55]],24),136,theta),'#22272b'],
      [at(turn([[3,-55],[6,-55],[6,-53],[5,-51],[3,-51]],16),136,theta),'#ebeff2'],
      [at(new T.CylinderGeometry(2.7,2.7,2,6).rotateX(Math.PI/2),136,theta,-52),'#272b31'],
      [at(turn([[0,-72],[5,-72],[5,-64],[4,-62],[0,-62]],12),169,theta*.8),'#d2d8dd'],
      [bridge([[124,-53],[126,-49],[128,-48],[129,-48],[130,-53]],.103,.014,side*(arc-.31)),'#484d51'],
      [at(turn([[0,-55],[6,-55],[6,-49],[5,-47],[0,-47]],16),158,side*(arc-.32)),'#5b6063'],
      [at(turn([[0,-48],[4,-48],[4,-46],[3,-45],[0,-45]],6),158,side*(arc-.32)),'#d5d4ce']
    );
  }
  for(const r of [135,148]){
    painted.push([bridge([[r,-51],[r+4,-51],[r+4,-48],[r+3,-46],[r+1,-46],[r,-48]],
      arc-.24,.028),'#ededed']);
  }
  // Bosses for two opposed pairs in front and one pair at the rear.
  for(const a of front?[-.24,.24]:[0]){
    const boss=turn([[0,-72],[29,-72],[28,-61],[25,-56],[20,-54],[0,-54]],28);
    painted.push([boss.translate(119*Math.cos(a),119*Math.sin(a),0),'#eeeeee']);
  }
  batch(g,'cast-caliper',painted,materials.caliper);
  batch(g,'disc-hat-and-fasteners',mechanical,materials.hardware);
  return g;
}

export function brakeSet(key){
  const caliper=new T.MeshPhysicalMaterial({name:key+'_Calipers',vertexColors:true,
    metalness:.29,roughness:.32,clearcoat:.6,clearcoatRoughness:.18});
  const materials={caliper,steel:rotorMaterial(),
    hardware:new T.MeshStandardMaterial({metalness:.59,roughness:.38,vertexColors:true})};
  const front=assembly(true,materials),rear=assembly(false,materials);
  const corners=[];
  let drilled;
  // Shared dark recesses with a small bright chamfer on the 2015 tS rotor face.
  function drillPattern(){
    const items=[];
    for(let n=0;n<16;n++)for(let j=0;j<4;j++){
      const a=n*Math.PI/8+j*.052,r=103+j*15;
      const x=r*Math.cos(a),y=r*Math.sin(a);
      items.push([new T.CircleGeometry(3.2,10).translate(x,y,-91.62),'#171b20'],
        [new T.RingGeometry(3.2,3.8,10).translate(x,y,-91.6),'#c2c8cc']);
    }
    const group=new T.Group();
    batch(group,'drilled-face',items,materials.hardware);
    return group.children[0];
  }
  return {
    add(wheel,sign,z){
      const brake=(z>0?front:rear).clone();
      const radius=(key==='zd8'?1:.9)*(z>0?1:.94);
      brake.scale.set(.001*radius,.001*radius,.001);
      brake.rotation.z=(sign*z<0)===(key==='zd8')?0:Math.PI;
      wheel.add(brake);
      if(key==='zc6')corners.push({brake,front:z>0});
    },
    paint(color,edition){
      if(edition==='ts15'&&!drilled){
        drilled=drillPattern();
        for(const corner of corners)corner.brake.add(drilled.clone());
      }
      for(const {brake,front} of corners){
        const radius=(edition==='stock'?.0009:.001)*(front?1:.94);
        brake.scale.set(radius,radius,.001);
        if(drilled)brake.getObjectByName('drilled-face').visible=edition==='ts15';
      }
      caliper.color.set(color==='stock'?(key==='zd8'?'#bc1513':'#85898d'):color);
    }
  };
}
