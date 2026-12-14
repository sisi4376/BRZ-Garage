package com.brz.gauge.trips

import org.json.JSONObject

internal data class TransferMergeResult(val snapshot: TransferSnapshot, val added: Int,
    val updated: Int, val removed: Int, val unchanged: Int, val conflicts: Int,
    val recordConflicts: Int, val preferenceConflicts: Int, val cacheConflicts: Int) {
    fun summary() = "新增 $added 条\n更新 $updated 条\n删除 $removed 条\n重复或未变化 $unchanged 条\n记录冲突 $recordConflicts 组\n设置差异 $preferenceConflicts 项\n缓存差异 $cacheConflicts 组"
}

internal object TransferMerge {
    /** Only used after the owner identifies two platform addresses as the same gauge. */
    fun forBoundGauge(snapshot: TransferSnapshot, address: String): TransferSnapshot {
        val source = snapshot.gauge
        require(TransferSchema.gaugePattern.matches(source) && TransferSchema.gaugePattern.matches(address))
        if (source == address) return snapshot
        require(address !in snapshot.devices && snapshot.preferences.keys.none { it.endsWith("_$address") } &&
            snapshot.tables.values.none { rows -> rows.any { it["device_id"] == address } }) {
            "数据包已包含当前地址的独立记录，请按原地址导入"
        }
        return snapshot.copy(
            gauge = address,
            tables = snapshot.tables.mapValues { (_, rows) -> rows.map {
                if (it["device_id"] == source) it + ("device_id" to address) else it
            } },
            preferences = snapshot.preferences.mapKeys { (key, _) ->
                if (key.endsWith("_$source")) key.removeSuffix(source) + address else key
            },
            devices = snapshot.devices.mapKeys { (key, _) -> if (key == source) address else key },
        ).also(TransferSchema::validate)
    }
    private fun preferencesEqual(key: String, a: Map<String, Any?>, b: Map<String, Any?>): Boolean {
        if (a == b) return true
        if (a["type"] != b["type"] || !key.startsWith("vehicle_registration_")) return false
        return runCatching {
            val x = JSONObject(a["value"] as String); val y = JSONObject(b["value"] as String)
            val keys = x.keys().asSequence().toSet()
            keys == y.keys().asSequence().toSet() && keys.all { x.get(it) == y.get(it) }
        }.getOrDefault(false)
    }

    // Link exits and undo markers across both phones, including events for
    // which one side only has a deletion marker.
    private fun assetFamilies(local: TransferSnapshot, incoming: TransferSnapshot): Map<String, String> {
        val parents = mutableMapOf<String, String>()
        fun root(id: String): String {
            var current = id
            while (current in parents) current = parents.getValue(current)
            var child = id
            while (child in parents) {
                val next = parents.getValue(child)
                parents[child] = current
                child = next
            }
            return current
        }
        val eventKinds = setOf("asset_sale", "asset_retire", "asset_cancel")
        val validRef = Regex("[0-9a-f]{32}")
        (local.tables.getValue("expenses") + incoming.tables.getValue("expenses")).forEach { row ->
            val ref = row["asset_ref"] as String
            if (row["ledger_kind"] !in eventKinds || !validRef.matches(ref)) return@forEach
            val event = root(row["transfer_id"] as String)
            val target = root(ref)
            if (event != target) parents[event] = target
        }
        parents.keys.forEach { root(it) }
        return parents
    }

    private val measurementGroups = listOf(
        listOf("odometer_calibration_m", "odometer_anchor_trip"),
        listOf("custom_base_distance", "custom_base_duration", "custom_base_fuel", "custom_reset_at")
    )
    private val manualFuel = listOf("manual_fuel_percent", "manual_fuel_baseline_ml")
    private fun preferenceGroup(key: String): List<String> {
        if (key in manualFuel) return manualFuel
        val suffix = key.takeLast(18)
        if (suffix.startsWith("_") && TransferSchema.gaugePattern.matches(suffix.drop(1))) {
            val prefix = key.dropLast(18)
            measurementGroups.firstOrNull { prefix in it }?.let { group -> return group.map { it + suffix } }
        }
        return listOf(key)
    }

