// +Z is the nose. The imported cars show their right flank from -X.
const halfPi = Math.PI / 2;
const overview = 8;
const angles = {
  front: [-.83, .19], nose: [0, .075], side: [-halfPi, .095],
  left: [halfPi, .095], rear: [-Math.PI + .83, .18], tail: [-Math.PI, .075],
  frontLeft: [.83, .19], rearLeft: [Math.PI-.83, .18],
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
// Each rightward swipe advances one place. Yaw wraps at the rear bumper.
const ring=['front','side','rear','tail','rearLeft','left','frontLeft','nose'];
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

// Keep a single drawing buffer through the entire zoom, including the tallest
// roof orientation. Header space overlaps native labels and costs no page height.
const detailMargin = width => Math.min(60,Math.round(width*.14));
export function stageBuffer(width,compact,roofLength,light,header) {
  const tall=Math.max(compact,Math.ceil(roofLength/.84));
  return light ? header+Math.min(520,tall+2*detailMargin(width)) : tall;
}
export function detailFrame(width,original,buffer,header,amount) {
  const room=Math.min(detailMargin(width),Math.floor((buffer-header-original)/2));
  const pad=Math.round(Math.max(0,room)*amount*(2-amount));
  const rise=amount>0?header:0;
  const pageHeight=original+2*pad;
  return {pad,rise,pageHeight,height:pageHeight+rise};
}

// Extend the frustum without changing the projected size or screen position
// of the original crop. Only the top edge has extra space behind the header.
export function detailProjection(fov,shiftY,original,height,rise) {
  if(height===original)return {fov,shiftY};
  return {
    fov:Math.atan(Math.tan(fov*Math.PI/360)*height/original)*360/Math.PI,
    shiftY:(shiftY*original+rise)/height
  };
}

// One stop per gesture. Require both a relative change and enough physical
// travel to reject jitter when the fingers start close together.
export function pinchDirection(start,span) {
  if(!(start>0 && span>0) || !Number.isFinite(start+span))return 0;
  return Math.abs(span-start)>=Math.max(10,start*.14) ? Math.sign(span-start) : 0;
}

// Only two stationary single-pointer taps count. Callers cancel the pair on
// a pinch, drag, pointer cancellation, page change or mouse-wheel event.
export class DoubleTap {
  cancel() { this.last=null; }
  release(x,y,time,duration,travel) {
    const previous=this.last;
    this.cancel();
    if(duration<0 || duration>250 || travel>12)return false;
    if(previous && time-previous.time<=330 && time>=previous.time &&
       Math.hypot(x-previous.x,y-previous.y)<=32)return true;
    this.last={x,y,time};
    return false;
  }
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
      return {yaw:side*(halfPi-end*.5),pitch:.115,distance:3.42,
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
  get angle() { return roof(this.mode)?this.mode+':'+this.roofAxis:this.mode; }
  // A direct selection or double tap cancels any queued swipe momentum.
  // A saved roof view also needs its compass heading, even at the pole.
  goToAngle(value,now,reduced=false,hasPlate=true) {
    let [name,axis]=String(value).split(':');
    if(!knownView(name))name='front';
    if(plate(name) && !hasPlate)name=name.startsWith('rear')?'tail':'nose';
    const heading=roofAxes.includes(axis)?angles[axis][0]:this.goalYaw;
    this.beforeRoof=this.beforeDetail=null;
    this.transitionTo(name,now,reduced,heading,true);
  }
  // Start at the last rendered pose, even when the next swipe arrives mid-turn.
  transitionTo(name,now,reduced=false,heading=this.yaw,direct=false) {
    if((!this.active && !direct) || !knownView(name)) return;
    if(!direct && name==='top' && ring.includes(this.mode))this.beforeRoof=this.mode;
    if(!direct && detailView(name) && !this.detailActive){
      this.beforeDetail=this.mode;
    }
    const to=this.pose(name,heading);
    const turning=(ring.includes(this.mode) && ring.includes(name)) || (roof(name) && name===this.mode);
    const previous=direct?null:this.flight;
    let turn=delta(this.yaw,to.yaw);
    if(turning && previous?.turning){
      // Accumulate adjacent stops in unwrapped angles. Repeated swipes near
      // the back of the car must not flip direction across the ±π seam.
      turn=previous.from.yaw+previous.turn-this.yaw+delta(previous.to.yaw,to.yaw);
    }
    const arc=Math.hypot(turn,to.pitch-this.pitch);
    const travel=Math.abs(to.distance-this.distance)/overview;
    const pan=Math.hypot(...to.target.map((v,i)=>v-this.target[i]));
    if(reduced || (arc+travel+pan<.001 && this.detail===to.detail)) return this.settle(name,to);
    const duration=direct ? clamp(185+75*arc+100*travel,185,430)
      : turning ? clamp(265+190*arc,265,740) : clamp(330+210*arc+285*travel+55*pan,330,1050);
    const tangent=turning && turn ? clamp((previous?.yawSpeed??0)*duration/turn,0,3) : 0;
    this.mode=name;
    this.flight={
      start:now, duration, turning, tangent, direct,
      from:{yaw:this.yaw,pitch:this.pitch,distance:this.distance,target:this.target,detail:this.detail},
      to, turn, arc
    };
  }
  advance(now) {
    if(!this.flight) return;
    const {start,duration,from,to,turn,arc,turning,tangent}=this.flight;
    const progress=clamp((now-start)/duration,0,1);
    if(progress===1) return this.settle(this.mode,to);
    let t=smooth(progress);
    if(turning){
      // Peak speed early and ease to zero speed and acceleration at the stop.
      // Carry forward angular speed on repeats, with a monotone curve (0..3).
      const p=progress,q=1-p;
      t=p*p*(6-8*p+3*p*p)+tangent*p*q*q*q;
      this.flight.yawSpeed=turn/duration*q*q*(12*p+tangent*(1-4*p));
    }
    // Logarithmic travel keeps the last metre of a push-in from rushing by.
    // The pivot follows the same curve as the lens, even on a mid-flight reversal.
    const ratio=to.distance/from.distance;
    // Clear the bumper early on the way out and approach it late on the way in.
    const dolly=this.flight.direct && ratio>1 ? 1-(1-t)**2 :
      this.flight.direct && ratio<1 ? t*t :
      Math.abs(ratio-1)<.001?t:(ratio**t-1)/(ratio-1);
    const lift=roof(this.mode) && from.pitch===halfPi ? 0 :
      Math.min(1,arc/1.5)*4*t*(1-t)*(1-Math.min(from.detail,to.detail));
    this.yaw=from.yaw+turn*t;
    this.pitch=Math.min(halfPi,mix(from.pitch,to.pitch,t)+.045*lift);
    this.distance=mix(from.distance,to.distance,dolly)+.23*lift;
    this.target=from.target.map((v,i)=>mix(v,to.target[i],dolly));
    this.detail=mix(from.detail,to.detail,dolly);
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
      case 'frontLeft':return 'leftFront';
      case 'rearLeft':return 'leftRear';
      case 'top':return 'glass';
      default:return 'rightFront';
    }
  }
  zoomStop(direction,hasPlate,x=.5) {
    const name=this.mode,heading=this.goalYaw;
    if(direction>0 && !detailView(name)){
      return {name:this.focusFor(name,hasPlate,x),heading};
    }
    if(direction<0 && detailView(name)){
      return {name:name==='glass'?'top':this.beforeDetail??nearestBody(heading),heading};
    }
    return null;
  }
  // Called only on lift. Displacement identifies intent, never an angle.
  // A quick flick can be shorter than a deliberate swipe (CSS pixels).
  swipeStop(dx,dy,ms,hasPlate=false) {
    const x=Math.abs(dx),y=Math.abs(dy);
    if(!this.active || !Number.isFinite(x+y+ms) || ms<0 ||
       Math.max(x,y)<clamp(ms*.20,22,42) || Math.max(x,y)<1.4*Math.min(x,y))return null;
    const horizontal=x>y,down=!horizontal && dy>0;
    const name=this.mode,heading=this.goalYaw;
    if(detailView(name)){
      if((plate(name) && !hasPlate) || down)return this.zoomStop(-1,hasPlate);
      if(horizontal && plate(name)){
        const face=name.startsWith('rear')?'rearPlate':'plate';
        return {name:name===face?face+'Angle':face};
      }
      if(horizontal && wheel(name)){
        const [side,end]=wheels[name];
        return {name:(side<0?'right':'left')+(end>0?'Rear':'Front')};
      }
      if(horizontal && name==='glass')return {name,heading:heading-Math.sign(dx)*halfPi};
      return null;
    }
    if(name==='top'){
      if(horizontal)return {name,heading:heading-Math.sign(dx)*halfPi};
      if(down)return null;
      const axis=roofAxis(heading),previous=this.beforeRoof;
      return {name:previous && roofAxis(angles[previous][0])===axis?previous:axis};
    }
    if(down)return {name:'top',heading};
    if(!horizontal)return hasPlate?{name:Math.cos(heading)<-.001?'rearPlate':'plate'}:null;
    return {name:ring[(ring.indexOf(name)+Math.sign(dx)+ring.length)%ring.length]};
  }
  setActive(value) { this.active=!!value; }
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
