// Refinements for the two audited GLBs. Run once, after separating removable
// trim by index range. Do not visit the generated wheels or plate mounts.
import * as T from './vendor/three.module.js';
import { mergeGeometries } from './vendor/BufferGeometryUtils.js';

// Keep all vertex splits. Position IDs are only used to identify neighbours.
function coincident(p){
  const table=new Map(),id=new Uint32Array(p.count);
  for(let i=0;i<p.count;i++){
    const x=p.getX(i),y=p.getY(i),z=p.getZ(i);
    const key=x+1.41421356*y+3.14159265*z;
    const j=table.get(key);
    if(j!==undefined && p.getX(j)===x && p.getY(j)===y && p.getZ(j)===z)id[i]=j;
    else{table.set(key,i);id[i]=i;}
  }
  return id;
}

// A SketchUp two-sided sheet can be exported as two triangles with opposite
// winding and normals. Keep coincident decals, UV seams and hard edges intact.
function removeBackCopies(mesh,id,zd){
  const {geometry:g,material}=mesh;
  const {normal:n,uv}=g.attributes,ix=g.index.array;
  const stride=id.length;
  const faces=new Map(),out=new ix.constructor(ix.length);
  // The early car also uses single sheets with a different material
  // on the inside. Keep those single-sided, in their own draw range.
  const mixed=!zd && /^(black1|wheel1)$/.test(material.name);
  const paired=mixed?new Uint8Array(ix.length/3):null;
  let count=0;
  function opposite(i,j){
    if(material.map && uv && (uv.getX(i)!==uv.getX(j)||uv.getY(i)!==uv.getY(j)))return false;
    return n.getX(i)*n.getX(j)+n.getY(i)*n.getY(j)+n.getZ(i)*n.getZ(j)<-.999;
  }
  for(let i=0;i<ix.length;i+=3){
    const x=id[ix[i]],y=id[ix[i+1]],z=id[ix[i+2]];
    const start=x<=y&&x<=z?0:y<=z?1:2;
    const a=ix[i+start],b=ix[i+(start+1)%3],c=ix[i+(start+2)%3];
    const first=id[a]*stride*stride;
    const reverse=first+id[c]*stride+id[b],j=faces.get(reverse);
    if(j!==undefined && opposite(a,out[j]) && opposite(b,out[j+2]) && opposite(c,out[j+1])){
      if(paired)paired[j/3]=1;
      faces.delete(reverse);
      continue;
    }
    faces.set(first+id[b]*stride+id[c],count);
    out[count++]=a;out[count++]=b;out[count++]=c;
  }
  if(count===ix.length)return;
  if(!zd && 2*count!==ix.length){
    if(!paired)return;
    const sorted=new ix.constructor(count);
    let front=0,both=count;
    for(let i=0;i<count;i+=3){
      const offset=paired[i/3]?(both-=3):front;
      if(!paired[i/3])front+=3;
      sorted[offset]=out[i];sorted[offset+1]=out[i+1];sorted[offset+2]=out[i+2];
    }
    const back=material.clone();
    back.side=T.DoubleSide;
    mesh.material=[material,back];
    g.setIndex(new T.BufferAttribute(sorted,1));
    g.addGroup(0,front,0);g.addGroup(front,count-front,1);
    return;
  }
  g.setIndex(new T.BufferAttribute(out.slice(0,count),1));
  material.side=T.DoubleSide;
  material.forceSinglePass=true;
}

