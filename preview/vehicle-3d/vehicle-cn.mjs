// Mainland ZC6 appearance references and model years are listed in VEHICLE_3D_APP.md.
// All dimensions below are visual fits to the licensed GLB in metres.
import * as T from './vendor/three.module.js';

function symmetric(rows){
  return [...rows.slice(1).reverse().map(([x,...rest])=>[-x,...rest]),...rows];
}

// Join successive cross-sections, wrapping the last edge back to the first.
function loft(rings){
  const n=rings[0].length,indices=[];
  for(let r=1;r<rings.length;r++)for(let i=0;i<n;i++){
    const a=(r-1)*n+i,b=(r-1)*n+(i+1)%n;
    indices.push(a,b,b+n,a,b+n,a+n);
  }
  const last=(rings.length-1)*n;
  for(let i=1;i<n-1;i++)indices.push(0,i+1,i,last,last+i,last+i+1);
  const g=new T.BufferGeometry();
  g.setAttribute('position',new T.Float32BufferAttribute(rings.flat(2),3));
  g.setIndex(indices);g.computeVertexNormals();
  return g;
}

function roofFin(){
  return loft([[-.798,1.236,1.295,.013],[-.79,1.234,1.322,.028],
    [-.768,1.235,1.33,.034],[-.726,1.24,1.305,.035],[-.69,1.245,1.28,.032],
    [-.638,1.248,1.265,.022],[-.62,1.25,1.26,.004]].map(([z,y,h,w])=>
      [[-w,y,z],[-w,(2*y+h)/3,z],[-w*.26,h-.002,z],[0,h,z],
       [w*.26,h-.002,z],[w,(2*y+h)/3,z],[w,y,z]]));
}

export const chinaEditions=['cn13','cn15','cn17s','cn17rs','cn17yellow','cn20rs'];

function add(parent,name,geometry,material,x=0,y=0,z=0){
  const mesh=new T.Mesh(geometry,material);
  mesh.position.set(x,y,z);mesh.name=name;parent.add(mesh);
  return mesh;
}
function group(parent,name){
  const item=new T.Group();item.name=name;parent.add(item);return item;
}
function surface(color,metalness,roughness){
  return new T.MeshStandardMaterial({color,metalness,roughness,side:T.DoubleSide});
}

// Mainland 16-inch alloy. A separate machined strip follows the same crown
// as the cast spoke. It is only exposed on the 2020 two-tone finish.
export function chinaWheel(alloy,turned,flatten,hardware){
  const wheel=new T.Group();
  const barrel=turned([[.195,-.151],[.203,-.151],[.207,-.014],[.215,-.008],
    [.217,-.004],[.216,0],[.205,.001],[.200,-.002],[.195,-.010],[.195,-.151]]);
  const hub=turned([[.027,-.044],[.077,-.044],[.082,-.031],[.074,-.024],
    [.052,-.021],[.031,-.018],[.027,-.019],[.027,-.044]]);
  const rim=[barrel,hub],accent=[];
  // Keep the cut face on the same crown as the casting, including at the
  // concave hub and rim flare. Cross sections avoid diagonal triangulation.
  const section=[[.063,.019,-.021],[.076,.017,-.014],[.097,.014,-.007],
    [.12,.013,-.003],[.145,.0125,0],[.172,.013,.001],
    [.188,.0145,.001],[.199,.018,0],[.207,.022,-.003]];
  const spoke=loft(section.map(([y,w,z])=>[
    [-w,y,z-.002],[-w+.001,y,z],[-w+.003,y,z+.001],[w-.003,y,z+.001],
    [w-.001,y,z],[w,y,z-.002],[w-.001,y,z-.018],[-w+.001,y,z-.018]]));
  spoke.setAttribute('uv',new T.BufferAttribute(new Float32Array(spoke.attributes.position.count*2),2));
  const face=loft(section.slice(1).map(([y,w,z])=>[
    [-w+.003,y,z+.0016],[.001,y,z+.0016],[.001,y,z],[-w+.003,y,z]]));
  for(let i=0;i<10;i++){
    const angle=(i+.5)*Math.PI/5;
    rim.push(spoke.clone().rotateZ(angle));accent.push(face.clone().rotateZ(angle));
  }
  spoke.dispose();face.dispose();
  add(wheel,'cn-alloy',flatten(rim),alloy);
  const bright=surface('#c3c9d1',.73,.21);
  add(wheel,'turned-face',flatten(accent),bright);
  hardware(wheel,[turned([[.212,-.014],[.223,-.013],[.223,-.002],[.215,-.002],[.212,-.014]]),
    turned([[0,-.024],[.029,-.023],[.029,-.018],[.026,-.016],[0,-.016]],36)]);
  const oval=turned([[.018,-.015],[.020,-.016],[.021,-.015],[.020,-.014],[.018,-.015]],36);
  oval.scale(1,.55,1);
  const stars=[oval];
  for(const [x,y,s] of [[-.008,.002,.005],[.001,-.005,.002],[.007,.004,.002],
    [.011,-.003,.002],[.014,.002,.0018],[.002,0,.0018]]){
    stars.push(new T.OctahedronGeometry(s).scale(1.45,.75,.21).translate(x,y,-.0148));
  }
  add(wheel,'hub-stars',flatten(stars),bright);
  return wheel;
}

