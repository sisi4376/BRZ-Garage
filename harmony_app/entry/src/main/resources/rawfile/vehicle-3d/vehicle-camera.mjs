// +Z is the nose. The imported cars show their right flank from -X.
const halfPi = Math.PI / 2;
const overview = 8;
const angles = {
  front: [-.83, .19], nose: [0, .075], side: [-halfPi, .095],
  left: [halfPi, .095], rear: [-Math.PI + .83, .18], tail: [-Math.PI, .075],
  plate: [0, .025], rearPlate: [-Math.PI, .025],
  plateAngle: [-.81,.18], rearPlateAngle: [Math.PI-.81,.18]
};
// At the pole the eye is stationary. Yaw determines the camera's up vector.
// Looking from the nose / left / tail / right puts the nose down / left / up / right.
const roofAxes=['nose','left','tail','side'];
function roofAxis(yaw) {
  const quarter=Math.round(yaw/halfPi);
  return roofAxes[(quarter%4+4)%4];
}
// In increasing rightward drag order. Yaw wraps at the rear bumper.
const ring=['front','side','rear','tail','left','nose'];
function nearestBody(yaw) {
  return ring.reduce((a,b)=>Math.abs(delta(yaw,angles[b][0]))<Math.abs(delta(yaw,angles[a][0]))?b:a);
}
const clamp = (x, min, max) => Math.max(min, Math.min(max, x));
const delta = (a, b) => Math.atan2(Math.sin(b-a), Math.cos(b-a));
const mix = (a, b, t) => a + (b-a)*t;
const smooth = t => t*t*t*(10+t*(6*t-15));
const knownView = name => name==='top'||Object.prototype.hasOwnProperty.call(angles,name);
const oblique = name => name==='plateAngle'||name==='rearPlateAngle';
const detailView = name => name==='plate'||name==='rearPlate'||oblique(name);

// Outer bumper corners, shoulders, tyres, mirrors and roof, in metres.
// Projecting this small envelope keeps the wheels and nose clear of the card
// edges even halfway through a turn, without traversing the GLB on each frame.
const outline = [];
for (const s of [-1, 1]) {
  for (const z of [-1, 1]) {
    for (const [x,y,d] of [[.56,.15,2.14],[.77,.2,2.02],[.89,.36,1.78],
      [.7,.81,2.01],[.88,.88,1.52],[.85,0,1.38],[.64,1.34,.54]]) {
      outline.push([s*x,y,z*d]);
    }
  }
  outline.push([s*1.02,.97,.52],[s*.68,1.03,-1.45]);
}
outline.push([0,1.38,-.17],[0,1.46,-.76],[0,.45,2.17],[0,.6,-2.17]);

