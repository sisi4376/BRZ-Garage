// LVGL INDEXED_8BIT: a BGRA palette (entry zero transparent), then one byte per pixel.
const W=132,H=276;
export function indexedCar(rgba){
  const output=new Uint8Array(1024+W*H), histogram=new Map();
  for(let i=0;i<rgba.length;i+=4){
    const alpha=rgba[i+3]/255;
    if(alpha<.1)continue;
    const r=Math.round(rgba[i]*alpha),g=Math.round(rgba[i+1]*alpha),b=Math.round(rgba[i+2]*alpha);
    const key=(r>>3)*1024+(g>>3)*32+(b>>3);
    let c=histogram.get(key);
    if(!c){c=[0,0,0,0];histogram.set(key,c);}
    c[0]+=r;c[1]+=g;c[2]+=b;c[3]++;
  }
  if(!histogram.size)throw Error('empty vehicle');
  // Weighted median cut keeps both paint gradients and small contrasting details.
  function box(colors){
    let count=0;
    const lo=[255,255,255],hi=[0,0,0];
    for(const c of colors){
      count+=c[3];
      for(let k=0;k<3;k++){
        lo[k]=Math.min(lo[k],c[k]);hi[k]=Math.max(hi[k],c[k]);
      }
    }
    const ranges=hi.map((v,k)=>v-lo[k]);
    const range=Math.max(...ranges);
    return {colors,count,axis:ranges.indexOf(range),score:range*Math.sqrt(count)};
  }
  const list=[...histogram.values()];
  for(const c of list)for(let k=0;k<3;k++)c[k]/=c[3];
  const boxes=[box(list)];
  while(boxes.length<255){
    let next=0;
    for(let i=1;i<boxes.length;i++)if(boxes[i].score>boxes[next].score)next=i;
    const {colors,count,axis,score}=boxes[next];
    if(!score)break;
    colors.sort((a,b)=>a[axis]-b[axis]);
    let split=0,n=0;
    while(n<count/2 && split<colors.length-1)n+=colors[split++][3];
    boxes[next]=box(colors.slice(0,split));boxes.push(box(colors.slice(split)));
  }
  boxes.forEach(({colors,count},i)=>{
    const sums=[0,0,0];
    for(const c of colors){
      for(let k=0;k<3;k++)sums[k]+=c[k]*c[3];
      c[4]=i+1;
    }
    const off=4*(i+1);
    for(let k=0;k<3;k++)output[off+2-k]=Math.round(sums[k]/count);
    output[off+3]=255;
  });
  for(let i=0;i<rgba.length;i+=4){
    const a=rgba[i+3]/255;
    if(a<.1)continue;
    const key=(Math.round(rgba[i]*a)>>3)*1024+(Math.round(rgba[i+1]*a)>>3)*32+(Math.round(rgba[i+2]*a)>>3);
    output[1024+(i>>2)]=histogram.get(key)[4];
  }
  return output;
}

// Render before the regular frame in the same task. Never change the interactive
// camera, its animation, the canvas size, colour pipeline or the saved angle.
export function captureTop(T,renderer,scene,contact,plates){
  const source=renderer.domElement,ratio=renderer.getPixelRatio();
  const scale=Math.min(3,source.width/W,source.height/H);
  const w=Math.floor(W*scale),h=Math.floor(H*scale);
  const camera=new T.OrthographicCamera(-1.055,1.055,1.055*H/W,-1.055*H/W,.1,16);
  camera.position.set(0,8,0);camera.up.set(0,0,1);camera.lookAt(0,0,0);
  const floor=contact.visible,plate=plates.visible;
  const canvas=document.createElement('canvas');
  canvas.width=W;canvas.height=H;
  const ctx=canvas.getContext('2d');
  try{
    contact.visible=plates.visible=false;
    renderer.setViewport(0,0,w/ratio,h/ratio);
    renderer.render(scene,camera);
    ctx.imageSmoothingQuality='high';
    ctx.drawImage(source,0,source.height-h,w,h,0,0,W,H);
  }finally{
    contact.visible=floor;plates.visible=plate;
  }
  const bytes=indexedCar(ctx.getImageData(0,0,W,H).data);
  let binary='';
  for(let i=0;i<bytes.length;i+=4096)binary+=String.fromCharCode(...bytes.subarray(i,i+4096));
  return btoa(binary);
}
