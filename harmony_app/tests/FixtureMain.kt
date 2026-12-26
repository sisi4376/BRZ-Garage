package com.brz.gauge.trips
import java.io.File
internal object BuildConfig { const val VERSION_NAME = "android-reference" }
fun main(args: Array<String>) {
  val root = File(args[0])
  if (args.getOrNull(1) == "verify") {
    val original = TransferArchive.read(File(root, "android.zip").inputStream())
    // Optional copies saved through the native document picker after importing android.zip.
    // Extra local preferences are valid, but every transferred field must still be present.
    for (file in args.drop(2)) {
      val returned = TransferArchive.read(File(file).inputStream())
      check(returned.gauge == original.gauge) { "Different archive gauge in $file" }
      check(returned.tables == original.tables) { "Record or deletion marker changed in $file" }
      check(returned.devices == original.devices) { "Device cache changed in $file" }
      val legacyExport = File(file).name.endsWith("-v7.zip")
      val expected = original.preferences.filterKeys { !legacyExport || !it.startsWith("page_layout_") }
      check(expected.all { (key, value) -> returned.preferences[key] == value }) { "Settings changed in $file" }
      if (legacyExport) check(returned.preferences.none { it.key.startsWith("page_layout_") })
      println("PASS Android read native Harmony export ${File(file).name}, ${original.tables.size} tables, ${expected.size} source preferences and device cache")
    }
    val roundtrip = TransferArchive.read(File(root, "harmony.zip").inputStream())
    check(original.tables == roundtrip.tables)
    check(original.preferences == roundtrip.preferences)
    check(original.devices == roundtrip.devices)
    check(original.gauge == roundtrip.gauge)
    val address = "C2:00:00:00:00:02"
    val mapped = TransferMerge.forBoundGauge(original, address)
    val harmonyMapped = TransferArchive.read(File(root, "harmony-mapped.zip").inputStream())
    check(mapped == harmonyMapped && TransferMerge.forBoundGauge(mapped, original.gauge) == original)
    val collision = original.copy(devices = original.devices + (address to original.devices.getValue(original.gauge)))
    check(runCatching { TransferMerge.forBoundGauge(collision, address) }.isFailure)
    val legacy = TransferArchive.read(File(root,"harmony-legacy.zip").inputStream())
    check(legacy.tables == original.tables && legacy.devices == original.devices)
    check(legacy.preferences == original.preferences.filterKeys { !it.startsWith("page_layout_") })
    val layout = GaugeLayout.parse(File(root,"harmony-layout.bin").readBytes())
    check(layout != null && layout.pages == listOf(86,5) && layout.usesFourSlots)
    val ledger = TransferArchive.read(File(root,"harmony-ledger.zip").inputStream())
    check(ledger.tables.getValue("expenses").size == 2)
    check(ledger.tables.getValue("expenses").any { it["ledger_kind"] == "asset_retire" && it["asset_ref"] == "1".repeat(32) && it["amount"] == 0.0 })
    check(ledger.tables.getValue("expenses_deleted").single()["transfer_id"] == "2".repeat(32))
    check(ledger.preferences.getValue("vehicle_registration_AA:BB:CC:DD:EE:01")["value"].toString().contains("\"estimated\":false"))
    val left = TransferArchive.read(File(root, "merge-left.zip").inputStream())
    val right = TransferArchive.read(File(root, "merge-right.zip").inputStream())
    for (preferIncoming in listOf(false, true)) {
      val name = if (preferIncoming) "incoming" else "local"
      val expected = TransferArchive.read(File(root, "merge-$name.zip").inputStream())
      val result = TransferMerge.merge(left, right, preferIncoming)
      check(result.recordConflicts == 1 && result.preferenceConflicts == 3)
      check(result.snapshot.copy(createdAt = expected.createdAt) == expected)
    }
    val purchase = left.copy(tables = left.tables + ("expenses" to left.tables.getValue("expenses").take(1)))
    check(TransferMerge.merge(purchase, left, false).snapshot.tables == left.tables)
    check(TransferMerge.merge(left, purchase, true).snapshot.tables == left.tables)
    println("PASS Android and Harmony resolve divergent asset events and linked calibration values identically")
    println("PASS Harmony-authored asset registration, retirement, sale deletion and vehicle registration read by Android")
    println("PASS Android -> Harmony -> Android roundtrip, all nine datasets, preferences and device state")
    return
  }
  val gauge = "AA:BB:CC:DD:EE:01"
  for (limit in listOf(20, 244)) {
    val upload = TpmsUpload("test", "ZC6", ByteArray(37456) { (it * 37).toByte() })
    upload.capacity = limit
    File(root, "android-art-$limit.bin").outputStream().use { stream ->
      while (!upload.sent) {
        val packet = upload.next()
        check(packet.size in 5..limit)
        stream.write(packet.size)
        stream.write(packet)
      }
    }
  }
  File(root,"android-layout.bin").writeBytes(GaugeLayout.default.packet())
  File(root,"android-legacy-layout.bin").writeBytes(checkNotNull(GaugeLayout.default.legacyPacket()))
  val withTpms = GaugeLayout.default.copy(pages = listOf(4,5,0,1,105,3,2,6,8,7))
  File(root,"android-tpms-layout.bin").writeBytes(withTpms.packet())
  var uid = 1
  val tables = TransferSchema.tables.associate { table ->
    val row = table.columns.mapValues { (name, column) ->
      if (column.nullable) null else when (column.kind) {
        'T' -> when(name) { "device_id" -> gauge; "transfer_id" -> (uid++).toString(16).padStart(32,'0'); else -> "中文记录 🏎" }
        'R' -> 123.45
        else -> when(name) { "trip_id", "interval_id" -> if(table.name=="deleted_trips") 99L else 1L; "category" -> 2L; else -> 0L }
      }
    }.toMutableMap()
    if(table.name=="expenses") {
      row["maintenance_type"]=3L; row["ledger_kind"]="insurance"; row["income"]=0L
      row["due_epoch_day"]=21365L; row["start_epoch_day"]=21000L
      row["party"]="测试保险公司"; row["item_name"]="商业险"
    }
    table.name to listOf(row.toMap())
  }
  val prefs = mapOf(
    "vehicle_registration_$gauge" to mapOf("type" to "string", "value" to """{"registeredDay":18000,"regularPrivateCar":true,"inspectionDueDay":21365,"estimated":true}"""),
    "page_layout_$gauge" to mapOf("type" to "string","value" to "4,5,0,1,3,2,6,8,7/0,1,2,0,2,3,4,1,0,8,0,2,8,5,6,4,7,10,11"),
    "vehicle_display_name" to mapOf("type" to "string", "value" to "BRZ 测试"),
    "default_start_tab" to mapOf("type" to "int", "value" to 2L),
    "refined_accounting_ui" to mapOf("type" to "boolean", "value" to true),
    "refined_home_ui" to mapOf("type" to "boolean", "value" to false),
    "appearance.ZD8_finish" to mapOf("type" to "string", "value" to "satin"),
    "custom_base_distance_$gauge" to mapOf("type" to "long", "value" to 4000000000L),
    "refuel_history_revision_$gauge" to mapOf("type" to "int", "value" to 7L))
  val device = TransferSchema.deviceStateTypes.mapValues { (_, type) ->
    when { type.endsWith("?") -> null; type == "boolean" -> false; else -> 0L }
  }.toMutableMap()
  device["vehicle_data"] = "AQIDBA=="; device["vehicle_fuel_percent"] = 62.5
  device["vehicle_total_distance"] = 456789L; device["vehicle_average"] = 8.2
  device["vehicle_max_decel"] = -92L; device["vehicle_at"] = 1780000001000L
  device["last_fuel_percent"] = 62.5; device["last_fuel_at"] = 1780000001100L
  device["gauge_settings_data"] = "AQIDBA=="; device["gauge_settings_at"] = 1780000001200L
  device["firmware_version"] = "2.6.0"; device["firmware_at"] = 1780000001300L
  device["time_at"] = 1780000001400L; device["time_verified"] = true
  TransferArchive.write(TransferSnapshot(tables,prefs,gauge,1780000000000, mapOf(gauge to device)),File(root,"android.zip").outputStream())
  println("PASS Android generated deflated ZIP fixture with descriptors")
}
