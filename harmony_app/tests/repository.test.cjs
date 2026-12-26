const {test}=require('node:test');
const assert=require('node:assert/strict');
const fs=require('node:fs'),path=require('node:path'),vm=require('node:vm'),crypto=require('node:crypto'),zlib=require('node:zlib');
const {DatabaseSync}=require('node:sqlite');
const root=path.join(__dirname,'../test-output');
const ts=require((process.env.DEVECO_HOME||'C:/Program Files/Huawei/DevEco Studio')+'/sdk/default/openharmony/ets/build-tools/ets-loader/node_modules/typescript');
const M=require(root+'/core/Models'),A=require(root+'/core/Archive');
const gauge='AA:BB:CC:DD:EE:01';
const runtime={sha256:async b=>crypto.createHash('sha256').update(b).digest('hex'),inflateRaw:async(b,n)=>new Uint8Array(zlib.inflateRawSync(b,{maxOutputLength:n+1}))};
function harness(name){
 const folder=path.join(root,'repository-'+name);fs.mkdirSync(folder,{recursive:true});
 const database=new DatabaseSync(':memory:');let failAt=0,steps=0;
 const db={executeSql:async(sql,args=[])=>{steps++;if(failAt&&steps===failAt)throw Error('injected disk failure');database.prepare(sql).run(...args);},
  querySql:async(sql,args=[])=>{const result=database.prepare(sql).all(...args);let index=-1;return{goToFirstRow:()=>{index=0;return result.length>0;},goToNextRow:()=>++index<result.length,getString:i=>Object.values(result[index])[i],close:()=>{}};},
  batchInsert:async(table,rows)=>{for(const row of rows){steps++;if(failAt&&steps===failAt)throw Error('injected disk failure');const keys=Object.keys(row);database.prepare('INSERT INTO '+table+'('+keys.join(',')+') VALUES('+keys.map(()=>'?').join(',')+')').run(...Object.values(row));}return rows.length;},
  beginTransaction:()=>database.exec('BEGIN'),commit:()=>database.exec('COMMIT'),rollBack:()=>database.exec('ROLLBACK')};
 const exports={};
 const source=fs.readFileSync(path.join(__dirname,'../entry/src/main/ets/platform/Repository.ets'),'utf8');
 const js=ts.transpileModule(source,{compilerOptions:{target:ts.ScriptTarget.ES2020,module:ts.ModuleKind.CommonJS}}).outputText;
 const requireMock=id=>id==='@kit.ArkData'?{relationalStore:{SecurityLevel:{S1:1},getRdbStore:async()=>db}}:
 id==='./ArchiveRuntime'?{HarmonyArchiveRuntime:class{sha256=runtime.sha256;inflateRaw=runtime.inflateRaw;},listBackupFiles:p=>fs.readdirSync(p).filter(n=>/^before-import-[0-9]+-[0-9a-f]+\.zip$/.test(n)).sort().reverse().map(n=>path.join(p,n)),readFile:p=>new Uint8Array(fs.readFileSync(p)),writeFile:(p,b)=>fs.writeFileSync(p,b)}:
 id.startsWith('../core/')?require(root+'/core/'+id.split('/').pop()):{};
 vm.runInNewContext(js,{exports,require:requireMock,console,Set,Map,JSON,Date,Error,Number,Uint8Array});
 return {Repository:exports.Repository,context:{filesDir:folder},inject:()=>{steps=0;failAt=3;},reset:()=>failAt=0,
  seedMeta:m=>database.prepare('INSERT OR REPLACE INTO local_state(id,payload) VALUES(1,?)').run(JSON.stringify(m))};
}
test('legacy local metadata without later cache fields exports and backs up successfully',async()=>{
 const h=harness('legacy-meta'),initial=new h.Repository();await initial.open(h.context);
 h.seedMeta({binding:'',archiveGauge:gauge,consent:false,cursors:{},lastSync:0,backup:'',automatic:false});
 const repo=new h.Repository();await repo.open(h.context);
 const exported=await A.decodeArchive(await A.encodeArchive(repo.snapshot(),runtime),runtime);
 assert.equal(exported.devices[gauge].last_fuel_percent,null);
 assert.equal(exported.devices[gauge].last_fuel_at,0);
 assert.equal(exported.devices[gauge].vehicle_at,0);
 await repo.importData(exported,true);
 assert.equal((await A.decodeArchive(new Uint8Array(fs.readFileSync(repo.backupPath())),runtime)).gauge,gauge);
});
function trip(id=1){return {device_id:gauge,trip_id:id,start_epoch_s:1780000000,end_epoch_s:1780000060,duration_s:60,distance_m:1000,fuel_ml:100,avg_l100_x100:1000,flags:1,time_revised:0,data_revised:0,max_speed_kmh:null,max_rpm:null,max_accel_x100:null,max_decel_x100:null,poll_requested:0,poll_received:0};}
test('current-trip archive marker commits atomically, survives deletion/restart and allows a new trip',async()=>{
 const h=harness('current-driving'),repo=new h.Repository();await repo.open(h.context);await repo.agree();await repo.bind(gauge);
 const v={epoch:1780000060,uptime:600,currentStart:1780000000,currentDistance:1000,currentDuration:60,currentFuel:100,
  totalDistance:10000,totalDuration:600,totalFuel:1000,fuelPercent:50,rpm:800,speed:0,average:10};
 await repo.cacheVehicle(v);assert.equal(repo.currentTripSnapshotArchived(),false);
 h.inject();await assert.rejects(repo.commitTrips(gauge,[trip()],1));h.reset();
 assert.equal(repo.currentTripSnapshotArchived(),false);assert.equal(repo.snapshot().tables.trips.length,0);
 await repo.commitTrips(gauge,[trip()],1);assert.equal(repo.currentTripSnapshotArchived(),true);
 await repo.edit(s=>{s.tables.trips=[];s.tables.deleted_trips=[{device_id:gauge,trip_id:1,deleted_at_s:1780000070}];});
 const reopened=new h.Repository();await reopened.open(h.context);
 assert.equal(reopened.currentTripSnapshotArchived(),true);assert.equal(reopened.snapshot().tables.trips.length,0);
 await reopened.cacheVehicle({...v,currentStart:1780001000,epoch:1780001060});
 assert.equal(reopened.currentTripSnapshotArchived(),false);
 assert.equal(reopened.snapshot().tables.trips.length,0);
 assert.equal(JSON.stringify(reopened.snapshot()).includes('archivedVehicles'),false);
});
const normalize=x=>JSON.parse(JSON.stringify(x));
test('production repository persists trips and cursor atomically, rolls back injected write failure',async()=>{
 const h=harness('atomic'),repo=new h.Repository();await repo.open(h.context);await repo.agree();await repo.bind(gauge);
 await repo.commitTrips(gauge,[trip()],1);assert.equal(repo.cursor(gauge),1);
 h.inject();await assert.rejects(repo.commitTrips(gauge,[trip(2)],2));h.reset();
 assert.equal(repo.cursor(gauge),1);
 const reopened=new h.Repository();await reopened.open(h.context);
 assert.equal(reopened.cursor(gauge),1);assert.equal(reopened.snapshot().tables.trips.length,1);assert.equal(reopened.consent(),true);assert.equal(reopened.binding(),gauge);
});
test('history overflow survives restart, a later clean sync and archive migration only after a successful commit',async()=>{
 const h=harness('overflow'),repo=new h.Repository();await repo.open(h.context);await repo.bind(gauge);
 const key='overflow_'+gauge;
 h.inject();await assert.rejects(repo.commitTrips(gauge,[trip(3)],3,true));h.reset();
 assert.equal(repo.snapshot().preferences[key],undefined);
 await repo.commitTrips(gauge,[trip(3)],3,true);
 await repo.commitTrips(gauge,[trip(4)],4,false);
 const reopened=new h.Repository();await reopened.open(h.context);
 const pack=await A.decodeArchive(await A.encodeArchive(reopened.snapshot(),runtime),runtime);
 const h2=harness('overflow-target'),target=new h2.Repository();await target.open(h2.context);await target.importData(pack,false);
 assert.deepEqual(normalize(target.snapshot().preferences[key]),{type:'boolean',value:true});
});
test('production import backs up before merge, retains tombstones and does not transfer pairing',async()=>{
 const h=harness('import'),repo=new h.Repository();await repo.open(h.context);await repo.commitTrips(gauge,[trip()],1);
 const incoming=M.emptySnapshot(gauge);incoming.tables.deleted_trips=[{device_id:gauge,trip_id:1,deleted_at_s:1780000010}];
 await repo.importData(incoming,true);assert.equal(repo.binding(),'');assert.equal(repo.cursor(gauge),0);
 const backup=await A.decodeArchive(new Uint8Array(fs.readFileSync(repo.backupPath())),runtime);assert.equal(backup.tables.trips.length,1);
 await repo.commitTrips(gauge,[trip()],1);assert.equal(repo.snapshot().tables.trips.length,0);
 const reopened=new h.Repository();await reopened.open(h.context);assert.equal(reopened.snapshot().tables.deleted_trips.length,1);assert.equal(reopened.snapshot().gauge,gauge);
});
test('v3 import persists and hydrates Android dashboard, firmware and appearance data',async()=>{
 const h=harness('v3-device'),repo=new h.Repository();await repo.open(h.context);
 const incoming=await A.decodeArchive(new Uint8Array(fs.readFileSync(root+'/android.zip')),runtime);
 await repo.importData(incoming,true);assert.equal(repo.binding(),'');assert.equal(repo.vehicle().totalDistance,456789);
 assert.equal(repo.snapshot().devices[gauge].firmware_version,'2.6.0');
 assert.equal(repo.snapshot().preferences['appearance.ZD8_finish'].value,'satin');
 const reopened=new h.Repository();await reopened.open(h.context);assert.equal(reopened.vehicle().fuelPercent,62.5);
 assert.equal(reopened.snapshot().devices[gauge].vehicle_max_decel,-92);
});
test('production database handles archive larger than one query buffer through paged records',async()=>{
 const h=harness('large'),repo=new h.Repository();await repo.open(h.context);
 const rows=Array.from({length:8000},(_,i)=>trip(i+1));await repo.commitTrips(gauge,rows,8000);
 const reopened=new h.Repository();await reopened.open(h.context);
 assert.equal(reopened.snapshot().tables.trips.length,8000);assert.equal(reopened.cursor(gauge),8000);
});
test('failed merge rolls back local data and retains a readable on-disk backup',async()=>{
 const h=harness('failed-merge'),repo=new h.Repository();await repo.open(h.context);await repo.commitTrips(gauge,[trip()],1);
 const incoming=M.emptySnapshot(gauge);incoming.tables.trips=[trip(2)];
 h.inject();await assert.rejects(repo.importData(incoming,true));h.reset();
 assert.equal(repo.snapshot().tables.trips.length,1);
 const reopened=new h.Repository();await reopened.open(h.context);assert.equal(reopened.snapshot().tables.trips.length,1);assert.equal(reopened.cursor(gauge),1);
 const backups=fs.readdirSync(h.context.filesDir).filter(n=>n.endsWith('.zip'));assert.ok(backups.length);
 const backup=await A.decodeArchive(new Uint8Array(fs.readFileSync(path.join(h.context.filesDir,backups.at(-1)))),runtime);assert.equal(backup.tables.trips.length,1);
});