// Sampled outer and inner edges of the ZD8 marker, in car-space mm.
// A continuous ribbed lens closes the holes in the original reflector.
function marker(mesh){
  const rows=[[382,1606,852,1631,849.6],[386,1605,852.5,1633,849.8],
    [408,1600,854.8,1629,851.7],[432,1593,857,1622,854.3],
    [456,1584,859.2,1614,856.2],[480,1573,861.5,1605,858.1],
    [504,1560,863.6,1593,860.4],[522,1549,864.8,1584,862],
    [528,1546,864.9,1573,863],[532,1545,865,1556,864.4]];
  const local=mesh.matrixWorld.clone().invert(),v=new T.Vector3();
  const positions=[],colors=[],indices=[];
  const steps=[0,.045,.23,.5,.77,.955,1];
  for(const sign of [-1,1]){
    for(let y=382;y<=532;y+=2){
      const i=rows.findIndex(row=>row[0]>=y && row[0]>382);
      const from=rows[i-1],to=rows[i],t=(y-from[0])/(to[0]-from[0]);
      const [,z0,x0,z1,x1]=from.map((a,j)=>T.MathUtils.lerp(a,to[j],t));
      for(const u of steps){
        const rim=u===0||u===1||y===382||y===532;
        const rib=Math.cos((y-382)*Math.PI/4);
        const x=T.MathUtils.lerp(x0,x1,u)+.75+1.15*Math.sin(u*Math.PI)+.22*rib;
        v.set(x*sign,y,T.MathUtils.lerp(z0,z1,u)).multiplyScalar(.001).applyMatrix4(local);
        const a=positions.length/3,b=a-steps.length;
        positions.push(v.x,v.y,v.z);
        const shade=rim ? .08 : .73+.24*rib;
        colors.push(shade,shade,shade);
        if(y>382 && u>0)indices.push(a-1,b-1,b,a-1,b,a);
      }
    }
  }
  const g=new T.BufferGeometry();
  g.setAttribute('position',new T.Float32BufferAttribute(positions,3));
  g.setAttribute('color',new T.Float32BufferAttribute(colors,3));
  g.setIndex(indices);g.computeVertexNormals();
  mesh.geometry=g;
  mesh.material.side=T.DoubleSide;mesh.material.vertexColors=true;
}

function blendNormals(g,id,threshold){
  const n=g.attributes.normal;
  const links=new Int32Array(n.count).fill(-1),head=new Int32Array(n.count);
  for(const i of g.index.array){
    if(links[i]!==-1)continue;
    links[i]=head[id[i]];head[id[i]]=i+1;
  }
  const normals=new T.BufferAttribute(new Float32Array(n.count*3),3);
  const v=new T.Vector3(),sum=new T.Vector3(),other=new T.Vector3();
  for(let i=0;i<n.count;i++){
    v.fromBufferAttribute(n,i);
    sum.set(0,0,0);
    for(let k=head[id[i]];k>0;k=links[k-1]){
      other.fromBufferAttribute(n,k-1);
      const weight=T.MathUtils.smoothstep(v.dot(other),threshold,1);
      if(weight>0)sum.addScaledVector(other,weight);
    }
    if(sum.lengthSq()===0)sum.copy(v);
    sum.normalize();normals.setXYZ(i,sum.x,sum.y,sum.z);
  }
  g.setAttribute('normal',normals);
}

