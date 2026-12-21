/* Downloaded BRZ models: sources and CC-BY credits are in models/. +Z front, +Y up. */
import * as T from './vendor/three.module.js';
import { GLTFLoader } from './vendor/GLTFLoader.js';
import { VehicleCamera } from './vehicle-camera.mjs';
(() => {
  'use strict';
  const $ = id => document.getElementById(id);
  const viewport = $('viewport');
  const loading = $('loading');
  const embedded=document.documentElement.dataset.embedded==='true';
  const host=embedded?window.BrzHost:null;
  let nativePlateUrl='',plateImageSerial=0,active=true;
  const fail=()=>host?.failed();
  let frameDirty=true;
  document.addEventListener('input',()=>{frameDirty=true;});
  document.addEventListener('change',()=>{frameDirty=true;});
  document.addEventListener('click',()=>{frameDirty=true;});

  let renderer;
  try { renderer = new T.WebGLRenderer({ antialias: true, alpha: true }); }
  catch (_) { loading.textContent = '当前浏览器无法启用 WebGL，请使用支持硬件加速的浏览器。'; fail(); return; }
  renderer.setPixelRatio(Math.min(window.devicePixelRatio || 1, embedded ? 2.5 : 2));
  // The studio uses a soft contact shadow; low-resolution directional shadows made a hard slab.
  renderer.shadowMap.enabled = false;
  renderer.shadowMap.type = T.PCFSoftShadowMap;
  renderer.outputColorSpace = T.SRGBColorSpace;
  // Backport Three.js NeutralToneMapping (MIT; vendor/THREE-LICENSE.txt) to r160.
  // https://github.com/mrdoob/three.js/blob/dev/src/renderers/shaders/ShaderChunk/tonemapping_pars_fragment.glsl.js
  T.ShaderChunk.tonemapping_pars_fragment=T.ShaderChunk.tonemapping_pars_fragment.replace(
    'vec3 CustomToneMapping( vec3 color ) { return color; }',`vec3 CustomToneMapping(vec3 color) {
      color *= toneMappingExposure;
      float x = min(color.r, min(color.g, color.b));
      color -= x < 0.08 ? x - 6.25 * x * x : 0.04;
      float peak = max(color.r, max(color.g, color.b));
      if (peak < 0.76) return color;
      float newPeak = 1.0 - 0.24 * 0.24 / (peak + 0.24 - 0.76);
      color *= newPeak / peak;
      float g = 1.0 - 1.0 / (0.15 * (peak - newPeak) + 1.0);
      return mix(color, vec3(newPeak), g);
    }`);
  renderer.toneMapping = T.CustomToneMapping;
  renderer.toneMappingExposure = .94;
  renderer.shadowMap.autoUpdate = false;
  viewport.appendChild(renderer.domElement);
  const scene = new T.Scene();
  const camera = new T.PerspectiveCamera(30, 1, .05, 80);
  scene.add(new T.HemisphereLight(0xfffaf4,0x464d5b,.36));
  const key=new T.DirectionalLight(0xfff9f1,.54);
  key.position.set(-4,7,3);
  scene.add(key);

  // Bake a continuous studio once. The long side strips trace the shoulders,
  // and the dark horizon separates their reflections from the floor bounce.
  const studio=new T.Scene();
  const dome=new T.Mesh(new T.BoxGeometry(10,10,10),new T.ShaderMaterial({
    side:T.BackSide,
    vertexShader:`
      varying vec3 direction;
      void main(){
        direction=position;
        gl_Position=projectionMatrix*modelViewMatrix*vec4(position,1.);
      }`,
    fragmentShader:`
      varying vec3 direction;
      float band(float x,float center,float width){
        float t=(x-center)/width;
        return exp(-t*t);
      }
      void main(){
        vec3 d=normalize(direction);
        vec3 cool=vec3(.74,.86,1.), warm=vec3(1.,.96,.90);
        float side=smoothstep(.06,.65,abs(d.x));
        vec3 light=cool*(.018+.19*band(d.y,-.38,.19));
        light+=cool*(.23+.52*side)*smoothstep(.18,.82,d.y);
        light+=warm*3.6*band(d.x,-.26,.32)*smoothstep(.61,.96,d.y);
        light+=cool*side*band(d.y,.38+.14*d.z,.064)*3.25;
        light+=warm*side*band(d.y,.75-.09*d.z,.115)*1.55;
        light+=mix(cool,warm,smoothstep(-.5,.5,d.z))*1.9*band(d.y,.49,.20)*(1.-side);
        gl_FragColor=vec4(light,1.);
      }`
  }));
  studio.add(dome);
  const pmrem = new T.PMREMGenerator(renderer);
  const environment = pmrem.fromScene(studio,.018); scene.environment = environment.texture;
  dome.geometry.dispose();dome.material.dispose();pmrem.dispose();

  const paint = new T.MeshPhysicalMaterial({side:T.DoubleSide});
  const black = new T.MeshStandardMaterial({color:0x151d27,roughness:.55});
  const chrome = new T.MeshStandardMaterial({color:0xc8d4e3,metalness:.9,roughness:.2});
  const car = new T.Group(); car.name='vehicle'; scene.add(car);
  function mesh(geometry, material, parent=car) {
    const result = new T.Mesh(geometry,material);result.castShadow=true;result.receiveShadow=true;parent.add(result);return result;
  }
  function box(w,h,d,x,y,z,mat,parent=car) {
    const obj=mesh(new T.BoxGeometry(w,h,d),mat,parent);obj.position.set(x,y,z);return obj;
  }
  const plates=[];
  const plateMount={width:.465,height:.154,depth:.014,clearance:.0025};
  const plateCanvas=document.createElement('canvas');
  plateCanvas.width=Math.min(2640,renderer.capabilities.maxTextureSize);
  plateCanvas.height=Math.round(plateCanvas.width*140/440);
  const ctx=plateCanvas.getContext('2d');
  // Keep text layout in logical units while uploading the full-resolution texture.
  ctx.scale(plateCanvas.width/1024,plateCanvas.height/320);
  const plateTexture=new T.CanvasTexture(plateCanvas);plateTexture.colorSpace=T.SRGBColorSpace;
  plateTexture.anisotropy=renderer.capabilities.getMaxAnisotropy();
  const plateFace=new T.MeshStandardMaterial({map:plateTexture,roughness:.42,metalness:.06,
    emissive:0xffffff,emissiveMap:plateTexture,emissiveIntensity:.31});
  for(const front of [true,false]) {
    const mount=new T.Group();mount.name=front?'front-plate-mount':'rear-plate-mount';
    mount.position.set(0,front?.535:.635,front?2.205:-2.192);mount.rotation.y=front?0:Math.PI;car.add(mount);
    box(plateMount.width,plateMount.height,plateMount.depth,0,0,0,black,mount);
    box(.455,.143,.003,0,0,.0085,chrome,mount);
    const face=mesh(new T.PlaneGeometry(embedded?.44:.445,embedded?.14:.136),plateFace,mount);face.position.z=.0105;
    for(const x of (embedded?[-.105,.105]:[-.202,.202]))for(const y of [-.055,.055]) {
      const screw=mesh(new T.CylinderGeometry(.006,.006,.004,12),chrome,mount);screw.rotation.x=Math.PI/2;screw.position.set(x,y,.013);
      box(.007,.0015,.001,x,y,.0155,black,mount);
    }
    plates.push(mount);
  }
  // One transparent draw for the floor, chassis occlusion and four tyre patches.
  const shadowCanvas=document.createElement('canvas');
  shadowCanvas.width=320;shadowCanvas.height=480;
  const sc=shadowCanvas.getContext('2d');
  sc.setTransform(80,0,0,80,160,240);
  function shadow(x,z,w,h,opacity) {
    sc.save();sc.translate(x,z);sc.scale(w,h);
    const gradient=sc.createRadialGradient(0,0,.23,0,0,1);
    gradient.addColorStop(0,'rgba(0,0,0,'+opacity+')');
    gradient.addColorStop(1,'rgba(0,0,0,0)');
    sc.fillStyle=gradient;sc.fillRect(-1,-1,2,2);sc.restore();
  }
  shadow(0,0,1.95,2.94,.47);
  for(const z of [-1,1]){
    shadow(0,z*.85,1.19,1.62,.84);
    for(const x of [-.78,.78])shadow(x,z*1.29,.36,.48,.95);
  }
  const contact=mesh(new T.PlaneGeometry(4,6),new T.MeshBasicMaterial({
    map:new T.CanvasTexture(shadowCanvas),transparent:true,depthWrite:false,toneMapped:false
  }),scene);
  contact.rotation.x=-Math.PI/2;contact.position.y=.002;contact.castShadow=false;

  let activeModel=null;
  const defaults={model:'zd8',color:'#155dcc',name:'拉力蓝',finish:'gloss',plate:'粤B·BRZ86',style:'blue',visible:true};
  if(embedded){defaults.plate='';defaults.visible=false;}
  let state={...defaults};
  try {
    const saved=embedded?null:JSON.parse(localStorage.getItem('brz-3d-prototype-v1'));
    if(saved && /^#[0-9a-f]{6}$/i.test(saved.color)) {
      state={model:saved.model==='zc6'?'zc6':'zd8',color:saved.color,name:typeof saved.name==='string'?saved.name.slice(0,20):'自定义',
        finish:saved.finish==='satin'?'satin':'gloss',plate:typeof saved.plate==='string'?saved.plate.slice(0,10):defaults.plate,
        style:['blue','green','white'].includes(saved.style)?saved.style:'blue',visible:typeof saved.visible==='boolean'?saved.visible:true};
    }
  }catch(_){}
  const palette=[['拉力蓝','#155dcc'],['珍珠白','#e7e9e8'],['烈焰红','#b91930'],['石墨灰','#565d66'],['曜石黑','#141a22'],['冰银','#a4b1bf']];
  let currentName=state.name;
  function save(){if(embedded)return;try{localStorage.setItem('brz-3d-prototype-v1',JSON.stringify(state));}catch(_){}}
  function updatePaint(){
    frameDirty=true;
    const satin=state.finish==='satin';
    const pearl=state.color.toLowerCase()==='#e7e9e8', silver=state.color.toLowerCase()==='#a4b1bf';
    paint.color.set(state.color);
    paint.metalness=pearl ? .20 : silver ? .69 : .54;
    paint.roughness=satin ? .56 : silver ? .34 : .32;
    paint.clearcoat=satin ? .24 : .88;
    paint.clearcoatRoughness=satin ? .48 : .12;
    paint.envMapIntensity=pearl ? .84 : .94;
    document.documentElement.style.setProperty('--paint',state.color);
    $('custom-color').value=state.color;$('finish').value=state.finish;
    document.querySelectorAll('.swatch').forEach(b=>b.setAttribute('aria-pressed',String(b.dataset.color===state.color)));
    $('selection').textContent=`${currentName} · ${state.finish==='satin'?'哑光车漆':'亮面车漆'}`;save();
  }
  function updatePlate(){
    frameDirty=true;
    document.querySelector('[data-view="plate"]').hidden=!state.visible;
    if(!state.visible && (orbit.detail || orbit.mode==='plate'||orbit.mode==='rearPlate'))view('front');
    const green=state.style==='green',white=state.style==='white';
    if(green){const g=ctx.createLinearGradient(0,0,0,320);g.addColorStop(0,'#f0fff0');g.addColorStop(1,'#68d780');ctx.fillStyle=g;}
    else ctx.fillStyle=white?'#f3f4f1':'#0752bd';
    ctx.fillRect(0,0,1024,320);ctx.strokeStyle=white||green?'#25312c':'#f5f8ff';ctx.lineWidth=7;ctx.strokeRect(15,15,994,290);
    ctx.fillStyle=ctx.strokeStyle;ctx.textAlign='center';ctx.textBaseline='middle';
    const text=state.plate.trim()||'BRZ';let size=190;ctx.font=`600 ${size}px "Microsoft YaHei", sans-serif`;
    while(ctx.measureText(text).width>910 && size>60){size-=2;ctx.font=`600 ${size}px "Microsoft YaHei", sans-serif`;}
    ctx.fillText(text,512,168);plateTexture.needsUpdate=true;plates.forEach(p=>p.visible=state.visible && !!activeModel);renderer.shadowMap.needsUpdate=true;save();
    if(embedded && nativePlateUrl){
      const serial=++plateImageSerial,img=new Image();
      img.onload=()=>{if(serial!==plateImageSerial)return;ctx.clearRect(0,0,1024,320);ctx.drawImage(img,0,0,1024,320);plateTexture.needsUpdate=true;frameDirty=true;};
      img.onerror=()=>{if(serial===plateImageSerial)fail();};img.src=nativePlateUrl;
    }else{plateImageSerial++;}
  }
  for(const [name,color] of palette){const b=document.createElement('button');b.className='swatch';b.dataset.color=color;b.style.setProperty('--paint',color);b.setAttribute('aria-label',name);b.innerHTML=`<i aria-hidden="true"></i>${name}`;b.onclick=()=>{state.color=color;state.name=currentName=name;updatePaint();};$('swatches').appendChild(b);}
  $('custom-color').oninput=e=>{state.color=e.target.value;state.name=currentName='自定义';updatePaint();};
  $('finish').onchange=e=>{state.finish=e.target.value;updatePaint();};
  $('plate-text').oninput=e=>{state.plate=e.target.value;updatePlate();};
  $('plate-style').onchange=e=>{state.style=e.target.value;updatePlate();};
  $('plate-visible').onchange=e=>{state.visible=e.target.checked;updatePlate();};
  function sync(){currentName=state.name;$('plate-text').value=state.plate;$('plate-style').value=state.style;$('plate-visible').checked=state.visible;updatePaint();updatePlate();}

  const orbit=new VehicleCamera(embedded);
  let automatic=false,lastTime=0;
  const reducedMotion=window.matchMedia('(prefers-reduced-motion: reduce)');
  function selectView(name) {
    if(name==='rearPlate')name='plate';
    for(const b of document.querySelectorAll('[data-view]')){
      const selected=b.dataset.view===name;
      b.classList.toggle('selected',selected);
      b.setAttribute('aria-pressed',String(selected));
      if(selected&&b.parentElement.id==='views') $('views').style.setProperty('--index',b.dataset.index);
    }
    $('views')?.classList.toggle('free',!name||name==='plate');
  }
  function view(name){
    if(name==='plate'&&Math.cos(orbit.yaw)<-.001)name='rearPlate';
    orbit.transitionTo(name,performance.now(),reducedMotion.matches);
    frameDirty=true;setAuto(false);selectView(orbit.mode);
  }
  function setAuto(value){automatic=value;$('rotate').setAttribute('aria-pressed',String(value));$('rotate').textContent=value?'暂停旋转':'自动旋转';}
  document.querySelectorAll('[data-view]').forEach((b,i)=>{
    b.dataset.index=i;
    b.onclick=()=>view(b.dataset.view);
  });
  if(embedded)$('appearance').onclick=()=>{
    if(host)host.appearance();
    else window.dispatchEvent(new Event('appearance'));
  };
  $('rotate').onclick=()=>{if(!automatic){orbit.orbit(0,0);selectView(null);}setAuto(!automatic);};
  $('reset').onclick=()=>{const model=state.model;state={...defaults,model};sync();view('front');};
  const pointers=new Map();let previousPinch=0,dragged=false,pinched=false;
  viewport.addEventListener('pointerdown',e=>{
    if(!pointers.size){dragged=false;pinched=false;}
    else pinched=true;
    viewport.setPointerCapture(e.pointerId);
    pointers.set(e.pointerId,{x:e.clientX,y:e.clientY});previousPinch=0;setAuto(false);
  });
  viewport.addEventListener('pointermove',e=>{
    const old=pointers.get(e.pointerId);if(!old)return;
    frameDirty=true;
    if(pointers.size===1){
      const dx=e.clientX-old.x,dy=e.clientY-old.y;
      if(!dragged&&Math.hypot(dx,dy)<3)return;
      if(!dragged)selectView(null);
      dragged=true;
      orbit.orbit(dx,dy,reducedMotion.matches?undefined:performance.now());
    }
    pointers.set(e.pointerId,{x:e.clientX,y:e.clientY});
    if(pointers.size===2){const [a,b]=[...pointers.values()],d=Math.hypot(a.x-b.x,a.y-b.y);if(previousPinch)orbit.zoom(previousPinch/d);previousPinch=d;}
    if(pinched&&!dragged){selectView(null);dragged=true;}
  });
  function endPointer(e){
    if(!pointers.delete(e.pointerId))return;
    previousPinch=0;
    if(!pointers.size&&dragged&&!pinched&&e.type==='pointerup'){
      const nearby=orbit.nearbyView();
      if(nearby)view(nearby);
    }
  }
  viewport.addEventListener('pointerup',endPointer);viewport.addEventListener('pointercancel',endPointer);viewport.addEventListener('lostpointercapture',endPointer);
  viewport.addEventListener('wheel',e=>{e.preventDefault();frameDirty=true;selectView(null);orbit.zoom(Math.exp(e.deltaY*.001));},{passive:false});
  function resize(){const w=viewport.clientWidth,h=viewport.clientHeight;if(!w||!h)return;renderer.setSize(w,h);camera.aspect=w/h;frameDirty=true;}
  const observer=new ResizeObserver(resize);observer.observe(viewport);resize();sync();
  renderer.domElement.addEventListener('webglcontextlost',e=>{e.preventDefault();loading.hidden=false;loading.textContent='3D 显示已中断，请刷新页面恢复。';fail();});
  function render(time){
    const dt=Math.min((time-lastTime)/1000,.05);lastTime=time;
    if(document.hidden || !active)return;
    if(!frameDirty&&!automatic&&!orbit.flight)return;
    orbit.advance(time);
    if(automatic)orbit.yaw+=dt*.26;
    frameDirty=false;
    const {up,fov,shiftX,shiftY}=orbit.framing(camera.aspect);
    // The light preview floor needs less occlusion. Fade the tyre patches
    // under the body as the view rises above the roof.
    contact.material.opacity=(embedded ? 1 : .64)*(.42+.58*up[1]);
    camera.up.set(...up);
    camera.fov=fov;
    camera.setViewOffset(camera.aspect,1,shiftX*camera.aspect/2,-shiftY/2,camera.aspect,1);
    camera.position.set(...orbit.position(camera.aspect));
    camera.lookAt(...orbit.target);renderer.render(scene,camera);
  }
  renderer.setAnimationLoop(render);
  window.addEventListener('pagehide',()=>setActive(false));
  document.addEventListener('visibilitychange',()=>setActive(!document.hidden));
  window.addEventListener('pageshow',()=>setActive(true));
  function setActive(value){active=!!value;orbit.setActive(active);pointers.clear();previousPinch=0;setAuto(false);if(!active)selectView('front');lastTime=0;frameDirty=true;renderer.setAnimationLoop(active?render:null);}

  const models={
    // Visual calibration against Subaru's 2021-11 TechTIPS p.7 bumper landmarks.
    // These are model-space plate centers, not factory mounting-height measurements.
    zd8:{length:4.265,paint:'2022_Subaru_BRZ_WR_Blue_Pearl',frontY:.45,rearY:.51,triangles:836008,id:'2e8aca0407ae44d2802bc34761054a69'},
    // ZC6 visual adjustment: lower the front plate 40 mm to clear the badge.
    zc6:{length:4.24,paint:'body',frontY:.44,rearY:.75,triangles:148158,id:'321a9ece66bb4616872892c01d279542'}
  };
  const loader=new GLTFLoader();
  let loadSerial=0,loadingModel=null;
  function disposeModel(root){
    const geometries=new Set(),materials=new Set(),textures=new Set();
    root.traverse(o=>{if(o.geometry)geometries.add(o.geometry);for(const m of o.material?(Array.isArray(o.material)?o.material:[o.material]):[]){if(m!==paint)materials.add(m);}});
    for(const m of materials){for(const value of Object.values(m)){if(value?.isTexture)textures.add(value);}m.dispose();}
    geometries.forEach(g=>g.dispose());textures.forEach(t=>t.dispose());
  }
  function installPlates(config){
    activeModel.updateMatrixWorld(true);
    const targets=[];activeModel.traverse(o=>{if(o.isMesh && !o.material.transparent)targets.push(o);});
    const ray=new T.Raycaster();
    plates.forEach((mount,index)=>{
      const sign=index===0?1:-1,y=index===0?config.frontY:config.rearY;
      const points=[];
      // Sample the entire backing footprint so its corners cannot sink into the bumper.
      for(const x of [-plateMount.width/2,0,plateMount.width/2])for(const dy of [-plateMount.height/2,0,plateMount.height/2]){
        ray.set(new T.Vector3(x,y+dy,sign*4),new T.Vector3(0,0,-sign));
        const hit=ray.intersectObjects(targets,false)[0];if(hit)points.push(hit.point.z);
      }
      const z=points.length?(sign===1?Math.max(...points):Math.min(...points)):sign*config.length/2;
      mount.position.set(0,y,z+sign*(plateMount.depth/2+plateMount.clearance));mount.rotation.set(0,index===0?0:Math.PI,0);
      mount.visible=state.visible;
    });
    renderer.shadowMap.needsUpdate=true;
  }
  async function loadModel(key){
    const serial=++loadSerial,config=models[key];
    loadingModel=key;
    loading.hidden=false;loading.textContent=`正在加载 BRZ ${key.toUpperCase()}…`;
    $('model-status').textContent='正在读取本地模型';
    $('vehicle-model').value=key;
    try{
      const result=await loader.loadAsync(`models/${key}/vehicle.glb`,event=>{
        if(serial!==loadSerial)return;
        loading.textContent=`正在加载 BRZ ${key.toUpperCase()} · ${event.total?Math.round(event.loaded/event.total*100)+'%':Math.round(event.loaded/1048576)+' MB'}`;
      });
      if(serial!==loadSerial){disposeModel(result.scene);return;}
      const root=result.scene;
      const oldPaint=new Set();let paintMeshCount=0;
      root.traverse(o=>{
        if(o.isCamera || o.isLight){o.visible=false;return;}
        if(!o.isMesh)return;
        const replace=m=>{
          if(m.name===config.paint){oldPaint.add(m);paintMeshCount++;return paint;}
          // The exports use pure black, mirror-smooth wheels and rubber. Give each its own finish.
          if(/^(2022_Subaru_BRZ_Tires|tires)$/.test(m.name)){
            m.color.set('#282a2d');m.metalness=0;m.roughness=.84;
          }else if(/^(2022_Subaru_BRZ_Rims1|wheel1)$/.test(m.name)){
            m.color.set('#4e535b');m.metalness=.79;m.roughness=.32;
          }else if(m.name==='2022_Subaru_BRZ_Rims2'){
            m.metalness=.85;m.roughness=.28;
          }else if(/^(2022_Subaru_BRZ_Windows|material_19|material_23)$/.test(m.name)){
            m.color.set('#182635');m.metalness=.18;m.roughness=.11;m.opacity=.73;
          }else if(/^(2022_Subaru_BRZ_(HeadLightsGlass|BrakeLightsGlass)|lamp0)$/.test(m.name)){
            m.color.set('#4d5967');m.metalness=.08;m.roughness=.10;m.opacity=.26;
          }else if(/^2022_Subaru_BRZ_(RedMain|Red1|Reflectors|RedGlass)$/.test(m.name)){
            m.color.set('#b10b1c');m.metalness=.36;m.roughness=.24;
            m.emissive.set('#65000a');m.emissiveIntensity=.65;
          }else if(m.name==='2022_Subaru_BRZ_Calipers'){
            m.color.set('#bc1513');m.metalness=.28;m.roughness=.38;
          }else if(/^(2022_Subaru_BRZ_(ChromeTrims|Exhausts)|chrome1?)$/.test(m.name)){
            m.roughness=.21;m.metalness=.92;
          }else if(/^(2022_Subaru_BRZ_(BlackTrims|BlackGrille1|BlackGrille2|Interior)|black1?)$/.test(m.name)){
            m.color.set('#15191e');m.metalness=.08;m.roughness=.55;
          }
          if(m.transparent)m.depthWrite=false;
          if(m.emissiveIntensity>1.5)m.emissiveIntensity=1.5;
          return m;
        };
        o.material=Array.isArray(o.material)?o.material.map(replace):replace(o.material);
        // Thin imported body shells self-shadow with severe acne; retain their ground shadow.
        o.castShadow=!o.material.transparent;o.receiveShadow=o.material!==paint;
      });
      if(!paintMeshCount){disposeModel(root);throw new Error('未找到已核实的独立车漆材质');}
      oldPaint.forEach(m=>m.dispose());
      // glTF already supplies the SketchUp Z-up to Y-up transform. Both models face +Z.
      root.updateMatrixWorld(true);
      const bounds=new T.Box3().setFromObject(root),size=bounds.getSize(new T.Vector3());
      const wrapper=new T.Group();wrapper.add(root);wrapper.scale.setScalar(config.length/size.z);
      root.position.sub(new T.Vector3((bounds.min.x+bounds.max.x)/2,bounds.min.y,(bounds.min.z+bounds.max.z)/2));
      if(activeModel){car.remove(activeModel);disposeModel(activeModel);}
      activeModel=wrapper;car.add(activeModel);state.model=key;
      const centeredBounds=new T.Box3().setFromObject(wrapper);
      orbit.setCenter(centeredBounds.getCenter(new T.Vector3()).toArray());
      orbit.frontPlateY=config.frontY;orbit.rearPlateY=config.rearY;
      frameDirty=true;
      installPlates(config);updatePaint();save();
      $('vehicle-title').textContent=`SUBARU / ${key.toUpperCase()} · 6MT`;
      $('model-status').textContent=`${key.toUpperCase()} · ${(config.triangles/10000).toFixed(1)} 万三角面`;
      $('model-source').textContent=`Subaru BRZ (${key.toUpperCase()})`;
      $('model-source').href=`https://sketchfab.com/3d-models/subaru-brz-${key}-${config.id}`;
      viewport.setAttribute('aria-label',`可旋转的 BRZ ${key.toUpperCase()} 车辆模型，前后安装立体车牌`);
      loadingModel=null;loading.hidden=true;view('front');host?.loaded();
    }catch(error){
      if(serial!==loadSerial)return;
      loadingModel=null;
      loading.hidden=false;loading.textContent='模型加载失败，请刷新重试，并确认通过本地预览地址打开。';
      $('model-status').textContent=activeModel?'保留上一辆车的预览':'未能加载模型';
      $('vehicle-model').value=state.model;console.error(error);fail();
    }
  }
  $('vehicle-model').onchange=e=>loadModel(e.target.value);
  if(embedded){
    window.BrzVehicle={
      apply(value){
        const key=value.model==='zc6'?'zc6':'zd8';
        if(/^#[0-9a-f]{6}$/i.test(value.color))state.color=value.color;
        state.finish=value.finish==='satin'?'satin':'gloss';
        state.plate=String(value.plate||'').slice(0,10);state.visible=!!value.visible && !!state.plate;
        nativePlateUrl=typeof value.plateUrl==='string'?value.plateUrl:'';
        sync();if((!activeModel && !loadingModel) || (loadingModel || state.model)!==key)loadModel(key);
      },
      view(name){view(name);},
      setActive
    };
    if(host)host.ready();else loadModel(state.model);
  }else loadModel(state.model);
})();