test('editable repository rolls back invalid edits and serializes live metadata with content',async()=>{
 const h=harness('edit'),repo=new h.Repository();await repo.open(h.context);await repo.commitTrips(gauge,[trip()],1);
 await assert.rejects(repo.edit(s=>{s.tables.trips[0].distance_m=-1;}));assert.equal(repo.snapshot().tables.trips[0].distance_m,1000);
 await Promise.all([repo.setAutomatic(true),repo.cacheVehicle({epoch:1780000000,uptime:10,fuelPercent:null,currentDistance:0,currentDuration:0,currentFuel:0,totalDistance:50000,totalDuration:1000,totalFuel:4000,rpm:null,speed:null,average:8,currentStart:0}),repo.edit(s=>{s.tables.trips[0].distance_m=1200;s.tables.trips[0].data_revised=1;})]);
 const reopened=new h.Repository();await reopened.open(h.context);assert.equal(reopened.automatic(),true);assert.equal(reopened.vehicle().totalDistance,50000);assert.equal(reopened.snapshot().tables.trips[0].distance_m,1200);
});
test('pending settings remain private, persist across reopen and clear when binding changes',async()=>{
 const h=harness('pending'),repo=new h.Repository();await repo.open(h.context);await repo.bind(gauge);await repo.queueSetting('display',false);await repo.queueSetting('profile',1);await repo.setRefinedHome(false);
 const reopened=new h.Repository();await reopened.open(h.context);assert.equal(reopened.pendingDisplay(),false);assert.equal(reopened.pendingProfile(),1);assert.equal(reopened.refinedHome(),false);assert.equal(reopened.snapshot().preferences.refined_home_ui.value,false);assert.equal(reopened.groupedSettings(),true);assert.equal(reopened.snapshot().preferences.grouped_settings_ui,undefined);assert.equal(Object.keys(reopened.snapshot().preferences).some(k=>k.startsWith('pending')),false);
 await reopened.bind('AA:BB:CC:DD:EE:02');assert.equal(reopened.pendingProfile(),null);assert.equal(reopened.pendingDisplay(),null);
});

test('backup history exposes all saved packages including failed imports, preserving restorable records',async()=>{
 const h=harness('backup-history'),repo=new h.Repository();await repo.open(h.context);const existing=repo.backupPaths().length;await repo.commitTrips(gauge,[trip()],1);
 await repo.importData(M.emptySnapshot(gauge),false);await repo.importData(M.emptySnapshot(gauge),false);
 h.inject();await assert.rejects(repo.importData(M.emptySnapshot(gauge),false));h.reset();
 const reopened=new h.Repository();await reopened.open(h.context);assert.equal(reopened.backupPaths().length,existing+3);
 for(const file of reopened.backupPaths()){const backup=await A.decodeArchive(new Uint8Array(fs.readFileSync(file)),runtime);assert.equal(backup.tables.trips.length,1);}
});

test('layout preferences import, conflict selection, re-export and reopen stay aligned',async()=>{
 const h=harness('layout-parity'),repo=new h.Repository();await repo.open(h.context);
 await repo.setRefinedHome(false);await repo.setGroupedSettings(false);
 const incoming=M.emptySnapshot(gauge);incoming.preferences={refined_home_ui:{type:'boolean',value:true},grouped_settings_ui:{type:'boolean',value:true}};
 await repo.importData(incoming,false);assert.equal(repo.refinedHome(),false);assert.equal(repo.groupedSettings(),false);
 await repo.importData(incoming,true);
 const reopened=new h.Repository();await reopened.open(h.context);
 assert.equal(reopened.refinedHome(),true);assert.equal(reopened.groupedSettings(),true);
 assert.equal(reopened.snapshot().preferences.refined_home_ui.value,true);
 await reopened.setRefinedHome(false);incoming.preferences.refined_home_ui.value=null;
 await reopened.importData(incoming,true);assert.equal(reopened.refinedHome(),true);
});