// One cubic Hermite midpoint per edge of the early car's untextured body.
// Reuse the displacement across normal splits and lock open panel boundaries.
function curvePanels(g,id,world){
  const limit=.0025/new T.Vector3().setFromMatrixScale(world).x;
  const inverse=world.clone().invert();
  // Roll the two concentric edges around each arch. Their normals can
  // point sideways, so tangents alone would leave a polygonal silhouette.
  const left=new T.Vector3(),right=new T.Vector3();
  function arch(point,a,b){
    left.copy(a).applyMatrix4(world);right.copy(b).applyMatrix4(world);
    if(Math.abs(left.x)<.81 || Math.abs(right.x)<.81 || Math.min(left.y,right.y)<.34)return;
    const z=left.z>0?1.272:-1.301;
    const r=v=>Math.hypot(v.y-.312,v.z-z);
    const ra=r(left),rb=r(right);
    if(ra<.33||ra>.416||Math.abs(ra-rb)>.014||left.distanceTo(right)>.12)return;
    left.lerp(right,.5);
    const s=(ra+rb)/(2*r(left));
    left.y=.312+(left.y-.312)*s;left.z=z+(left.z-z)*s;
    point.copy(left).applyMatrix4(inverse);
  }
  const {position:p,normal:n}=g.attributes,ix=g.index.array;
  const stride=p.count,edges=new Map(),split=new Map();
  const pair=(i,j)=>Math.min(i,j)*stride+Math.max(i,j);
  for(let i=0;i<ix.length;i+=3)for(let j=0;j<3;j++){
    const e=pair(id[ix[i+j]],id[ix[i+(j+1)%3]]);
    edges.set(e,(edges.get(e)||0)+1);
  }
  const positions=[],normals=[],faces=[];
  for(let i=0;i<stride;i++){
    positions.push(p.getX(i),p.getY(i),p.getZ(i));
    normals.push(n.getX(i),n.getY(i),n.getZ(i));
  }
  const a=new T.Vector3(),b=new T.Vector3(),u=new T.Vector3(),v=new T.Vector3(),d=new T.Vector3();
  function mid(i,j){
    const key=pair(i,j);
    if(split.has(key))return split.get(key);
    const index=positions.length/3,e=pair(id[i],id[j]);
    a.fromBufferAttribute(p,i);b.fromBufferAttribute(p,j);
    u.fromBufferAttribute(n,i);v.fromBufferAttribute(n,j);
    const previous=edges.get(e);
    if(typeof previous==='number'){
      const point=a.clone().lerp(b,.5);
      d.subVectors(b,a);
      if(previous===2 && u.dot(v)>.65){
        const offset=v.clone().multiplyScalar(d.dot(v)).addScaledVector(u,-d.dot(u));
        point.add(offset.multiplyScalar(.125).clampLength(0,Math.min(limit,d.length()*.055)));
      }
      if(previous===2)arch(point,a,b);
      edges.set(e,point);
    }
    const point=edges.get(e);
    positions.push(point.x,point.y,point.z);
    u.add(v).normalize();normals.push(u.x,u.y,u.z);
    split.set(key,index);
    return index;
  }
  for(let i=0;i<ix.length;i+=3){
    const a=ix[i],b=ix[i+1],c=ix[i+2],ab=mid(a,b),bc=mid(b,c),ca=mid(c,a);
    faces.push(a,ab,ca,ab,b,bc,ca,bc,c,ab,bc,ca);
  }
  const result=new T.BufferGeometry();
  result.setAttribute('position',new T.Float32BufferAttribute(positions,3));
  result.setAttribute('normal',new T.Float32BufferAttribute(normals,3));
  result.setIndex(faces);
  return result;
}


