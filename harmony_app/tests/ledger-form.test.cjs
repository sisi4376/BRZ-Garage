const {test}=require('node:test'),assert=require('node:assert/strict'),fs=require('node:fs');
const G=require('../test-output/core/Garage'),R=require('../test-output/core/Registration');
function ledgerMethod(name,bindings={}){
 const ts=require((process.env.DEVECO_HOME||'C:/Program Files/Huawei/DevEco Studio')+'/sdk/default/openharmony/ets/build-tools/ets-loader/node_modules/typescript');
 const source=fs.readFileSync(require('node:path').join(__dirname,'../entry/src/main/ets/pages/Index.ets'),'utf8');
 const start=source.indexOf('  private '+name+'(');
 assert.notEqual(start,-1);
 const end=source.indexOf('\n  }',start);
 const js=ts.transpileModule('class Form { '+source.slice(start,end+4)+' }',{compilerOptions:{target:ts.ScriptTarget.ES2020}}).outputText;
 const args={dayText:G.dayText,parseDay:G.parseDay,annualInsuranceEnd:R.annualInsuranceEnd,monthEnd:R.monthEnd,...bindings};
 return new Function(...Object.keys(args),js+';return Form.prototype.'+name+';')(...Object.values(args));
}
test('only insurance dates follow one-year auto end, including clearing and manual override',()=>{
 const pick=ledgerMethod('datePicked'),{context,values}=form();
 context.insuranceAutoEnd=true;
 values.ledger_kind='inspection';values.due_epoch_day='2028-10-31';
 pick.call(context,'start_epoch_day','2021-10-04');assert.equal(values.due_epoch_day,'2028-10-31');
 values.ledger_kind='insurance';pick.call(context,'start_epoch_day','2024-02-29');
 assert.equal(values.due_epoch_day,'2025-02-27');
 pick.call(context,'start_epoch_day','');assert.equal(values.due_epoch_day,'');
 pick.call(context,'due_epoch_day','2027-03-17');pick.call(context,'start_epoch_day','2026-06-06');
 assert.equal(values.due_epoch_day,'2027-03-17');
});
test('deadline progress shows valid policies only and clamps expired and future dates',()=>{
 const progress=ledgerMethod('deadlineProgress',{today:()=>G.dayText(20500),ledgerSection:require('../test-output/core/Ledger').ledgerSection});
 const policy={record:{ledger_kind:'insurance',start_epoch_day:20400},due:20600};
 assert.equal(progress(policy),.5);
 assert.equal(progress({...policy,due:20499}),1);
 assert.equal(progress({...policy,due:null}),-1);
 assert.equal(progress({...policy,record:{...policy.record,start_epoch_day:20510}}),0);
 assert.equal(progress({...policy,record:{...policy.record,ledger_kind:'inspection'}}),-1);
});
test('yearly percentages handle small fractional amounts, zero spending and refined asset categories',()=>{
 const slices=ledgerMethod('statisticsCategories'),context={statisticsLabels:()=>['加油','固定开销','日常','资产']};
 const values=slices.call(context,{fuel:.2,fixed:.05,daily:0,assets:.25,total:.5});
 assert.deepEqual(values.map(v=>v.detail),['40%','10%','0%','50%']);
 assert.deepEqual(slices.call(context,{fuel:0,fixed:0,daily:0,assets:0,total:0}).map(v=>v.detail),['0%','0%','0%','0%']);
});
test('fixed expense forms do not carry maintenance mileage and retain pre-binding policy identity on renewal',()=>{
 const L=require('../test-output/core/Ledger'),{context,values}=form();
 context.refinedAccounting=true;
 context.edit=()=>{values.odometer='15000';values.maintenance='2'};
 context.ledgerEdit=ledgerMethod('ledgerEdit',{ledgerSection:L.ledgerSection});
 const record={device_id:'local',transfer_id:'policy',ledger_kind:'insurance',item_name:'商业险',party:'承保公司',due_epoch_day:G.parseDay('2026-11-14')};
 context.ledgerHistory=()=>[record];
 const renew=ledgerMethod('renewLedger',{ledgerSection:L.ledgerSection});
 renew.call(context,{profile:false,record:{...record,device_id:'AA:BB:CC:DD:EE:01'}});
 assert.equal(values.odometer,'');assert.equal(values.maintenance,'');
 assert.equal(context.renewalDevice,'local');assert.equal(context.insuranceLinked,false);
 assert.equal(values.start_epoch_day,'2026-11-15');assert.equal(values.due_epoch_day,'2027-11-14');
 assert.equal(values.item_name,'商业险');assert.equal(values.party,'承保公司');
});
test('inspection form reads registered dates and keeps its effective date independent of insurance',()=>{
 const {context,values}=form();
 context.edit=()=>{};context.gauge=()=>'local';
 const edit=ledgerMethod('ledgerEdit',{registration:()=>({registeredDay:G.parseDay('2022-02-18'),inspectionDueDay:G.parseDay('2028-02-29')})});
 edit.call(context,'inspection');
 assert.equal(values.start_epoch_day,'2022-02-18');assert.equal(values.due_epoch_day,'2028-02-29');
 assert.equal(context.insuranceLinked,false);assert.equal(context.insuranceAutoEnd,false);
});
// Execute the production form transition method, without replacing its date logic.
function form(){
 const text=fs.readFileSync(require('node:path').join(__dirname,'../entry/src/main/ets/pages/Index.ets'),'utf8');
 const start=text.indexOf('  private ledgerTitleChanged'),end=text.indexOf('  private editMaintenance',start);
 const source=text.slice(start,end).replace('private ledgerTitleChanged(title:string):void','function change(title)');
 const change=new Function('dayText','annualInsuranceEnd','parseDay',source+';return change;')(G.dayText,R.annualInsuranceEnd,G.parseDay);
 const values={title:'停车',ledger_kind:'daily',date:'2026-11-05',income:'0',start_epoch_day:'',due_epoch_day:''};
 return {values,change,context:{selected:null,insuranceInitialized:false,ordinaryStart:'',ordinaryDue:'',insuranceDraftStart:'',insuranceDraftDue:'',fieldValue:key=>values[key]||'',setField:(key,value)=>values[key]=value}};
}
test('basic insurance selection exposes date fields, restores ordinary dates and preserves explicit clearing',()=>{
 const {values,change,context}=form();change.call(context,'保险');assert.equal(values.ledger_kind,'insurance');assert.equal(values.start_epoch_day,'2026-11-05');assert.equal(values.due_epoch_day,'2027-11-04');assert.equal(context.ledgerMore,true);
 values.start_epoch_day='';values.due_epoch_day='';change.call(context,'停车');assert.equal(values.start_epoch_day,'');change.call(context,'保险');assert.equal(values.start_epoch_day,'');assert.equal(values.due_epoch_day,'');
});
test('ordinary legacy optional dates survive repeated category switches',()=>{
 const {values,change,context}=form();values.start_epoch_day='2020-01-01';values.due_epoch_day='2028-10-31';change.call(context,'保险');values.due_epoch_day='2027-01-01';change.call(context,'证件手续');assert.equal(values.due_epoch_day,'2028-10-31');change.call(context,'保险');assert.equal(values.due_epoch_day,'2027-01-01');
});

