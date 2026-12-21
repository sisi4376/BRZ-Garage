import * as T from './vendor/three.module.js';

// Metres, measured from the centre of the carrier. Both cars use the same hardware.
export const plateMount = {width:.446, height:.142, depth:.010, clearance:.0025};
const width=.440, height=.140, sheetDepth=.002;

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
  const sheet=roundedSheet(width,height,.010,sheetDepth,.0004);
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
    screws.setMatrixAt(i++,new T.Matrix4().makeTranslation(x,y,d/2+sheetDepth-.0004));
  }
  mount.add(screws);
  return mount;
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
  // White ink and the border have a high red channel, blue has none. Reuse it
  // as a relief map with a thin clear coat, including on the rear plate.
  const face=new T.MeshPhysicalMaterial({
    map:texture,bumpMap:texture,roughness:.42,metalness:.02,
    clearcoat:.36,clearcoatRoughness:.26,emissive:0xffffff,emissiveMap:texture
  });
  const front=makePlateMount(face), rear=front.clone();
  front.name='front-plate-mount';
  rear.name='rear-plate-mount';
  const group=new T.Group();
  group.add(front,rear);
  group.visible=false;
  let requested='',ready='';
  function display(key){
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
        display(key);
      };
      image.onerror=()=>{if(requested===key)fail();};
      image.src=url;
    }else{
      drawPreview(ctx,plate,style,glyphs);
      display(key);
    }
  }
  function setView({detail,yaw,pitch}){
    // Keep sub-pixel strokes stable at the full-car viewing distance.
    face.bumpScale=.10+.38*detail;
    // Approximate reflective sheeting illuminated from near the viewer.
    // The front and rear normals are opposite, so the same response works for both.
    const facing=Math.cos(yaw)*Math.cos(pitch);
    face.emissiveIntensity=.15+.27*facing**4;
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
