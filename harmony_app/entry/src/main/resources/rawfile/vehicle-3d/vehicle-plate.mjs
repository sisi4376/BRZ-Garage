import * as T from './vendor/three.module.js';

// Metres, measured from the centre of the carrier. Both cars use the same hardware.
export const plateMount = {width:.446, height:.142, depth:.010, clearance:.0025};
const width=.440, height=.140, sheetDepth=.002, sheetBevel=.0004;
const surfaceZ=plateMount.depth/2+sheetDepth-sheetBevel;

function roundedSheet(w,h,r,depth,bevel) {
  const x=w/2-r, y=h/2-r, shape=new T.Shape();
  shape.absarc( x, y,r,0,Math.PI/2);
  shape.absarc(-x, y,r,Math.PI/2,Math.PI);
  shape.absarc(-x,-y,r,Math.PI,Math.PI*1.5);
  shape.absarc( x,-y,r,Math.PI*1.5,Math.PI*2);
  return new T.ExtrudeGeometry(shape,{
    depth:depth-2*bevel, bevelThickness:bevel, bevelSize:bevel,
    curveSegments:5, bevelSegments:3, steps:1
  }).translate(0,0,bevel);
}

export function makePlateMount(face) {
  const mount=new T.Group();
  const {width:w,height:h,depth:d}=plateMount;
  const edge=.0008;
  const backing=roundedSheet(w-2*edge,h-2*edge,.0105,d,edge);
  backing.translate(0,0,-d/2);
  mount.add(new T.Mesh(backing,new T.MeshStandardMaterial({color:0x171d25,roughness:.66})));

  // ExtrudeGeometry separates the printed caps from the bare aluminium bevel.
  // Map the cap to the exact artwork bounds without a second coplanar face.
  const sheet=roundedSheet(width,height,.010,sheetDepth,sheetBevel);
  const {position,uv}=sheet.attributes;
  for(let i=0;i<position.count;i++){
    uv.setXY(i,position.getX(i)/width+.5,position.getY(i)/height+.5);
  }
  const metal=new T.MeshStandardMaterial({color:0xb6bfcb,metalness:.8,roughness:.35});
  const panel=new T.Mesh(sheet,[face,metal]);
  panel.position.z=d/2;
  mount.add(panel);

  // A rolled rim and recessed centre pick up the studio lights at different angles.
  const profile=[[5.6,0],[5.6,1.3],[5.3,2],[4.7,2.6],[4.1,2.6],[3.8,2],[3.4,1.8],[0,2.1]];
  const cap=new T.LatheGeometry(profile.map(([r,z])=>new T.Vector2(r/1000,z/1000)),24);
  cap.rotateX(Math.PI/2);
  const screws=new T.InstancedMesh(cap,metal,4);
  let i=0;
  for(const x of [-.105,.105])for(const y of [-.0575,.0575]){
    screws.setMatrixAt(i++,new T.Matrix4().makeTranslation(x,y,surfaceZ));
  }
  mount.add(screws);
  return mount;
}

// Surface coordinates are millimetres until the finished mesh is scaled to metres.
// Trace the antialiased red channel of the native blue plate only once per number.
// A shared edge ID joins adjacent marching squares, including the inside of a glyph.
const segments=[
  [],[0,3],[1,0],[1,3],[2,1],[0,3,2,1],[2,0],[2,3],
  [3,2],[0,2],[1,0,3,2],[1,2],[3,1],[0,1],[3,0],[]
];

function simplifyLoop(points) {
  // Split a closed loop into two arcs, retaining corners to within 0.13 mm.
  const result=[];
  function arc(a,b){
    const p=points[a],q=points[b],dx=q.x-p.x,dy=q.y-p.y;
    const length2=dx*dx+dy*dy;
    let max=.13**2,split=0;
    for(let i=a+1;i<b;i++){
      const x=points[i].x-p.x,y=points[i].y-p.y;
      const t=length2 ? Math.min(1,Math.max(0,(x*dx+y*dy)/length2)) : 0;
      const dist=(x-t*dx)**2+(y-t*dy)**2;
      if(dist>max){max=dist;split=i;}
    }
    if(split){arc(a,split);arc(split,b);}
    else result.push(p);
  }
  const half=points.length>>1;
  points.push(points[0]);
  arc(0,half);arc(half,points.length-1);
  return result;
}

