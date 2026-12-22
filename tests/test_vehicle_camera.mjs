import test from 'node:test';
import assert from 'node:assert/strict';
import { VehicleCamera, pinchDirection } from '../preview/vehicle-3d/vehicle-camera.mjs';

for (const embedded of [true,false]) {
  test(`orbit stays centered, including after a plate closeup (embedded=${embedded})`,()=>{
    const camera=new VehicleCamera(embedded);
    camera.setCenter([.03,.67,-.02]);
    for(const preset of ['front','rear','plate','rearPlate']){
      camera.preset(preset); camera.orbit(75,10);
      assert.deepEqual(camera.target,camera.center);
      const position=camera.position(2);
      assert.ok(Math.abs(Math.hypot(...position.map((v,i)=>v-camera.center[i]))-camera.distance)<1e-9);
    }
  });
  test(`page hide resets view and resuming preserves the default (embedded=${embedded})`,()=>{
    const camera=new VehicleCamera(embedded);camera.setCenter([0,.7,0]);
    const initial=camera.position(1.8);
    camera.preset('rearPlate');camera.orbit(50,20);
    camera.setActive(false);assert.equal(camera.active,false);
    camera.setActive(true);assert.deepEqual(camera.position(1.8),initial);
    assert.equal(camera.mode,'front');assert.deepEqual(camera.center,[0,.7,0]);
  });
}
test('narrow views keep the full car in frame and pinches ignore jitter',()=>{
  const camera=new VehicleCamera(true);
  assert.ok(Math.hypot(...camera.position(.8).map((v,i)=>v-camera.target[i]))>camera.distance);
  for(const [start,end] of [[0,20],[80,0],[15,21],[100,113],[100,87],[NaN,80],[100,Infinity]]){
    assert.equal(pinchDirection(start,end),0);
  }
  assert.equal(pinchDirection(80,95),1);
  assert.equal(pinchDirection(80,65),-1);
});

const views=['front','nose','side','left','tail','rear','top'];
const pose=camera=>[...camera.position(1.65),...camera.target,...camera.framing(1.65).up];
const close=(a,b)=>assert.ok(Math.abs(a-b)<1e-8,`${a} ≠ ${b}`);

test('right front remains the default, with true front, rear, flanks and a horizontal roof shot',()=>{
  const camera=new VehicleCamera(true);
  assert.equal(camera.mode,'front');
  const [x,y,z]=camera.position(2);
  assert.ok(x<0&&y>camera.center[1]&&z>0);
  for(const [mode,heading] of [['nose',0],['tail',-2],['side',-1],['left',1]]){
    camera.preset(mode);
    close(camera.yaw,heading*Math.PI/2);
  }
  camera.reset();
  camera.preset('top');
  const [tx,ty,tz]=camera.position(2);
  close(tx,0);close(tz,0);assert.ok(ty>camera.center[1]);
  close(camera.framing(2).up[0],1);
});

test('roof entry keeps the closest of four headings across the whole orbit',()=>{
  for(const reduced of [false,true]){
    const c=new VehicleCamera(true);
    for(let deg=-720;deg<=720;deg+=3){
      const yaw=deg*Math.PI/180;
      c.reset();c.orbit((c.yaw-yaw)/.008,0);
      c.transitionTo('top',0,reduced);
      assert.ok(Math.abs(c.flight?.turn??0)<=Math.PI/4+1e-8);
      c.advance(1200);
      close(c.pitch,Math.PI/2);
      close(c.yaw/(Math.PI/2),Math.round(c.yaw/(Math.PI/2)));
      assert.ok(Math.cos(c.yaw-yaw)>=Math.SQRT1_2-1e-8);
      assert.equal(c.mode,'top');
    }
  }
});

function drag(c,dx,dy,ms,hasPlate=false){
  const start=c.startDrag();
  if(!c.detailActive)c.orbit(dx,dy);
  const next=c.releaseDrag(start,dx,dy,ms,hasPlate);
  if(next)c.transitionTo(next.name,ms,false,next.heading);
  c.advance(ms+1200);
  return c.mode;
}

test('downward flick from each standard angle locks a stable heading and upward flick returns',()=>{
  const c=new VehicleCamera(true);
  for(const [from,axis] of [['front','side'],['rear','side'],['side','side'],['left','left'],['tail','tail'],['nose','nose']]){
    c.preset(from);
    // Nine pixels sideways would otherwise cross the diagonal for the front or rear.
    assert.equal(drag(c,from==='rear'?9:-9,68,140),'top');
    assert.equal(c.roofAxis,axis);
    const {up}=c.framing(1.65);
    close(up[0],axis==='side'?1:axis==='left'?-1:0);
    close(up[2],axis==='tail'?1:axis==='nose'?-1:0);
    assert.equal(drag(c,0,-68,140),from);
  }
});

