import test from 'node:test';
import assert from 'node:assert/strict';
import { VehicleCamera, DoubleTap, pinchDirection, stageBuffer, detailFrame, detailProjection } from '../preview/vehicle-3d/vehicle-camera.mjs';

for (const embedded of [true,false]) {
  test(`overview stays centered, including after a plate closeup (embedded=${embedded})`,()=>{
    const camera=new VehicleCamera(embedded);
    camera.setCenter([.03,.67,-.02]);
    for(const preset of ['front','rear','plate','rearPlate']){
      camera.preset(preset); camera.transitionTo('side',0);camera.advance(1200);
      assert.deepEqual(camera.target,camera.center);
      const position=camera.position(2);
      assert.ok(Math.abs(Math.hypot(...position.map((v,i)=>v-camera.center[i]))-camera.distance)<1e-9);
    }
  });
  test(`page hide preserves the current view, including an interrupted flight (embedded=${embedded})`,()=>{
    const camera=new VehicleCamera(embedded);camera.setCenter([0,.7,0]);
    camera.preset('rearPlate');camera.transitionTo('left',0);camera.advance(180);
    const initial=camera.position(1.8);
    camera.setActive(false);assert.equal(camera.active,false);
    camera.setActive(true);assert.deepEqual(camera.position(1.8),initial);
    camera.advance(1200);
    assert.equal(camera.mode,'left');assert.deepEqual(camera.center,[0,.7,0]);
  });
}

test('only two nearby, short, stationary taps trigger the shortcut',()=>{
  const taps=new DoubleTap();
  const up=(time,x=40,duration=80,travel=2)=>taps.release(x,60,time,duration,travel);
  assert.equal(up(100),false);assert.equal(up(320,54),true);
  assert.equal(up(430),false);taps.cancel();assert.equal(up(500),false);
  assert.equal(up(850),false);assert.equal(up(950,100),false);
  assert.equal(up(1060,100,60,30),false);assert.equal(up(1150,100),false);
  assert.equal(up(1450,100,290),false);
});

test('default angles restore exactly on load and take a single short arc on double tap',()=>{
  const names=[...views.slice(0,8),'top:side','top:tail','top:left','top:nose',
    'glass:tail','rightFront','rearPlateAngle','plate','leftRear','grille','trunk'];
  const c=new VehicleCamera(true);
  for(const from of names)for(const to of names){
    c.goToAngle(from,0,true);
    assert.equal(c.angle,from);
    const initial=pose(c);
    c.setActive(false);c.setActive(true);
    assert.deepEqual(pose(c),initial);
    c.goToAngle(to,100);
    assert.equal(c.angle,to);
    if(c.flight){
      assert.ok(c.flight.duration<=430);assert.ok(Math.abs(c.flight.turn)<=Math.PI);
      c.advance(100);assert.deepEqual(pose(c),initial);
      for(let t=115;t<530;t+=15){c.advance(t);assert.ok(pose(c).every(Number.isFinite));}
    }
    c.advance(530);
    assert.equal(c.flight,null);
    const fresh=new VehicleCamera(true);
    fresh.goToAngle(to,0,true);
    assert.deepEqual(pose(c),pose(fresh));
  }
  c.goToAngle('bogus',0,true);assert.equal(c.angle,'front');
  c.goToAngle('rearPlateAngle',0,true,false);assert.equal(c.angle,'tail');
  c.goToAngle('plate',0,true,false);assert.equal(c.angle,'nose');
});