export function traceInk({data,width:w,height:h},sx,sy,x0,y0) {
  const links=new Map();
  // Edges 0..3 are top, right, bottom, left. White stays to the right.
  for(let y=0;y<h-1;y++){
    for(let i=y*w;i<y*w+w-1;i++){
      const code=(data[i*4]>>7) | ((data[(i+1)*4]>>7)<<1) |
        ((data[(i+w+1)*4]>>7)<<2) | ((data[(i+w)*4]>>7)<<3);
      if(code===0||code===15)continue;
      const edges=[2*i,2*i+3,2*(i+w),2*i+1], pairs=segments[code];
      for(let j=0;j<pairs.length;j+=2)links.set(edges[pairs[j]],edges[pairs[j+1]]);
    }
  }
  const outlines=[],holes=[];
  for(const start of links.keys()){
    const points=[];
    let key=start;
    do{
      const i=key>>1,vertical=key&1,red=data[i*4];
      const t=(127.5-red)/(data[4*(i+(vertical?w:1))]-red);
      points.push(new T.Vector2(
        (x0+i%w+.5+(vertical?0:t))/sx-220,
        70-(y0+Math.floor(i/w)+.5+(vertical?t:0))/sy
      ));
      const next=links.get(key);
      links.delete(key);
      if(next===undefined)return []; // incomplete artwork
      key=next;
    }while(key!==start);
    const loop=simplifyLoop(points), area=T.ShapeUtils.area(loop);
    if(Math.abs(area)<.2)continue;
    if(area<0)outlines.push({loop,holes:[],area:-area});
    else holes.push(loop);
  }
  // Assign a hole to its smallest enclosing contour, preserving islands in province glyphs.
  outlines.sort((a,b)=>a.area-b.area);
  for(const hole of holes){
    const {x,y}=hole[0];
    const parent=outlines.find(({loop})=>{
      let inside=false;
      for(let i=0,j=loop.length-1;i<loop.length;j=i++){
        const a=loop[i],b=loop[j];
        if((a.y>y)!==(b.y>y) && x<(b.x-a.x)*(y-a.y)/(b.y-a.y)+a.x)inside=!inside;
      }
      return inside;
    });
    if(!parent)return [];
    parent.holes.push(hole);
  }
  return outlines;
}

// Each contour has a white face, a rolled lip, a sloped enamel shoulder and
// a recessed foot. Inner walls use the opposite winding, including both holes of B.
export function buildLettering(shapes) {
  if(!shapes.length)return null;
  const xyz=[],colors=[],indices=[],walls=[];
  const profile=[
    [0,2.2,0xffffff],[.32,2.12,0xf5f8ff],[.62,1.83,0xcbd7e7],
    [1.12,.40,0x3775be],[1.42,-.05,0x0a3267]
  ].map(([out,z,color])=>({out,z,color:new T.Color(color)}));
  for(const {loop,holes} of shapes){
    const base=xyz.length/3;
    const triangles=T.ShapeUtils.triangulateShape(loop,holes);
    for(const tri of triangles)indices.push(base+tri[0],base+tri[1],base+tri[2]);
    const contours=[loop,...holes];
    // Independent vertices keep the broad faces flat all the way to the lip.
    for(const contour of contours)for(const p of contour){
      xyz.push(p.x,p.y,profile[0].z);
      colors.push(1,1,1);
    }
    for(const contour of contours){
      const n=contour.length,first=xyz.length/3;
      // Tighter shoulders fit between densely spaced province strokes.
      const scale=contour[0].x < -153 ? .40 : 1;
      for(let i=0;i<n;i++){
        const p=contour[i],a=contour[(i+n-1)%n],b=contour[(i+1)%n];
        const u=p.clone().sub(a).normalize(),v=b.clone().sub(p).normalize();
        const miter=scale/Math.max(.75,1+u.dot(v));
        for(const {out,z,color} of profile){
          xyz.push(p.x-out*(u.y+v.y)*miter,p.y+out*(u.x+v.x)*miter,z);
          colors.push(color.r,color.g,color.b);
        }
        const k=profile.length;
        for(let j=0;j<k-1;j++){
          const l=first+i*k+j,r=first+(i+1)%n*k+j;
          walls.push(l,r,l+1,l+1,r,r+1);
        }
      }
    }
  }
  const geometry=new T.BufferGeometry();
  geometry.setAttribute('position',new T.Float32BufferAttribute(xyz,3));
  geometry.setAttribute('color',new T.Float32BufferAttribute(colors,3));
  geometry.setIndex(indices.concat(walls));
  geometry.addGroup(0,indices.length,0);
  geometry.addGroup(indices.length,walls.length,1);
  geometry.computeVertexNormals();
  geometry.scale(.001,.001,.001);
  return geometry;
}

