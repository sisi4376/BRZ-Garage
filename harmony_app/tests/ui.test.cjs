const {test}=require('node:test'),assert=require('node:assert/strict');
const fs=require('node:fs'),path=require('node:path'),vm=require('node:vm');
const root=path.join(__dirname,'../test-output');
const U=require(root+'/core/Ui'),P=require(root+'/core/AndroidPresentation');
test('production calendar selection refreshes its detail and clears only when its date disappears',()=>{
 const ts=require((process.env.DEVECO_HOME||'C:/Program Files/Huawei/DevEco Studio')+'/sdk/default/openharmony/ets/build-tools/ets-loader/node_modules/typescript');
 let source=fs.readFileSync(path.join(__dirname,'../entry/src/main/ets/components/CalendarHeatmap.ets'),'utf8').split('  build(){')[0]+'\n}';
 source=source.replace('@Component','').replace('export struct CalendarHeatmap','export class CalendarHeatmap')
  .replace(/@Prop @Watch\('refreshWeeks'\)/g,'').replace(/@State /g,'');
 const exports={};vm.runInNewContext(ts.transpileModule(source,{compilerOptions:{target:ts.ScriptTarget.ES2020,module:ts.ModuleKind.CommonJS}}).outputText,
  {exports,require:id=>id.endsWith('Ui')?U:P,CanvasRenderingContext2D:class{width=0;},RenderingContextSettings:class{}});
 const calendar=new exports.CalendarHeatmap(),messages=[];
 calendar.selected='2026-10-20';calendar.onSelect=value=>messages.push(value);
 calendar.weeks=[{cells:[{date:'2026-10-20',detail:'1 次 · 1.0 km'}]}];calendar.refreshWeeks();
 calendar.weeks=[{cells:[{date:'2026-10-20',detail:'1 次 · 2.5 km'}]}];calendar.refreshWeeks();
 assert.equal(calendar.selected,'2026-10-20');assert.deepEqual(messages,['1 次 · 1.0 km','1 次 · 2.5 km']);
 calendar.weeks=[];calendar.refreshWeeks();assert.equal(calendar.selected,'');assert.equal(messages.at(-1),'点击日期方格查看当天统计');
});
test('small accent text and filled controls remain readable on every shared light surface',()=>{
 for(const color of [...P.COLORS,...P.DAILY_COLORS,'#E08426','#2B8B6F','#7E8694']){
  for(const surface of ['#FFFFFF','#F7F8FB','#E8EBF1',P.soften(color)])assert.ok(U.contrast(U.readable(color),surface)>=4.5,color+' on '+surface);
 }
 assert.equal(U.readable('#181D27'),'#181D27');
});
test('summary and detail duration matches Android including seconds and durations exceeding one day',()=>{
 assert.equal(U.preciseDuration(59),'00:00:59');assert.equal(U.preciseDuration(3661),'01:01:01');assert.equal(U.preciseDuration(90061),'25:01:01');
});
test('low fuel indication follows Android 25 percent boundary and ignores unknown sensor readings',()=>{
 assert.equal(U.isLowFuel(24.99),true);assert.equal(U.isLowFuel(25),false);assert.equal(U.isLowFuel(null),false);assert.equal(U.isLowFuel(NaN),false);
});
test('calendar hit testing ignores labels and out-of-year cells and selects exact dates',()=>{
 const weeks=P.calendar([],2025);
 assert.equal(U.calendarHit(weeks,1,21),'');assert.equal(U.calendarHit(weeks,3,19),'');
 assert.equal(U.calendarHit(weeks,3,21),'');assert.equal(U.calendarHit(weeks,3,51),'2025-01-01');
 assert.equal(U.calendarHit(weeks,2+weeks.length*15+1,21),'');
});
test('calendar month labels follow the first valid date in each week and details retain seconds',()=>{
 const start=new Date(2025,0,1,12).getTime()/1000;
 const trip={flags:1,start_epoch_s:start,end_epoch_s:start+61,distance_m:1000,duration_s:61,fuel_ml:100};
 const invalid={...trip,end_epoch_s:start-1};
 assert.equal(P.summary([invalid]).days,0);
 const weeks=P.calendar([trip,invalid],2025);
 let previous='';for(const week of weeks){const first=week.cells.find(c=>c.date);assert.equal(week.label,first&&first.month!==previous?first.month:'');if(first)previous=first.month;}
 assert.ok(weeks.flatMap(w=>w.cells).find(c=>c.date==='2025-01-01').detail.includes('00:01:01'));
});
test('fuel interval labels identify exact records even when two fills share a date',()=>{
 const G=require(root+'/core/Garage');
 const records=[100,200,300].map((km,i)=>({transfer_id:'fill-'+i,draft:0,full_tank:1,litres:10,odometer_km:km,date_epoch_day:20000}));
 const points=G.fuelAnalysis(records);assert.deepEqual(points.map(p=>p.recordId),['fill-1','fill-2']);assert.equal(points[0].value,10);
});
function chart(){
 const ts=require((process.env.DEVECO_HOME||'C:/Program Files/Huawei/DevEco Studio')+'/sdk/default/openharmony/ets/build-tools/ets-loader/node_modules/typescript');
 let source=fs.readFileSync(path.join(__dirname,'../entry/src/main/ets/components/ReplicaChart.ets'),'utf8').split(' build(){')[0]+'\n}';
 source=source.replace('@Component','').replace('export struct ReplicaChart','export class ReplicaChart').replace(/@Prop @Watch\('draw'\)/g,'').replace(/@State /g,'');
 const log=[];const canvas=new Proxy({width:280,height:220},{get:(target,key)=>key in target?target[key]:(...args)=>{for(const a of args)if(typeof a==='number')assert.ok(Number.isFinite(a),key+' contains invalid coordinates');log.push([key,...args]);}});
 const exports={};vm.runInNewContext(ts.transpileModule(source,{compilerOptions:{target:ts.ScriptTarget.ES2020,module:ts.ModuleKind.CommonJS}}).outputText,{exports,require:id=>id.endsWith('Ui')?U:id.endsWith('AndroidPresentation')?P:{},CanvasRenderingContext2D:class{constructor(){return canvas;}},RenderingContextSettings:class{},Math});
 return {view:new exports.ReplicaChart(),log};
}
test('production statistics cards distinguish unknown from zero and rebuild updated metrics',()=>{
 const ts=require((process.env.DEVECO_HOME||'C:/Program Files/Huawei/DevEco Studio')+'/sdk/default/openharmony/ets/build-tools/ets-loader/node_modules/typescript');
 let source=fs.readFileSync(path.join(__dirname,'../entry/src/main/ets/components/StatisticsCard.ets'),'utf8').split('  build(){')[0]+'\n}';
 source=source.replace('@Component','').replace('export struct StatisticsCard','export class StatisticsCard').replace(/@Prop /g,'');
 const exports={};vm.runInNewContext(ts.transpileModule(source,{compilerOptions:{target:ts.ScriptTarget.ES2020,module:ts.ModuleKind.CommonJS}}).outputText,{exports,require:id=>id.endsWith('Ui')?U:P});
 const card=new exports.StatisticsCard();assert.equal(card.items()[0].value,'—');card.values=[0,0,0];assert.equal(card.items()[0].value,'0.0 km');assert.equal(card.items()[2].hint,'消耗 0.00 L');
 card.values=[10000,3600,800];assert.equal(card.items()[0].value,'10.0 km');assert.equal(card.items()[2].value,'8.0 L/100km');
});
test('production fuel chart renders an average-only cache without indexing nonexistent points',()=>{
 const {view,log}=chart();view.average=8.93;view.draw();assert.ok(view.labels.some(x=>x.text==='历史均值 8.93'));
 assert.ok(!view.labels.some(x=>x.text.includes('至少录入')));
});
test('production charts handle empty, long Unicode labels, single points and rounded stacked bars',()=>{
 const {view,log}=chart();view.draw();view.points=[{label:'2026-10-08',value:8.5,detail:''}];view.draw();
 view.kind='cost';view.months=[{label:'2026-10',fuel:300,maintenance:100,daily:50,total:450}];view.draw();
 assert.ok(log.some(x=>x[0]==='arcTo'));assert.ok(view.labels.some(x=>x.text==='10月'));
 view.kind='daily';view.points=[{label:'车辆洗护🧼',value:42,detail:''}];view.draw();
 assert.ok(view.description().includes('车辆洗护🧼'));
});