test('unbound multi-gauge imports never project another gauge cache onto the active archive gauge',async()=>{
 const h=harness('multi-gauge-cache'),repo=new h.Repository();await repo.open(h.context);
 const a=await A.decodeArchive(new Uint8Array(fs.readFileSync(root+'/android.zip')),runtime),b=M.cloneSnapshot(a);
 const other='AA:BB:CC:DD:EE:02';b.gauge=other;b.tables=M.emptySnapshot().tables;b.preferences={};
 b.devices={[other]:{...a.devices[gauge],vehicle_total_distance:1234567,vehicle_at:Number(a.devices[gauge].vehicle_at)+10000}};
 await repo.importData(a,true);await repo.importData(b,true);
 assert.equal(repo.snapshot().gauge,gauge);assert.equal(repo.vehicle().totalDistance,456789);
 assert.equal(repo.snapshot().devices[gauge].vehicle_total_distance,456789);
 assert.equal(repo.snapshot().devices[other].vehicle_total_distance,1234567);
 await repo.bind(other);assert.equal(repo.vehicle().totalDistance,1234567);
 await repo.bind(gauge);assert.equal(repo.vehicle().totalDistance,456789);
 const reopened=new h.Repository();await reopened.open(h.context);assert.equal(reopened.vehicle().totalDistance,456789);
});

test('unbinding preserves the same offline dashboard before and after restart without leaking it to another gauge',async()=>{
 const h=harness('unbind-offline'),repo=new h.Repository();await repo.open(h.context);
 await repo.bind('C2:00:00:00:00:02',gauge);await repo.setAutomatic(true);await repo.queueSetting('profile',1);
 await repo.cacheVehicle({...vehicle,fuelPercent:57,fuelSequence:19});
 await repo.cacheRefuelLive(fuelWindow([fuelRow(1)],4).meta);
 const previous=normalize(repo.snapshot().devices[gauge]);
 await repo.unbind();
 const reopened=new h.Repository();await reopened.open(h.context);
 for(const offline of [repo,reopened]){
   assert.equal(offline.binding(),'');assert.equal(offline.radioAddress(),'');assert.equal(offline.automatic(),false);
   assert.equal(offline.pendingProfile(),null);assert.equal(offline.snapshot().gauge,gauge);
   assert.equal(offline.vehicle().totalDistance,vehicle.totalDistance);assert.equal(offline.vehicle().fuelPercent,57);
   assert.equal(offline.refuelLive().distance,10);
   assert.deepEqual(normalize(offline.snapshot().devices[gauge]),previous);
 }
 await reopened.bind('AA:BB:CC:DD:EE:02');
 assert.equal(reopened.vehicle(),null);assert.equal(reopened.refuelLive(),null);
 await reopened.bind(gauge);assert.equal(reopened.vehicle().fuelPercent,57);
});

test('live vehicle peaks and cache groups persist in exports after restarting',async()=>{
 const h=harness('live-cache-parity'),repo=new h.Repository();await repo.open(h.context);await repo.bind(gauge);
 await repo.cacheVehicle({epoch:1780000000,uptime:100,fuelPercent:62.5,currentDistance:12000,currentDuration:900,currentFuel:1250,
  totalDistance:456789,totalDuration:32100,totalFuel:38500,rpm:2500,speed:88,average:8.2,currentStart:1779999100,
  maxSpeed:165,maxRpm:7200,maxAccel:135,maxDecel:-92,fuelSequence:77});
 await repo.cacheDevice(gauge,{firmware_version:'4.0.3',firmware_at:Date.now(),time_at:Date.now(),time_verified:true,gauge_settings_data:'AQIDBA==',gauge_settings_at:Date.now()});
 const reopened=new h.Repository();await reopened.open(h.context);const d=reopened.snapshot().devices[gauge];
 assert.equal(d.vehicle_max_speed,165);assert.equal(d.vehicle_max_rpm,7200);assert.equal(d.vehicle_max_accel,135);assert.equal(d.vehicle_max_decel,-92);
 assert.equal(d.vehicle_fuel_sequence,77);assert.equal(d.last_fuel_sequence,77);assert.equal(d.firmware_version,'4.0.3');assert.equal(d.time_verified,true);
 const exported=await A.decodeArchive(await A.encodeArchive(reopened.snapshot(),runtime),runtime);assert.deepEqual(normalize(exported.devices[gauge]),normalize(d));
 reopened.state.createdAt=1;assert.ok(reopened.snapshot().createdAt>1);
});


test('fresh-phone ZIP migration restores visible home, calibrated mileage and both expense categories across restart and re-export',async()=>{
 const G=require(root+'/core/Garage'),P=require(root+'/core/AndroidPresentation'),H=require(root+'/core/Home'),T=require(root+'/core/Transfer'),K=require(root+'/core/Maintenance');
 const source=await A.decodeArchive(new Uint8Array(fs.readFileSync(root+'/android.zip')),runtime);
 source.preferences['odometer_calibration_m_'+gauge]={type:'long',value:42000000};
 source.preferences['odometer_anchor_trip_'+gauge]={type:'long',value:1};
 source.preferences['show_since_refuel_'+gauge]={type:'boolean',value:true};
 source.tables.trips=[trip()];source.tables.deleted_trips=[];
 source.tables.expenses=[{transfer_id:'11111111111111111111111111111111',device_id:gauge,date_epoch_day:20500,category:1,amount:300,title:'机油',note:'换手机保留',odometer_km:41000,maintenance_type:1},
  {transfer_id:'22222222222222222222222222222222',device_id:'local',date_epoch_day:20500,category:2,amount:25,title:'停车',note:'绑定前费用',odometer_km:null,maintenance_type:null}];
 source.tables.expenses=source.tables.expenses.map(row=>({...T.LEDGER_DEFAULTS,...row}));
 const h=harness('fresh-migration'),repo=new h.Repository();await repo.open(h.context);
 await repo.importData(await A.decodeArchive(await A.encodeArchive(source,runtime),runtime),false);
 const reopened=new h.Repository();await reopened.open(h.context);
 const s=reopened.snapshot();assert.equal(reopened.binding(),'');assert.equal(reopened.consent(),false);assert.equal(s.gauge,gauge);
 assert.equal(H.homeMetrics(s,s.gauge,reopened.vehicle(),'total')[0],456789);
 assert.equal(G.mileage(s,s.gauge),42000000);
 const costs=P.vehicleRows(s,'expenses','');assert.equal(costs.length,2);assert.equal(costs.filter(r=>r.category===1)[0].amount,300);assert.equal(costs.filter(r=>r.category===2)[0].amount,25);
 assert.ok(K.maintenanceItems(s,s.gauge,20501).find(r=>r.title==='发动机油').detail.includes('41000'));
 assert.equal(P.monthCosts(s,'').find(r=>r.maintenance===300).daily,25);
 const exported=await A.decodeArchive(await A.encodeArchive(s,runtime),runtime);
 assert.equal(exported.gauge,gauge);assert.equal(exported.devices[gauge].vehicle_total_distance,456789);
 const h2=harness('fresh-migration-again'),newPhone=new h2.Repository();await newPhone.open(h2.context);await newPhone.importData(exported,true);
 const cold=new h2.Repository();await cold.open(h2.context);assert.equal(G.mileage(cold.snapshot(),gauge),42000000);assert.equal(cold.vehicle().fuelPercent,62.5);
 await cold.bind('AA:BB:CC:DD:EE:02');assert.equal(cold.vehicle(),null);assert.equal(P.vehicleRows(cold.snapshot(),'expenses',cold.binding()).length,1);
 const invalid=normalize(source);invalid.tables.trips[0].device_id='local';assert.throws(()=>T.validate(invalid));
});
test('legacy package without selected gauge hydrates caches; old local metadata without cache fields recovers on cold start',async()=>{
 const source=await A.decodeArchive(new Uint8Array(fs.readFileSync(root+'/android.zip')),runtime);source.gauge='';
 const h=harness('missing-selection'),repo=new h.Repository();await repo.open(h.context);await repo.importData(source,false);
 assert.equal(repo.snapshot().gauge,gauge);assert.equal(repo.vehicle().totalDistance,456789);
 h.seedMeta({binding:'',archiveGauge:'',consent:false,cursors:{},lastSync:0,backup:'',automatic:false});
 const cold=new h.Repository();await cold.open(h.context);assert.equal(cold.snapshot().gauge,gauge);assert.equal(cold.vehicle().totalDistance,456789);
 // Local live caches may be newer than archive_devices; cold start must not roll them back.
 await cold.cacheVehicle({...cold.vehicle(),totalDistance:987654});
 const latest=new h.Repository();await latest.open(h.context);assert.equal(latest.vehicle().totalDistance,987654);
});
test('local maintenance recorded before binding remains visible in tracking after binding and export',async()=>{
 const E=require(root+'/core/Editor'),K=require(root+'/core/Maintenance'),P=require(root+'/core/AndroidPresentation');
 const h=harness('local-before-binding'),repo=new h.Repository();await repo.open(h.context);
 await repo.edit(s=>E.applyEdit(s,'expenses',null,[{key:'date',value:'2026-10-08'},{key:'category',value:'1'},{key:'amount',value:'300'},{key:'title',value:'机油'},{key:'note',value:''},{key:'odometer',value:'41000'},{key:'maintenance',value:'1'}],'33333333333333333333333333333333',''));
 assert.equal(repo.snapshot().tables.expenses[0].device_id,'local');await repo.bind(gauge);
 assert.equal(P.vehicleRows(repo.snapshot(),'expenses',gauge).length,1);
 assert.ok(K.maintenanceItems(repo.snapshot(),gauge).find(r=>r.title==='发动机油').detail.includes('41000'));
 const zip=await A.decodeArchive(await A.encodeArchive(repo.snapshot(),runtime),runtime);assert.equal(zip.tables.expenses[0].device_id,'local');
});


