package com.brz.obdstudio

import java.io.File
import java.util.UUID

annotation class SuppressLint(vararg val value:String)
object Build {object VERSION {var SDK_INT=33}}
class Handler(val looper:Any)
class HandlerThread(name:String){val looper=Any();fun start(){};fun quitSafely()=true}
object BluetoothProfile {const val STATE_CONNECTED=2;const val STATE_DISCONNECTED=0}
object BluetoothStatusCodes {const val SUCCESS=0}
class Context {
    @Suppress("UNCHECKED_CAST") fun <T>getSystemService(clazz:Class<T>):T=BluetoothManager() as T
}
class BluetoothManager {val adapter:BluetoothAdapter?=BluetoothAdapter()}
class BluetoothAdapter {val isEnabled=true;val bluetoothLeScanner:BluetoothLeScanner?=BluetoothLeScanner()}
class BluetoothLeScanner {
    fun startScan(filters:Any?,settings:ScanSettings,callback:ScanCallback){callback.onBatchScanResults(mutableListOf(ScanResult(FakeBle.target)))}
    fun stopScan(callback:ScanCallback){}
}
class ScanSettings {class Builder{fun setScanMode(mode:Int)=this;fun build()=ScanSettings()};companion object{const val SCAN_MODE_LOW_LATENCY=2}}
open class ScanCallback {open fun onScanResult(type:Int,result:ScanResult){};open fun onBatchScanResults(results:MutableList<ScanResult>){};open fun onScanFailed(code:Int){}}
class ScanResult(val device:BluetoothDevice)
class BluetoothDevice(val address:String){
    companion object {const val TRANSPORT_LE=2;const val PHY_LE_1M_MASK=1}
    fun connectGatt(context:Context,auto:Boolean,callback:BluetoothGattCallback,transport:Int,phy:Int,handler:Handler):BluetoothGatt? {
        check(this===FakeBle.target){"Must connect using freshly scanned device"}
        check(!auto&&transport==TRANSPORT_LE&&phy==PHY_LE_1M_MASK)
        FakeBle.connections++
        val g=BluetoothGatt(callback)
        if(FakeBle.failFirst&&FakeBle.connections==1){FakeBle.old=g;callback.onConnectionStateChange(g,133,0)}else{
            FakeBle.old?.let{it.callback.onConnectionStateChange(it,133,0)}
            callback.onConnectionStateChange(g,0,2)
        };return g
    }
}
open class BluetoothGattCallback {
    open fun onConnectionStateChange(g:BluetoothGatt,status:Int,newState:Int){}
    open fun onServicesDiscovered(g:BluetoothGatt,status:Int){}
    open fun onDescriptorWrite(g:BluetoothGatt,d:BluetoothGattDescriptor,status:Int){}
    open fun onCharacteristicWrite(g:BluetoothGatt,c:BluetoothGattCharacteristic,status:Int){}
    open fun onCharacteristicChanged(g:BluetoothGatt,c:BluetoothGattCharacteristic){}
    open fun onCharacteristicChanged(g:BluetoothGatt,c:BluetoothGattCharacteristic,value:ByteArray){}
}
class BluetoothGattDescriptor(val uuid:UUID){var value=byteArrayOf();companion object{val ENABLE_NOTIFICATION_VALUE=byteArrayOf(1,0);val ENABLE_INDICATION_VALUE=byteArrayOf(2,0)}}
class BluetoothGattCharacteristic(val uuid:UUID,val properties:Int){
    var writeType=0;var value=byteArrayOf();private val descriptor=BluetoothGattDescriptor(uuid(0x2902))
    fun getDescriptor(id:UUID):BluetoothGattDescriptor?=if(FakeBle.cccd)descriptor else null
    companion object {const val PROPERTY_WRITE_NO_RESPONSE=4;const val WRITE_TYPE_NO_RESPONSE=1;const val WRITE_TYPE_DEFAULT=2}
}
class BluetoothGattService(val uuid:UUID,val characteristics:List<BluetoothGattCharacteristic>){fun getCharacteristic(id:UUID)=characteristics.first{it.uuid==id}}
class BluetoothGatt(val callback:BluetoothGattCallback){
    val services=listOf(BluetoothGattService(uuid(0xfff0),listOf(BluetoothGattCharacteristic(uuid(0xfff1),FakeBle.writeProperties or if(FakeBle.multiNotify)16 else 0),BluetoothGattCharacteristic(uuid(0xfff2),if(FakeBle.indicate)32 else 16))))
    private var subscribed:UUID?=null
    fun discoverServices():Boolean{callback.onServicesDiscovered(this,0);return true}
    fun getService(id:UUID)=services.first{it.uuid==id}
    fun setCharacteristicNotification(c:BluetoothGattCharacteristic,on:Boolean):Boolean{subscribed=c.uuid;return true}
    fun writeDescriptor(d:BluetoothGattDescriptor,value:ByteArray):Int{d.value=value;writeDescriptor(d);return 0}
    fun writeDescriptor(d:BluetoothGattDescriptor):Boolean{
        check(d.value.contentEquals(if(FakeBle.indicate)byteArrayOf(2,0)else byteArrayOf(1,0)))
        val c=services[0].getCharacteristic(subscribed!!);callback.onCharacteristicChanged(this,c,"ELM startup\r>".toByteArray())
        callback.onDescriptorWrite(this,d,0);return true
    }
    fun writeCharacteristic(c:BluetoothGattCharacteristic,value:ByteArray,type:Int):Int{c.value=value;c.writeType=type;writeCharacteristic(c);return 0}
    fun writeCharacteristic(c:BluetoothGattCharacteristic):Boolean{
        callback.onCharacteristicWrite(this,c,if(FakeBle.writeError)3 else 0)
        val command=c.value.toString(Charsets.US_ASCII).trim()
        FakeBle.commands.add(command)
        val route = "${FakeBle.header}/$command"
        if (!command.startsWith("AT")) {
            FakeBle.routed.add(route)
            if (FakeBle.strictRouting && FakeBle.header != "7DF") {
                val response = (FakeBle.header.toInt(16) + 8).toString(16).uppercase()
                check(FakeBle.filter == response) { "Wrong receive filter for $route: ${FakeBle.filter}" }
                check(FakeBle.fcHeader == FakeBle.header && FakeBle.fcMode == "1" && FakeBle.fcData == (if(FakeBle.header=="750")"2A300000" else "300000")) { "Wrong flow control for $route" }
                check(FakeBle.caf && FakeBle.cfc) { "CAN formatting/flow control disabled for $route" }
            }
        }
        val target=if(FakeBle.uartOnFirst)0 else 1
        if(!FakeBle.writeError && subscribed==services[0].characteristics[target].uuid && (FakeBle.requiredType==0||c.writeType==FakeBle.requiredType) && !(FakeBle.silentPoll&&command=="010C") && route != FakeBle.silentCommand){
            val bytes = when {
                command == "ATZ" -> "ELM327 v2.1\r" + if (FakeBle.partial) "" else ">"
                FakeBle.rejectEcho -> "?\r>"
                command == FakeBle.rejectCommand -> "?\r>"
                route in FakeBle.moduleReplies -> FakeBle.moduleReplies.getValue(route)
                command.startsWith("01") && FakeBle.mode01Replies != null ->
                    (if(FakeBle.header=="7E0")FakeBle.mode01Replies?.get(command) else null) ?: "NO DATA\r>"
                command.startsWith("22") -> "NO DATA\r>"
                else -> "OK\r>"
            }
            if (bytes == "OK\r>") when {
                command.startsWith("ATSH") -> FakeBle.header=command.drop(4)
                command.startsWith("ATCRA") -> FakeBle.filter=command.drop(5)
                command.startsWith("ATFCSH") -> FakeBle.fcHeader=command.drop(6)
                command.startsWith("ATFCSM") -> FakeBle.fcMode=command.drop(6)
                command.startsWith("ATFCSD") -> FakeBle.fcData=command.drop(6)
                command=="ATCAF1" -> FakeBle.caf=true
                command=="ATCFC1" -> FakeBle.cfc=true
            }
            callback.onCharacteristicChanged(this,services[0].characteristics[target],bytes.toByteArray())};return true
    }
    fun disconnect(){}
    fun close(){FakeBle.closed++}
}
object FakeBle {
    val target=BluetoothDevice("81:23:45:67:89:BA")
    var connections=0;var closed=0;var failFirst=false;var indicate=false;var writeError=false;var cccd=true;var old:BluetoothGatt?=null
    var multiNotify=false;var uartOnFirst=false;var requiredType=0;var writeProperties=12;var partial=false;var rejectEcho=false;var silentPoll=false
    var mode01Replies: Map<String, String>? = null
    val commands=mutableListOf<String>()
    val routed=mutableListOf<String>()
    var moduleReplies=emptyMap<String,String>()
    var header="7E0";var filter="";var fcHeader="";var fcMode="0";var fcData=""
    var caf=false;var cfc=false;var strictRouting=false;var rejectCommand="";var silentCommand=""
    fun reset(){connections=0;closed=0;failFirst=false;indicate=false;writeError=false;cccd=true;old=null;multiNotify=false;uartOnFirst=false;requiredType=0;writeProperties=12;partial=false;rejectEcho=false;silentPoll=false;mode01Replies=null;commands.clear();routed.clear();moduleReplies=emptyMap();header="7E0";filter="";fcHeader="";fcMode="0";fcData="";caf=false;cfc=false;strictRouting=false;rejectCommand="";silentCommand=""}
}
fun main(args:Array<String>){
    val dir=File(args[0]);var checks=0
    for(sdk in listOf(32,33))for(indicate in listOf(false,true)){
        FakeBle.reset();Build.VERSION.SDK_INT=sdk;FakeBle.indicate=indicate
        Journal(File(dir,"ble-$sdk-$indicate.jsonl"),"zd8-mt",FakeBle.target.address).use{journal->
            BleCapture(Context(),journal){false}.use{capture->
                capture.connect(FakeBle.target.address)
                check(capture.query("ATZ","init")=="ELM327 v2.1\r>");checks++
                check(capture.query("ATE0","init")=="OK\r>");checks++
            }
        };check(FakeBle.closed==1);checks++
    }
    FakeBle.reset();FakeBle.failFirst=true
    Journal(File(dir,"retry.jsonl"),"all",FakeBle.target.address).use{j->BleCapture(Context(),j){false}.use{it.connect(FakeBle.target.address);it.check()}}
    check(FakeBle.connections==2&&FakeBle.closed==2);checks++
    FakeBle.reset();FakeBle.writeError=true
    Journal(File(dir,"write-error.jsonl"),"all",FakeBle.target.address).use{j->BleCapture(Context(),j){false}.use{c->
        c.connect(FakeBle.target.address);check(runCatching{c.query("ATZ","init")}.exceptionOrNull()?.message?.contains("status=3")==true);checks++
    }}
    fun ep(s:Int,id:Int,p:Int,cccd:Boolean=true)=BleEndpoint(uuid(s).toString(),uuid(id).toString(),p,cccd)
    val fallback=BleChannelPolicy.select(listOf(ep(0xfff0,0xfff1,28),ep(0xfff0,0xfff2,16,false)))
    check(fallback.receive.id==uuid(0xfff1).toString());checks++
    check(BleChannelPolicy.select(listOf(ep(0xffe0,0xffe1,28))).receive.id==uuid(0xffe1).toString());checks++
    check(runCatching{BleChannelPolicy.select(listOf(ep(0xffe0,0xffe1,28),ep(0xffe5,0xffe6,28)))}.isFailure);checks++
    check(runCatching{BleChannelPolicy.select(listOf(ep(0xfff0,0xfff1,12),ep(0xfff0,0xfff2,16,false)))}.isFailure);checks++
    // Regression: both FFF1 and FFF2 notify. The gauge subscribes FFF1, not the UUID-preferred FFF2.
    val dual=listOf(ep(0xfff0,0xfff1,28),ep(0xfff0,0xfff2,16))
    check(BleChannelPolicy.select(dual).receive.id==uuid(0xfff1).toString());checks++
    FakeBle.reset();FakeBle.multiNotify=true;FakeBle.uartOnFirst=true
    Journal(File(dir,"same-channel.jsonl"),"all",FakeBle.target.address).use{j->BleCapture(Context(),j){false}.use{c->c.connect(FakeBle.target.address);c.initializeElm()}}
    check(FakeBle.connections==1&&FakeBle.commands==listOf("ATZ","ATE0"));checks++
    // A successful Android write callback is not evidence the adapter consumed the command.
    FakeBle.reset();FakeBle.requiredType=BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
    Journal(File(dir,"write-fallback.jsonl"),"all",FakeBle.target.address).use{j->BleCapture(Context(),j){false}.use{c->c.connect(FakeBle.target.address);c.initializeElm()}}
    check(FakeBle.connections==2&&FakeBle.closed==2&&FakeBle.commands==listOf("ATZ","ATZ","ATE0"));checks++
    FakeBle.reset();FakeBle.multiNotify=true;FakeBle.writeProperties=4 // first subscription is a silent non-UART endpoint
    Journal(File(dir,"notify-fallback.jsonl"),"all",FakeBle.target.address).use{j->BleCapture(Context(),j){false}.use{c->c.connect(FakeBle.target.address);c.initializeElm()}}
    check(FakeBle.connections==2&&FakeBle.commands==listOf("ATZ","ATZ","ATE0"));checks++
    FakeBle.reset();FakeBle.partial=true
    Journal(File(dir,"partial.jsonl"),"all",FakeBle.target.address).use{j->BleCapture(Context(),j){false}.use{c->c.connect(FakeBle.target.address);check(runCatching{c.initializeElm()}.isFailure)}}
    check(FakeBle.connections==1);checks++ // partial response must not be retried or mixed
    FakeBle.reset();FakeBle.rejectEcho=true
    Journal(File(dir,"bad-echo.jsonl"),"all",FakeBle.target.address).use{j->BleCapture(Context(),j){false}.use{c->c.connect(FakeBle.target.address);check(runCatching{c.initializeElm()}.isFailure)}}
    check(FakeBle.connections==1);checks++
    FakeBle.reset();FakeBle.silentPoll=true
    Journal(File(dir,"poll-timeout.jsonl"),"all",FakeBle.target.address).use{j->BleCapture(Context(),j){false}.use{c->c.connect(FakeBle.target.address);c.initializeElm();check(runCatching{c.query("010C")}.isFailure)}}
    check(FakeBle.connections==1&&FakeBle.commands==listOf("ATZ","ATE0","010C"));checks++
    FakeBle.reset()
    StudioState.reset("all")
    FakeBle.mode01Replies = mapOf(
        "0100" to "41 00 08 00 00 00\r>",
        "010C" to "41 0C 00 00\r>",
        "010D" to "41 0C 00 00\r>",
        "0110" to "41 10 00\r>",
        "016D" to "00D\r0: 41 6D 1B 01 90 00\r1: 21 00 01 90 00 19 00\r>",
        "017A" to "009\r0: 41 7A 01 00 16 00\r>",
        "01A6" to "41 A6 FF FF FF FF\r>",
        "01FF" to "41 FF 01\r>",
    )
    Journal(File(dir, "probe-all.jsonl"), "all", FakeBle.target.address).use { journal ->
        BleCapture(Context(), journal) { false }.use { capture ->
            capture.connect(FakeBle.target.address)
            capture.run("all", emptyList(), 0.02, 0, probeAllStandardPids = true) {
                check(FakeBle.routed.filter { it.startsWith("7E0/01") }.map { it.substringAfter("/") } == (0..255).map { "01%02X".format(it) })
                checks++
            }
        }
    }
    // The advanced all-mode entry must probe even when no quick-capture flag is supplied.
    FakeBle.reset()
    StudioState.reset("all")
    FakeBle.mode01Replies = mapOf(
        "0100" to "41 00 00 10 00 00\r>", // only RPM, no continuation page
        "010C" to "41 0C 00 00\r>",
        "0123" to "7F 01 12\r>",
        "019D" to "41 9D 00 01 00 02\r>",
        "01A6" to "41 A6 00 01 86 A0\r>",
    )
    Journal(File(dir, "manual-probe-all.jsonl"), "all", FakeBle.target.address).use { journal ->
        BleCapture(Context(), journal) { false }.use { capture ->
            capture.connect(FakeBle.target.address)
            capture.run("all", listOf("019D", "2210E7"), 0.02, 0) {
                check(FakeBle.routed.filter { it.startsWith("7E0/01") }.map { it.substringAfter("/") } == (0..255).map { "01%02X".format(it) })
                checks++
            }
        }
    }
    FakeBle.reset()
    FakeBle.mode01Replies = emptyMap()
    Journal(File(dir, "empty-probe-all.jsonl"), "all", FakeBle.target.address).use { journal ->
        BleCapture(Context(), journal) { false }.use { capture ->
            capture.connect(FakeBle.target.address)
            check(runCatching { capture.run("all", emptyList(), 0.02, 0) }.isFailure)
            check(FakeBle.routed.filter { it.startsWith("7E0/01") }.map { it.substringAfter("/") }.size == 256)
            checks++
        }
    }
    FakeBle.reset()
    StudioState.reset("all")
    FakeBle.mode01Replies = emptyMap()
    Journal(File(dir, "extra-only-probe-all.jsonl"), "all", FakeBle.target.address).use { journal ->
        BleCapture(Context(), journal) { false }.use { capture ->
            capture.connect(FakeBle.target.address)
            capture.run("all", listOf("2210E7"), 0.02, 0)
            check("2210E7" in FakeBle.commands)
            checks++
        }
    }
    FakeBle.reset()
    FakeBle.mode01Replies = emptyMap()
    Journal(File(dir, "cancel-probe-all.jsonl"), "all", FakeBle.target.address).use { journal ->
        BleCapture(Context(), journal) { "0120" in FakeBle.commands }.use { capture ->
            capture.connect(FakeBle.target.address)
            check(runCatching { capture.run("all", emptyList(), 0.02, 0) }.exceptionOrNull() is InterruptedException)
            check("0121" !in FakeBle.commands)
            checks++
        }
    }
    // Exercise the actual capture loop with different modules answering the same DID.
    FakeBle.reset();StudioState.reset("all");FakeBle.strictRouting=true
    FakeBle.mode01Replies=mapOf("010C" to "41 0C 1F 40\r>")
    FakeBle.moduleReplies=mapOf(
        "7DF/0100" to "7E8 06 41 00 11 00 00 00 00\r7EA06410000000000\r>",
        "7E2/01FF" to "41 FF 01\r>",
        "7E1/010D" to "41 0D 01\r>",
        "7B0/221024" to "62 10 24 03 48\r>",
        "7C0/2129" to "61 29 52\r>",
        "750/2116" to "007\r0: 61 16 3E 40 3D\r1: 3D 00\r>",
        "7E0/22122F" to "62 12 2F 11\r>",
        "7A2/22122F" to "62 12 2F FF\r>",
        "7A2/2210A6" to "62 10 A6 80\r>",
        "7A2/221321" to "62 13 21 01\r>", // incomplete 2-byte field
        "7A2/221322" to "00A\r0: 62 13 22 00 00 00\r1: 00 01 02 03\r>",
        "7A2/221323" to "62 13 24 00 80\r>", // wrong DID
        "7A3/2210C8" to "7F 22 31\r>",
        "7A3/2210CB" to "62 10 CB 20\r>",
        "7A3/2210D2" to "NO DATA\r>"
    )
    Journal(File(dir,"enhanced-all.jsonl"),"all",FakeBle.target.address).use { journal ->
        BleCapture(Context(),journal){false}.use { capture ->
            capture.connect(FakeBle.target.address)
            capture.run("all",listOf("22122F","22122F"),1.0,0) {
                check(FakeBle.routed.count { it.startsWith("7E0/01") }==256)
                check(FakeBle.routed.count { it.startsWith("7A2/") }==79)
                check(FakeBle.routed.count { it.startsWith("7A3/") }==6)
                checks++
            }
        }
    }
    check(StudioState.snapshot().rows.count { it.command.contains("22122F") }==2);checks++
    val tape=loadTape(File(dir,"enhanced-all.jsonl"))
    check(tape.samples.getValue("7E0/22122F").first().text.contains("11"))
    check(tape.samples.getValue("7A2/22122F").first().text.contains("FF"));checks++
    val replay=ReplayElm(tape,1.0,false){0.0}
    replay.command("ATE0");replay.command("010C")
    // Advance to the first complete enhanced cycle, keeping the replay clock deterministic.
    var replayClock=0.0
    val timedReplay=ReplayElm(tape,1.0,false){replayClock}
    timedReplay.command("ATE0");timedReplay.command("010C")
    replayClock=tape.samples.getValue("7A3/2210CB").first().t-tape.origin
    timedReplay.command("ATSH7E0")
    check(timedReplay.command("22122F").bytes.toString(Charsets.US_ASCII).contains("11"))
    timedReplay.command("ATSH7A2")
    check(timedReplay.command("22122F").bytes.toString(Charsets.US_ASCII).contains("FF"));checks++
    FakeBle.reset();StudioState.reset("all");FakeBle.strictRouting=true
    FakeBle.mode01Replies=emptyMap();FakeBle.moduleReplies=mapOf("7A2/22122F" to "62 12 2F 00\r>")
    Journal(File(dir,"enhanced-only.jsonl"),"all",FakeBle.target.address).use { journal ->
        BleCapture(Context(),journal){false}.use { capture ->
            capture.connect(FakeBle.target.address);capture.run("all",emptyList(),0.03,0)
        }
    };checks++
    // Only generate reads for a matching four-byte 7A2 page. Bit zero just announces the next page.
    check(EnhancedProbes.bitmapRequests(mapOf(
        "221000" to "62 10 20 FF FF FF FF\r>",
        "221020" to "62 10 20 FF FF FF\r>",
        "221040" to "62 10 40 FF FF FF FF 00\r>",
        "221060" to "62 10 60 00 00 00 01\r>",
        "221080" to "62 10 80 80 00 00 00\r62 10 80 00 00 00 02\r>",
        "2210A0" to "62 10 A0 08 00 00 00\r>", // 10A5 already has a stricter two-byte definition
        "2210C0" to "62 10 C0 Z0 00 00 02\r>",
        "22F100" to "62 F1 00 FF FF FF FF\r>"
    )).isEmpty())
    check(EnhancedProbes.bitmapRequests(mapOf("221000" to
        "22 10 00\r62 10 00 80 00 00 03\r62 10 00 80 00 00 03\r>"))
        .map { it.command } == listOf("221001","22101F"))
    checks++
    // ZD8 support masks only. The single-DID responses below are synthetic.
    val bitmapPages = """
        1000 FFC1000D
        1020 50000019
        1040 00000001
        1060 A0000001
        1080 01800001
        10A0 0C245FD5
        10C0 80300007
        10E0 281FB801
        1100 003C1001
        1120 80001201
        1140 00000001
        11C0 1D557EC5
        1200 00000001
        1220 0006F001
        1240 00400001
        1280 0FFFEE21
        12E0 000BF781
        1300 01981E79
        1320 FFFFE0DF
        1340 00000001
    """.trimIndent().lines().associate { line ->
        val (page, mask) = line.split(" ")
        "7A2/22$page" to "62 $page $mask\r>"
    }
    FakeBle.reset(); StudioState.reset("all"); FakeBle.strictRouting = true
    FakeBle.mode01Replies = mapOf("010C" to "41 0C 00 00\r>")
    FakeBle.moduleReplies = bitmapPages + mapOf(
        "7A2/2210A5" to "62 10 A5 80\r>", // short fixed candidate must not be relaxed
        "7A2/22122F" to "62 12 2F 00\r>",
        "7A2/221001" to "62 10 01 00\r>",
        "7A2/221002" to "62 10 01 FF\r>", // mismatched echo
        "7A2/221003" to "7F 22 31\r>",
        "7A2/221004" to "62 10 04\r>", // no payload
        "7A2/221005" to "008\r0: 62 10 05 11 22 33\r>", // missing continuation
        "7A2/22122E" to "008\r0: 62 12 2E 11 22 33\r1: 44 55\r>",
        "7A2/22133F" to "62 13 3F 12 34\r>"
    )
    Journal(File(dir,"bitmap-brz.jsonl"),"all",FakeBle.target.address).use { journal ->
        BleCapture(Context(),journal){false}.use { capture ->
            capture.connect(FakeBle.target.address)
            capture.run("all", emptyList(), 0.2, 0, probeAllStandardPids = true) {
                check(FakeBle.routed.count { it.startsWith("7A2/") } == 20 + 59 + 114)
            }
        }
    }
    check(loadTape(File(dir,"bitmap-brz.jsonl")).samples.containsKey("7A2/22122E"))
    checks++
    FakeBle.reset(); StudioState.reset("all"); FakeBle.strictRouting = true
    FakeBle.mode01Replies = emptyMap()
    FakeBle.moduleReplies = mapOf("7A2/221220" to "62 12 20 00 06 F0 01\r>",
        "7A2/22122E" to "62 12 2E FF\r>")
    Journal(File(dir,"bitmap-manual.jsonl"),"all",FakeBle.target.address).use { journal ->
        BleCapture(Context(),journal){false}.use { capture ->
            capture.connect(FakeBle.target.address)
            capture.run("all", emptyList(), 0.03, 0)
        }
    };checks++
    // Forester must ignore even a valid 7A2 page and retain its fixed candidate list.
    FakeBle.reset();StudioState.reset("forester");FakeBle.strictRouting=true
    FakeBle.mode01Replies=mapOf("010D" to "41 0D 10\r>")
    FakeBle.moduleReplies=mapOf(
        "7A2/221220" to "62 12 20 00 06 F0 01\r>",
        "7E1/010D" to "41 0D 11\r>",
        "7E5/01FF" to "41 FF 00\r>",
        "7E2/019D" to "41 9D 00 01\r>", // incomplete fuel rate
        "7E6/019A" to "008\r0: 41 9A 03 00 10 00\r1: FF FF\r>",
        "7E6/221055" to "62 10 55 01 23\r>",
        "7E6/221058" to "62 10 58 01\r>",
        "7E7/221077" to "62 10 77 70\r>",
        "7A3/22113E" to "62 11 3E 12 34\r>",
        "753/221028" to "00F\r0: 62 10 28 01 02 03\r1: 04 05 06 07 08 09 0A\r2: 0B 0C\r>"
    )
    Journal(File(dir,"forester.jsonl"),"forester",FakeBle.target.address).use { journal ->
        BleCapture(Context(),journal){false}.use { capture ->
            capture.connect(FakeBle.target.address);capture.run("forester",emptyList(),0.1,0)
        }
    };checks++
    for(rejected in listOf("ATCRA7AA","ATFCSH7A2","ATFCSD300000","ATFCSM1")) {
        FakeBle.reset();FakeBle.mode01Replies=emptyMap();FakeBle.rejectCommand=rejected
        Journal(File(dir,"rejected-${rejected}.jsonl"),"all",FakeBle.target.address).use { journal ->
            BleCapture(Context(),journal){false}.use { capture ->
                capture.connect(FakeBle.target.address)
                check(runCatching{capture.run("all",emptyList(),0.03,0)}.isFailure)
                check(FakeBle.commands.last()==rejected)
                check(FakeBle.routed.none{it.startsWith("7A2/")||it.startsWith("7A3/")});checks++
            }
        }
    }
    for(timeout in listOf(false,true)) {
        FakeBle.reset();FakeBle.mode01Replies=emptyMap()
        if(timeout)FakeBle.silentCommand="7A2/220005"
        Journal(File(dir,if(timeout)"enhanced-timeout.jsonl" else "enhanced-cancel.jsonl"),"all",FakeBle.target.address).use { journal ->
            BleCapture(Context(),journal){!timeout&&"7A2/220005" in FakeBle.routed}.use { capture ->
                capture.connect(FakeBle.target.address)
                val error=runCatching{capture.run("all",emptyList(),0.03,0)}.exceptionOrNull()
                check(if(timeout)error?.message?.contains("超时")==true else error is InterruptedException)
                check(FakeBle.routed.last()=="7A2/220005");checks++
            }
        }
    }
    val previous=Thread.getDefaultUncaughtExceptionHandler();var forwarded:Throwable?=null
    Thread.setDefaultUncaughtExceptionHandler{_,error->forwarded=error}
    try {
        StudioCrashLog.install(File(dir,"crashes"),mapOf("version" to "test","api" to 33))
        val error=IllegalStateException("callback failure",IllegalArgumentException("cause"))
        Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread.currentThread(),error)
        check(forwarded===error);checks++
        check(File(dir,"crashes/last-app-crash.jsonl").readText().contains("IllegalArgumentException"));checks++
    }finally{Thread.setDefaultUncaughtExceptionHandler(previous)}
    println("PASS: $checks actual BLE connect/subscribe/write checks")
}
