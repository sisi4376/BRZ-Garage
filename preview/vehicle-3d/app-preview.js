const car=document.getElementById('car'),picker=document.getElementById('model');
const palette=document.getElementById('palette');
const lightStage=document.getElementById('light-stage');
try{lightStage.checked=localStorage.getItem('brz-light-stage')==='true';}catch{}
lightStage.onchange=()=>{
  try{localStorage.setItem('brz-light-stage',String(lightStage.checked));}catch{}
  apply();
};
window.addEventListener('message',event=>{
  if(event.source!==car.contentWindow || event.origin!==location.origin)return;
  const extra=event.data?.vehicleExtra;
  if(Number.isInteger(extra) && extra>=0 && extra<=400)car.style.setProperty('--extra',extra+'px');
});
let color='#155dcc';
const edition=document.getElementById('edition');
const editions={zd8:'stock',zc6:'cn13'};
edition.onchange=()=>{editions[picker.value]=edition.value;apply();};
function apply(){
  for(const group of edition.querySelectorAll('optgroup'))group.hidden=group.dataset.model!==picker.value;
  edition.value=editions[picker.value];
  palette.querySelector('[data-color="#ffd025"]').hidden=picker.value!=='zc6';
  palette.querySelector('[data-color="#ffd442"]').hidden=picker.value!=='zd8';
  const yellow=edition.value==='cn17yellow'||edition.value==='cn26yellow';
  for(const b of palette.querySelectorAll('.colors button')){
    b.disabled=yellow;
    b.setAttribute('aria-pressed',String(!yellow&&b.dataset.color===color));
  }
  document.getElementById('vehicle-page').classList.toggle('light',show3D.checked && lightStage.checked);
  car.contentWindow.BrzVehicle?.apply({model:picker.value,trim:{edition:edition.value},color,lightStage:lightStage.checked,headerSpace:lightStage.checked?120:0,finish:document.getElementById('satin').checked?'satin':'gloss',plate:'粤B·12345',visible:document.getElementById('show-plate').checked});
  document.getElementById('subtitle').textContent=`SUBARU / ${picker.value.toUpperCase()} · 6MT`;
  document.getElementById('flat-car').src=`../../android_app/app/src/main/res/drawable-nodpi/brz_${picker.value}_hero.png`;
}
let retries=0;
const ready=setInterval(()=>{if(car.contentWindow.BrzVehicle){clearInterval(ready);apply();}else if(++retries>200)clearInterval(ready);},100);
picker.onchange=apply;
let vehiclePage=true;
const show3D=document.getElementById('show-3d');
show3D.onchange=()=>{
  lightStage.parentElement.hidden=!show3D.checked;
  apply();
  car.style.display=show3D.checked?'':'none';
  document.getElementById('flat-car').style.display=show3D.checked?'none':'block';
  car.contentWindow.BrzVehicle?.setActive(show3D.checked && vehiclePage);
};
document.getElementById('switch-page').onclick=()=>{
  vehiclePage=!vehiclePage;
  car.contentWindow.BrzVehicle?.setActive(vehiclePage && show3D.checked);
  document.getElementById('vehicle-page').style.display=vehiclePage?'':'none';
  document.getElementById('switch-page').textContent=vehiclePage?'模拟离开车辆页':'返回车辆页';
  const reads=car.contentWindow.performance.getEntriesByType('resource').filter(r=>r.name.endsWith('/vehicle.glb')).length;
  document.getElementById('cache-status').textContent=`本次预览模型读取：${reads} 次`;
};
document.getElementById('settings').onclick=()=>palette.showModal();
palette.querySelector('.close').onclick=()=>palette.close();
document.getElementById('satin').onchange=apply;
document.getElementById('show-plate').onchange=apply;
for(const [name,hex] of [['拉力蓝','#155dcc'],['珍珠白','#e7e9e8'],['烈焰红','#b91930'],['石墨灰','#565d66'],['曜石黑','#141a22'],['冰银','#a4b1bf'],['亮黄色','#ffd025'],['竞速黄','#ffd442']]){
  const b=document.createElement('button');b.textContent=name;b.dataset.color=hex;b.style.setProperty('--color',hex);b.onclick=()=>{color=hex;apply();};palette.querySelector('.colors').append(b);
}