test('refined daily lists retain imported unknown categories while fixed items stay in their own pages',()=>{
 const ts=require((process.env.DEVECO_HOME||'C:/Program Files/Huawei/DevEco Studio')+'/sdk/default/openharmony/ets/build-tools/ets-loader/node_modules/typescript');
 const source=fs.readFileSync(require('node:path').join(__dirname,'../entry/src/main/ets/pages/Index.ets'),'utf8');
 const a=source.indexOf('  private dailyLedgerRows'),b=source.indexOf('  @Builder private dailyBreakdown',a);
 const js=ts.transpileModule(source.slice(a,b).replace('private dailyLedgerRows','function dailyLedgerRows'),{compilerOptions:{target:ts.ScriptTarget.ES2020}}).outputText;
 const select=new Function('dayText','ledgerSection',js+';return dailyLedgerRows;')(G.dayText,require('../test-output/core/Ledger').ledgerSection);
 const rows=[{date_epoch_day:G.parseDay('2026-01-01'),category:2,income:0,title:'旧版自定义',ledger_kind:'custom_old'}, {date_epoch_day:G.parseDay('2026-01-01'),category:2,income:0,title:'保险',ledger_kind:'insurance'}];
 assert.deepEqual(select.call({rows:()=>rows,ledgerYear:'2026',refinedAccounting:true},false),[rows[0]]);
});