function stampPlate(ctx,canvas){
  // Exclude the border and the screw slots. Leave the flat artwork intact on
  // browsers that cannot read back the native image or produce a closed loop.
  const sx=canvas.width/440,sy=canvas.height/140;
  const x=Math.round(10*sx),y=Math.round(18*sy);
  let mask;
  try{mask=ctx.getImageData(x,y,canvas.width-2*x,canvas.height-2*y);}
  catch{return null;}
  const shapes=traceInk(mask,sx,sy,x,y);
  const geometry=buildLettering(shapes);
  if(!geometry)return null;
  // Remove the original ink so a second copy cannot appear at grazing angles.
  // Bake just the soft contact shadow underneath the raised metal.
  ctx.save();
  ctx.fillStyle='#0052a8';
  ctx.fillRect(10,18,420,104);
  ctx.beginPath();
  for(const {loop,holes} of shapes)for(const ring of [loop,...holes]){
    ctx.moveTo(220+ring[0].x,70-ring[0].y);
    for(let i=1;i<ring.length;i++)ctx.lineTo(220+ring[i].x,70-ring[i].y);
    ctx.closePath();
  }
  ctx.shadowColor='rgba(0,10,32,.87)';
  ctx.shadowOffsetX=1.15*sx;ctx.shadowOffsetY=1.85*sy;ctx.shadowBlur=1.4*sx;
  ctx.fillStyle='#062958';
  ctx.fill();
  ctx.restore();
  return geometry;
}