test('real Android database export -> fresh Harmony repository -> re-export for fresh Android store',
 {skip:!process.env.BRZ_TRANSFER_FIXTURE_DIR || !fs.existsSync(path.join(process.env.BRZ_TRANSFER_FIXTURE_DIR,'android-store.zip'))},async()=>{
 const folder=process.env.BRZ_TRANSFER_FIXTURE_DIR;
 const input=fs.readFileSync(path.join(folder,'android-store.zip'));fs.writeFileSync(path.join(root,'android-store-source.zip'),input);
 const incoming=await A.decodeArchive(new Uint8Array(input),runtime);
 const h=harness('real-android-store'),repo=new h.Repository();await repo.open(h.context);await repo.importData(incoming,false);
 const cold=new h.Repository();await cold.open(h.context);const s=cold.snapshot(),G=require(root+'/core/Garage'),P=require(root+'/core/AndroidPresentation');
 assert.equal(cold.binding(),'');assert.equal(cold.refinedHome(),false);assert.equal(cold.groupedSettings(),false);assert.deepEqual(normalize(s.preferences),normalize(incoming.preferences));assert.equal(cold.vehicle().totalDistance,456789);assert.equal(cold.vehicle().maxDecel,-92);assert.equal(G.mileage(s,s.gauge),42000000);
 const costs=P.vehicleRows(s,'expenses',s.gauge);assert.equal(costs.length,2);assert.equal(costs.find(r=>r.category===1).amount,300);assert.equal(costs.find(r=>r.category===2).amount,25);
 assert.equal(s.tables.custom.length,55);assert.equal(cold.refuelLive().distance,12345);
 fs.writeFileSync(path.join(root,'harmony-store.zip'),await A.encodeArchive(s,runtime));
});

