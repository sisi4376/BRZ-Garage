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
const roofBlend = pitch => smooth(clamp((pitch-.20)/1.03,0,1));
const wheels = {
  rightFront: [-1,1], rightRear: [-1,-1], leftFront: [1,1], leftRear: [1,-1]
};
const wheel = name => Object.prototype.hasOwnProperty.call(wheels,name);
const roof = name => name==='top'||name==='glass';
const knownView = name => roof(name)||wheel(name)||name==='grille'||name==='trunk'||Object.prototype.hasOwnProperty.call(angles,name);
const oblique = name => name==='plateAngle'||name==='rearPlateAngle';
const plate = name => name==='plate'||name==='rearPlate'||oblique(name);
const detailView = name => plate(name)||wheel(name)||name==='grille'||name==='trunk'||name==='glass';

// One stop per gesture. Require both a relative change and enough physical
// travel to reject jitter when the fingers start close together.
export function pinchDirection(start,span) {
  if(!(start>0 && span>0) || !Number.isFinite(start+span))return 0;
  return Math.abs(span-start)>=Math.max(10,start*.14) ? Math.sign(span-start) : 0;
}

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
    this.wheelCenters={height:.320,front:1.249,rear:-1.288};
    this.active=true;
    this.reset();
  }
  setCenter(center) { this.center=[...center]; this.reset(); }
  pose(name,heading=this.yaw) {
    if(roof(name)){
      const yaw=angles[roofAxis(heading)][0];
      if(name==='glass')return {yaw,pitch:halfPi,distance:5.55,target:[0,1.26,-.17],detail:1};
      return {yaw,pitch:halfPi,distance:overview,target:[...this.center],detail:0};
    }
    if(wheel(name)){
      const [side,end]=wheels[name], hubs=this.wheelCenters;
      return {yaw:side*(halfPi-end*.24),pitch:.115,distance:3.42,
        target:[side*.855,hubs.height+.018,end>0?hubs.front:hubs.rear],detail:1};
    }
    if(name==='grille'||name==='trunk'){
      const front=name==='grille';
      return {yaw:front?0:-Math.PI,pitch:.09,distance:4.65,
        target:[0,front ? .52 : .64,front?2.06:-2.06],detail:1};
    }
    const [yaw,pitch]=angles[name];
    if(plate(name)){
      const rear=name==='rearPlate'||name==='rearPlateAngle';
      const y=rear ? this.rearPlateY??.61 : this.frontPlateY??.45;
      const z=rear ? this.rearPlateZ??-2.12 : this.frontPlateZ??2.12;
      // Pivot around the installed surface. Bias the aim toward the nearer edge
      // to compensate for perspective while keeping both ends of the plate in view.
      const target=oblique(name)?[rear ? .031 : -.031,y+.007,z]:[0,y,z];
      return {yaw,pitch,distance:oblique(name) ? 1.12 : 1.58,target,detail:1};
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
  reset() { this.beforeRoof=null;this.beforeDetail=null;this.preset('front'); }
  get goalYaw() { return this.flight?.to?.yaw??this.yaw; }
  get plateActive() { return plate(this.mode); }
  get detailActive() { return detailView(this.mode); }
  get wheelActive() { return wheel(this.mode); }
  get plateAngled() { return oblique(this.mode); }
  get roofAxis() { return roofAxis(this.goalYaw); }
  // Start at the last rendered pose, including when a second tap retargets a flight.
  transitionTo(name,now,reduced=false,heading=this.yaw) {
    if(!this.active || !knownView(name)) return;
    if(name==='top' && ring.includes(this.mode))this.beforeRoof=this.mode;
    if(detailView(name) && !this.detailActive && this.mode!=='orbit'){
      this.beforeDetail=this.mode;
    }
    const to=this.pose(name,heading);
    const turn=delta(this.yaw,to.yaw);
    const arc=Math.hypot(turn,to.pitch-this.pitch);
    const travel=Math.abs(to.distance-this.distance)/overview;
    const pan=Math.hypot(...to.target.map((v,i)=>v-this.target[i]));
    if(reduced || (arc+travel+pan<.001 && this.detail===to.detail)) return this.settle(name,to);
    this.mode=name;
    this.flight={
      start:now, duration:clamp(330+210*arc+285*travel+55*pan,330,1050),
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
    // Logarithmic travel keeps the last metre of a push-in from rushing by.
    // The pivot follows the same curve as the lens, even on a mid-flight reversal.
    const ratio=to.distance/from.distance;
    const dolly=Math.abs(ratio-1)<.001?t:(ratio**t-1)/(ratio-1);
    const lift=roof(this.mode) && from.pitch===halfPi ? 0 :
      Math.min(1,arc/1.5)*4*t*(1-t)*(1-Math.min(from.detail,to.detail));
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
    return {name,heading:this.goalYaw};
  }
  // The screen-right half of the right flank contains the front wheel.
  // Mirror the hit test on the opposite flank.
  focusFor(name,hasPlate,x=.5) {
    switch(name){
      case 'nose':return hasPlate?'plate':'grille';
      case 'tail':return hasPlate?'rearPlate':'trunk';
      case 'side':return x<.5?'rightRear':'rightFront';
      case 'left':return x>.5?'leftRear':'leftFront';
      case 'rear':return 'rightRear';
      case 'top':return 'glass';
      default:return 'rightFront';
    }
  }
  zoomStop(start,direction,hasPlate,x=.5) {
    const {name,heading}=start;
    if(direction>0 && !detailView(name)){
      this.beforeDetail=name;
      return {name:this.focusFor(name,hasPlate,x),heading};
    }
    if(direction<0 && detailView(name)){
      return {name:name==='glass'?'top':this.beforeDetail??nearestBody(heading),heading};
    }
    return {name,heading};
  }
  // A short flick advances by one stop. A longer drag uses its actual endpoint.
  releaseDrag(start,dx,dy,ms,hasPlate=false) {
    const x=Math.abs(dx),y=Math.abs(dy);
    const flick=ms>=0 && ms<=350 && Math.max(x,y)>=Math.max(34,ms*.26);
    const vertical=y>1.7*x && (flick || y>=56);
    const horizontal=x>1.7*y && (flick || x>=48);
    const {name,heading}=start;
    if(detailView(name)){
      if((plate(name) && !hasPlate) || (vertical && dy>0))return this.zoomStop(start,-1,hasPlate);
      if(horizontal && plate(name)){
        const face=name.startsWith('rear')?'rearPlate':'plate';
        return {name:name===face?face+'Angle':face};
      }
      if(horizontal && wheel(name)){
        const [side,end]=wheels[name];
        return {name:(side<0?'right':'left')+(end>0?'Rear':'Front')};
      }
      if(horizontal && name==='glass')return {name,heading:heading-Math.sign(dx)*halfPi};
      return {name,heading};
    }
    if(name==='top'){
      if((vertical && dy<0) || (!horizontal && this.pitch<Math.PI/3)){
        const axis=roofAxis(heading),previous=this.beforeRoof;
        return {name:previous && roofAxis(angles[previous][0])===axis?previous:axis};
      }
      return {name:'top',heading:horizontal?heading-Math.sign(dx)*halfPi:this.yaw};
    }
    if(vertical && dy<0 && hasPlate){
      this.beforeDetail=name;
      return {name:Math.cos(heading)<-.001?'rearPlate':'plate'};
    }
    if((vertical && dy>0) || this.pitch>=Math.PI/3){
      this.beforeRoof=name;
      return {name:'top',heading:vertical && (flick || x<16)?heading:this.yaw};
    }
    let stop=nearestBody(this.yaw);
    if(horizontal && (stop===name || x<90)){
      stop=ring[(ring.indexOf(name)+Math.sign(dx)+ring.length)%ring.length];
    }
    return {name:stop};
  }
  setActive(value) { this.active=!!value; if(!this.active)this.reset(); }
  position(aspect) {
    const d=this.distance*mix(Math.max(1,1.28/aspect),1,this.detail);
    return [this.target[0]+Math.sin(this.yaw)*Math.cos(this.pitch)*d,
      this.target[1]+Math.sin(this.pitch)*d,this.target[2]+Math.cos(this.yaw)*Math.cos(this.pitch)*d];
  }
  // Reserve enough space to rotate the car in screen pixels. The compact
  // aspect stays fixed while the host moves its rows below the render surface.
  roofLength(width,height) {
    return Math.min(width*(this.embedded ? .895 : .835),height*(this.embedded?1.94:1.74));
  }
  stageHeight(width,height) {
    const tall=Math.max(height,this.roofLength(width,height)/.84);
    // Make room early for the diagonal. Wide cards have less spare height.
    const power=mix(4,6,clamp((width/height-1.65)/.45,0,1));
    const vertical=1-Math.abs(Math.sin(this.yaw))**power;
    return Math.round(mix(height,tall,roofBlend(this.pitch)*vertical));
  }
  framing(aspect,compactAspect=aspect) {
    const sy=Math.sin(this.yaw),cy=Math.cos(this.yaw),sp=Math.sin(this.pitch),cp=Math.cos(this.pitch);
    // Explicit up keeps roll continuous at the pole, including a true 90° roof view.
    const up=[-sy*sp,cp,-cy*sp];
    const radius=overview*Math.max(1,1.28/compactAspect);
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
    const fit=(horizontal+vertical+Math.hypot(horizontal-vertical,.008))/2;
    const fixed=4.34/(2*radius*aspect*this.roofLength(1,1/compactAspect));
    const half=mix(fit,fixed,roofBlend(this.pitch));
    const scale=mix(half,Math.max(.111,.174/aspect),this.detail);
    return {
      up, fov:2*Math.atan(scale)*180/Math.PI,
      shiftX:(right+left)/(2*scale*aspect)*(1-this.detail),
      shiftY:(top+bottom)/(2*scale)*(1-this.detail)
    };
  }
}