function floatingWing(parent,paint,dark){
  const wing=group(parent,'cn-floating-wing');
  // A shallow span over the deck, with body-colour end caps and short mounts.
  const blade=loft(symmetric([[0,1.033,-2.019],[.22,1.030,-2.008],[.415,1.024,-1.981],
    [.535,1.018,-1.945],[.62,1.012,-1.903],[.679,1.006,-1.865]]).map(([x,y,z])=>
    [[x,y,z+.061],[x,y+.006,z+.05],[x,y+.011,z-.025],[x,y+.015,z-.052],
     [x,y+.004,z-.054],[x,y-.009,z+.022],[x,y-.01,z+.044]]));
  add(wing,'alloy-spoiler',blade,surface('#383e48',.72,.25));
  for(const side of [-1,1]){
    const stay=loft([[.276,.947,-1.931,.025],[.278,.966,-1.932,.021],
      [.29,1.02,-1.983,.011],[.293,1.031,-1.988,.015]].map(([x,y,z,w])=>
        [[side*(x-w),y,z-.027],[side*(x+w),y,z-.027],[side*(x+w),y,z+.039],[side*(x-w),y,z+.039]]));
    add(wing,'central-mount',stay,dark);
    const cap=loft([[.47,.929,-1.893,.049],[.51,.94,-1.882,.061],[.586,.966,-1.879,.072],
      [.659,.987,-1.869,.076],[.694,.996,-1.855,.077],[.702,1.001,-1.85,.068]].map(([x,y,z,d])=>
        [[side*x,y,z+d],[side*x,y+.009,z-d*.67],[side*x,1.025,z-d],
         [side*x,1.031,z-d*.93],[side*x,1.02,z+d*.37],[side*x,1.008,z+d]]));
    add(wing,'wing-tip',cap,paint);
  }
  return wing;
}