export class VehicleCamera {
  constructor(embedded=false) {
    this.embedded=embedded;
    this.center=[0,.64,0];
    this.active=true;
    this.reset();
  }
  setCenter(center) { this.center=[...center]; this.reset(); }
  pose(name,heading=this.yaw) {
    if(name==='top'){
      return {yaw:angles[roofAxis(heading)][0],pitch:halfPi,distance:overview,target:[...this.center],detail:0};
    }
    const [yaw,pitch]=angles[name];
    if(detailView(name)){
      const rear=name==='rearPlate'||name==='rearPlateAngle';
      const y=rear ? this.rearPlateY??.61 : this.frontPlateY??.45;
      const z=rear ? this.rearPlateZ??-2.12 : this.frontPlateZ??2.12;
      // Pivot around the installed surface. Bias the aim toward the nearer edge
      // to compensate for perspective while keeping both ends of the plate in view.
      const target=oblique(name)?[rear ? .031 : -.031,y+.007,z]:[0,y,z];
      return {yaw,pitch,distance:oblique(name) ? 1.12 : 2,target,detail:1};
    }
    return {yaw,pitch,distance:overview,target:[...this.center],detail:0};
  }
  preset(name) {
    if(!knownView(name)) return;
    this.settle(name,this.pose(name));
  }
  settle(name,pose) {
    this.flight=null;
    this.mode=name;
    Object.assign(this,pose);
  }
  reset() { this.beforeRoof=null;this.beforePlate=null;this.preset('front'); }
  get goalYaw() { return this.flight?.to?.yaw??this.yaw; }
  get plateActive() { return detailView(this.mode); }
  get plateAngled() { return oblique(this.mode); }
  get roofAxis() { return roofAxis(this.goalYaw); }
  // Start at the last rendered pose, including when a second tap retargets a flight.
  transitionTo(name,now,reduced=false,heading=this.yaw,zoom) {
    if(!this.active || !knownView(name)) return;
    if(name==='top' && this.mode!=='top' && this.mode!=='orbit'){
      this.beforeRoof=detailView(this.mode)?null:this.mode;
    }
    const to=this.pose(name,heading);
    if(zoom!==undefined && !to.detail)to.distance=zoom;
    const turn=delta(this.yaw,to.yaw);
    const arc=Math.hypot(turn,to.pitch-this.pitch);
    const travel=Math.abs(to.distance-this.distance)/overview;
    if(reduced || (arc+travel<.001 && this.detail===to.detail)) return this.settle(name,to);
    this.mode=name;
    this.flight={
      start:now, duration:clamp(330+210*arc+360*travel,330,1100),
      from:{yaw:this.yaw,pitch:this.pitch,distance:this.distance,target:this.target,detail:this.detail},
      to, turn, arc
    };
  }
  advance(now) {
    if(!this.flight) return;
    const {start,duration,from,to,turn,arc}=this.flight;
    const progress=clamp((now-start)/duration,0,1);
    // When a drag takes over a close-up, yaw and pitch belong to the finger.
    if(this.mode==='orbit'){
      const t=smooth(progress);
      this.distance=mix(from.distance,overview,t);
      this.target=from.target.map((v,i)=>mix(v,this.center[i],t));
      this.detail=from.detail*(1-t);
      if(progress===1)this.flight=null;
      return;
    }
    if(progress===1) return this.settle(this.mode,to);
    const t=smooth(progress);
    // Hold the wide shot while turning, then ease towards the plate. Reverse
    // that order on exit so the camera never cuts through the bumper.
    const dolly=to.detail>from.detail ? t*t : to.detail<from.detail ? 1-(1-t)**2 : t;
    const lift=Math.min(1,arc/1.5)*4*t*(1-t)*(1-Math.min(from.detail,to.detail));
    this.yaw=from.yaw+turn*t;
    this.pitch=Math.min(halfPi,mix(from.pitch,to.pitch,t)+.045*lift);
    this.distance=mix(from.distance,to.distance,dolly)+.23*lift;
    this.target=from.target.map((v,i)=>mix(v,to.target[i],dolly));
    this.detail=mix(from.detail,to.detail,dolly);
  }
  orbit(dx,dy,now) {
    if(this.detail && now!==undefined){
      if(this.mode!=='orbit'||!this.flight){
        this.flight={start:now,duration:400,
          from:{distance:this.distance,target:this.target,detail:this.detail}};
      }
    }else{
      this.flight=null;
      if(this.detail) this.distance=overview;
      this.detail=0;
      this.target=[...this.center];
    }
    this.mode='orbit';
    this.yaw-=dx*.008;
    this.pitch=clamp(this.pitch+dy*.006,.02,halfPi);
  }
  startDrag() {
    const name=this.mode==='orbit'?nearestBody(this.yaw):this.mode;
    return {name,yaw:this.yaw,heading:this.goalYaw,zoom:this.flight?.to?.distance??this.distance};
  }
  // A short flick advances by one stop. A longer drag uses its actual endpoint.
  // Only explicit vertical gestures can enter a plate close-up.
  releaseDrag(start,dx,dy,ms,hasPlate=false) {
    const x=Math.abs(dx),y=Math.abs(dy);
    const flick=ms>=0 && ms<=350 && Math.max(x,y)>=Math.max(34,ms*.26);
    const vertical=y>1.7*x && (flick || y>=56);
    const horizontal=x>1.7*y && (flick || x>=48);
    const {name,heading}=start;
    if(detailView(name)){
      if(!hasPlate || (vertical && dy>0))return {name:this.beforePlate??nearestBody(heading)};
      if(horizontal){
        const face=name.startsWith('rear')?'rearPlate':'plate';
        return {name:name===face?face+'Angle':face};
      }
      return {name};
    }
    const zoom=start.zoom;
    if(name==='top'){
      if((vertical && dy<0) || (!horizontal && this.pitch<Math.PI/3)){
        const axis=roofAxis(heading),previous=this.beforeRoof;
        return {name:previous && roofAxis(angles[previous][0])===axis?previous:axis,zoom};
      }
      return {name:'top',heading:horizontal?heading-Math.sign(dx)*halfPi:this.yaw,zoom};
    }
    if(vertical && dy<0 && hasPlate){
      this.beforePlate=name;
      return {name:Math.cos(heading)<-.001?'rearPlate':'plate'};
    }
    if((vertical && dy>0) || this.pitch>=Math.PI/3){
      this.beforeRoof=name;
      return {name:'top',heading:vertical && (flick || x<16)?heading:this.yaw,zoom};
    }
    let stop=nearestBody(this.yaw);
    if(horizontal && (stop===name || x<90)){
      stop=ring[(ring.indexOf(name)+Math.sign(dx)+ring.length)%ring.length];
    }
    return {name:stop,zoom};
  }
  zoom(factor) {
    if(!Number.isFinite(factor)||factor<=0) return;
    if(this.flight?.to)this.settle(this.mode,this.flight.to);
    this.distance=clamp(this.distance*factor,mix(3.4,(this.plateAngled || this.distance<1.5) ? .65 : 1.5,this.detail),12);
  }
  setActive(value) { this.active=!!value; if(!this.active)this.reset(); }
  position(aspect) {
    const d=this.distance*mix(Math.max(1,1.28/aspect),1,this.detail);
    return [this.target[0]+Math.sin(this.yaw)*Math.cos(this.pitch)*d,
      this.target[1]+Math.sin(this.pitch)*d,this.target[2]+Math.cos(this.yaw)*Math.cos(this.pitch)*d];
  }
  framing(aspect) {
    const sy=Math.sin(this.yaw),cy=Math.cos(this.yaw),sp=Math.sin(this.pitch),cp=Math.cos(this.pitch);
    // Explicit up keeps roll continuous at the pole, including a true 90° roof view.
    const up=[-sy*sp,cp,-cy*sp];
    const radius=overview*Math.max(1,1.28/aspect);
    let left=Infinity,right=-Infinity,bottom=Infinity,top=-Infinity;
    for(const [x,y,z] of outline) {
      const h=y-this.center[1], along=x*sy+z*cy;
      const depth=radius-along*cp-h*sp;
      const u=(x*cy-z*sy)/depth,v=(h*cp-along*sp)/depth;
      left=Math.min(left,u); right=Math.max(right,u);
      top=Math.max(top,v); bottom=Math.min(bottom,v);
    }
    const horizontal=(right-left)/(2*(this.embedded ? .90 : .84)*aspect);
    const vertical=(top-bottom)/(2*(this.embedded ? .81 : .73));
    // Blend across the width/height constraint instead of changing zoom speed abruptly.
    const half=(horizontal+vertical+Math.hypot(horizontal-vertical,.008))/2;
    const scale=mix(half,Math.max(.111,.174/aspect),this.detail);
    return {
      up, fov:2*Math.atan(scale)*180/Math.PI,
      shiftX:(right+left)/(2*scale*aspect)*(1-this.detail),
      shiftY:(top+bottom)/(2*scale)*(1-this.detail)
    };
  }
}