const H=require('../test-output/core/RefuelHistory'),C=require('../test-output/core/CustomTrip'),I=require('../test-output/core/IntervalSync'),P=require('../test-output/core/Protocol');
function fuelRow(id){return {device_id:gauge,interval_id:id,start_epoch_s:id*100,end_epoch_s:(id+1)*100,duration_s:100,distance_m:1000,fuel_ml:100,odometer_x10_km:id*10,detected_added_ml:10000,flags:1,data_revised:0};}
function fuelWindow(rows,revision=0){return {rows,meta:{version:2,count:rows.length,oldest:rows[0]?.interval_id||0,newest:rows.at(-1)?.interval_id||0,revision,start:3000,duration:10,distance:10,fuel:1}};}
const vehicle={epoch:1780000000,uptime:10,fuelPercent:null,currentDistance:0,currentDuration:0,currentFuel:0,totalDistance:50000,totalDuration:1000,totalFuel:4000,rpm:null,speed:null,average:8,currentStart:0};
test('Android null or partial custom counters cannot enqueue zeroed baselines, including after a cold start',async()=>{
 for(const distance of [null,43000]){
  const h=harness('android-counter-'+distance),repo=new h.Repository();await repo.open(h.context);
  const incoming=M.emptySnapshot(gauge);
  for(const key of ['distance','duration','fuel']) incoming.preferences['custom_base_'+key+'_'+gauge]={type:'long',value:key==='distance'?distance:null};
  await repo.importData(incoming,true);assert.equal(repo.customRequest(gauge),null);
  const cold=new h.Repository();await cold.open(h.context);assert.equal(cold.customRequest(gauge),null);
  await cold.bind(gauge);await cold.cacheVehicle(vehicle);await cold.ensureCustom(gauge,vehicle);
  assert.deepEqual(normalize(cold.customRequest(gauge).values),[distance??vehicle.totalDistance,vehicle.totalDuration,vehicle.totalFuel]);
  assert.equal(cold.snapshot().tables.custom.length,0);
 }
});
test('an unrelated import keeps confirmed custom baselines and local refuel requests until a history change',async()=>{
 const h=harness('local-intents'),repo=new h.Repository();await repo.open(h.context);await repo.bind(gauge);
 await repo.ensureCustom(gauge,vehicle);
 const baseline=repo.customRequest(gauge);
 await repo.updateCustom(gauge,baseline,{token:baseline.token,values:baseline.values,durable:true},'confirmed');
 const window=fuelWindow([fuelRow(1),fuelRow(2)],3);
 await repo.commitRefuel(gauge,window.rows,window);
 await repo.queueRefuel(gauge,{id:1,discard:false,revision:3,issued:false});
 await repo.importData(M.emptySnapshot('AA:BB:CC:DD:EE:02'),true);
 const cold=new h.Repository();await cold.open(h.context);
 assert.equal(cold.customGeneration(gauge),baseline.generation);assert.equal(cold.customStatus(gauge),'confirmed');
 assert.equal(cold.pendingRefuel(gauge).id,1);
 const changed=M.emptySnapshot(gauge);changed.preferences['refuel_history_revision_'+gauge]={type:'int',value:4};
 await cold.importData(changed,true);assert.equal(cold.pendingRefuel(gauge),null);
});
test('rolling refuel window retains 25 archives; phone deletion survives repeated gauge sync exactly once',async()=>{
 const h=harness('window25'),repo=new h.Repository();await repo.open(h.context);await repo.bind(gauge);
 const all=Array.from({length:25},(_,i)=>fuelRow(i+1));await repo.edit(s=>s.tables.refuel=all);
 let window=fuelWindow(all.slice(5));await repo.commitRefuel(gauge,window.rows,window);
 await repo.deleteArchivedRefuel(gauge,5,false);
 assert.equal(repo.refuelRows(gauge).find(r=>r.interval_id===6).distance_m,2000);
 await repo.commitRefuel(gauge,window.rows,window);await repo.commitRefuel(gauge,window.rows,window);
 assert.equal(repo.refuelRows(gauge).length,24);assert.equal(repo.refuelRows(gauge).find(r=>r.interval_id===6).distance_m,2000);
 // Another phone deletes node 6; gauge folds only its raw contribution into 7.
 const merged={...fuelRow(7),start_epoch_s:600,distance_m:2000,duration_s:200,fuel_ml:200};
 window=fuelWindow([merged,...all.slice(7)],1);await repo.commitRefuel(gauge,window.rows,window);await repo.commitRefuel(gauge,window.rows,window);
 assert.equal(repo.refuelRows(gauge).find(r=>r.interval_id===7).distance_m,3000);
 assert.equal(repo.refuelRows(gauge).length,23);
 const reopened=new h.Repository();await reopened.open(h.context);assert.equal(reopened.refuelRows(gauge).find(r=>r.interval_id===7).distance_m,3000);
});
test('refuel transaction rollback and unresolved latest correction preserve both raw and visible history',async()=>{
 const h=harness('refuel-rollback'),repo=new h.Repository();await repo.open(h.context);await repo.bind(gauge);
 const w=fuelWindow([fuelRow(1),fuelRow(2)]);await repo.commitRefuel(gauge,w.rows,w);
 h.inject();await assert.rejects(repo.commitRefuel(gauge,[fuelRow(3)],fuelWindow([fuelRow(3)])));h.reset();
 assert.equal(repo.refuelRows(gauge).length,2);
 await repo.edit(s=>{s.tables.refuel[1].distance_m=1200;s.tables.refuel[1].data_revised=1;});
 await assert.rejects(repo.commitRefuel(gauge,[fuelRow(1)],fuelWindow([fuelRow(1)],1)),/后续区间/);
 const merged={...fuelRow(3),start_epoch_s:200,distance_m:2000,duration_s:200,fuel_ml:200};
 const after=fuelWindow([fuelRow(1),merged],1);await repo.commitRefuel(gauge,after.rows,after);
 assert.equal(repo.refuelRows(gauge).find(r=>r.interval_id===3).distance_m,2200);
});
test('custom reset transaction persists history, baseline and intent together and rejects stale dialog',async()=>{
 const h=harness('custom-atomic'),repo=new h.Repository();await repo.open(h.context);await repo.bind(gauge);await repo.cacheVehicle(vehicle);await repo.ensureCustom(gauge,vehicle);
 const old=repo.customRequest(gauge),v={...vehicle,epoch:vehicle.epoch+120,totalDistance:51000,totalDuration:1120,totalFuel:4100};
 h.inject();await assert.rejects(repo.archiveCustom(gauge,old.generation,v,'旅途','11111111111141118111111111111111',Date.now()));h.reset();
 assert.equal(repo.snapshot().tables.custom.length,0);assert.equal(repo.customGeneration(gauge),old.generation);
 await repo.archiveCustom(gauge,old.generation,v,'旅途','22222222222242228222222222222222',Date.now());
 await assert.rejects(repo.archiveCustom(gauge,old.generation,v,'旅途','33333333333343338333333333333333',Date.now()),/不会重复归档/);
 const reopened=new h.Repository();await reopened.open(h.context);
 assert.equal(reopened.snapshot().tables.custom.length,1);assert.equal(reopened.snapshot().tables.custom[0].end_epoch_s,v.epoch);
 assert.equal(reopened.customRequest(gauge).values[0],51000);assert.equal(reopened.customRequest(gauge).pending,true);
 await reopened.updateCustom(gauge,old,{token:old.token,values:old.values,durable:true},'confirmed');assert.equal(reopened.customRequest(gauge).pending,true);
 const current=reopened.customRequest(gauge);await reopened.updateCustom(gauge,current,{token:current.token,values:[50900,1110,4090],durable:true},'confirmed');
 assert.equal(reopened.customStatus(gauge),'confirmed');assert.equal(reopened.snapshot().preferences['custom_base_distance_'+gauge].value,50900);
 const exported=reopened.snapshot();await reopened.importData(exported,true);
 assert.notEqual(reopened.customGeneration(gauge),current.generation);assert.equal(reopened.customRequest(gauge).pending,true);
 assert.equal(Object.keys(exported.preferences).some(k=>k.includes('generation')||k.includes('token')),false);
});
test('custom v2 receipt validates CRC, token and persistence; legacy write remains pending',async()=>{
 const h=harness('custom-wire'),repo=new h.Repository();await repo.open(h.context);await repo.bind(gauge);await repo.ensureCustom(gauge,vehicle);
 const request=repo.customRequest(gauge),bytes=C.customConfirmedPacket(request);
 assert.equal(bytes.length,20);assert.equal(new DataView(bytes.buffer).getUint32(14,true),request.token);
 assert.throws(()=>C.parseCustomReceipt(bytes.slice(1)));
 const broken=bytes.slice();broken[2]^=1;assert.throws(()=>C.parseCustomReceipt(broken));
 let reads=0;const t={has:()=>true,readable:()=>true,write:async(id,b)=>assert.equal(b[0],2),read:async()=>{const b=bytes.slice();b[1]=++reads<2?0:1;new DataView(b.buffer).setUint16(18,P.crc16(b,18),true);return b;}};
 await I.syncCustom(gauge,t,repo);assert.equal(reads,2);assert.equal(repo.customStatus(gauge),'confirmed');
 await I.syncCustom(gauge,{...t,readable:()=>false,write:async(id,b)=>assert.equal(b[0],1)},repo);
 assert.equal(repo.customStatus(gauge),'legacy_sent');assert.equal(repo.customRequest(gauge).pending,true);
});
function metaBytes(w){const b=new Uint8Array(36),d=new DataView(b.buffer);b[0]=2;b[1]=w.meta.count;d.setUint16(2,36,true);d.setUint32(4,w.meta.oldest,true);d.setUint32(8,w.meta.newest,true);d.setUint16(32,w.meta.revision,true);d.setUint16(34,P.crc16(b,34),true);return b;}
function rowBytes(r){const b=new Uint8Array(48),d=new DataView(b.buffer);b[0]=1;b[1]=r.flags;d.setUint16(2,48,true);d.setUint32(4,r.interval_id,true);d.setUint32(8,r.start_epoch_s,true);d.setUint32(16,r.end_epoch_s,true);d.setUint32(24,r.duration_s,true);d.setUint32(28,r.distance_m,true);d.setUint32(32,r.fuel_ml,true);d.setUint16(46,P.crc16(b,46),true);return b;}
test('full refuel read rejects partial records and changed bounds before committing',async()=>{
 const w=fuelWindow([fuelRow(1),fuelRow(2)]);let meta=0,record=0;
 const t={has:()=>true,readable:()=>true,write:async()=>{},read:async(id)=>id===11?metaBytes(++meta===1?w:{...w,meta:{...w.meta,oldest:2}}):rowBytes(w.rows[record++])};
 await assert.rejects(I.readRefuelWindow(gauge,t),/发生变化/);
 meta=0;record=0;await assert.rejects(I.readRefuelWindow(gauge,{...t,read:async(id)=>id===11?metaBytes(w):rowBytes(w.rows[0])}),/游标/);
});
test('deleting an archived refuel node sends no destructive command to gauge',async()=>{
 const h=harness('archive-command'),repo=new h.Repository();await repo.open(h.context);await repo.bind(gauge);
 await repo.edit(s=>s.tables.refuel=[fuelRow(1),fuelRow(2)]);const w=fuelWindow([fuelRow(2)]),writes=[];
 const t={has:()=>true,readable:()=>true,write:async(id,b)=>writes.push(b[1]),read:async(id)=>id===11?metaBytes(w):rowBytes(w.rows[0])};
 await I.mutateRefuel(gauge,t,repo,3,1);assert.ok(writes.every(c=>c===1));assert.equal(repo.refuelRows(gauge).length,1);assert.equal(repo.refuelRows(gauge)[0].distance_m,2000);
});