test('four consecutive roof swipes turn in quarters without tipping at the pole',()=>{
  const c=new VehicleCamera(true);
  c.preset('top');
  for(const axis of ['nose','left','tail','side']){
    const start=c.startDrag();
    const next=c.releaseDrag(start,-64,0,120);
    c.transitionTo(next.name,0,false,next.heading);
    close(c.flight.turn,Math.PI/2);
    for(const t of [0,170,410,1200]){
      c.advance(t);close(c.pitch,Math.PI/2);
    }
    assert.equal(c.roofAxis,axis);
  }
  for(const axis of ['tail','left','nose','side']){
    assert.equal(drag(c,60,3,120),'top');
    assert.equal(c.roofAxis,axis);
  }
  assert.equal(drag(c,-62,0,150),'top');
  assert.equal(c.roofAxis,'nose');
  assert.equal(drag(c,0,-60,150),'nose');
});

test('gentle diagonal roof drag snaps to the nearest quadrant at overview distance',()=>{
  const c=new VehicleCamera(true);
  for(const yaw of [-.6,1.05,-2.12,3.37]){
    c.reset();
    assert.equal(drag(c,(c.yaw-yaw)/.008,(1.49-c.pitch)/.006,1400),'top');
    assert.ok(Math.cos(c.yaw-yaw)>=Math.SQRT1_2);
  }
  c.reset();assert.equal(drag(c,0,64,650),'top');
  c.reset();assert.equal(drag(c,50,58,120),'side');
  c.reset();assert.equal(drag(c,0,80,120),'top');
  close(c.distance,8);
  c.preset('plate');assert.equal(drag(c,0,80,120,true),'nose');
});

test('short swipes go one stop, tiny adjustments settle back, long drags use wraparound',()=>{
  const c=new VehicleCamera(true);
  for(const name of ['side','rear','tail','left','nose','front']){
    assert.equal(drag(c,58,1,490),name);
    assert.equal(drag(c,-12,3,570),name);
  }
  for(const name of ['nose','left','tail','rear','side','front'])assert.equal(drag(c,-40,2,96),name);
  for(let x=-700;x<=700;x+=7){
    c.reset();
    const angle=c.yaw-.008*x;
    const name=drag(c,x,4,920);
    assert.ok(views.includes(name));
    if(Math.abs(x)>=90)for(const n of views.slice(0,6)){
      assert.ok(Math.cos(c.yaw-angle)+1e-9>=Math.cos(c.pose(n).yaw-angle));
    }
  }
});

test('the bumper facing the user opens on swipe up and returns with a downward swipe',()=>{
  const c=new VehicleCamera(true);
  for(const [from,to] of [['front','plate'],['nose','plate'],['rear','rearPlate'],['tail','rearPlate']]){
    c.preset(from);
    assert.equal(drag(c,1,-85,240),from);
    assert.equal(drag(c,1,-85,240,true),to);
    assert.equal(drag(c,-60,2,280,true),to+'Angle');
    assert.equal(drag(c,74,2,220,true),to);
    assert.equal(drag(c,3,69,420,true),from);
  }
});

test('every pair of views has a finite, upright basis and reaches the exact destination',()=>{
  const camera=new VehicleCamera(true);
  const all=[...views,'plate','rearPlate'];
  for(const start of all)for(const end of all){
    camera.preset(start);
    const initial=pose(camera);
    camera.transitionTo(end,100);
    camera.advance(100);
    assert.deepEqual(pose(camera),initial);
    for(let t=116;t<1250;t+=32){
      camera.advance(t);
      for(const aspect of [.76,1.3,1.65,2.2]){
        const {up,fov,shiftX,shiftY}=camera.framing(aspect);
        const eye=camera.position(aspect);
        close(Math.hypot(...up),1);
        close(up.reduce((sum,v,i)=>sum+v*(eye[i]-camera.target[i]),0),0);
        assert.ok(up[1]>=0 && fov>0 && fov<90);
        assert.ok(Math.abs(shiftX)<1&&Math.abs(shiftY)<1);
      }
    }
    assert.equal(camera.flight,null);
    const arrival=pose(camera);
    camera.preset(end);
    assert.deepEqual(arrival,pose(camera));
  }
});

test('turns take the short path across the seam and can be retargeted without a position jump',()=>{
  const camera=new VehicleCamera(true);
  camera.preset('left');
  camera.transitionTo('tail',0);
  camera.advance(300);
  assert.ok(camera.yaw>Math.PI/2 && camera.yaw<Math.PI);
  const interrupted=pose(camera);
  camera.transitionTo('top',300);
  camera.advance(300);
  assert.deepEqual(pose(camera),interrupted);
  camera.advance(490);
  const yaw=camera.yaw;
  camera.orbit(10,-2,490);
  camera.advance(5000);
  close(camera.yaw,yaw-.08);
  assert.equal(camera.mode,'orbit');
});