test('a direct return interrupts queued swipes at the rendered pose',()=>{
  const c=new VehicleCamera(true);
  for(let i=0;i<6;i++){
    c.transitionTo(c.swipeStop(80,0,100).name,i*15);
    c.advance(i*15+14);
  }
  assert.ok(Math.abs(c.flight.turn)>Math.PI);
  const start=pose(c);
  c.goToAngle('rearLeft',90);
  c.advance(90);assert.deepEqual(pose(c),start);
  assert.ok(Math.abs(c.flight.turn)<=Math.PI);
  c.advance(520);assert.equal(c.flight,null);assert.equal(c.angle,'rearLeft');
});
test('narrow views keep the full car in frame and pinches ignore jitter',()=>{
  const camera=new VehicleCamera(true);
  assert.ok(Math.hypot(...camera.position(.8).map((v,i)=>v-camera.target[i]))>camera.distance);
  for(const [start,end] of [[0,20],[80,0],[15,21],[100,113],[100,87],[NaN,80],[100,Infinity]]){
    assert.equal(pinchDirection(start,end),0);
  }
  assert.equal(pinchDirection(80,95),1);
  assert.equal(pinchDirection(80,65),-1);
});

const views=['front','nose','side','left','tail','rear','frontLeft','rearLeft','top'];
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

test('the two left quarters mirror the original right views and focus their own wheels',()=>{
  const c=new VehicleCamera(true);
  for(const [right,left,focus] of [['front','frontLeft','leftFront'],['rear','rearLeft','leftRear']]){
    c.preset(right);
    const [x,y,z]=c.position(1.9);
    c.preset(left);
    const [lx,ly,lz]=c.position(1.9);
    close(lx,-x);close(ly,y);close(lz,z);
    assert.ok(lx>0);
    assert.equal(c.zoomStop(1,true).name,focus);
    assert.equal(c.swipeStop(0,-105,180,true).name,z>0?'plate':'rearPlate');
  }
});