test('two repository instances reload committed changes instead of overwriting each other',async()=>{
 const h=harness('two-instances'),front=new h.Repository(),back=new h.Repository();await front.open(h.context);await front.bind(gauge);await back.open(h.context);
 await back.commitTrips(gauge,[trip(1)],1);await front.edit(s=>s.preferences.vehicle_display_name={type:'string',value:'保留后台行程'});
 await back.reload();assert.equal(back.snapshot().tables.trips.length,1);assert.equal(back.snapshot().preferences.vehicle_display_name.value,'保留后台行程');
 await back.ensureCustom(gauge,vehicle);await front.reload();const before=front.customRequest(gauge);
 await back.archiveCustom(gauge,before.generation,{...vehicle,totalDistance:51000},'后台','aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa',Date.now());
 await assert.rejects(front.archiveCustom(gauge,before.generation,vehicle,'前台','bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb',Date.now()),/不会重复归档/);
 await front.reload();assert.equal(front.snapshot().tables.custom.length,1);
});
test('custom pending receipt stays pending for wrong token and retries after NVS failure',async()=>{
 const h=harness('wrong-receipt'),repo=new h.Repository();await repo.open(h.context);await repo.bind(gauge);await repo.ensureCustom(gauge,vehicle);
 const request=repo.customRequest(gauge);let durable=false;
 const t={has:()=>true,readable:()=>true,write:async()=>{},read:async()=>{const b=C.customConfirmedPacket(request);b[1]=durable?1:0;new DataView(b.buffer).setUint16(18,P.crc16(b,18),true);return b;}};
 assert.ok((await I.syncCustom(gauge,t,repo)).includes('等待'));assert.equal(repo.customRequest(gauge).pending,true);
 durable=true;await I.syncCustom(gauge,t,repo);assert.equal(repo.customRequest(gauge).pending,false);
});
test('pending refuel deletion survives restart and requires missing target plus changed revision',async()=>{
 const h=harness('refuel-receipt'),repo=new h.Repository();await repo.open(h.context);await repo.bind(gauge);const before=fuelWindow([fuelRow(1),fuelRow(2)]);
 await repo.commitRefuel(gauge,before.rows,before);await repo.queueRefuel(gauge,{id:1,discard:false,revision:0});
 const restarted=new h.Repository();await restarted.open(h.context);
 const unrelated=fuelWindow(before.rows,1);await restarted.commitRefuel(gauge,unrelated.rows,unrelated);assert.equal(restarted.pendingRefuel(gauge).id,1);
 const merged={...fuelRow(2),start_epoch_s:100,distance_m:2000,duration_s:200,fuel_ml:200},after=fuelWindow([merged],2);
 await restarted.commitRefuel(gauge,after.rows,after);assert.equal(restarted.pendingRefuel(gauge),null);assert.equal(restarted.refuelRows(gauge)[0].distance_m,2000);
});

test('offline manual refuel reset survives restart and a lost response never creates a duplicate node',async()=>{
 const h=harness('offline-reset'),repo=new h.Repository();await repo.open(h.context);await repo.bind(gauge);
 await repo.queueRefuel(gauge,{id:0,discard:false,revision:-1,issued:false});
 const restarted=new h.Repository();await restarted.open(h.context);assert.equal(restarted.pendingRefuel(gauge).id,0);
 assert.equal(restarted.pendingRefuel('AA:BB:CC:DD:EE:02'),null);
 let w=fuelWindow([]),writes=0,selected;
 const t={write:async(id,b)=>{
   if(b[1]===1){selected=w.rows.find(r=>r.interval_id>new DataView(b.buffer).getUint32(4,true));return;}
   assert.equal(id,12);assert.equal(b[1],2);writes++;
   w=fuelWindow([{...fuelRow(1),flags:2}]);throw Error('disconnected');
 },read:async(id)=>id===11?metaBytes(w):rowBytes(selected)};
 await assert.rejects(I.mutateRefuel(gauge,t,restarted,2,0),/disconnected/);
 const afterDrop=new h.Repository();await afterDrop.open(h.context);
 assert.equal(afterDrop.pendingRefuel(gauge).resetAfter,0);
 await I.mutateRefuel(gauge,t,afterDrop,2,0);
 assert.equal(afterDrop.pendingRefuel(gauge),null);assert.equal(writes,1);assert.equal(afterDrop.refuelRows(gauge).length,1);
});

test('manual refuel reset accepts a new manual record but ignores a deletion revision or automatic refuel',async()=>{
 const h=harness('reset-receipt'),repo=new h.Repository();await repo.open(h.context);await repo.bind(gauge);
 const manual={...fuelRow(1),flags:2},initial=fuelWindow([manual]);
 await repo.commitRefuel(gauge,initial.rows,initial);
 await repo.queueRefuel(gauge,{id:0,discard:false,revision:0,issued:true,resetAfter:1});
 const auto=fuelWindow([manual,fuelRow(2)],1);
 await repo.commitRefuel(gauge,auto.rows,auto);assert.equal(repo.pendingRefuel(gauge).resetAfter,1);
 await assert.rejects(repo.queueRefuel(gauge,{id:1,discard:false,revision:-1,issued:false}),/另一个/);
 const done=fuelWindow([...auto.rows,{...fuelRow(3),flags:2}],1);
 await repo.commitRefuel(gauge,done.rows,done);assert.equal(repo.pendingRefuel(gauge),null);
 assert.equal(repo.refuelRows(gauge).length,3);
});


test('offline queued archive deletion is not mistaken for a confirmed gauge mutation',async()=>{
 const h=harness('offline-refuel'),repo=new h.Repository();await repo.open(h.context);await repo.bind(gauge);
 await repo.edit(s=>s.tables.refuel=[fuelRow(1),fuelRow(2)]);
 await repo.queueRefuel(gauge,{id:1,discard:false,revision:-1,issued:false});
 const w=fuelWindow([fuelRow(2)],5);await repo.commitRefuel(gauge,w.rows,w);
 assert.equal(repo.refuelRows(gauge).length,2);assert.equal(repo.pendingRefuel(gauge).issued,false);
 const restarted=new h.Repository();await restarted.open(h.context);const writes=[];
 const t={has:()=>true,readable:()=>true,write:async(id,b)=>writes.push(b[1]),read:async(id)=>id===11?metaBytes(w):rowBytes(w.rows[0])};
 await I.mutateRefuel(gauge,t,restarted,3,1);
 assert.equal(restarted.refuelRows(gauge)[0].distance_m,2000);assert.equal(restarted.pendingRefuel(gauge),null);assert.ok(writes.every(c=>c===1));
});