// Lathed profiles below are in mm. Vertex colours follow the machined
// steps, so the four optical assemblies share one draw call per finish.
function fittings(wrapper,zd){
  const detail=new T.Group();
  detail.name='optics-and-trim';
  detail.scale.setScalar(.001/wrapper.scale.x);
  wrapper.add(detail);
  const alloy=[],glass=[],ruby=[],core=[];
  function pair(target,profile,x,y,z,yaw=0,segments=40){
    const shape=new T.LatheGeometry(profile.map(([r,d])=>new T.Vector2(r,d)),segments);
    shape.rotateX(Math.PI/2);
    const colors=[];
    for(let i=0;i<=segments;i++)for(const [r,,color] of profile){
      const tint=new T.Color(color);
      if(target===ruby && r<51)tint.multiplyScalar(i%2===0?1.5:.46);
      tint.toArray(colors,colors.length);
    }
    shape.setAttribute('color',new T.Float32BufferAttribute(colors,3));
    for(const sign of [-1,1]){
      const angle=(z<0?Math.PI:0)+sign*yaw;
      target.push(shape.clone().rotateY(angle).translate(x*sign,y,z));
    }
  }
  function projector(x,y,z,r,yaw){
    const profile=rows=>rows.map(([u,v,c])=>[u*r,v*r,c]);
    pair(alloy,profile([[1.08,-.6,0x222830],[1.08,-.08,0x333a47],[1.03,.02,0xa8bed6],
      [.98,.05,0xe3efff],[.93,.04,0x9aacc2],[.90,0,0x1c2733],[.88,-.06,0x11181c],
      [.83,-.05,0x647381],[.80,-.02,0xbad3e0],[.77,-.11,0x394954]]),x,y,z,yaw);
    pair(glass,profile([[.80,-.12,0x385781],[.78,-.056,0x507da1],[.69,.044,0x24445f],
      [.56,.131,0x122030],[.38,.21,0x101626],[.22,.242,0x152742],[0,.255,0x273f56]]),x,y,z,yaw);
  }
  if(zd){
    projector(647,661,1686,32,.12);
    projector(537,637,1781,19,.06);
  }else{
    projector(669,611,1757,32,.09);
    projector(701,294,1804,34,.035);
    pair(ruby,[[66,-7,0x440309],[66,0,0x78040c],[63,3,0xcc0a1b],[61,4,0xf53639],
      [57,4,0xbd0813],[55,2,0x7e0212],[53,1,0x45040a],[52,-3,0x57050b],[48,-4,0x63050a],[45,-2,0xc40c18],
      [40,-1,0xd81224],[34,-3,0x75030f],[23,-6,0x46030b],[21,-4,0xc60e19],[18,-3,0xfb323a],[13,-2,0x75010a],[0,0,0xc00616]],659,778,-1871,-.39,64);
  }
  const [x,y,z,r]=zd?[447,295,-2037,52]:[444,288,-2026,47];
  pair(alloy,[[r-2,-65,0x393838],[r,-24,0x888989],[r,-3,0xcad0d5],[r-1,0,0xf7fbfd],
    [r-2,1,0xf6f5f2],[r-4,1,0xd5d3d1],[r-6,-1,0x99999a],[r-7,-5,0x474544],
    [r-8,-12,0x2f2f30],[r-10,-36,0x0b0c0f],[0,-39,0x040509]],x,y,z,0,64);
  // A recessed, slightly bowed heat exchanger, behind the bumper blades.
  for(let i=-53;i<=53;i++){
    const fin=new T.BoxGeometry(2.3,zd?138:105,3.5);
    const x=i*7,shade=1-Math.pow(x/420,4);
    fin.translate(x,zd?360:319,(zd?1968:2013)-.00019*x*x);
    const colors=[];
    for(let j=0;j<fin.attributes.position.count;j++){
      const c=fin.attributes.normal.getZ(j)>0 ? .039 : .009;
      colors.push(c*shade,c*shade*1.12,c*shade*1.26);
    }
    fin.setAttribute('color',new T.Float32BufferAttribute(colors,3));core.push(fin);
  }
  function attach(items,name,settings){
    if(!items.length)return;
    const material=new T.MeshPhysicalMaterial({vertexColors:true,...settings});
    const mesh=new T.Mesh(mergeGeometries(items),material);
    mesh.name=name;detail.add(mesh);
  }
  attach(alloy,'bezels-and-tailpipes',{metalness:.78,roughness:.23});
  attach(glass,'projectors',{metalness:.20,roughness:.11,clearcoat:1,clearcoatRoughness:.056});
  attach(ruby,'tail-light-rings',{metalness:.38,roughness:.22,clearcoat:.7});
  attach(core,'radiator-fins',{metalness:.28,roughness:.55});
}

export function finishModel(wrapper,root,key,paint){
  const zd=key==='zd8';
  fittings(wrapper,zd);
  paint.side=zd?T.DoubleSide:T.FrontSide;
  paint.needsUpdate=true;
  root.updateMatrixWorld(true);
  root.traverseVisible(m=>{
    if(!m.isMesh||!m.geometry.index||!m.geometry.attributes.normal)return;
    const g=m.geometry,material=m.material,part=material.name.replace('2022_Subaru_BRZ_','');
    if(m.name==='mirror'||m.name==='fender')material.side=paint.side;
    if(part==='OrangeSide')return marker(m);
    const id=coincident(g.attributes.position);
    removeBackCopies(m,id,zd);
    const panel=material===paint || m.name==='mirror' || m.name==='fin' || m.name==='fender';
    if(panel || /^(wheel1|Rims1|Windows|material_19|material_23|lamp0)$/.test(part)){
      blendNormals(g,id,zd ? .91 : .73);
    }
    if(!zd && panel){
      m.geometry=curvePanels(g,id,m.matrixWorld);
    }
  });
}