test('plate drag keeps tracking the finger while pulling back to the car',()=>{
  const camera=new VehicleCamera(true);
  camera.frontPlateY=.44;camera.rearPlateY=.75;
  for(const name of ['plate','rearPlate']){
    camera.preset(name);
    assert.equal(camera.target[1],name==='plate' ? .44 : .75);
    const yaw=camera.yaw;
    camera.orbit(5,0,0);
    camera.advance(150);
    assert.ok(camera.distance>2&&camera.distance<8);
    camera.orbit(10,0,150);
    camera.advance(450);
    close(camera.yaw,yaw-.12);
    assert.deepEqual(camera.target,camera.center);
    assert.equal(camera.flight,null);
  }
});

test('overview stays snapped on release, respecting reduced motion and page lifecycle',()=>{
  const camera=new VehicleCamera(true);
  for(const name of views){
    camera.preset(name);
    assert.equal(drag(camera,7,2,150),name);
    close(camera.distance,8);
  }
  camera.reset();assert.equal(drag(camera,40,20,450),'front');
  camera.transitionTo('top',0,true);
  assert.equal(camera.flight,null);close(camera.pitch,Math.PI/2);
  camera.transitionTo('nose',100);
  camera.advance(300);
  camera.setActive(false);camera.setActive(true);camera.advance(2000);
  assert.equal(camera.flight,null);
  assert.deepEqual(pose(camera),pose(new VehicleCamera(true)));
});

function pinch(c,direction,hasPlate=true,x=.5,now=0,reduced=true){
  const stop=c.zoomStop(c.startDrag(),direction,hasPlate,x);
  c.transitionTo(stop.name,now,reduced,stop.heading);
  return c.mode;
}

test('pinches alternate only between an overview and its detail, including both ends of either flank',()=>{
  const c=new VehicleCamera(true);
  for(const [start,end,x,hasPlate] of [
    ['front','rightFront'],['rear','rightRear'],['side','rightFront',.8],['side','rightRear',.2],
    ['left','leftFront',.2],['left','leftRear',.8],['nose','plate'],['tail','rearPlate'],
    ['nose','grille',.5,false],['tail','trunk',.5,false],['top','glass']
  ]){
    c.preset(start);
    const overview=pose(c);
    assert.equal(pinch(c,-1),start);
    assert.equal(pinch(c,1,hasPlate,x),end);
    const detail=pose(c);
    assert.equal(c.detail,1);
    assert.equal(pinch(c,1),end);
    assert.deepEqual(pose(c),detail);
    if(c.wheelActive){
      const [side,,axle]=c.target;
      assert.ok(side*(end.startsWith('left')?1:-1)>0);
      drag(c,60,0,180);
      assert.equal(c.target[0],side);
      assert.ok(c.target[2]*axle<0);
    }
    assert.equal(pinch(c,-1),start);
    assert.deepEqual(pose(c),overview);
    assert.equal(c.flight,null);
  }
});

test('a pinch can reverse an unfinished dolly without jumping to its endpoint',()=>{
  const c=new VehicleCamera(true);
  for(const name of views){
    c.preset(name);
    const before=pose(c);
    pinch(c,1,true,.5,0,false);
    c.advance(230);
    const interrupted=pose(c);
    assert.ok(c.detail>0 && c.detail<1);
    pinch(c,-1,true,.5,230,false);
    c.advance(230);assert.deepEqual(pose(c),interrupted);
    c.advance(1500);assert.deepEqual(pose(c),before);
  }
});

test('the roof rotates at constant projected length and leaves room for the rows below it',()=>{
  const c=new VehicleCamera(true);
  for(const [w,h] of [[244,188],[314,188],[336,180],[354,224],[620,188]]){
    c.reset();assert.equal(c.stageHeight(w,h),h);
    c.preset('top');
    const lengths=[];
    let previous=h;
    for(let degree=0;degree<=90;degree++){
      c.yaw=(degree-90)*Math.PI/180;
      const height=c.stageHeight(w,h);
      const {fov}=c.framing(w/height,w/h);
      const radius=c.position(w/h)[1]-c.center[1];
      lengths.push(4.34*height/(2*radius*Math.tan(fov*Math.PI/360)));
      assert.ok(height>=previous && height-previous<10);
      previous=height;
    }
    close(Math.min(...lengths),Math.max(...lengths));
    assert.ok(previous>h && lengths[0]<previous && lengths[0]>=Math.min(.89*w,1.93*h));
    pinch(c,1);assert.equal(c.stageHeight(w,h),previous);
    pinch(c,-1);assert.equal(c.roofAxis,'nose');
    c.setActive(false);c.setActive(true);assert.equal(c.stageHeight(w,h),h);
  }
});