test('unbound registration adopts first gauge once, persists after restart and never overwrites other profile',async()=>{
 const h=harness('registration-adopt'),repo=new h.Repository();await repo.open(h.context);
 const value=JSON.stringify({registeredDay:18000,regularPrivateCar:true,inspectionDueDay:21365,estimated:true});
 await repo.edit(s=>s.preferences.vehicle_registration_local={type:'string',value});await repo.bind(gauge);
 assert.equal(repo.snapshot().preferences['vehicle_registration_'+gauge].value,value);assert.equal(repo.snapshot().preferences.vehicle_registration_local,undefined);
 const reopened=new h.Repository();await reopened.open(h.context);assert.equal(reopened.snapshot().preferences['vehicle_registration_'+gauge].value,value);
 await reopened.bind('AA:BB:CC:DD:EE:02');assert.equal(reopened.snapshot().preferences['vehicle_registration_AA:BB:CC:DD:EE:02'],undefined);
});

test('v7 bookkeeping mode survives restart and cross-device import while v6 absence preserves local mode',async()=>{
 const h=harness('mode-transfer'),source=new h.Repository();await source.open(h.context);
 await source.setRefinedAccounting(true);
 const pack=await A.decodeArchive(await A.encodeArchive(source.snapshot(),runtime),runtime);
 assert.equal(pack.preferences.refined_accounting_ui.value,true);
 const h2=harness('mode-transfer-target'),target=new h2.Repository();await target.open(h2.context);
 await target.importData(pack,false);assert.equal(target.refinedAccounting(),true);
 const reopened=new h2.Repository();await reopened.open(h2.context);assert.equal(reopened.refinedAccounting(),true);
 const old=M.cloneSnapshot(pack);delete old.preferences.refined_accounting_ui;
 await reopened.importData(old,true);assert.equal(reopened.refinedAccounting(),true);
 pack.preferences.refined_accounting_ui.value=false;
 await reopened.importData(pack,false);assert.equal(reopened.refinedAccounting(),true);
 await reopened.importData(pack,true);assert.equal(reopened.refinedAccounting(),false);
});
test('desktop migration preserves logical gauge after BLE address changes and stale replies cannot clear newer edits',async()=>{
 const h=harness('radio-address'),repo=new h.Repository();await repo.open(h.context);
 const {GaugeLayout,FACTORY_LAYOUT}=require('../test-output/core/GaugeLayout');
 const layout=GaugeLayout.decode(FACTORY_LAYOUT).encode(),radio='AA:BB:CC:DD:EE:02';
 await repo.queueDisplay('',4,layout,4);await repo.bind(radio,gauge);
 assert.equal(repo.displayValue(gauge,4),layout);assert.equal(repo.displayValue('',4),undefined);
 await repo.queueDisplay(gauge,2,'5');await repo.confirmDisplay(gauge,2,'4');
 assert.equal(repo.displayValue(gauge,2),'5');await repo.confirmDisplay(gauge,4,layout,layout);
 const reopened=new h.Repository();await reopened.open(h.context);
 assert.equal(reopened.binding(),gauge);assert.equal(reopened.radioAddress(),radio);
 assert.equal(reopened.cachedLayout(gauge),layout);assert.equal(reopened.displayValue(gauge,4),undefined);
 const full=await A.decodeArchive(await A.encodeArchive(reopened.snapshot(),runtime),runtime);
 const legacy=await A.decodeArchive(await A.encodeArchive(reopened.snapshot(),runtime,true),runtime);
 assert.equal(full.preferences['page_layout_'+gauge].value,layout);
 assert.equal(legacy.preferences['page_layout_'+gauge],undefined);assert.equal(full.gauge,gauge);
 assert.ok(!JSON.stringify(full).includes(radio));
});

test('manual fuel starts at the first sample, follows counter resets and survives reopen and clearing',async()=>{
 const G=require(root+'/core/Garage');
 const h=harness('manual-fuel'),repo=new h.Repository();await repo.open(h.context);await repo.agree();await repo.bind(gauge);
 const v={epoch:1780000060,uptime:600,currentStart:1780000000,currentDistance:1000,currentDuration:60,currentFuel:100,
  totalDistance:10000,totalDuration:600,totalFuel:7000,fuelPercent:null,rpm:800,speed:0,average:10};
 await repo.edit(s=>G.setManualFuel(s,60,null));
 assert.equal(G.effectiveFuel(repo.snapshot(),null),60);
 h.inject();await assert.rejects(repo.cacheVehicle(v));h.reset();
 assert.equal(repo.vehicle(),null);
 assert.equal(repo.snapshot().preferences.manual_fuel_baseline_ml.value,-1);
 await repo.cacheVehicle(v);await repo.cacheVehicle({...v,totalFuel:8500});
 const restored=new h.Repository();await restored.open(h.context);
 assert.equal(G.effectiveFuel(restored.snapshot(),restored.vehicle()),57);
 await restored.cacheVehicle({...v,totalFuel:100});await restored.cacheVehicle({...v,totalFuel:1100});
 assert.equal(G.effectiveFuel(restored.snapshot(),restored.vehicle()),58);
 await restored.edit(s=>G.setManualFuel(s,0,restored.vehicle()));
 assert.equal(G.effectiveFuel(restored.snapshot(),restored.vehicle()),0);
 await restored.cacheVehicle({...v,fuelPercent:46,fuelSequence:0});
 const sampled=restored.snapshot().devices[gauge].last_fuel_at;
 await new Promise(resolve=>setTimeout(resolve,12));
 await restored.cacheVehicle({...v,fuelPercent:46,fuelSequence:0});
 assert.equal(restored.snapshot().devices[gauge].last_fuel_at,sampled);
 await restored.cacheVehicle({...v,fuelPercent:46,fuelSequence:1});
 assert.ok(restored.snapshot().devices[gauge].last_fuel_at>sampled);
 await restored.cacheVehicle(v);
 assert.equal(G.effectiveFuel(restored.snapshot(),null),46);
 assert.equal(G.effectiveFuel(restored.snapshot(),restored.vehicle()),46);
 await restored.edit(s=>G.setManualFuel(s,null,null));
 const reopened=new h.Repository();await reopened.open(h.context);
 const cleared=await A.decodeArchive(await A.encodeArchive(reopened.snapshot(),runtime),runtime);
 assert.equal(cleared.preferences.manual_fuel_baseline_ml.value,null);
 assert.equal(cleared.preferences.manual_fuel_percent.value,null);
 assert.equal(G.manualFuel(reopened.snapshot()),null);
 assert.equal(G.effectiveFuel(reopened.snapshot(),reopened.vehicle()),46);
});
test('custom naming uses eight code points, archives the old label and permits an unnamed next trip',()=>{
 const G=require(root+'/core/Garage'),s=M.emptySnapshot();
 s.gauge=gauge;
 G.putPref(s,'custom_base_distance_'+gauge,null);
 const v={totalDistance:10000,totalDuration:600,totalFuel:7000};
 G.resetCustom(s,gauge,v,'  雪山   🚙12345后  ','',1780000000);
 assert.equal(s.tables.custom.length,0);
 assert.equal(G.customTripTitle(s.preferences['custom_trip_name_'+gauge].value),'自定义行程-雪山 🚙1234');
 G.resetCustom(s,gauge,{...v,totalDistance:10200},'',crypto.randomBytes(16).toString('hex'),1780001000);
 assert.equal(s.tables.custom[0].name,'雪山 🚙1234');
 assert.equal(s.tables.custom[0].distance_m,200);
 assert.equal(G.customTripTitle(s.preferences['custom_trip_name_'+gauge].value),'自定义行程');
});