test('production trip detail keeps local date and exact time visible on separate lines',()=>{
 const source=fs.readFileSync(path.join(__dirname,'../entry/src/main/ets/pages/Index.ets'),'utf8');
 const formatBody=source.match(/private detailedTime\(seconds:number\):string \{([^\n]+)\}/)[1];
 const formatter=vm.runInNewContext('(seconds)=>{'+formatBody.replace(/:number/g,'')+'}',{Date,timeText:P.timeText});
 const start=new Date(2026,9,8,23,58,47),end=new Date(2026,9,9,0,12,9);
 const values=[formatter(start.getTime()/1000),formatter(end.getTime()/1000)];
 assert.deepEqual(values,['2026-10-08\n23:58:47','2026-10-09\n00:12:09']);
 // Exercise the production getter and modifier chain with both plain and live labels.
 const resolveLabel=vm.runInNewContext('(value)=>{'+source.match(/function resolveLabel\(value: DisplayText\): string \{([^}]+)\}/)[1]+'}');
 let current='old';
 const read=()=>current;
 assert.equal(resolveLabel(read),'old');current='updated';assert.equal(resolveLabel(read),'updated');
 const metric=source.slice(source.indexOf('@Builder private metricBox('),source.indexOf('@Builder private metricPair('));
 const chain=metric.match(/Text\(resolveLabel\(value\)\)[^;]+;/)[0];
 for(const value of [...values,'8.2 L/100km']){
  const attributes={};let view;
  view=new Proxy({},{get:(_,key)=>(arg)=>{attributes[key]=arg;return view;}});
  vm.runInNewContext(chain,{resolveLabel,value:value.includes('\n')?()=>value:value,color:'#181D27',readable:U.readable,FontWeight:{Medium:500},TextHeightAdaptivePolicy:{MIN_FONT_SIZE_FIRST:0},Text:()=>view});
  assert.equal(attributes.maxLines,value.includes('\n')?2:1);
  assert.ok(attributes.maxLines>=value.split('\n').length);
 }
});