export function createPlates(renderer,redraw,fail) {
  const canvas=document.createElement('canvas');
  canvas.width=Math.min(2640,renderer.capabilities.maxTextureSize);
  canvas.height=Math.round(canvas.width*height/width);
  const ctx=canvas.getContext('2d');
  ctx.scale(canvas.width/440,canvas.height/140);
  const texture=new T.CanvasTexture(canvas);
  texture.colorSpace=T.SRGBColorSpace;
  texture.anisotropy=renderer.capabilities.getMaxAnisotropy();
  // The outline stripe remains printed on the substrate.
  const face=new T.MeshPhysicalMaterial({
    map:texture,bumpMap:texture,roughness:.42,metalness:.02,
    clearcoat:.36,clearcoatRoughness:.26,emissive:0xffffff,emissiveMap:texture
  });
  const front=makePlateMount(face), rear=front.clone();
  const enamel=new T.MeshStandardMaterial({roughness:.39,metalness:.03,emissive:0xffffff});
  const lip=new T.MeshStandardMaterial({vertexColors:true,metalness:.23,roughness:.33});
  let letters=[];
  front.name='front-plate-mount';
  rear.name='rear-plate-mount';
  const group=new T.Group();
  group.add(front,rear);
  group.visible=false;
  let requested='',ready='';
  function display(key,stamp){
    const lettering=stamp ? stampPlate(ctx,canvas) : null;
    letters[0]?.geometry.dispose();
    for(const mesh of letters)mesh.removeFromParent();
    letters=lettering ? [front,rear].map(mount=>{
      const mesh=new T.Mesh(lettering,[enamel,lip]);
      mesh.name='raised-plate-letters';
      mesh.position.z=surfaceZ;
      mount.add(mesh);
      return mesh;
    }) : [];
    // Recesses behind the caps, in the same coordinate system as the native slots.
    ctx.fillStyle='#101b2d';
    for(const x of [115,325])for(const y of [12.5,127.5]){
      ctx.beginPath();
      ctx.arc(x-3.5,y,4,Math.PI/2,Math.PI*1.5);
      ctx.arc(x+3.5,y,4,-Math.PI/2,Math.PI/2);
      ctx.fill();
    }
    ready=key;
    texture.needsUpdate=true;
    group.visible=true;
    redraw();
  }
  function update({visible,plate,style},url,glyphs){
    // Wait for native artwork instead of flashing an old number or a system font.
    const key=url || JSON.stringify([style,plate,!!glyphs]);
    group.visible=visible && key===ready;
    if(!visible){requested='';return;}
    if(key===requested)return;
    requested=key;
    if(group.visible)return;
    if(url){
      const image=new Image();
      image.onload=()=>{
        if(requested!==key)return;
        ctx.clearRect(0,0,440,140);
        ctx.drawImage(image,0,0,440,140);
        display(key,true);
      };
      image.onerror=()=>{if(requested===key)fail();};
      image.src=url;
    }else{
      drawPreview(ctx,plate,style,glyphs);
      display(key,style==='blue' && !!glyphs && plate.replace(/[·•.\s-]/g,'').length===7);
    }
  }
  function setView({detail,yaw,pitch}){
    // Keep sub-pixel strokes stable at the full-car viewing distance.
    face.bumpScale=.10+.38*detail;
    // Approximate reflective sheeting illuminated from near the viewer.
    // The front and rear normals are opposite, so the same response works for both.
    const facing=Math.cos(yaw)*Math.cos(pitch);
    face.emissiveIntensity=.15+.27*facing**4;
    enamel.emissiveIntensity=face.emissiveIntensity;
  }
  return {group,update,setView};
}

// Browser preview only. Native clients supply the finished PNG or SVG.
function drawPreview(ctx,plate,style,glyphs){
  const blue=style==='blue', text=plate.trim()||'BRZ';
  ctx.save();
  ctx.fillStyle=blue?'#0052a8':'#f3f4f1';
  if(style==='green'){
    const g=ctx.createLinearGradient(0,0,0,140);
    g.addColorStop(0,'#f0fff0');g.addColorStop(1,'#68d780');ctx.fillStyle=g;
  }
  ctx.fillRect(0,0,440,140);
  ctx.fillStyle=ctx.strokeStyle=blue?'white':'#25312c';
  ctx.lineWidth=2.4;
  ctx.beginPath();ctx.roundRect(5,5,430,130,6.2);ctx.stroke();
  const chars=Array.from(text.replace(/[·•.\s-]/g,''));
  if(blue && chars.length===7 && chars.every(c=>glyphs?.[c])){
    ctx.beginPath();ctx.arc(134.5,70,5,0,Math.PI*2);ctx.fill();
    chars.forEach((c,i)=>{
      ctx.save();ctx.translate(15.5+i*57+(i>=2?22:0),25);
      for(const layer of glyphs[c]){
        ctx.fillStyle=layer.cutout?'#0052a8':'white';
        ctx.fill(new Path2D(layer.path));
      }
      ctx.restore();
    });
  }else{
    ctx.font='600 85px "Microsoft YaHei", sans-serif';
    ctx.textAlign='center';ctx.textBaseline='middle';ctx.fillText(text,220,74,408);
  }
  ctx.restore();
}
