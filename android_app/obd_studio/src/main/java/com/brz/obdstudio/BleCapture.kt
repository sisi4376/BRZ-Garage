@file:Suppress("DEPRECATION")
package com.brz.obdstudio

import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.*
import android.os.Handler
import android.os.HandlerThread
import android.content.Context
import android.os.Build
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

fun uuid(short: Int)=UUID.fromString("0000%04x-0000-1000-8000-00805f9b34fb".format(short))
@SuppressLint("MissingPermission")
class BleCapture(val context: Context,val journal: Journal,val cancelled: ()->Boolean):AutoCloseable {
    private data class Event(val kind:String,val status:Int=0)
    private val events=LinkedBlockingQueue<Event>()
    private val rx=LinkedBlockingQueue<ByteArray>()
    private var gatt:BluetoothGatt?=null
    private lateinit var write:BluetoothGattCharacteristic
    private lateinit var receive:BluetoothGattCharacteristic
    private val callbackThread=HandlerThread("OBD-GATT-callback").apply{start()}
    private val callbackHandler=Handler(callbackThread.looper)
    @Volatile private var connected=false
    @Volatile private var generation=0
    private var startup=true
    private data class Probe(val channel:BleChannel,val writeType:Int)
    private var probes=emptyList<Probe>()
    private var probeIndex=0
    private var address=""
    private var writeType=BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
    private var requestHeader="7E0"
    private var responseFilter:String?=null
    private val probeCounts=linkedMapOf<String,Int>()
    private val unavailable=mutableSetOf<String>()
    private var configuredModule:Pair<String,String>?=null
    private class LinkFailure(val step:String,val code:Int,message:String):IllegalStateException(message)
    private class ResponseTimeout(val received:Int,command:String):IllegalStateException("ELM 响应超时，命令 $command（收到 $received 字节）；录制已保存")
    private fun report(stage:String,detail:String="") {
        journal.emit("ble_event",mapOf("stage" to stage,"detail" to detail))
        StudioState.message("蓝牙：$stage${if(detail.isEmpty())""else " · $detail"}")
    }
    private fun callback(token:Int)=object:BluetoothGattCallback(){
        private fun current()=token==generation
        override fun onConnectionStateChange(g:BluetoothGatt,status:Int,newState:Int){
            if(!current())return
            journal.emit("ble_event",mapOf("stage" to "connection_callback","status" to status,"state" to newState))
            if(status==0&&newState==BluetoothProfile.STATE_CONNECTED){connected=true;events.offer(Event("connected"))}
            else if(status!=0||newState==BluetoothProfile.STATE_DISCONNECTED){connected=false;events.offer(Event("disconnected",status))}
        }
        override fun onServicesDiscovered(g:BluetoothGatt,status:Int){if(current())events.offer(Event("services",status))}
        override fun onDescriptorWrite(g:BluetoothGatt,d:BluetoothGattDescriptor,status:Int){if(current()&&d.uuid==uuid(0x2902))events.offer(Event("notify",status))}
        override fun onCharacteristicWrite(g:BluetoothGatt,c:BluetoothGattCharacteristic,status:Int){if(current()&&::write.isInitialized&&c.uuid==write.uuid){journal.emit("ble_event",mapOf("stage" to "write_callback","status" to status));events.offer(Event("written",status))}}
        override fun onCharacteristicChanged(g:BluetoothGatt,c:BluetoothGattCharacteristic){received(c,c.value?:byteArrayOf())}
        override fun onCharacteristicChanged(g:BluetoothGatt,c:BluetoothGattCharacteristic,value:ByteArray){received(c,value)}
        private fun received(c:BluetoothGattCharacteristic,value:ByteArray){
            if(!current()||!::receive.isInitialized||c.uuid!=receive.uuid)return
            journal.emit("rx",mapOf("hex" to value.hex()));StudioState.bytes(value.size);rx.offer(value.copyOf())
        }
    }
    fun check(){if(cancelled()||Thread.currentThread().isInterrupted)throw InterruptedException("停止");check(connected){"ELM 已断开，录制已保存"}}
    private fun waitEvent(expected:String,seconds:Long=20){
        val deadline=System.nanoTime()+seconds*1000000000
        while(System.nanoTime()<deadline){
            if(cancelled())throw InterruptedException()
            val event=events.poll(100,TimeUnit.MILLISECONDS)?:continue
            if(event.kind=="disconnected"||event.kind==expected&&event.status!=0)
                throw LinkFailure(expected,event.status,"$expected 失败：GATT status=${event.status}；请确认仪表及其他 App 已断开 ELM")
            if(event.kind==expected)return
        }
        throw LinkFailure(expected,-1,"$expected 超时；请确认 ELM 供电、靠近手机，并重新扫描选择设备")
    }
    private fun findDevice(adapter:BluetoothAdapter,address:String):BluetoothDevice {
        val scanner=adapter.bluetoothLeScanner?:error("蓝牙扫描不可用")
        val found=LinkedBlockingQueue<BluetoothDevice>()
        val failures=LinkedBlockingQueue<Int>()
        val scan=object:ScanCallback(){
            override fun onScanResult(type:Int,result:ScanResult){if(result.device.address.equals(address,true))found.offer(result.device)}
            override fun onBatchScanResults(results:MutableList<ScanResult>){results.forEach{onScanResult(0,it)}}
            override fun onScanFailed(code:Int){failures.offer(code)}
        }
        report("重新确认已选设备",address)
        try {
            scanner.startScan(null,ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),scan)
            val deadline=System.nanoTime()+10000000000L
            while(System.nanoTime()<deadline){
                if(cancelled())throw InterruptedException()
                failures.poll()?.let{error("连接前扫描失败：code=$it；请稍后再试")}
                found.poll(100,TimeUnit.MILLISECONDS)?.let{return it}
            }
            error("未发现所选 ELM 的广播：$address。请让仪表/其他 App 断开 ELM；地址可能已变化，请重新扫描选择")
        } finally {scanner.stopScan(scan)}
    }
    fun connect(address:String){this.address=address;openLink()}
    private fun openLink(){
        val adapter=context.getSystemService(BluetoothManager::class.java).adapter?:error("手机没有蓝牙")
        check(adapter.isEnabled){"请先开启蓝牙"}
        for(attempt in 1..2){
            val device=findDevice(adapter,address)
            generation++;val token=generation;events.clear();rx.clear();connected=false
            try {
                report("建立 GATT 连接","第 $attempt/2 次")
                gatt=device.connectGatt(context,false,callback(token),BluetoothDevice.TRANSPORT_LE,BluetoothDevice.PHY_LE_1M_MASK,callbackHandler)?:error("无法创建 GATT 连接")
                waitEvent("connected",30);break
            }catch(e:LinkFailure){
                generation++;connected=false;gatt?.disconnect();gatt?.close();gatt=null
                journal.emit("ble_event",mapOf("stage" to "connect_failed","attempt" to attempt,"status" to e.code))
                if(attempt==2)throw e
                report("连接未成功，释放后重试","status=${e.code}");Thread.sleep(1000)
            }
        }
        report("发现 GATT 服务");check(gatt!!.discoverServices()){"服务发现未启动"};waitEvent("services")
        val chars=gatt!!.services.flatMap{s->s.characteristics.map{c->BleEndpoint(s.uuid.toString(),c.uuid.toString(),c.properties,c.getDescriptor(uuid(0x2902))!=null)}}
        journal.emit("ble_inventory",mapOf("endpoints" to org.json.JSONArray(chars.map{json(mapOf("service" to it.service,"uuid" to it.id,"properties" to it.properties,"cccd" to it.cccd))})))
        if(probes.isEmpty())probes=BleChannelPolicy.channels(chars).flatMap{channel->
            buildList {
                if(channel.write.properties and 4 != 0)add(Probe(channel,BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE))
                if(channel.write.properties and 8 != 0)add(Probe(channel,BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT))
            }
        }.take(8)
        val probe=probes[probeIndex];val channel=probe.channel;writeType=probe.writeType
        write=gatt!!.getService(UUID.fromString(channel.write.service)).getCharacteristic(UUID.fromString(channel.write.id))
        receive=gatt!!.getService(UUID.fromString(channel.receive.service)).getCharacteristic(UUID.fromString(channel.receive.id))
        report("订阅 ELM 数据",receive.uuid.toString())
        check(gatt!!.setCharacteristicNotification(receive,true)){"无法启用本地通知"}
        val descriptor=receive.getDescriptor(uuid(0x2902))?:error("ELM 缺少 CCCD")
        val value=if(channel.indication)BluetoothGattDescriptor.ENABLE_INDICATION_VALUE else BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        if(Build.VERSION.SDK_INT>=33)check(gatt!!.writeDescriptor(descriptor,value)==BluetoothStatusCodes.SUCCESS){"ELM CCCD 写入未开始"}
        else {descriptor.value=value;check(gatt!!.writeDescriptor(descriptor)){"ELM CCCD 写入未开始"}}
        waitEvent("notify")
        journal.emit("transport",mapOf("service" to channel.write.service,"write" to write.uuid.toString(),"notify" to receive.uuid.toString(),"indication" to channel.indication,"write_type" to writeType,"probe" to probeIndex+1))
        // The gauge waits 300 ms after CCCD success before its first ATZ.
        Thread.sleep(300);startup=true;check()
        report("BLE 通道就绪，准备初始化 ELM")
    }
    fun initializeElm(){
        while(true){
            try {
                query("ATZ","init")
                Thread.sleep(30)
                // A prompt/banner alone does not prove a working command channel.
                val echo=query("ATE0","init")
                check(body(echo,"ATE0").contains("OK")){"ELM 未确认 ATE0：$echo"}
                report("ELM 收发验证成功")
                return
            }catch(e:Exception){
                val retry=e is ResponseTimeout && e.received==0 || e is LinkFailure && e.step=="written"
                journal.emit("ble_event",mapOf("stage" to "handshake_failed","probe" to probeIndex+1,"detail" to e.message))
                if(!retry||cancelled()||probeIndex+1>=probes.size)throw e
                // Never reuse a timed-out connection: late replies belong to the old GATT generation.
                releaseLink();probeIndex++
                report("ELM 未应答，重连验证备用通道","${probeIndex+1}/${probes.size}")
                Thread.sleep(1000);openLink()
            }
        }
    }
    private fun drainStartup(){
        val deadline=System.nanoTime()+1000000000L;var size=0
        while(System.nanoTime()<deadline){check();val bytes=rx.poll(150,TimeUnit.MILLISECONDS)?:break;size+=bytes.size}
        if(size>0)journal.emit("ble_event",mapOf("stage" to "startup_banner","bytes" to size))
    }
    fun query(input:String,phase:String="poll"):String {
        check();val c=norm(input)
        if(startup&&c=="ATZ"){drainStartup();startup=false}
        check(rx.isEmpty()){"命令间收到意外数据，停止以避免响应错配"}
        val packet=(c+"\r").toByteArray(Charsets.US_ASCII)
        val start=journal.time();val buffer=ByteArrayOutputStream()
        val header=requestHeader;val filter=responseFilter
        journal.emit("tx",mapOf("command" to c,"header" to header,"response_filter" to filter,"hex" to packet.hex(),"write_type" to writeType))
        var complete=false
        try {
            val type=writeType
            if(phase=="init")report("ELM 初始化",c)
            if(Build.VERSION.SDK_INT>=33)check(gatt!!.writeCharacteristic(write,packet,type)==BluetoothStatusCodes.SUCCESS){"ELM 写入未开始（Android GATT busy/permission），命令 $c"}
            else {write.writeType=type;write.value=packet;check(gatt!!.writeCharacteristic(write)){"ELM 写入未开始，命令 $c"}}
            // Android reports local write completion for both write types.
            // Await it before issuing any further ATT operation; never swallow NR errors.
            waitEvent("written",8)
            val deadline=System.nanoTime()+8000000000L
            while(System.nanoTime()<deadline){check();val bytes=rx.poll(100,TimeUnit.MILLISECONDS)?:continue;buffer.write(bytes)
                check(buffer.size()<=1048576){"ELM 无结束提示且响应超过 1 MiB"}
                if(bytes.contains('>'.code.toByte())){complete=true;break}}
            if(!complete)throw ResponseTimeout(buffer.size(),c)
            return buffer.toString("US-ASCII")
        } finally {
            val text=buffer.toString("US-ASCII")
            journal.emit("reply",mapOf("command" to c,"header" to header,"response_filter" to filter,"phase" to phase,"started" to start,"hex" to buffer.toByteArray().hex(),"complete" to complete))
            if(complete && !c.startsWith("AT") && phase!="poll")
                probeCounts[header]=(probeCounts[header] ?: 0)+1
            if(phase=="poll")StudioState.reply(c,text,journal.time(),complete,header=header)
            if(complete && c=="ATZ"){requestHeader="7E0";responseFilter=null;configuredModule=null}
            if(complete && body(text,c).trim()=="OK"){
                if(c.startsWith("ATSH")){requestHeader=c.drop(4);configuredModule=null}
                if(c.startsWith("ATCRA")){responseFilter=c.drop(5).ifEmpty{null};configuredModule=null}
            }
        }
    }
    private fun setting(command:String, optional:Boolean=false):Boolean {
        val response=query(command,"module_setup")
        val ok=body(response,command).trim()=="OK"
        check(ok || optional){"ELM 拒绝模块配置 $command，已保存录制"}
        return ok
    }
    private fun queryGaugeTpms(command: String): String {
        val ext = command != "221022"
        val steps = mutableListOf(
            (if (ext) "ATSH750" else "ATSH753") to "ATSH7E0",
            (if (ext) "ATCRA758" else "ATCRA75B") to "ATCRA",
            (if (ext) "ATST96" else "ATST64") to "ATST0A"
        )
        if (ext) steps.addAll(listOf("ATFCSH750" to "", "ATFCSD2A300000" to "",
            "ATFCSM1" to "ATFCSM0", "ATCEA2A" to "ATCEA", "ATCER2A" to "ATCERF1"))
        val restore = mutableListOf<String>()
        val ready = steps.all { (setup, undo) ->
            setting(setup, optional = true).also { if (it && undo.isNotEmpty()) restore.add(undo) }
        }
        val response = if (ready) query(command) else ""
        for (undo in restore.asReversed()) setting(undo)
        return response
    }
    private fun selectModule(request:DiagnosticRequest, optional:Boolean=false):Boolean {
        val target=request.header to request.responseHeader
        if(configuredModule==target)return true
        if(configuredModule?.first=="750"){
            setting("ATCEA")
            setting("ATCERF1")
        }
        configuredModule=null
        val commands=EnhancedProbes.moduleCommands(request.header,request.responseHeader) +
            if(request.header=="750")listOf("ATCEA2A","ATCER2A") else emptyList()
        for(command in commands){
            if(!setting(command,optional)){
                if(command=="ATCER2A")setting("ATCEA")
                unavailable.add(request.header)
                StudioState.message("已跳过 ${request.header}，适配器拒绝 $command")
                journal.emit("module_skipped",mapOf("header" to request.header,"rejected" to command))
                return false
            }
        }
        configuredModule=target
        journal.emit("module_selected",mapOf("header" to request.header,"response_filter" to request.responseHeader))
        return true
    }
    private fun discoverEcus():List<String>{
        // Fresh ATZ session, before installing any physical CRA or manual flow control.
        StudioState.message("正在通过 7DF 识别应答模块")
        setting("ATSH7DF")
        setting("ATH1")
        var ids=emptyList<String>()
        for(attempt in 1..3){
            ids=EnhancedProbes.respondingEcus(query("0100","ecu_discovery"))
            if(ids.isNotEmpty())break
            if(attempt<3)Thread.sleep(150)
        }
        StudioState.message("7DF 应答地址 "+ids.joinToString().ifEmpty{"未识别，继续物理寻址"})
        journal.emit("ecu_discovery",mapOf("header" to "7DF","response_ids" to org.json.JSONArray(ids)))
        setting("ATH0")
        return ids
    }
    private data class ModuleProbe(
        val valid: List<DiagnosticRequest>,
        val supplemental: List<DiagnosticRequest>
    )
    private fun probeModules(ids:List<String>,interval:Long,forester:Boolean):ModuleProbe{
        val valid=mutableListOf<DiagnosticRequest>()
        val pages7a2 = mutableMapOf<String, String>()
        val targets=if(forester) listOf("7E1","7E6","7E7","7E2","7E3","7E4","7E5")
        else (listOf("7E1")+ids.filter{it!="7E8"}.map{"%03X".format(it.toInt(16)-8)}).distinct()
        for((moduleIndex,tx) in targets.withIndex()){
            val rx="%03X".format(tx.toInt(16)+8)
            selectModule(DiagnosticRequest(tx,rx,"0100"))
            var scanAll=forester || rx in ids
            val first=EnhancedProbes.tcmStandard
            val all=(0..255).map{"01%02X".format(it)}
            val order=if(scanAll)all else first+(all-first.toSet())
            for((index,command) in order.withIndex()){
                if(!scanAll && index>=first.size)break
                if(index%16==0)StudioState.message(if(forester)
                    "森林人 · $tx 标准 PID ${256*(1+moduleIndex)+index}/2048"
                    else "正在探测 $tx · $index/${if(scanAll)256 else first.size}")
                val response=query(command,"ecu_probe")
                val pid=command.drop(2).toInt(16)
                if(hasMode01Data(pid,command,response,forester)){
                    scanAll=true
                    if(pid%32!=0)valid.add(DiagnosticRequest(tx,rx,command))
                }
                Thread.sleep(interval)
            }
        }
        for(tx in listOf("7E0")+targets+listOf("7A2","7A3")){
            StudioState.message("正在读取 $tx 诊断快照")
            val commands=buildList {
                if(tx.startsWith("7E"))addAll(EnhancedProbes.info)
                if(tx=="7E0")addAll(EnhancedProbes.tests)
                addAll(EnhancedProbes.pages[tx].orEmpty())
            }
            selectModule(DiagnosticRequest(tx,"%03X".format(tx.toInt(16)+8),commands.first()))
            for(command in commands){
                val response = query(command,"snapshot")
                if (!forester && tx == "7A2") pages7a2[command] = response
                Thread.sleep(interval)
            }
        }
        journal.emit("ecu_probe_end",mapOf("targets" to org.json.JSONArray(targets),"valid" to org.json.JSONArray(valid.map{json(it.fields())})))
        return ModuleProbe(valid, EnhancedProbes.bitmapRequests(pages7a2))
    }
    fun run(mode: String,extra: List<String>,duration: Double,interval: Long,probeAllStandardPids:Boolean=false,onPollingStarted: ()->Unit = {}){
        val gauge=Modes.gauge(mode)
        val forester=mode==Modes.FORESTER
        val full=probeAllStandardPids || mode=="all" || forester
        require(!forester || extra.isEmpty()){"森林人模式使用固定探测清单"}
        initializeElm()
        for(c in listOf("ATL0","ATS1","ATH0","ATAT1",if(gauge)"ATST0A" else if(full)"ATST64" else "ATST19","ATSP6","ATSH7E0")){
            val r=query(c,"init");check(c=="ATZ"||body(r,c).contains("OK")){"ELM 拒绝初始化 $c：$r"};Thread.sleep(30)
        }
        if(gauge){
            val poll=GaugePoll(mode)
            repeat(3){poll.observe("0100",query("0100","discovery"));Thread.sleep(150)}
            journal.emit("poll_plan",mapOf("commands" to org.json.JSONArray(poll.plan),"schedule" to "brz-ab-v1","vehicle" to mode,"automatic" to mode.endsWith("-at"),"oil_command" to poll.oil))
            StudioState.message("正在录制 · $mode 仪表轮询")
            onPollingStarted();val started=journal.time()
            while(duration==0.0||journal.time()-started<duration){check();val slot=poll.slot;val commands=poll.commands(journal.time());journal.emit("poll_slot",mapOf("slot" to slot,"commands" to org.json.JSONArray(commands)))
                for(c in commands){
                    if(duration>0&&journal.time()-started>=duration)return
                    val response = when (c) {
                        "221022", "2115", "2130", "2116" -> queryGaugeTpms(c)
                        else -> query(c, if (c=="0140") "discovery" else "poll")
                    }
                    poll.observe(c, response)
                }
                Thread.sleep(1)
            }
        } else {
            val requests = if (full) {
                setting("ATCAF1");setting("ATCFC1")
                val ids=discoverEcus()
                selectModule(DiagnosticRequest("7E0","7E8","0100"))
                val standard=(probeStandardPids(interval,forester)+extra).distinct().map{DiagnosticRequest("7E0","7E8",it)}
                // Probe hybrid and CVT candidates before the long scans of silent ECUs.
                val found = if (forester) {
                    val enhanced = probeEnhanced(interval, EnhancedProbes.foresterRequests)
                    val modules = probeModules(ids,interval,true)
                    standard + modules.valid + enhanced.filterNot { it.header=="753" && it.command=="221028" }
                } else {
                    val modules = probeModules(ids, interval, false)
                    val fixed = probeEnhanced(interval, EnhancedProbes.requests)
                    val supplemental = probeEnhanced(interval, modules.supplemental, bitmap = true)
                    standard + modules.valid + fixed + supplemental
                }
                found
                    .distinctBy{it.header to it.command}
                    .sortedWith(compareBy({it.header!="7E0"},{it.header=="750"},{it.header}))
            } else {
                val pids=mutableSetOf<Int>()
                for(base in 0..224 step 32){var block:Set<Int>?=null;repeat(if(base==0)3 else 1){if(block==null){block=supportedBlock(query("01%02X".format(base),"discovery"),base);if(block==null)Thread.sleep(150)}}
                    val values=block.orEmpty();pids.addAll(values.filter{it<=255&&it%32!=0});if(base+32 !in values)break}
                if(pids.isEmpty()){pids.addAll(Modes.core);StudioState.message("支持位图不可用，尝试仪表常用 PID")}
                (pids.intersect(Modes.core.toSet()).sorted().map{"01%02X".format(it)}+(if(mode=="zc6")listOf("2101")else emptyList())+extra).distinct().map{DiagnosticRequest("7E0","7E8",it)}
            }
            if(full){
                journal.emit("probe_summary",mapOf("by_header" to json(probeCounts),"total" to probeCounts.values.sum(),
                    "skipped" to org.json.JSONArray(unavailable),"poll_count" to requests.size))
                StudioState.message("探测结束 · "+probeCounts.entries.joinToString {"${it.key} × ${it.value}"})
            }
            check(requests.isNotEmpty()){"没有可采集的 PID"}
            if(full)selectModule(requests.first())
            journal.emit("poll_plan",mapOf("seconds" to duration,"commands" to org.json.JSONArray(requests.map{it.command}),"requests" to org.json.JSONArray(requests.map{json(it.fields())})))
            StudioState.message("正在录制 · ${requests.size} 个请求"+(if(full)(if(forester)" · 森林人全量" else " · 多模块全量")+(if(unavailable.isEmpty())"" else " · 已跳过 ${unavailable.joinToString()}") else ""))
            onPollingStarted();val started=journal.time()
            while(duration==0.0||journal.time()-started<duration)for(request in requests){
                check();if(duration>0&&journal.time()-started>=duration)return
                if(full)selectModule(request)
                if(duration>0&&journal.time()-started>=duration)return
                query(request.command);Thread.sleep(interval)
            }
        }
    }
    private fun probeEnhanced(interval:Long,candidates:List<DiagnosticRequest>,bitmap:Boolean=false):List<DiagnosticRequest>{
        val valid=mutableListOf<DiagnosticRequest>()
        val phase = if (bitmap) "bitmap_probe" else "enhanced_probe"
        val label = if (bitmap) "7A2 位图补读" else "增强探测"
        val start = mutableMapOf<String, Any>("total" to candidates.size)
        if (bitmap) {
            start["header"] = "7A2"
            start["commands"] = org.json.JSONArray(candidates.map { it.command })
        }
        journal.emit("${phase}_start", start)
        if (candidates.isNotEmpty()) StudioState.message("$label · 0/${candidates.size}")
        candidates.forEachIndexed{index,request->
            check()
            if(request.header in unavailable)return@forEachIndexed
            if(!selectModule(request,optional=request.header=="750"))return@forEachIndexed
            if(hasEnhancedData(request,query(request.command,phase)))valid.add(request)
            journal.emit("${phase}_progress",mapOf("tested" to index+1,"total" to candidates.size,"valid_count" to valid.size,"header" to request.header,"command" to request.command))
            StudioState.message("$label ${index+1}/${candidates.size} · ${request.header} / ${request.command} · 有效 ${valid.size} 项")
            Thread.sleep(interval)
        }
        val skipped = unavailable.intersect(candidates.map { it.header }.toSet())
        journal.emit("${phase}_end",mapOf("tested" to candidates.count{it.header !in skipped},"skipped" to org.json.JSONArray(skipped),"valid" to org.json.JSONArray(valid.map{json(it.fields())})))
        if (bitmap) StudioState.message("7A2 位图补读完成 · 共 ${candidates.size} 项，${valid.size} 项加入轮询")
        return valid
    }
    private fun probeStandardPids(interval: Long, forester: Boolean): List<String> {
        val valid = mutableListOf<String>()
        StudioState.message("正在逐项探测 01xx PID · 0/256")
        journal.emit("pid_probe_start", mapOf("first" to "0100", "last" to "01FF", "total" to 256))
        for (pid in 0..0xFF) {
            val command = "01%02X".format(pid)
            val bitmap = pid % 32 == 0
            val reply = query(command, if (bitmap) "discovery" else "probe")
            if (!bitmap && hasMode01Data(pid, command, reply, forester)) valid.add(command)
            if ((pid + 1) % 16 == 0) StudioState.message("PID 探测 ${pid + 1}/256 · 有效数据 ${valid.size} 项")
            Thread.sleep(interval)
        }
        journal.emit("pid_probe_end", mapOf("tested" to 256, "valid" to org.json.JSONArray(valid)))
        return valid
    }
    private fun releaseLink(){generation++;connected=false;try{gatt?.disconnect()}finally{gatt?.close();gatt=null;events.clear();rx.clear()}}
    override fun close(){try{releaseLink()}finally{callbackThread.quitSafely()}}
}