test('home current detail preserves extrema and falls back to epoch minus duration',()=>{
 const ts=require((process.env.DEVECO_HOME||'C:/Program Files/Huawei/DevEco Studio')+'/sdk/default/openharmony/ets/build-tools/ets-loader/node_modules/typescript');
 const source=fs.readFileSync(path.join(__dirname,'../entry/src/main/ets/pages/Index.ets'),'utf8');
 const method=source.slice(source.indexOf('  private showCurrent():'),source.indexOf('  private fuelPercent():'));
 const vehicle={currentStart:0,epoch:1780000060,currentDuration:60,currentDistance:1000,currentFuel:100,maxSpeed:120,maxRpm:5000,maxAccel:120,maxDecel:-200};
 const exports={};vm.runInNewContext(ts.transpileModule('export class Detail { '+method+' }',{compilerOptions:{target:ts.ScriptTarget.ES2020,module:ts.ModuleKind.CommonJS}}).outputText,{exports,repository:{vehicle:()=>vehicle},Math});
 const page=new exports.Detail();page.gauge=()=> 'AA:BB:CC:DD:EE:01';page.navigate=route=>page.route=route;
 page.showCurrent();assert.equal(page.selected.start_epoch_s,1780000000);assert.equal(page.selected.max_speed_kmh,120);assert.equal(page.selected.max_rpm,5000);assert.equal(page.selected.max_decel_x100,-200);assert.equal(page.selectedTable,'trips');assert.equal(page.route,'trip');
});

test('ledger swipe uses Android travel, direction, velocity and end stops',()=>{
 assert.equal(U.ledgerSwipeTarget(1,-79,0,500),1);
 assert.equal(U.ledgerSwipeTarget(1,-80,66,500),1);
 assert.equal(U.ledgerSwipeTarget(1,90,10,249),1);
 assert.equal(U.ledgerSwipeTarget(1,-80,64,-250),2);
 assert.equal(U.ledgerSwipeTarget(3,-99,0,-300),3);
 assert.equal(U.ledgerSwipeTarget(0,99,0,300),0);
 assert.equal(U.sampleTimeText(new Date(2026,5,2,1,23,45).getTime()),'06-02 01:23:45');
});

