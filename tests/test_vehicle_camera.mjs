import test from 'node:test';
import assert from 'node:assert/strict';
import { VehicleCamera } from '../preview/vehicle-3d/vehicle-camera.mjs';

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
    camera.preset('rearPlate');camera.zoom(.5);camera.orbit(50,20);
    camera.setActive(false);assert.equal(camera.active,false);
    camera.setActive(true);assert.deepEqual(camera.position(1.8),initial);
    assert.equal(camera.mode,'front');assert.deepEqual(camera.center,[0,.7,0]);
  });
}
test('narrow views keep the full car in frame and zoom is bounded',()=>{
  const camera=new VehicleCamera(true);
  assert.ok(Math.hypot(...camera.position(.8).map((v,i)=>v-camera.target[i]))>camera.distance);
  camera.zoom(.0001);assert.equal(camera.distance,3.4);
  camera.zoom(10000);assert.equal(camera.distance,12);
  camera.preset('rearPlate');camera.zoom(.0001);assert.equal(camera.distance,1.5);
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
  camera.preset('top');
  const [tx,ty,tz]=camera.position(2);
  close(tx,0);close(tz,0);assert.ok(ty>camera.center[1]);
  close(camera.framing(2).up[0],1);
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

test('snap respects zoom, free rotation, reduced motion and page lifecycle',()=>{
  const camera=new VehicleCamera(true);
  for(const name of views){
    camera.preset(name);
    camera.orbit(7,2);
    assert.equal(camera.nearbyView(),name);
    camera.zoom(.9);
    assert.equal(camera.nearbyView(),undefined);
  }
  camera.reset();camera.orbit(40,20);
  assert.equal(camera.nearbyView(),undefined);
  camera.transitionTo('top',0,true);
  assert.equal(camera.flight,null);close(camera.pitch,Math.PI/2);
  camera.transitionTo('nose',100);
  camera.advance(300);
  camera.setActive(false);camera.setActive(true);camera.advance(2000);
  assert.equal(camera.flight,null);
  assert.deepEqual(pose(camera),pose(new VehicleCamera(true)));
});
