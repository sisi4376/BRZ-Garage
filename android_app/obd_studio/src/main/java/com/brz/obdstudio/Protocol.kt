package com.brz.obdstudio

import kotlin.math.*

object Modes {
    const val FORESTER = "forester"
    val quickIds = listOf("zd8-mt", "zd8-at", "zc6-mt", "zc6-at", FORESTER)
    val ids = quickIds.take(4) + listOf("all", "gauge", "zc6", FORESTER)
    val labels = listOf("ZD8 6MT · 仪表轮询", "ZD8 6AT · 仪表轮询", "ZC6 6MT · 仪表轮询", "ZC6 6AT · 仪表轮询", "全量 PID + 多模块增强", "仪表常用 PID", "ZC6 · 原有精简采集", "森林人 SK7 / SKE · 全量探测")
    fun gauge(id: String) = id in ids.take(4) || id == "zd8"
    val core = listOf(3,4,5,11,12,13,14,15,16,17,31,47,51,66,68,92,94,164,166)
}
data class DiagnosticRequest(val header: String, val responseHeader: String, val command: String, val minDataBytes: Int = 1) {
    fun fields(): Map<String, String> = linkedMapOf("header" to header, "response_header" to responseHeader, "command" to command).apply {
        if (header == "750") put("extended_address", "2A")
    }
}
object EnhancedProbes {
    // Candidate definitions, not a claim of support on a particular vehicle.
    // OBDb/Subaru-BRZ, CC BY-SA 4.0, snapshot supplied in BRZ_enhanced_commands_122.csv:
    // https://github.com/OBDb/Subaru-BRZ/blob/8f1616c0cd2e4f7955d9fa169dcc499755716962/signalsets/v3/default.json
    // Format command[:minimum bytes]. 746/74E uses an unverified response filter.
    // Additional 7B0/2121,2141 and ScanGauge TPMS Method 2 are same-platform candidates.
    private fun module(header: String, rx: String, entries: String) = entries.split(" ").map {
        DiagnosticRequest(header, rx, it.substringBefore(":"), it.substringAfter(":", "1").toInt())
    }
    val requests = buildList {
        addAll(module("7E0", "7E8", "2101:29 2121:2 2151:10 220005 22002F 22101E:2 2210A3 2210E5:2 2210E7 2210EC 2210ED 221155 2211BE 2211BF 22122F 221233 221275 221276 221277 221278 221279 221289:2 22128A:2 22128B:2 22128C 22128D 22128E:2 22128F 221290 221291 221292 221295 221298:2 221299 2212CE 2212D1 221352 221353 221354 221355 221357:2 221358:2 221359:2 22135A:2"))
        addAll(module("7E1", "7E9", "221067 2211CB:2"))
        addAll(module("7A2", "7AA", "220005 220023:2 2210A1 2210A4 2210A5:2 2210A6 2210AB 2210AE 2210B1 2210B2 2210B3 2210B4 2210B5 2210B6 2210B7 2210BE 2210DE 2210E3 2210E5:2 2210E6:2 2210E8 2210E9 2210EE 2210EF 22110B 22110C 22110D 22110E 221118 22111B 22111C 22111F 221121:2 22112C 221135 221136 22114B 221155 2211D0 22122F 221230 221231 221232 221233 221234 22124A 22124C 221251 22129C:2 2212ED:2 221314:2 221315:2 221316:2 221317:2 221321:2 221322:4 221323:2 221324:2 22307A"))
        addAll(module("7A3", "7AB", "2210C8 2210CB 2210D2"))
        addAll(module("7B0", "7B8", "2103:4 2121 2141 2147:5 221024:2 221025:2 221026:2 221027:2 221029:2"))
        addAll(module("7C0", "7C8", "2129"))
        addAll(module("753", "75B", "221022:4 221028:12"))
        addAll(module("746", "74E", "221032"))
        addAll(module("750", "758", "2115:5 2116:5 211A 2130:5 2138 2190"))
    }
    // Additional read-only candidates and minimum payload lengths derived from OBDb
    // Subaru-Forester (CC BY-SA 4.0), merged with the existing Studio set.
    // https://github.com/OBDb/Subaru-Forester/tree/52e2bcaa219ef44e6d34c51b5d5e69e9110d9ec1
    val foresterRequests = buildList {
        addAll(requests)
        addAll(module("7E6", "7EE", "221052:2 221055:2 221057:2 221058:2 221059:2 22105D 22105E 221063:2 221065 221066 221067 221068 22106D 22106E"))
        addAll(module("7E7", "7EF", "221037 221039 221077 221079 222006:2 222012:2 222014 222034:2 222035 222061 222062:2 2220E2"))
        addAll(module("7A3", "7AB", "2210C9 221138:2 22113A:2 22113B:2 22113C:2 22113D 22113E:2 221141:2 221146:2 221147:2 2212B1:2 2212B2:2 2212B4:2 2212B5:2"))
        addAll(module("7A2", "7AA", "22003C:2 22003E:2 2210A7 2210D2 2210D3:2 2210D4:2 221116:2 22112A:2 22112B:2 22112D 22112E 22112F 221130 22114A 22114C 22114D 22114E 221156:2 221157:2 221158:5 221159:5 22115A:5 22115B:5 221161:2 221162:2 221189 2211A1:2 22124F 221254 22125B"))
    }.distinctBy { it.header to it.command }.sortedWith(compareBy<DiagnosticRequest> {
        when (it.header) {
            "7E6" -> 0
            "7E7" -> 1
            "7A3" -> 2
            "7E1" -> 3
            "750" -> 5 // optional extended addressing last
            else -> 4
        }
    }.thenBy { it.header })
    val info = "0900 0904 0906 0908 090A 03 07 0A 020000 020200".split(" ")
    val tests = "0600 0620 0640 0660 0680 06A0 0601 0602 0621 0635 0636 063C 063D 0641 0642 06A1 06A2 06A3 06A4 06A5 06B2 026500 026D00 027A00 027C00 029F00".split(" ")
    val tcmStandard = "0100 0101 0105 010C 010D 011C 011F 0121 0130 0131 0141 0142 014D 014E 01A4".split(" ")
    val pages = mapOf(
        "7E0" to "221000 2210A0 221220 221280 221340".split(" "),
        "7A2" to "221000 221020 221040 221060 221080 2210A0 2210C0 2210E0 221100 221120 221140 2211C0 221200 221220 221240 221280 2212E0 221300 221320 221340".split(" "),
        "7A3" to "221000 2210C0 221100".split(" "),
    )
    // Only interpret the BRZ 7A2 pages we actually requested. A page never suppresses a fixed probe.
    fun bitmapRequests(replies: Map<String, String>): List<DiagnosticRequest> {
        val existing = requests.filter { it.header == "7A2" }.mapTo(mutableSetOf()) { it.command }
        return buildList {
            for (page in pages.getValue("7A2")) {
                val reply = replies[page] ?: continue
                val prefix = "62" + page.drop(2)
                val frame = body(reply, page).lineSequence()
                    .map { it.filterNot(Char::isWhitespace).uppercase() }
                    .filter { it.isNotEmpty() }.distinct().singleOrNull() ?: continue
                if (!frame.startsWith(prefix) || frame.length != prefix.length + 8) continue
                val mask = frame.drop(prefix.length)
                if (!mask.all { it in "0123456789ABCDEF" }) continue
                val bits = mask.toLong(16)
                val base = page.drop(2).toInt(16)
                // Bit 0 is a continuation flag, not a measurement DID.
                for (offset in 1..31) {
                    if (bits and (1L shl (32 - offset)) == 0L) continue
                    val command = "22%04X".format(base + offset)
                    if (existing.add(command)) add(DiagnosticRequest("7A2", "7AA", command))
                }
            }
        }
    }
    fun respondingEcus(response: String): List<String> {
        val frame = Regex("(7E[89A-F])064100[0-9A-F]{8}([0-9A-F]{2})?")
        return response.replace(">", "").lines().mapNotNull { line ->
            frame.matchEntire(line.uppercase().filterNot(Char::isWhitespace))?.groupValues?.get(1)
        }.distinct().sorted()
    }
    fun moduleCommands(header: String, rx: String) = listOf(
        "ATFCSM0", "ATSH$header", "ATCRA$rx", "ATFCSH$header",
        if (header == "750") "ATFCSD2A300000" else "ATFCSD300000", "ATFCSM1"
    )
}
fun norm(s: String): String {
    val v = s.uppercase().filterNot(Char::isWhitespace)
    return if (!v.startsWith("AT") && v.length % 2 == 1 && v.lastOrNull() in '1'..'9') v.dropLast(1) else v
}
fun ByteArray.hex() = joinToString("") { "%02x".format(it.toInt() and 255) }
fun unhex(s: String): ByteArray {
    val v = s.filterNot(Char::isWhitespace)
    require(v.length % 2 == 0 && v.all { it in "0123456789abcdefABCDEF" }) { "Invalid hex" }
    return v.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
fun body(reply: String, cmd: String) = reply.replace(">", "").split('\r','\n').map(String::trim)
    .filter { it.isNotEmpty() && norm(it) != norm(cmd) }.joinToString("\r", postfix="\r")
fun supported(reply: String, base: Int): Set<Int> {
    return supportedBlock(reply, base).orEmpty()
}
fun supportedBlock(reply: String, base: Int): Set<Int>? {
    val result = mutableSetOf<Int>()
    var received = false
    reply.split('\r','\n').forEach { line ->
        val s = line.filterNot(Char::isWhitespace).replace(">", "")
        if (s.matches(Regex("41%02X[0-9a-fA-F]{8}".format(base), RegexOption.IGNORE_CASE))) {
            received = true
            val mask = s.substring(4).toLong(16)
            for (i in 1..32) if (mask and (1L shl (32-i)) != 0L) result.add(base+i)
        }
    }
    return if (received) result else null
}
private val groupWidths = mapOf(3 to 2, 4 to 1, 5 to 1, 12 to 2, 13 to 1,
    14 to 1, 15 to 1, 16 to 2, 17 to 1, 47 to 1, 66 to 2, 68 to 2, 92 to 1, 94 to 2)

private fun numberedPayload(lines: List<String>, length: Int, cf: Int = 7): ByteArray {
    val data = ByteArray(length)
    var pos = 0
    lines.drop(1).forEachIndexed { row, line ->
        require(pos < length && line.startsWith(row.toString(16) + ":", ignoreCase = true))
        val chunk = unhex(line.substring(line.indexOf(':') + 1))
        val capacity = if (row == 0) cf - 1 else cf
        val used = min(length - pos, capacity)
        require(chunk.size in used..capacity)
        chunk.copyInto(data, pos, 0, used)
        pos += used
    }
    require(pos == length)
    return data
}

private val foresterWidths = mapOf(0x49 to 1, 0x5B to 1, 0x67 to 3, 0x9A to 6, 0x9D to 4)

fun hasMode01Data(pid: Int, command: String, response: String, forester: Boolean = false): Boolean {
    val lines = body(response, command).lines().map(String::trim).filter(String::isNotEmpty)
    fun matches(data: ByteArray): Boolean {
        if (data.size < 3 || data[0] != 0x41.toByte() || data[1] != pid.toByte()) return false
        val width = if (pid % 32 == 0) 4 else groupWidths[pid] ?: if (forester) foresterWidths[pid] else null
        if (width != null && data.size != width + 2) return false
        return pid != 0xA6 || (data.size == 6 && data.drop(2).any { it != 0xFF.toByte() })
    }
    return lines.indices.any { index ->
        val line = lines[index]
        runCatching {
            if (line.length == 3) {
                val length = line.toInt(16)
                require(length in 3..0xFFF)
                val frameCount = 1 + length / 7
                val end = index + 1 + frameCount
                require(end <= lines.size)
                matches(numberedPayload(lines.subList(index, end), length))
            } else {
                matches(unhex(line))
            }
        }.getOrDefault(false)
    }
}

fun hasEnhancedData(request: DiagnosticRequest, response: String): Boolean {
    val prefix = unhex((if (request.command.startsWith("21")) "61" else "62") + request.command.drop(2))
    val cf = if (request.header == "750") 6 else 7
    val lines = body(response, request.command).lines().map(String::trim).filter(String::isNotEmpty)
    return lines.indices.any { index -> runCatching {
        val line = lines[index]
        val data = if (line.length == 3) {
            val length = line.toInt(16)
            require(length in (prefix.size + request.minDataBytes)..0xFFF)
            val end = index + 2 + length / cf
            require(end <= lines.size)
            numberedPayload(lines.subList(index, end), length, cf)
        } else unhex(line)
        data.size >= prefix.size + request.minDataBytes && data.take(prefix.size).toByteArray().contentEquals(prefix)
    }.getOrDefault(false) }
}

fun splitGroup(command: String, response: String): Map<String,String> {
    if (!command.startsWith("01") || command.length !in 6..14 || command.length % 2 != 0) return emptyMap()
    val lines = response.trim().removeSuffix(">").lines().map(String::trim).filter(String::isNotEmpty)
    if (lines.isEmpty()) return emptyMap()
    return runCatching {
        val payload = if (lines.size == 1) unhex(lines.first()) else {
            require(lines.first().length == 3)
            val length = lines.first().toInt(16)
            require(length in 3..24)
            numberedPayload(lines, length)
        }
        require(payload.firstOrNull() == 0x41.toByte())
        val expected = command.drop(2).chunked(2).toSet()
        val parts = linkedMapOf<String,String>()
        var pos = 1
        while (pos < payload.size) {
            val pid = payload[pos].toInt() and 255
            val key = "%02X".format(pid)
            val end = pos + 1 + groupWidths.getValue(pid)
            require(key in expected && "01$key" !in parts && end <= payload.size)
            parts["01$key"] = "41 " + payload.copyOfRange(pos,end).hex().uppercase().chunked(2).joinToString(" ") + "\r"
            pos = end
        }
        parts
    }.getOrDefault(emptyMap())
}

class GaugePoll(val mode: String) {
    val oil = if (mode.startsWith("zc6")) "2101" else "015C"
    var slot = 0
    private var slowIndex = 0
    private var status: Boolean? = null
    private val failures = IntArray(2)
    private val pressure = (if (mode.startsWith("zd8")) listOf("221022","2115","2130") else listOf("2115","2130"))
        .map { cmd -> EnhancedProbes.requests.first { it.command == cmd } }
    private var candidate = 0
    private val slow = mutableListOf("010F","0105",oil,"0142","012F","015E","0140",pressure.first().command,"2116")
    val plan = listOf("010C","010D","0110","0111","0104","0103","0144","010E") + slow.take(7) +
        pressure.map { it.command } + "2116"

    fun commands(t: Double): List<String> {
        val group = slot
        slot = 1 - slot
        val pids = mutableListOf("010C","010D","0110")
        val extra = mutableListOf<String>()
        if (group == 0) {
            pids.addAll(listOf("0111","0104",if (status == false) "0144" else "0103"))
        } else {
            pids.addAll(listOf("0144","010E"))
            val last = slow[slowIndex]
            slowIndex = (slowIndex + 1) % slow.size
            if (!last.startsWith("01") || last == "0140") extra.add(last) else pids.add(last)
        }
        val requests = if (failures[group] >= 2) pids else listOf("01" + pids.joinToString("") { it.drop(2) })
        return requests + extra
    }

    fun observe(cmd: String, reply: String) {
        if (cmd == pressure[candidate].command && !hasEnhancedData(pressure[candidate], reply)) {
            candidate = (candidate + 1) % pressure.size
            slow[7] = pressure[candidate].command
        }
        if (cmd.startsWith("01") && cmd.length >= 10) {
            val parts = splitGroup(cmd,reply)
            val group = if (cmd.substring(8,10) == "44") 1 else 0
            val ok = parts.size > 3 && listOf("010C","010D","0110").all { it in parts }
            failures[group] = if (ok) 0 else failures[group] + 1
            if ("0103" in parts) status = true
        } else if (cmd == "0100") {
            supportedBlock(reply,0)?.let { status = 3 in it }
        } else if (cmd == "0103" && decode(cmd,body(reply,cmd)) != null) {
            status = true
        }
    }
}
data class Value(val name: String, val value: Double, val unit: String)
fun decode(cmd: String, text: String): Value? {
    if(cmd=="2101") return runCatching {
        val lines=text.replace(">", "").split('\r','\n').map(String::trim).filter(String::isNotEmpty)
        val p=if(lines.size==1) unhex(lines[0]) else {
            require(lines[0].length==3);val n=lines[0].toInt(16);require(n==40||n==41)
            var b=byteArrayOf()
            lines.drop(1).forEachIndexed { row,line ->
                require(line.startsWith("${row.toString(16).uppercase()}:"));val c=unhex(line.substring(2))
                require(c.size==min(if(row==0)6 else 7,n-b.size) && c.isNotEmpty());b+=c
            };require(b.size==n);b
        }
        require(p.size==40||p.size==41);require(p[0]==0x61.toByte()&&p[1]==1.toByte())
        Value("机油温度 · ZC6",(p[p.size-5].toInt() and 255)-40.0,"°C")
    }.getOrNull()
    val fields=mapOf("010E" to Triple("点火提前角","°",1),"010F" to Triple("进气温度","°C",1),"0103" to Triple("燃油系统状态","",2),"010C" to Triple("转速","rpm",2),"010D" to Triple("车速","km/h",1),"0105" to Triple("水温","°C",1),"015C" to Triple("油温","°C",1),"0111" to Triple("节气门","%",1),"0104" to Triple("负荷","%",1),"012F" to Triple("燃油余量","%",1),"0142" to Triple("电压","V",2),"0110" to Triple("MAF","g/s",2),"015E" to Triple("燃油流量","L/h",2),"0144" to Triple("指令 λ","",2),"01A6" to Triple("ECU 总里程","km",4))
    val f=fields[cmd]?:return null
    for(line in text.split('\r','\n')) {
        val d=runCatching{unhex(line)}.getOrNull()?:continue
        if(d.size!=f.third+2 || d[0]!=65.toByte() || (d[1].toInt() and 255)!=cmd.takeLast(2).toInt(16))continue
        var raw=0L;d.drop(2).forEach{raw=(raw shl 8)+(it.toInt() and 255)}
        if(cmd=="01A6" && raw==0xffffffffL)return null
        val n=when(cmd){"0103"->(raw shr 8).toDouble();"010C"->raw/4.0;"010E"->raw/2.0-64;"0105","010F","015C"->raw-40.0;"0111","0104","012F"->raw*100.0/255;"0142"->raw/1000.0;"0110"->raw/100.0;"015E"->raw/20.0;"0144"->raw/32768.0;"01A6"->raw/10.0;else->raw.toDouble()}
        return Value(f.first,n,f.second)
    };return null
}
class Trip(val full: Boolean) {
    private var cutActive=false
    private var candidateSince:Double?=null
    private fun updateCut(now:Double) {
        val rpm=evidence("010C",now)?:0.0
        val speed=evidence("010D",now)?:0.0
        val throttle=evidence("0111",now)?.toInt()?:101
        val load=evidence("0104",now)?.toInt()?:101
        val status=evidence("0103",now)?.toInt()?:0
        val lowAir=(evidence("0110",now)?:Double.POSITIVE_INFINITY)<=rpm*.005
        val direct=status==4 && (load<=3 || lowAir)
        val inferred=load<=3 && lowAir
        if(cutActive) {
            cutActive=rpm>950 && speed>=3 && throttle<=18 && (direct || inferred || (status==0 && load<=5 && lowAir))
        } else if(rpm>=1050 && speed>=5 && throttle<=16) {
            if(direct)cutActive=true
            else if(inferred) {
                val since=candidateSince?:now
                candidateSince=since;cutActive=now>=since+.4
                if(!cutActive)return
            }
        }
        candidateSince=null
    }
    private val cutAges=mapOf("0103" to 2.5,"0104" to 2.5,"0111" to 2.5,"010C" to 3.0,"010D" to 3.0,"0110" to 5.0)
    private fun evidence(pid:String,now:Double)=samples[pid]?.takeIf{now>=it.second && now-it.second<cutAges.getValue(pid)}?.first
    private val maxAge=if(full)Double.POSITIVE_INFINITY else 5.0
    val samples=mutableMapOf<String,Pair<Double,Double>>()
    var t: Double?=null;var km=0.0;var fuel=0.0;var pairKm=0.0;var pairFuel=0.0
    var kmSeconds=0.0;var fuelSeconds=0.0;var pairSeconds=0.0
    var hasSpeed=false;var hasFuel=false;var estimated=false
    fun get(c: String,now: Double): Double?=samples[c]?.takeIf{now-it.second>=0&&now-it.second<maxAge}?.first
    fun rate(now: Double): Pair<Double?,String> {

        val rpm=get("010C",now);if(rpm==0.0)return 0.0 to "发动机停止"
        if(cutActive)return 0.0 to "滑行断油估算"
        val maf=get("0110",now)
        if(rpm==null||maf==null||maf<=0)return null to "等待燃油数据"
        val afr=((get("0144",now)?:1.0)*14.7).takeIf{it in 8.0..22.0}?:14.7
        return maf/afr/745*3600 to "MAF 汽油估算"
    }
    fun update(c: String,v: Double?,now: Double,sampled: Double=now) {
        updateMany(mapOf(c to v),now,sampled)
    }
    fun updateMany(readings: Map<String, Double?>, now: Double, sampled: Double=now) {
        val previous=t
        if(previous!=null) {
            require(now>=previous){"Time moved backwards"}
            val expiries=samples.values.map{it.second+maxAge} + cutAges.mapNotNull{(pid,age)->samples[pid]?.second?.plus(age)} + listOfNotNull(candidateSince?.plus(.4))
            val breaks=(listOf(previous,now)+expiries.filter{it>previous&&it<now}).distinct().sorted()
            breaks.zipWithNext().forEach{(a,b)->
                updateCut(a)
                val mid=(a+b)/2;val speed=get("010D",mid);val r=rate(mid);val dt=b-a
                if(speed!=null){km+=speed*dt/3600;kmSeconds+=dt}
                if(r.first!=null){fuel+=r.first!!*dt/3600;fuelSeconds+=dt;estimated=estimated||r.second.startsWith("MAF")}
                if(speed!=null&&r.first!=null){pairKm+=speed*dt/3600;pairFuel+=r.first!!*dt/3600;pairSeconds+=dt}
            }
        }
        updateCut(now)
        t=now
        for ((c,v) in readings) {
            if (v == null) samples.remove(c) else samples[c] = v to sampled
        }
        updateCut(now)
        hasSpeed=hasSpeed||get("010D",now)!=null;hasFuel=hasFuel||rate(now).first!=null
        estimated=estimated||rate(now).second.startsWith("MAF")
    }
    fun snapshot(): Map<String,Any?> {
        val now=t?:0.0;val speed=get("010D",now);val r=rate(now)
        return linkedMapOf("distance_km" to km.takeIf{hasSpeed},"fuel_l" to fuel.takeIf{hasFuel},"fuel_rate_lph" to r.first,"fuel_source" to r.second,"instant" to if(speed!=null&&r.first!=null) {if(speed<3)r.first else r.first!!*100/speed} else null,"instant_unit" to if(speed!=null&&speed<3)"L/h" else "L/100km","average_l100km" to (pairFuel*100/pairKm).takeIf{pairKm>=.01},"distance_seconds" to kmSeconds,"fuel_seconds" to fuelSeconds,"paired_seconds" to pairSeconds,"includes_maf_estimate" to estimated)
    }
}
data class Sample(val t: Double,val text: String)
data class Tape(val profile: String,val samples: Map<String,List<Sample>>,val discovery: Map<String,String>,val origin: Double,val duration: Double,val vehicle:String=profile)
data class Reply(val command: String,val bytes: ByteArray,val t: Double?=null,val sampled: Double?=null,val cycle: Int=0,val header:String="7E0")
class ReplayElm(val tape: Tape,val speed: Double,val loop: Boolean,val clock: ()->Double) {
    var echo=true;var spaces=true;var headers=false;var lf=false;var header="7E0"
    var started: Double?=null
    private val pending=StringBuilder();private var discard=false;private var afterCr=false
    fun reset(){echo=true;spaces=true;headers=false;lf=false;header="7E0"}
    fun command(input: String): Reply {
        val c=norm(input);val oldEcho=echo
        var stamp: Double?=null;var sampled: Double?=null;var cycle=0
        val response=if(c.startsWith("AT")) when {
            c in listOf("ATZ","ATWS","ATD")->{reset();if(c=="ATD")"OK\r" else "ELM327 v1.5\r"}
            c=="ATI"->"ELM327 v1.5\r";c=="ATRV"->"NO DATA\r";c=="ATDPN"->"6\r";c=="ATDP"->"ISO 15765-4 (CAN 11/500)\r"
            c.matches(Regex("AT[EHSL][01]"))->{val on=c.last()=='1';when(c[2]){'E'->echo=on;'H'->headers=on;'S'->spaces=on;'L'->lf=on};"OK\r"}
            c.matches(Regex("ATSH[0-9A-F]{3}"))->{header=c.drop(4);"OK\r"}
            c in listOf("ATSP0","ATSP6","ATSPA6","ATTP6","ATAL","ATPC","ATAR","ATCRA")||c.matches(Regex("AT(?:AT[012]|ST[0-9A-F]{2}|CAF[01]|CFC[01]|CRA[0-9A-F]{3}|FCSM[012]|FCSH[0-9A-F]{3}|FCSD[0-9A-F]{6}|FCSD2A300000|CEA(?:2A)?|CER(?:2A|F1))"))->"OK\r"
            else->"?\r"
        } else {
            val key="$header/$c"
            var result=tape.discovery[key]
            if(result==null) {
                if(started==null)started=clock()
                var elapsed=(clock()-started!!)*speed
                if(loop){cycle=floor(elapsed/tape.duration).toInt();elapsed%=tape.duration}
                stamp=tape.origin+min(elapsed,tape.duration)
                val rows=tape.samples[key].orEmpty()
                // Binary search keeps long recordings responsive.
                var low=0;var high=rows.size
                while(low<high){val mid=(low+high)/2;if(rows[mid].t<=stamp)low=mid+1 else high=mid}
                val row=if(low>0&&elapsed<=tape.duration)rows[low-1] else null
                sampled=row?.t;result=row?.text?:"NO DATA\r"
            }
            if(headers)"NO DATA\r" else result
        }
        val formatted=if(spaces)response else response.split('\r').joinToString("\r"){if(it.matches(Regex("[0-9a-fA-F :]+")))it.replace(" ","") else it}
        var out=(if(oldEcho)input+"\r" else "")+formatted
        if(lf)out=out.replace("\r","\r\n")
        return Reply(input,(out+">").toByteArray(Charsets.US_ASCII),stamp,sampled,cycle,header)
    }
    fun feed(bytes: ByteArray): List<Reply> {
        val out=mutableListOf<Reply>()
        bytes.forEach { b->val c=(b.toInt() and 255).toChar()
            if(c=='\n'&&afterCr){afterCr=false;return@forEach}
            afterCr=c=='\r'
            if(c=='\r'||c=='\n') {
                val cmd=pending.toString().trim();pending.clear()
                out+=if(discard)Reply("<oversize command>","?\r>".toByteArray()) else if(cmd.isEmpty())Reply("","\r>".toByteArray()) else command(cmd)
                discard=false
            } else if(!discard) {if(pending.length>=256){pending.clear();discard=true}else pending.append(c)}
        };return out
    }
}