test('settings and pending writes are atomic and imports cancel only superseded commands',async()=>{
 const G=require(root+'/core/Garage'),h=harness('atomic-settings'),repo=new h.Repository();
 await repo.open(h.context);await repo.agree();
 await assert.rejects(repo.queueSetting('mileage',1200),/绑定/);
 await repo.bind(gauge);
 h.inject();await assert.rejects(repo.queueSetting('mileage',1200));h.reset();
 assert.equal(repo.pendingMileage(),null);
 assert.equal(G.pref(repo.snapshot(),'odometer_calibration_m_'+gauge,null),null);
 await repo.queueSetting('display',false);await repo.queueSetting('profile',1);await repo.queueSetting('mileage',1200);
 await repo.confirmSetting(gauge,'mileage',900);
 await repo.confirmSetting('AA:BB:CC:DD:EE:02','display',false);
 await repo.adoptOdometerDisplay(gauge,true);
 const local=repo.snapshot();assert.equal(G.pref(local,'odometer_display_'+gauge),false);
 const incoming=M.cloneSnapshot(local);
 G.putPref(incoming,'odometer_anchor_trip_'+gauge,20);
 G.putPref(incoming,'selected_vehicle_profile',4);
 await repo.importData(incoming,false);
 assert.equal(repo.pendingMileage(),1200);assert.equal(repo.pendingDisplay(),false);assert.equal(repo.pendingProfile(),1);
 await repo.importData(incoming,true);
 const opened=new h.Repository();await opened.open(h.context);
 assert.equal(opened.pendingMileage(),null);assert.equal(opened.pendingProfile(),null);assert.equal(opened.pendingDisplay(),false);
 await opened.confirmSetting(gauge,'display',false);assert.equal(opened.pendingDisplay(),null);
 await opened.adoptOdometerDisplay(gauge,true);assert.equal(G.pref(opened.snapshot(),'odometer_display_'+gauge),true);
 await opened.queueSetting('display',false);await opened.queueSetting('mileage',1000);
 const changed=M.cloneSnapshot(opened.snapshot());
 G.putPref(changed,'odometer_display_'+gauge,true);await opened.importData(changed,true);
 assert.equal(opened.pendingDisplay(),null);assert.equal(opened.pendingMileage(),1000);
 await opened.bind('AA:BB:CC:DD:EE:02');await assert.rejects(opened.queueSetting('mileage',1000,gauge),/切换/);
});

test('an explicit binding after consent starts automatic sync, but reopening keeps a manual opt-out',async()=>{
 const h=harness('binding-policy'), repo=new h.Repository();
 await repo.open(h.context);await repo.agree();await repo.bind(gauge);
 assert.equal(repo.automatic(),true);
 await repo.setAutomatic(false);const restored=new h.Repository();await restored.open(h.context);
 assert.equal(restored.automatic(),false);
 await restored.bind(gauge);assert.equal(restored.automatic(),true);
 await restored.unbind();assert.equal(restored.automatic(),false);
});

test('unchanged 20-node window takes one read after reopen, updates live values and retains phone edits',async()=>{
 const h=harness('window-load'),repo=new h.Repository();await repo.open(h.context);await repo.bind(gauge);
 let w=fuelWindow(Array.from({length:20},(_,i)=>fuelRow(i+1)),4), cursor=0, calls=[],live=100;
 const link={
  read:async id=>{
   calls.push('r'+id);
   if(id===11){const packet=metaBytes(w),d=new DataView(packet.buffer);d.setUint32(24,live,true);d.setUint16(34,P.crc16(packet,34),true);return packet;}
   assert.equal(id,13);return rowBytes(w.rows[cursor]);
  },
  write:async(id,packet)=>{calls.push('w'+id);assert.equal(id,12);cursor=new DataView(packet.buffer).getUint32(4,true);}
 };
 await I.syncRefuel(gauge,link,repo,repo);assert.equal(calls.length,42);
 await repo.edit(s=>{s.tables.refuel[1].distance_m=1999;s.tables.refuel[1].data_revised=1;});
 const reopened=new h.Repository();await reopened.open(h.context);
 calls=[];live=122;await I.syncRefuel(gauge,link,reopened,reopened);
 assert.deepEqual(calls,['r11']);assert.equal(reopened.refuelLive().distance,122);
 assert.equal(reopened.refuelRows(gauge).find(r=>r.interval_id===2).distance_m,1999);
 calls=[];w.meta.revision++;await I.syncRefuel(gauge,link,reopened,reopened);assert.equal(calls.length,42);
 calls=[];await reopened.queueRefuel(gauge,{id:2,discard:false,revision:-1,issued:false});
 await I.syncRefuel(gauge,link,reopened,reopened);assert.equal(calls.length,42);
 assert.equal(reopened.pendingRefuel(gauge).id,2);
});

test('Quick Start resumes after consent and queues the chosen vehicle for its first binding only',async()=>{
 const h=harness('quick-start'),repo=new h.Repository();await repo.open(h.context);
 assert.equal(repo.quickStartStep(),0);
 await repo.agree();assert.equal(repo.quickStartStep(),1);
 await repo.queueSetting('profile',16);await repo.setQuickStartStep(2);
 const next=new h.Repository();await next.open(h.context);
 assert.equal(next.quickStartStep(),2);
 assert.equal(next.snapshot().preferences.selected_vehicle_profile.value,16);
 assert.equal(Object.keys(next.snapshot().preferences).some(name=>/quick/i.test(name)),false);
 await next.setQuickStartStep(0);await next.revoke();await next.agree();
 assert.equal(next.quickStartStep(),0);
 await next.bind(gauge);assert.equal(next.pendingProfile(),16);
 await next.bind('AA:BB:CC:DD:EE:02');assert.equal(next.pendingProfile(),null);
});

test('fresh databases start in refined mode, older installations and an explicit compact choice survive startup',async()=>{
 const h=harness('new-mode'),repo=new h.Repository();await repo.open(h.context);
 await repo.agree();assert.equal(repo.refinedAccounting(),true);
 await repo.setRefinedAccounting(false);
 const next=new h.Repository();await next.open(h.context);assert.equal(next.refinedAccounting(),false);
 const old=harness('compact-upgrade');await new old.Repository().open(old.context);
 old.seedMeta({consent:true,revision:4,binding:'',cursors:{}});
 const upgrade=new old.Repository();await upgrade.open(old.context);await upgrade.agree();
 assert.equal(upgrade.quickStartStep(),0);
 assert.equal(upgrade.refinedAccounting(),false);
});

test('a delayed reset receipt never repeats a destructive write, even across reconnects',async()=>{
 const h=harness('delayed-reset'),repo=new h.Repository();await repo.open(h.context);await repo.bind(gauge);
 await repo.queueRefuel(gauge,{id:0,discard:false,revision:-1,issued:false});
 let w=fuelWindow([]),writes=0;
 const t={write:async(id,b)=>{if(b[1]===1)return;writes++;throw Error('lost response');},
 read:async(id)=>id===11?metaBytes(w):rowBytes(w.rows[0])};
 await assert.rejects(I.mutateRefuel(gauge,t,repo,2,0),/lost response/);
 const next=new h.Repository();await next.open(h.context);
 await assert.rejects(I.mutateRefuel(gauge,t,next,2,0),/未重复执行/);
 assert.equal(writes,1);assert.equal(next.pendingRefuel(gauge).issued,true);
 w=fuelWindow([{...fuelRow(1),flags:2}]);await I.mutateRefuel(gauge,t,next,2,0);
 assert.equal(writes,1);assert.equal(next.pendingRefuel(gauge),null);
});