function facelift(parent,paint,dark){
  const revised=group(parent,'cn-facelift');
  const lens=surface('#710719',.43,.24);
  const red=surface('#ed1627',.31,.21);red.emissive.setHex(0x66030a);
  const glass=surface('#788795',.56,.22);
  const led=surface('#e8f2ff',.34,.19);led.emissive.setHex(0x465974);
  // Coordinates follow the sweep of the lens and the bumper at each section.
  const line=(name,path,r,material)=>{
    const curve=new T.CatmullRomCurve3(path.map(p=>new T.Vector3(...p)));
    add(lamps,name,new T.TubeGeometry(curve,path.length*4,r,8,false),material);
  };
  const lamps=group(revised,'right-lamps');
  const back=(x,y)=>-1.992+.544*(x-.445)+.152*(y-.782);
  const tail=loft([[.45,.805,.834],[.475,.751,.836],[.566,.739,.839],
    [.606,.714,.843],[.656,.699,.849],[.7,.708,.849],[.739,.752,.839],
    [.751,.775,.807]].map(([x,b,t])=>[[x,b,back(x,b)+.014],[x,b,back(x,b)-.007],
      [x,b+.012,back(x,b)-.012],[x,t-.009,back(x,t)-.010],
      [x,t,back(x,t)],[x,t,back(x,t)+.026]]));
  add(lamps,'red-lens',tail,lens);
  const rear=(name,path,r,mat)=>line(name,path.map(([x,y])=>[x,y,back(x,y)-.014]),r,mat);
  rear('rear-light-guide',[[.465,.817],[.525,.815],[.61,.817],[.684,.824],[.718,.815],
    [.717,.77],[.685,.743],[.641,.74],[.574,.767],[.498,.775]],.009,red);
  rear('indicator',[[.515,.792],[.606,.79],[.673,.789]],.007,glass);
  // Place the light pipe behind the original cover, following its curved edge.
  line('front-light-guide',[[.547,.577,1.892],[.601,.575,1.86],[.670,.557,1.833],
    [.711,.56,1.804],[.731,.575,1.782],[.738,.607,1.763],[.723,.64,1.759],
    [.695,.657,1.765],[.665,.658,1.781],[.624,.646,1.812],[.57,.623,1.853],
    [.53,.609,1.884],[.491,.589,1.917]],.0056,led);
  const dots=[[.485,.577,1.928],[.505,.579,1.917],[.525,.581,1.906],[.545,.584,1.892],[.565,.588,1.878]];
  const chip=new T.BoxGeometry(.013,.007,.005);
  for(const [x,y,z] of dots)add(lamps,'indicator-led',chip,led,x,y,z).rotation.y=.55;
  // Winglet-shaped surrounds sweep around the bumper towards the wheel.
  const recess=loft([[.556,1.973,.255,.285],[.61,1.936,.242,.333],
    [.689,1.879,.231,.377],[.753,1.826,.232,.399],[.781,1.796,.241,.388]].map(
    ([x,z,b,t])=>[[x,b,z-.052],[x,b,z+.013],[x,b+.009,z+.015],
      [x,t-.009,z+.008],[x,t,z+.004],[x,t,z-.044]]));
  add(lamps,'fog-intake',recess,dark);
  const bezel=new T.CylinderGeometry(.045,.048,.033,40).rotateX(Math.PI/2);
  add(lamps,'fog-surround',bezel,dark,.697,.306,1.882).rotation.y=.61;
  add(lamps,'fog-led',new T.SphereGeometry(.034,24,12).scale(1,1,.4),glass,
    .707,.306,1.899).rotation.y=.61;
  add(lamps,'fog-reflector',new T.TorusGeometry(.027,.002,6,32),led,.713,.306,1.908).rotation.y=.61;
  const vane=loft([[.533,1.965,.205],[.615,1.938,.225],[.734,1.855,.212],
    [.773,1.824,.213],[.793,1.803,.25],[.796,1.788,.344],[.787,1.781,.397]].map(
    ([x,z,y])=>[[x,y-.015,z-.04],[x,y-.013,z+.009],[x,y+.011,z+.016],[x,y+.022,z-.033]]));
  add(lamps,'intake-vane',vane,paint);
  line('lower-fin',[[.593,.269,1.968],[.635,.263,1.939],[.714,.254,1.879],[.767,.256,1.831]],.0045,dark);
  const left=lamps.clone();left.scale.x=-1;left.name='left-lamps';revised.add(left);
  return revised;
}

export function createChinaExterior(parent,body){
  const g=group(parent,'zc6-cn');
  const dark=surface('#10141a',.28,.33);
  const paint=body.clone();
  const fin=add(g,'body-fin',roofFin(),paint);
  let wing,lights,deflectors;
  return (edition,active,revised)=>{
    g.visible=active;
    if(!active)return;
    paint.copy(body);paint.side=T.DoubleSide;
    fin.visible=edition!=='cn13';
    fin.material=edition==='cn17yellow'?dark:paint;
    const rs=revised&&edition!=='cn17s';
    if(rs&&!wing)wing=floatingWing(g,paint,dark);
    if(wing)wing.visible=rs;
    if(revised&&!lights)lights=facelift(g,paint,dark);
    if(lights)lights.visible=revised;
    if(edition==='cn20rs'&&!deflectors){
      deflectors=group(g,'rear-arch-deflectors');
      for(const sign of [-1,1]){
        add(deflectors,'deflector',new T.BoxGeometry(.106,.046,.016),dark,
          sign*.793,.147,-1.012).rotation.x=-.22;
      }
    }
    if(deflectors)deflectors.visible=edition==='cn20rs';
  };
}