test('settings groups, destinations, app and trip switches follow the Android activity',()=>{
 const source=process.env.BRZ_ANDROID_REFERENCE_ROOT||path.resolve(__dirname,'../..');
 const android=fs.readFileSync(path.join(source,'android_app/app/src/main/java/com/brz/gauge/trips/MainActivity.kt'),'utf8');
 const ark=fs.readFileSync(path.join(__dirname,'../entry/src/main/ets/pages/Index.ets'),'utf8');
 const block=(text,marker)=>{const i=text.indexOf(marker);assert.notEqual(i,-1,marker);return text.slice(i).split(/\r?\n    ? ?\}/)[0];};
 const builders=name=>ark.split('@Builder private '+name+'(')[1].split(/\r?\n  \}/)[0];
 const titles=(text,re)=>[...text.matchAll(re)].map(match=>match[1]);
 for(const [kt,ets] of [['settings','settings'],['tripSettingsPage','tripSettings'],['appSettingsPage','appSettings']]){
   const expected=titles(block(android,'private fun '+kt+'()'),/settings(?:List|Switch)Row\(SettingsIconView\.Icon\.\w+,\s*"([^"]+)"/g);
   const actual=titles(builders(ets),/this\.(?:list|switch)Row\('[^']+',\s*'([^']+)'/g);
   assert.ok(expected.length>=4);assert.deepEqual(actual,expected);
 }
 const routes=titles(builders('settings'),/this\.openRoute\('([^']+)'\)/g);
 assert.deepEqual(routes,['vehicle','gauge','tripSettings','appSettings','feedback','legal']);
 for(const route of routes)assert.ok(builders('content').includes("this.route==='"+route+"'"));
 assert.match(builders('gaugePage'),/我的仪表[\s\S]*openRoute\('binding'\)[\s\S]*仪表固件更新[\s\S]*openRoute\('firmware'\)/);
 assert.match(builders('vehicleSettings'),/首页车辆名称[\s\S]*首页车牌[\s\S]*vehicle3DRow[\s\S]*显示车辆里程[\s\S]*手动里程校准/);
 const labels=android.match(/val sectionTitles = if \(refinedAccounting\) listOf\(([^)]+)\)/)[1];
 assert.deepEqual(require(root+'/core/Ledger').ledgerTabs(true),JSON.parse('['+labels+']'));
});

test('history retains old gauges while overview, calendar and live driving remain vehicle-specific',()=>{
 const start=Math.floor(new Date(2025,5,10,12).getTime()/1000);
 const previous=Math.floor(new Date(2024,1,1,12).getTime()/1000);
 const current={device_id:'new',trip_id:4,flags:1,start_epoch_s:start,end_epoch_s:start+60,distance_m:700,duration_s:60,fuel_ml:80};
 const old={...current,device_id:'old',trip_id:9,start_epoch_s:previous,end_epoch_s:previous+60,distance_m:50000};
 const lost={...current,trip_id:3,flags:1,end_epoch_s:start-20,distance_m:300};
 const live={epoch:start+180,currentStart:start+120,currentDistance:500,currentDuration:60,currentFuel:90};
 const records=[current,old,lost];
 const view=P.drivingView(records,'new',live,false);
 assert.deepEqual(view.list.map(r=>r.trip_id),[0,9,4,3]);
 assert.deepEqual(view.vehicle.map(r=>r.trip_id),[0,4,3]);
 assert.deepEqual(view.years,[2025]);assert.equal(view.complete,2);
 assert.deepEqual(view.months,{'2025-06':2,'2024-02':1,'时间未知':1});
 assert.equal(view.totals.distance,1500);assert.equal(view.totals.days,1);
 assert.equal(P.drivingView(records,'new',live,true).totals.distance,1000);
 assert.equal(P.drivingView(records,'old',null,false).totals.distance,50000);
 assert.deepEqual(records.map(r=>r.trip_id),[4,9,3]);
});
