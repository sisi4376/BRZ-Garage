// Visual interpretations of Subaru's 2013 and 2015 Japan-market tS packages.
// Metres in the centred ZC6 frame, +Z forward. Keep all parts with the model
// so the renderer can release their geometries and materials on a car change.
import * as T from './vendor/three.module.js';

function mesh(parent,name,geometry,material,x=0,y=0,z=0){
  const part=new T.Mesh(geometry,material);
  part.name=name;part.position.set(x,y,z);parent.add(part);
  return part;
}
export function symmetric(rows){
  return [...rows.slice(1).reverse().map(([x,...rest])=>[-x,...rest]),...rows];
}

// Join successive cross-sections, wrapping the last edge back to the first.
export function loft(rings){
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
function splitter(){
  // Trace the bumper from its centre to the return ahead of each front tyre.
  const rim=symmetric([[0,2.139,.161],[.14,2.133,.161],[.30,2.118,.161],
    [.356,2.115,.161],[.399,2.123,.165],[.45,2.101,.166],[.506,2.068,.166],
    [.61,1.996,.165],[.706,1.92,.165],[.79,1.843,.168],[.828,1.792,.172],
    [.844,1.738,.181],[.851,1.674,.186],[.853,1.626,.18]]);
  return loft(rim.map(([x,z,y])=>{
    const inset=Math.max(0,Math.abs(x)-.81)*1.4;
    const back=Math.max(1.617,z-.165+inset);
    return [[x,.125,back],[x,.125,z-.015],[x,.13,z-.002],[x,.138,z],
      [x,.145,z-.005],[x,y,z-.041],[x,y,back]];
  }));
}

function plateShape(points,thickness,hole){
  const contour=arr=>arr.map(([z,y])=>new T.Vector2(-z,y));
  const s=new T.Shape(contour(points));
  if(hole)s.holes.push(new T.Path(contour(hole)));
  return new T.ExtrudeGeometry(s,{depth:thickness,bevelThickness:.0014,bevelSize:.0014,bevelSegments:2})
    .translate(0,0,-thickness/2).rotateY(Math.PI/2);
}

function gtWing(parent,finish,hardware){
  const wing=new T.Group();wing.name='gt-wing';parent.add(wing);
  // Swept airfoil with a thin trailing edge and a slightly raised centre.
  const blade=loft(Array.from({length:41},(_,i)=>{
    const t=(i-20)/20,tip=t*t;
    const z=-2.015+.047*tip,y=1.154-.016*tip+.024*tip*tip;
    const section=[[.108,-.006],[.105,.001],[.093,.006],[.065,.009],
      [.03,.01],[-.012,.013],[-.072,.022],[-.106,.032],[-.108,.026],
      [-.08,.015],[-.033,-.001],[.006,-.011],[.047,-.016],[.083,-.016],[.1,-.012]];
    return section.map(([dz,dy])=>[.718*t,y+dy,z+dz*(1-.21*tip)]);
  }));
  mesh(wing,'carbon-blade',blade,finish);
  const mount=plateShape([[-1.772,.963],[-1.888,.95],[-2.048,1.152],[-1.975,1.134]],
    .012,[[-1.84,.982],[-1.883,.981],[-1.989,1.118],[-1.973,1.111]]);
  const tip=plateShape([[-1.874,1.156],[-1.886,1.178],[-2.068,1.209],
    [-2.087,1.192],[-2.05,1.097],[-2.015,1.087],[-1.9,1.115]],.006);
  const foot=plateShape([[-1.743,.956],[-1.754,.971],[-1.898,.96],[-1.914,.944]],.068);
  const bolt=new T.CylinderGeometry(.006,.006,.019,12).rotateZ(Math.PI/2);
  for(const side of [-1,1]){
    mesh(wing,'wing-foot',foot,finish,side*.397);
    mesh(wing,'wing-stay',mount,finish,side*.397);
    mesh(wing,'endplate',tip,finish,side*.717);
    for(const z of [-2.02,-1.995])mesh(wing,'fastener',bolt,hardware,side*.397,1.134,z);
  }
}

function stripe(parent,name,points,radius,red){
  const curve=new T.CatmullRomCurve3(symmetric(points).map(p=>new T.Vector3(...p)));
  mesh(parent,name,new T.TubeGeometry(curve,72,radius,8,false),red);
}
export function roofFin(){
  return loft([[-.798,1.236,1.295,.013],[-.79,1.234,1.322,.028],
    [-.768,1.235,1.33,.034],[-.726,1.24,1.305,.035],[-.69,1.245,1.28,.032],
    [-.638,1.248,1.265,.022],[-.62,1.25,1.26,.004]].map(([z,y,h,w])=>
      [[-w,y,z],[-w,(2*y+h)/3,z],[-w*.26,h-.002,z],[0,h,z],
       [w*.26,h-.002,z],[w,(2*y+h)/3,z],[w,y,z]]));
}

function lateTrim(parent,finish,red){
  const late=new T.Group();late.name='ts-2015';parent.add(late);
  mesh(late,'black-fin',roofFin(),finish);
  stripe(late,'cherry-grille',[[0,.357,2.054],[.14,.357,2.046],[.29,.357,2.029],
    [.36,.356,2.014],[.412,.355,1.999],[.423,.345,1.994]],.0058,red);
  stripe(late,'cherry-bumper',[[0,.497,-2.12],[.2,.497,-2.115],[.35,.497,-2.103],
    [.44,.497,-2.092],[.52,.497,-2.075],[.61,.498,-2.026],[.68,.501,-1.966],
    [.72,.506,-1.927],[.763,.52,-1.874]],.004,red);
}

function tsMark(){
  const t=new T.Shape();
  t.moveTo(-.029,.012);t.lineTo(-.022,.012);t.lineTo(-.022,.006);
  t.lineTo(-.011,.006);t.lineTo(-.011,.001);t.lineTo(-.022,.001);
  t.lineTo(-.022,-.006);t.quadraticCurveTo(-.022,-.009,-.018,-.009);
  t.lineTo(-.012,-.009);t.lineTo(-.012,-.014);t.lineTo(-.022,-.014);
  t.quadraticCurveTo(-.029,-.014,-.029,-.006);t.lineTo(-.029,.001);
  t.lineTo(-.034,.001);t.lineTo(-.034,.006);t.lineTo(-.029,.006);t.closePath();
  const s=new T.Shape();
  s.moveTo(.027,.015);s.lineTo(.001,.015);
  s.bezierCurveTo(-.012,.015,-.012,-.002,.001,-.002);s.lineTo(.016,-.002);
  s.bezierCurveTo(.021,-.002,.021,-.008,.016,-.008);s.lineTo(-.008,-.008);
  s.lineTo(-.008,-.014);s.lineTo(.017,-.014);
  s.bezierCurveTo(.031,-.014,.031,.004,.017,.004);s.lineTo(.002,.004);
  s.bezierCurveTo(-.003,.004,-.003,.009,.002,.009);s.lineTo(.027,.009);s.closePath();
  return new T.ExtrudeGeometry([t,s],{depth:.003,bevelThickness:.0005,bevelSize:.0007,bevelSegments:2})
    .applyMatrix4(new T.Matrix4().makeShear(0,0,.24,0,0,0));
}

export function createTsExterior(emblem){
  const group=new T.Group();group.name='zc6-ts';
  const carbon=new T.MeshPhysicalMaterial({color:'#171a20',metalness:.37,roughness:.33,
    clearcoat:.65,clearcoatRoughness:.18,side:T.DoubleSide});
  const red=new T.MeshStandardMaterial({color:'#ec1647',metalness:.28,roughness:.3,
    emissive:'#7c031c',emissiveIntensity:.42});
  const silver=new T.MeshStandardMaterial({color:'#e2e4e7',metalness:.72,roughness:.23});
  mesh(group,'front-lip',splitter(),carbon);
  const face=[red,silver];
  mesh(group,'sti-grille',emblem(.082,.003),face,.31,.316,2.048).rotation.y=.109;
  mesh(group,'grille-bracket',new T.BoxGeometry(.067,.013,.013),carbon,.309,.316,2.041).rotation.y=.109;
  const sideMark=emblem(.063,.002);
  for(const side of [-1,1]){
    mesh(group,'sti-fender',sideMark,face,side*.817,.783,.775)
      .rotation.set(-.32,side*Math.PI/2,0,'YXZ');
    const mark=mesh(group,side>0?'sti-trunk':'ts-trunk',side>0?emblem(.078,.003):tsMark(),
      face,side*.38,.82,-2.012);
    mark.rotation.set(-.10,Math.PI-side*.277,0,'YXZ');
  }
  gtWing(group,carbon,silver);
  lateTrim(group,carbon,red);
  return group;
}