    fun merge(local: TransferSnapshot, incoming: TransferSnapshot, preferIncoming: Boolean): TransferMergeResult {
        TransferSchema.validate(local)
        TransferSchema.validate(incoming)
        val output = local.tables.mapValues { (_, rows) -> rows.toMutableList() }.toMutableMap()
        var recordConflicts = 0
        var preferenceConflicts = 0
        var cacheConflicts = 0
        val revisionGauges = incoming.preferences.keys.filter { key ->
            key.startsWith("refuel_history_revision_") && local.preferences[key]?.get("value") != null &&
                incoming.preferences[key]?.get("value") != null && local.preferences[key]?.get("value") != incoming.preferences[key]?.get("value")
        }.map { it.removePrefix("refuel_history_revision_") }.toSet()
        val handled = HashSet<String>()
        val assets = assetFamilies(local, incoming)
        fun choose(a: Map<String, List<TransferRow>>, b: Map<String, List<TransferRow>>, count: Boolean,
                   expense: Boolean): Map<String, List<TransferRow>> {
            fun normalized(v: Map<String, List<TransferRow>>) = v.mapValues { (_, rows) -> rows.toSet() }
            val left = normalized(a)
            val right = normalized(b)
            if (left == right) return a
            // A new exit or cancellation on just one phone is an addition,
            // while divergent histories require choosing the whole asset.
            if (expense) {
                if (left.all { (name, rows) -> rows.containsAll(right.getValue(name)) }) return a
                if (right.all { (name, rows) -> rows.containsAll(left.getValue(name)) }) return b
            }
            if (count) recordConflicts++
            return if (preferIncoming) b else a
        }
        TransferSchema.tables.forEach { table ->
            if (!handled.add(table.name)) return@forEach
            val names = listOfNotNull(table.name, table.deletedTable)
            handled.addAll(names)
            // A split parent, its children and their tombstones form one indivisible edit.
            fun group(row: TransferRow): String {
                if (table.name == "expenses") return table.key(row).let { assets[it] ?: it }
                if (table.name != "trips") return table.key(row)
                val id = row.getValue("trip_id") as Long
                val parent = if (id < 0) (-id - 1L) / 2L else id
                return "${row["device_id"]}|$parent"
            }
            fun groups(snapshot: TransferSnapshot): Map<String, Map<String, List<TransferRow>>> {
                val keys = names.flatMap { name -> snapshot.tables.getValue(name).map(::group) }.toSet()
                val indexed = names.associateWith { snapshot.tables.getValue(it).groupBy(::group) }
                return keys.associateWith { key -> names.associateWith { indexed.getValue(it)[key].orEmpty() } }
            }
            val a = groups(local)
            val b = groups(incoming)
            val merged = a.toMutableMap()
            b.forEach { (key, rows) ->
                val count = table.name != "refuel" || rows.getValue(table.name).firstOrNull()?.get("device_id") !in revisionGauges
                merged[key] = a[key]?.let { choose(it, rows, count, table.name == "expenses") } ?: rows
            }
            names.forEach { name -> output[name] = merged.values.flatMap { it.getValue(name) }.toMutableList() }
        }
        // Refuel node deletion can merge adjacent rows without changing their IDs.
        // When generations differ, resolve that vehicle's whole refuel history together.
        val revisions = (local.preferences.keys + incoming.preferences.keys).filter { it.startsWith("refuel_history_revision_") }
        revisions.forEach { key ->
            val a = local.preferences[key]?.get("value")
            val b = incoming.preferences[key]?.get("value")
            if (a != null && b != null && a != b) {
                val gauge = key.removePrefix("refuel_history_revision_")
                recordConflicts++
                output.getValue("refuel").removeAll { it["device_id"] == gauge }
                output.getValue("refuel").addAll((if (preferIncoming) incoming else local).tables.getValue("refuel")
                    .filter { it["device_id"] == gauge })
            }
        }
        val prefs = local.preferences.toMutableMap()
        // An imported measurement must never inherit the other phone's anchor.
        val mergedPreferences = mutableSetOf<String>()
        incoming.preferences.keys.forEach { key ->
            if (key in mergedPreferences) return@forEach
            val group = preferenceGroup(key)
            mergedPreferences.addAll(group)
            val conflict = group.any { k ->
                val old = local.preferences[k]
                val value = incoming.preferences[k]
                old != null && old["value"] != null && (value == null || !preferencesEqual(k, old, value))
            }
            if (conflict) {
                if (!key.startsWith("refuel_history_revision_") || key.removePrefix("refuel_history_revision_") !in revisionGauges) preferenceConflicts++
                if (!preferIncoming) return@forEach
            }
            group.forEach { k ->
                val value = incoming.preferences[k]
                if (value != null) prefs[k] = value
                else if (k in prefs) prefs[k] = prefs.getValue(k) + ("value" to null)
            }
        }
        val devices = local.devices.toMutableMap()
        val groups = listOf("vehicle" to "vehicle_at", "last_fuel" to "last_fuel_at",
            "refuel" to "refuel_meta_at", "gauge_settings" to "gauge_settings_at",
            "firmware" to "firmware_at", "time" to "time_at")
        incoming.devices.forEach { (gauge, value) ->
            val old = devices[gauge]
            if (old == null) devices[gauge] = value else {
                val merged = old.toMutableMap()
                groups.forEach { (prefix, stamp) ->
                    val oldAt = old[stamp] as? Long ?: 0L
                    val incomingAt = value[stamp] as? Long ?: 0L
                    val keys = value.keys.filter { it == stamp || it.startsWith("${prefix}_") }
                    val differs = keys.any { it != "vehicle_data" && old[it] != value[it] }
                    if (differs && oldAt == incomingAt) cacheConflicts++
                    if (incomingAt > oldAt || incomingAt == oldAt && preferIncoming)
                        keys.forEach { merged[it] = value[it] }
                }
                devices[gauge] = merged
            }
        }
        val knownGauges = (devices.keys + output.values.flatten().mapNotNull { it["device_id"] as? String } +
            prefs.keys.mapNotNull { Regex("([0-9A-F]{2}(?::[0-9A-F]{2}){5})$").find(it)?.value })
            .filter { TransferSchema.gaugePattern.matches(it) }.toSet()
        val gauge = local.gauge.ifEmpty { incoming.gauge }.ifEmpty { knownGauges.singleOrNull().orEmpty() }
        val result = TransferSnapshot(output, prefs, gauge, devices = devices)
        TransferSchema.validate(result)
        var added = 0; var updated = 0; var removed = 0; var unchanged = 0
        TransferSchema.tables.filter { it.name != "deleted_trips" && !it.name.endsWith("_deleted") }.forEach { table ->
            val a = local.tables.getValue(table.name).associateBy(table::key)
            val b = result.tables.getValue(table.name).associateBy(table::key)
            b.forEach { (id, row) -> when {
                id !in a -> added++
                a[id] != row -> updated++
                else -> unchanged++
            } }
            removed += a.keys.count { it !in b }
        }
        return TransferMergeResult(result, added, updated, removed, unchanged, recordConflicts + preferenceConflicts + cacheConflicts, recordConflicts, preferenceConflicts, cacheConflicts)
    }
}
