const {test}=require('node:test'),assert=require('node:assert/strict'),fs=require('node:fs'),path=require('node:path'),vm=require('node:vm');
const ts=require((process.env.DEVECO_HOME||'C:/Program Files/Huawei/DevEco Studio')+'/sdk/default/openharmony/ets/build-tools/ets-loader/node_modules/typescript');
function harness(fail=false){
 const stats={sessions:0,held:0,stopped:0,syncs:0,delays:[]};const timers=new Map();let id=0;
 const bt={close:()=>{},isConnected:()=>true,has:()=>false,session:async(c,a,p,action)=>{stats.sessions++;if(fail)throw Error('offline');return action();},syncConnected:async()=>{stats.syncs++;return{warning:''};}};
 const mock=id=>id==='./DrivingNotifications'?{drivingNotifications:{update:async()=>{},clear:async()=>{}}}:id==='@kit.AbilityKit'?{wantAgent:{getWantAgent:async()=>({}),OperationType:{START_ABILITY:0},WantAgentFlags:{UPDATE_PRESENT_FLAG:0}}}:id==='@kit.BackgroundTasksKit'?{backgroundTaskManager:{BackgroundMode:{BLUETOOTH_INTERACTION:5},startBackgroundRunning:async()=>{stats.held++;},stopBackgroundRunning:async()=>{stats.stopped++;}}}:id==='./Bluetooth'?{bluetooth:bt}:id==='./Repository'?{repository:{automatic:()=>true,binding:()=>'AA:BB:CC:DD:EE:01',consent:()=>true}}:{};
 const exports={};const source=fs.readFileSync(path.join(__dirname,'../entry/src/main/ets/platform/Automatic.ets'),'utf8');
 vm.runInNewContext(ts.transpileModule(source,{compilerOptions:{module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2020}}).outputText,{exports,require:mock,Error,setTimeout:(fn,ms)=>{stats.delays.push(ms);timers.set(++id,fn);return id;},clearTimeout:n=>timers.delete(n)});
 return{auto:new exports.Automatic(),bt,stats,tick:()=>{const item=timers.entries().next().value;if(item){timers.delete(item[0]);item[1]();}}};
}
const settle=()=>new Promise(resolve=>setImmediate(resolve));
test('automatic session is exclusive, suspended during manual work, and releases background task on stop',async()=>{
 const h=harness();h.auto.suspended=true;h.auto.start({});assert.equal(h.stats.sessions,0);h.auto.suspended=false;h.auto.start({});h.auto.start({});await settle();
 assert.equal(h.stats.sessions,1);assert.equal(h.stats.held,1);assert.equal(h.stats.syncs,1);assert.equal(h.auto.backgroundHeld,true);
 await h.auto.stop();assert.equal(h.auto.running,false);assert.equal(h.auto.backgroundHeld,false);assert.equal(h.stats.stopped,1);
});
test('background reconnection stops after three failures and never requests an idle long task',async()=>{
 const h=harness(true);h.auto.foreground=false;h.auto.start({});await settle();h.tick();await settle();h.tick();await settle();
 assert.equal(h.stats.sessions,3);assert.equal(h.auto.running,false);assert.equal(h.stats.held,0);
});
test('a disconnected gauge without a vehicle characteristic promptly releases the active background task',async()=>{
 const h=harness();h.auto.start({});await settle();
 h.bt.isConnected=()=>false;h.tick();await settle();
 assert.equal(h.stats.stopped,1);assert.equal(h.auto.backgroundHeld,false);assert.match(h.auto.status,/等待重连/);
 h.bt.isConnected=()=>true;h.tick();await settle();assert.equal(h.stats.sessions,2);
 await h.auto.stop();
});
test('stopping while a sync finishes does not schedule a new polling timer',async()=>{
 const h=harness();let done;
 h.bt.syncConnected=()=>new Promise(resolve=>{done=resolve;});
 h.auto.start({});await settle();const stopped=h.auto.stop();done({warning:''});await stopped;
 assert.equal(h.stats.stopped,1);assert.equal(h.auto.running,false);
});

test('foreground and background auto polling wait after each completed GATT cycle',async()=>{
 const h=harness();h.auto.start({});await settle();
 assert.deepEqual(h.stats.delays,[15000]);
 h.auto.foreground=false;h.tick();await settle();
 assert.deepEqual(h.stats.delays,[15000,30000]);
 assert.equal(h.stats.syncs,2);assert.equal(h.stats.sessions,1);
 await h.auto.stop();h.tick();await settle();assert.equal(h.stats.syncs,2);
});

test('manual refresh wakes a sleeping link without reconnecting or interleaving writes',async()=>{
 const h=harness(),events=[],gauge='AA:BB:CC:DD:EE:01';
 h.bt.requestHistory=()=>events.push('due');
 h.auto.start({});await settle();h.auto.syncNow({});await settle();
 assert.deepEqual(events,['due']);assert.equal(h.stats.syncs,2);assert.equal(h.stats.sessions,1);
 let release;
 h.bt.syncConnected=async()=>{events.push('read');await new Promise(resolve=>release=resolve);events.push('read complete');return{warning:''}};
 h.tick();await settle();
 const command=h.auto.onLink(gauge,async()=>events.push('write'));
 await assert.rejects(h.auto.onLink('AA:BB:CC:DD:EE:02',async()=>events.push('wrong')));
 assert.deepEqual(events,['due','read']);release();await command;
 assert.deepEqual(events,['due','read','read complete','write']);
 await h.auto.stop();
});
test('an outstanding UI command never crosses a disconnect or a stop',async()=>{
 const h=harness();let release,ran=false;
 h.bt.syncConnected=async()=>{await new Promise(res=>release=res);return {warning:''}};
 h.auto.start({});await settle();
 const rejected=assert.rejects(h.auto.onLink('AA:BB:CC:DD:EE:01',async()=>ran=true),/断开/);
 const stop=h.auto.stop();release();await stop;await rejected;
 assert.equal(ran,false);
});