test('roof entry keeps the closest of four headings across the whole orbit',()=>{
  for(const reduced of [false,true]){
    const c=new VehicleCamera(true);
    for(let deg=-720;deg<=720;deg+=3){
      const yaw=deg*Math.PI/180;
      c.reset();c.yaw=yaw;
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

function swipe(c,dx,dy,ms,hasPlate=false){
  const next=c.swipeStop(dx,dy,ms,hasPlate);
  if(next)c.transitionTo(next.name,ms,false,next.heading);
  c.advance(ms+1200);
  return c.mode;
}

test('downward flick from each standard angle locks a stable heading and upward flick returns',()=>{
  const c=new VehicleCamera(true);
  for(const [from,axis] of [['front','side'],['rear','side'],['frontLeft','left'],['rearLeft','left'],['side','side'],['left','left'],['tail','tail'],['nose','nose']]){
    c.preset(from);
    // Nine pixels sideways would otherwise cross the diagonal for the front or rear.
    assert.equal(swipe(c,from==='rear'?9:-9,68,140),'top');
    assert.equal(c.roofAxis,axis);
    const {up}=c.framing(1.65);
    close(up[0],axis==='side'?1:axis==='left'?-1:0);
    close(up[2],axis==='tail'?1:axis==='nose'?-1:0);
    assert.equal(swipe(c,0,-68,140),from);
  }
});

test('four consecutive roof swipes turn in quarters without tipping at the pole',()=>{
  const c=new VehicleCamera(true);
  c.preset('top');
  for(const axis of ['nose','left','tail','side']){
    const next=c.swipeStop(-64,0,120);
    c.transitionTo(next.name,0,false,next.heading);
    close(c.flight.turn,Math.PI/2);
    for(const t of [0,170,410,1200]){
      c.advance(t);close(c.pitch,Math.PI/2);
    }
    assert.equal(c.roofAxis,axis);
  }
  for(const axis of ['tail','left','nose','side']){
    assert.equal(swipe(c,60,3,120),'top');
    assert.equal(c.roofAxis,axis);
  }
  assert.equal(swipe(c,-62,0,150),'top');
  assert.equal(c.roofAxis,'nose');
  assert.equal(swipe(c,0,-60,150),'nose');
});

test('ambiguous diagonals, taps and accidental motion do not retarget an active turn',()=>{
  const c=new VehicleCamera(true);
  c.transitionTo('side',0);c.advance(110);
  const flight=c.flight,initial=pose(c);
  for(const [x,y,ms] of [[0,0,70],[10,1,30],[-32,-2,600],[50,58,120],[200,-198,860],
    [NaN,70,90],[50,0,-1],[65,1,Infinity],[0,-130,300]]){
    assert.equal(c.swipeStop(x,y,ms),null);
    assert.strictEqual(c.flight,flight);assert.deepEqual(pose(c),initial);
  }
  assert.equal(c.swipeStop(25,2,90).name,'rear');
  assert.equal(c.swipeStop(2,47,720).name,'top');
  assert.deepEqual(pose(c),initial);
  c.advance(1200);assert.equal(c.mode,'side');
  c.setActive(false);assert.equal(c.swipeStop(70,0,150),null);
});

test('a short flick and a full-width swipe advance exactly one adjacent view in either direction',()=>{
  const c=new VehicleCamera(true);
  for(const [length,ms] of [[26,96],[58,490],[145,150],[260,1100],[700,920]]){
    for(const name of ['side','rear','tail','rearLeft','left','frontLeft','nose','front']){
      assert.equal(swipe(c,length,1,ms),name);
      assert.equal(swipe(c,-12,3,570),name);
    }
    for(const name of ['nose','frontLeft','left','rearLeft','tail','rear','side','front'])assert.equal(swipe(c,-length,2,ms),name);
  }
  assert.equal(swipe(c,-45,180,920),'top');
  assert.equal(c.roofAxis,'side');
  assert.equal(swipe(c,-280,12,1400),'top');
  assert.equal(c.roofAxis,'nose');
  assert.equal(swipe(c,0,-80,140),'nose');
});

test('the bumper facing the user opens on swipe up and returns with a downward swipe',()=>{
  const c=new VehicleCamera(true);
  for(const [from,to] of [['front','plate'],['frontLeft','plate'],['rearLeft','rearPlate'],['nose','plate'],['rear','rearPlate'],['tail','rearPlate']]){
    c.preset(from);
    assert.equal(swipe(c,1,-85,240),from);
    assert.equal(swipe(c,1,-85,240,true),to);
    assert.equal(swipe(c,-60,2,280,true),to+'Angle');
    assert.equal(swipe(c,74,2,220,true),to);
    assert.equal(swipe(c,3,69,420,true),from);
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
  camera.advance(5000);
  assert.equal(camera.mode,'top');
  close(camera.pitch,Math.PI/2);
});

test('repeated swipes carry speed across the rear seam and a reversal starts at the last frame',()=>{
  const c=new VehicleCamera(true);
  c.preset('tail');
  function step(dx,now){
    const next=c.swipeStop(dx,0,90),before=pose(c);
    c.transitionTo(next.name,now,false,next.heading);
    c.advance(now);assert.deepEqual(pose(c),before);
  }
  step(80,0);
  c.advance(165);
  const v=c.flight.yawSpeed;
  assert.ok(v<0);
  step(80,165);assert.equal(c.mode,'left');
  close(c.flight.yawSpeed,v);
  c.advance(198);
  step(80,198);assert.equal(c.mode,'frontLeft');
  c.advance(210);step(80,210);assert.equal(c.mode,'nose');
  c.advance(221);step(80,221);assert.equal(c.mode,'front');
  assert.ok(c.flight.turn<-Math.PI);
  let yaw=c.yaw;
  for(let t=222;t<940;t+=15){
    c.advance(t);assert.ok(c.yaw<=yaw);yaw=c.yaw;
  }
  c.advance(1200);close(c.yaw,c.pose('front').yaw);
  step(80,1300);c.advance(1510);step(-80,1510);
  assert.ok(c.flight.turn>0);
  c.advance(2100);close(c.yaw,c.pose('front').yaw);
});

test('plate swipes keep the calibrated height and return to the previous overview',()=>{
  const camera=new VehicleCamera(true);
  camera.frontPlateY=.44;camera.rearPlateY=.75;
  for(const [from,name] of [['nose','plate'],['tail','rearPlate']]){
    camera.preset(from);
    assert.equal(swipe(camera,0,-72,130,true),name);
    assert.equal(camera.target[1],name==='plate' ? .44 : .75);
    assert.equal(swipe(camera,280,0,920,true),name+'Angle');
    assert.equal(swipe(camera,0,90,150,true),from);
    assert.deepEqual(camera.target,camera.center);
  }
});

test('overview stays snapped on release, respecting reduced motion and page lifecycle',()=>{
  const camera=new VehicleCamera(true);
  for(const name of views){
    camera.preset(name);
    assert.equal(swipe(camera,7,2,150),name);
    close(camera.distance,8);
  }
  camera.reset();assert.equal(swipe(camera,40,20,450),'front');
  camera.transitionTo('top',0,true);
  assert.equal(camera.flight,null);close(camera.pitch,Math.PI/2);
  camera.transitionTo('nose',100);
  camera.advance(300);
  camera.setActive(false);camera.setActive(true);camera.advance(2000);
  assert.equal(camera.flight,null);
  assert.equal(camera.mode,'nose');
  close(camera.yaw,0);
});

function pinch(c,direction,hasPlate=true,x=.5,now=0,reduced=true){
  const stop=c.zoomStop(direction,hasPlate,x);
  if(stop)c.transitionTo(stop.name,now,reduced,stop.heading);
  return c.mode;
}

test('pinches alternate only between an overview and its detail, including both ends of either flank',()=>{
  const c=new VehicleCamera(true);
  for(const [start,end,x,hasPlate] of [
    ['front','rightFront'],['rear','rightRear'],['frontLeft','leftFront'],['rearLeft','leftRear'],['side','rightFront',.8],['side','rightRear',.2],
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
      swipe(c,60,0,180);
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
    c.setActive(false);c.setActive(true);assert.equal(c.stageHeight(w,h),previous);
  }
});

test('light detail fits one buffer from horizontal to upright roof, header excluded from page height',()=>{
  const camera=new VehicleCamera(true);
  for(const w of [320,390,430,768]){
    const h=Math.max(188,Math.min(224,Math.round(w*.54)));
    const roof=camera.roofLength(w,h);
    assert.equal(stageBuffer(w,h,roof,false,0),Math.max(h,Math.ceil(roof/.84)));
    for(const header of [0,94,120]){
      const buffer=stageBuffer(w,h,roof,true,header);
      assert.ok(buffer<=520+header);
      assert.deepEqual(detailFrame(w,h,buffer,header,0),{pad:0,rise:0,pageHeight:h,height:h});
      for(const original of [h,Math.round(roof/.84)]){
        let previous=original;
        for(const amount of [.001,.25,.5,.75,1]){
          const frame=detailFrame(w,original,buffer,header,amount);
          assert.ok(frame.pageHeight>=previous && frame.height<=buffer);
          assert.equal(frame.height-frame.pageHeight,header);
          assert.equal(frame.pageHeight-original,2*frame.pad);
          previous=frame.pageHeight;
        }
      }
    }
  }
  assert.deepEqual(detailFrame(390,211,640,120,1),{pad:55,rise:120,pageHeight:321,height:441});
});

test('extending the projection behind the header preserves focal length and the original centre',()=>{
  for(const shift of [-.12,0,.09]){
    const fov=30;
    assert.deepEqual(detailProjection(fov,shift,211,211,0),{fov,shiftY:shift});
    for(const rise of [0,94,120]){
      const height=321+rise;
      const next=detailProjection(fov,shift,211,height,rise);
      assert.ok(Math.abs(Math.tan(next.fov*Math.PI/360)*211-Math.tan(fov*Math.PI/360)*height)<1e-9);
      assert.ok(Math.abs(next.shiftY*height-shift*211-rise)<1e-9);
    }
  }
});
