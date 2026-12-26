package com.brz.gauge.trips

import android.content.Context
import android.util.Base64

class AppState(context: Context) {
    private val customContext = context
    val prefs = context.getSharedPreferences("vehicle_companion", Context.MODE_PRIVATE)
    init { CustomTripDatabase.recover(context) }

    private fun recoverCustomTrip() {
        if (CustomTripDatabase.recoveryRequired) CustomTripDatabase.recover(customContext)
    }

    /**
     * Some development builds stored newly introduced numeric preferences as
     * strings. SharedPreferences throws ClassCastException instead of returning
     * the supplied default in that situation, which can otherwise crash the app
     * while the home page is being created after an in-place update.
     */
    private fun compatibleInt(key: String, defaultValue: Int): Int {
        return try {
            prefs.getInt(key, defaultValue)
        } catch (_: ClassCastException) {
            val recovered = when (val raw = prefs.all[key]) {
                is Number -> raw.toInt()
                is String -> raw.toIntOrNull() ?: defaultValue
                else -> defaultValue
            }
            prefs.edit().putInt(key, recovered).apply()
            recovered
        }
    }
    private fun compatibleString(key: String, defaultValue: String? = null): String? {
        return try {
            prefs.getString(key, defaultValue)
        } catch (_: ClassCastException) {
            val recovered = try {
                prefs.all[key]?.toString()?.takeIf { it.isNotEmpty() }
            } catch (_: RuntimeException) {
                null
            }
            try {
                val edit = prefs.edit()
                if (recovered == null) edit.remove(key) else edit.putString(key, recovered)
                edit.apply()
            } catch (_: RuntimeException) { }
            recovered ?: defaultValue
        }
    }
    private fun compatibleLongOrNull(key: String): Long? {
        if (!prefs.contains(key)) return null
        return try {
            prefs.getLong(key, 0L)
        } catch (_: ClassCastException) {
            val recovered = when (val raw = prefs.all[key]) {
                is Number -> raw.toLong()
                is String -> raw.toLongOrNull()
                else -> null
            }
            if (recovered == null) prefs.edit().remove(key).apply()
            else prefs.edit().putLong(key, recovered).apply()
            recovered
        }
    }
    private fun compatibleBoolean(key: String, defaultValue: Boolean): Boolean {
        return try {
            prefs.getBoolean(key, defaultValue)
        } catch (_: ClassCastException) {
            val recovered = when (val raw = prefs.all[key]) {
                is Boolean -> raw
                is Number -> raw.toInt() != 0
                is String -> raw.equals("true", true) || raw == "1"
                else -> defaultValue
            }
            prefs.edit().putBoolean(key, recovered).apply()
            recovered
        }
    }
    private fun odometerKey(prefix: String, deviceId: String): String =
        "${prefix}_${deviceId.trim().uppercase()}"
    private fun lastFuelKey(deviceId: String): String =
        "last_gauge_fuel_percent_${deviceId.trim().uppercase()}"
    private fun deviceKey(prefix: String, deviceId: String = dataDeviceId): String =
        "${prefix}_${deviceId.trim().uppercase()}"
    var address: String
        // Also normalize older saved bindings on read, so an in-place update
        // restores the existing companion association without rebinding.
        get() = GaugeBluetoothAddress.normalize(prefs.getString("address", "") ?: "")
        set(value) { prefs.edit().putString("address", GaugeBluetoothAddress.normalize(value)).apply() }
    /** Vehicle selected for offline data; this never establishes a Bluetooth binding. */
    val dataDeviceId: String
        get() {
            address.takeIf { it.isNotBlank() }?.let { return it.trim().uppercase() }
            compatibleString("archive_gauge")?.takeIf { TransferSchema.gaugePattern.matches(it) }?.let { return it }
            // Recover packages imported by older releases which omitted the active vehicle.
            val suffix = Regex("([0-9A-F]{2}(?::[0-9A-F]{2}){5})$")
            return prefs.all.keys.mapNotNull { suffix.find(it)?.value }.toSet().singleOrNull().orEmpty()
        }
    /** Assign an unbound vehicle's registration once, on its first selected gauge. */
    private fun adoptLocalRegistration() {
        val device = dataDeviceId
        if (device.isBlank()) return
        val localKey = REGISTRATION_PREFIX + "local"
        val local = compatibleString(localKey) ?: return
        if (prefs.contains(REGISTRATION_PREFIX + device)) return
        val edit = prefs.edit()
        edit.putString(REGISTRATION_PREFIX + device, local)
        edit.remove(localKey).apply()
    }
    internal fun vehicleRegistration(device: String = dataDeviceId.ifBlank { "local" }): VehicleRegistration? {
        adoptLocalRegistration()
        return VehicleRegistration.decode(compatibleString(REGISTRATION_PREFIX + device))
    }
    internal fun saveVehicleRegistration(value: VehicleRegistration?, device: String = dataDeviceId.ifBlank { "local" }) {
        require(device == "local" || TransferSchema.gaugePattern.matches(device))
        adoptLocalRegistration()
        val edit = prefs.edit()
        if (value == null) edit.remove(REGISTRATION_PREFIX + device)
        else edit.putString(REGISTRATION_PREFIX + device, value.encode())
        edit.apply()
    }
    internal fun vehicleRegistrations(): Map<String, VehicleRegistration> {
        adoptLocalRegistration()
        return prefs.all.keys.filter(::registrationPreference).mapNotNull { key ->
            VehicleRegistration.decode(compatibleString(key))?.let { key.removePrefix(REGISTRATION_PREFIX) to it }
        }.toMap()
    }
    var automatic: Boolean
        get() = compatibleBoolean("automatic", true) && hasAcceptedCurrentUserNotice &&
            !DataTransferSession.busy && !DataTransferSession.recoveryRequired
        set(value) { prefs.edit().putBoolean("automatic", value).apply() }
    val acceptedUserNoticeVersion: Int
        get() = compatibleInt("accepted_user_notice_version", 0)
    val acceptedUserNoticeAt: Long
        get() = compatibleLongOrNull("accepted_user_notice_at") ?: 0L
    val hasAcceptedCurrentUserNotice: Boolean
        get() = acceptedUserNoticeVersion >= UserNotice.VERSION
    fun acceptCurrentUserNotice() {
        prefs.edit()
            .putInt("accepted_user_notice_version", UserNotice.VERSION)
            .putLong("accepted_user_notice_at", System.currentTimeMillis())
            .putString("accepted_user_notice_app_version", BuildConfig.VERSION_NAME)
            .apply()
    }
    fun withdrawUserNotice() {
        prefs.edit()
            .remove("accepted_user_notice_version")
            .remove("accepted_user_notice_at")
            .remove("accepted_user_notice_app_version")
            .putBoolean("automatic", false)
            .apply()
    }
    var maintenanceSevereConditions: Boolean
        get() = compatibleBoolean("maintenance_severe_conditions", false)
        set(value) { prefs.edit().putBoolean("maintenance_severe_conditions", value).apply() }
    var vehicleDisplayName: String
        get() = normalizeVehicleDisplayName(
            prefs.getString("vehicle_display_name", DEFAULT_VEHICLE_DISPLAY_NAME)
                ?: DEFAULT_VEHICLE_DISPLAY_NAME)
        set(value) {
            prefs.edit().putString("vehicle_display_name", normalizeVehicleDisplayName(value)).apply()
        }
    var customLicensePlate: String?
        get() = compatibleString("custom_license_plate")
            ?.let { LicensePlateGenerator.parse(it).plate?.compactText }
        set(value) {
            val normalized = value?.let { LicensePlateGenerator.parse(it).plate?.compactText }
            val edit = prefs.edit()
            if (normalized == null) edit.remove("custom_license_plate")
            else edit.putString("custom_license_plate", normalized)
            edit.apply()
        }
    var showCustomLicensePlate: Boolean
        get() = compatibleBoolean("show_custom_license_plate", false) && customLicensePlate != null
        set(value) { prefs.edit().putBoolean("show_custom_license_plate", value).apply() }
    // Older releases only wrote the key after a manual switch. A missing key
    // on an upgrade therefore means the previous compact layout.
    fun initializeAccountingMode(isFreshInstall: () -> Boolean) {
        if (!prefs.contains("refined_accounting_ui")) {
            refinedAccounting = acceptedUserNoticeVersion == 0 && isFreshInstall()
        }
    }
    var refinedAccounting: Boolean
        get() = compatibleBoolean("refined_accounting_ui", false)
        set(value) { prefs.edit().putBoolean("refined_accounting_ui", value).apply() }
    // Local only. A completed setup must survive notice withdrawal and archive imports.
    fun initializeQuickStart() {
        if (!prefs.contains("quick_start_step")) {
            val firstUse = acceptedUserNoticeVersion == 0 && !prefs.contains("refined_accounting_ui") &&
                !prefs.contains("selected_vehicle_profile") && address.isEmpty()
            quickStartStep = if (firstUse) 1 else 0
        }
    }
    var quickStartStep: Int
        get() = compatibleInt("quick_start_step", 0)
        set(value) { prefs.edit().putInt("quick_start_step", value).apply() }
    var show3DVehicle: Boolean
        get() = compatibleBoolean("show_3d_vehicle", true)
        set(value) { prefs.edit().putBoolean("show_3d_vehicle", value).apply() }
    val selectedVehicleModel: SupportedVehicleModel
        get() = SupportedVehicleModel.fromProfileIndex(
            compatibleInt("selected_vehicle_profile", SupportedVehicleModel.DEFAULT_PROFILE_INDEX)
        ) ?: SupportedVehicleModel.ZD8
    val pendingVehicleProfile: Int?
        get() = compatibleInt("pending_vehicle_profile", -1).takeIf {
            SupportedVehicleModel.fromProfileIndex(it) != null
        }
    fun requestVehicleModel(model: SupportedVehicleModel) {
        prefs.edit().putInt("selected_vehicle_profile", model.profileIndex)
            .putInt("pending_vehicle_profile", model.profileIndex).apply()
    }
    fun confirmVehicleProfile(profileIndex: Int) {
        if (SupportedVehicleModel.fromProfileIndex(profileIndex) == null) return
        val pending = pendingVehicleProfile
        // A newer phone choice may arrive while an older command is being
        // verified. Keep the latest local image/selection stable; the service
        // will send that newer pending profile on the next idle slot.
        if (pending != null && pending != profileIndex) return
        val edit = prefs.edit().putInt("selected_vehicle_profile", profileIndex)
        if (pending == profileIndex) edit.remove("pending_vehicle_profile")
        edit.apply()
    }
    fun adoptVehicleProfileFromGauge(profileIndex: Int) {
        if (pendingVehicleProfile == null) confirmVehicleProfile(profileIndex)
    }
    var tankLitres: Double
        get() = (prefs.getString("tank", "50")?.toDoubleOrNull() ?: 50.0).coerceIn(1.0, 150.0)
        set(value) { prefs.edit().putString("tank", value.toString()).apply() }
    var rangeConsumptionSource: RangeConsumptionSource
        get() = RangeConsumptionSource.fromKey(prefs.getString("range_consumption_source", null))
        set(value) { prefs.edit().putString("range_consumption_source", value.key).apply() }
    var rangeCorrectionFactor: Double
        get() = prefs.getString("range_correction_factor", "1.06")?.toDoubleOrNull()
            ?.takeIf { it.isFinite() && it in 0.5..2.0 } ?: 1.06
        set(value) { prefs.edit().putString("range_correction_factor", value.coerceIn(0.5, 2.0).toString()).apply() }
    val manualFuelPercent: Double?
        get() = prefs.getString("manual_fuel_percent", null)?.toDoubleOrNull()?.takeIf { it in 0.0..100.0 }
    fun setManualFuel(percent: Double, vehicle: VehicleState?) {
        prefs.edit().putString("manual_fuel_percent", percent.coerceIn(0.0, 100.0).toString())
            .putLong("manual_fuel_baseline_ml", vehicle?.totalFuelMl ?: -1L).apply()
    }
    fun clearManualFuel() {
        prefs.edit().remove("manual_fuel_percent").remove("manual_fuel_baseline_ml").apply()
    }
    /**
     * Prefer the ECU tank-level PID. If the car does not expose it, decrease a
     * user-entered fuel level by the fuel consumed since calibration.
     */
    fun effectiveFuelPercent(vehicle: VehicleState?): Double? {
        vehicle?.fuelPercent?.let { return it }
        lastGaugeFuelPercent()?.let { return it }
        val initial = manualFuelPercent ?: return null
        if (vehicle == null) return initial
        var baseline = prefs.getLong("manual_fuel_baseline_ml", -1L)
        if (baseline < 0L || vehicle.totalFuelMl < baseline) {
            baseline = vehicle.totalFuelMl
            prefs.edit().putLong("manual_fuel_baseline_ml", baseline).apply()
        }
        val initialLitres = tankLitres * initial / 100.0
        val remaining = (initialLitres - (vehicle.totalFuelMl - baseline) / 1000.0).coerceAtLeast(0.0)
        return (remaining / tankLitres * 100.0).coerceIn(0.0, 100.0)
    }
    fun status(message: String, connected: Boolean) {
        prefs.edit().putString("status", message).putBoolean("connected", connected)
            .putLong("status_at", System.currentTimeMillis()).apply()
    }
    val connected: Boolean get() = prefs.getBoolean("connected", false)
    fun saveVehicle(bytes: ByteArray) {
        val deviceId = address
        val previousFuel = vehicle()?.fuelPercent
        val parsed = VehicleState.parse(bytes)
        val receivedFuel = parsed?.fuelPercent
        val rememberedFuel = receivedFuel ?: previousFuel ?: lastGaugeFuelPercent(deviceId)
        val edit = prefs.edit()
            .putString("vehicle_$deviceId", Base64.encodeToString(bytes, Base64.NO_WRAP))
            .putLong("vehicle_at_$deviceId", System.currentTimeMillis())
        if (rememberedFuel != null && rememberedFuel.isFinite() && rememberedFuel in 0.0..100.0) {
            edit.putString(lastFuelKey(deviceId), rememberedFuel.toString())
        }
        if (receivedFuel != null) {
            val sequenceKey = deviceKey("last_gauge_fuel_sequence", deviceId)
            val previousSequence = compatibleLongOrNull(sequenceKey)
            val sequence = parsed.fuelSampleSequence
            if (sequence == null || sequence != previousSequence) {
                edit.putLong(deviceKey("last_gauge_fuel_at", deviceId), System.currentTimeMillis())
                if (sequence != null) edit.putLong(sequenceKey, sequence)
            }
        }
        edit.apply()
    }
    fun vehicle(): VehicleState? = try {
        prefs.getString("vehicle_$dataDeviceId", null)?.let { VehicleState.parse(Base64.decode(it, Base64.NO_WRAP)) }
    } catch (_: RuntimeException) { null }
    val vehicleAt: Long get() = prefs.getLong("vehicle_at_$dataDeviceId", 0)
    fun markCurrentTripArchived(record: TripRecord) {
        if (record.deviceId != dataDeviceId) return
        if (currentTripSnapshotArchived()) return
        val current = currentDrivingRecord(dataDeviceId, vehicle()) ?: return
        if (archivedCurrentDriving(record, current)) {
            // Preserve the raw snapshot identity even if the historical row is
            // later edited, split or deleted. A new snapshot no longer matches.
            prefs.edit().putString("archived_vehicle_snapshot_$dataDeviceId",
                prefs.getString("vehicle_$dataDeviceId", null)).apply()
        }
    }
    fun currentTripSnapshotArchived(): Boolean {
        val snapshot = prefs.getString("vehicle_$dataDeviceId", null) ?: return false
        return snapshot == prefs.getString("archived_vehicle_snapshot_$dataDeviceId", null)
    }
    fun lastGaugeFuelPercent(deviceId: String = dataDeviceId): Double? =
        deviceId.takeIf { it.isNotBlank() }
            ?.let { prefs.getString(lastFuelKey(it), null)?.toDoubleOrNull() }
            ?.takeIf { it.isFinite() && it in 0.0..100.0 }
    fun lastGaugeFuelAt(deviceId: String = dataDeviceId): Long =
        deviceId.takeIf { it.isNotBlank() }
            ?.let { compatibleLongOrNull(deviceKey("last_gauge_fuel_at", it)) } ?: 0L

    var showSinceRefuelTrip: Boolean
        get() = compatibleBoolean(deviceKey("show_since_refuel"), false)
        set(value) { prefs.edit().putBoolean(deviceKey("show_since_refuel"), value).apply() }
    var showCustomTrip: Boolean
        get() = compatibleBoolean(deviceKey("show_custom_trip"), false)
        set(value) { prefs.edit().putBoolean(deviceKey("show_custom_trip"), value).apply() }
    val customTripName: String
        get() { recoverCustomTrip(); return normalizeCustomTripName(compatibleString(deviceKey("custom_trip_name"), "")) }
    val customTripResetAtMs: Long
        get() { recoverCustomTrip(); return compatibleLongOrNull(deviceKey("custom_reset_at")) ?: 0L }
    fun setCustomTripName(name: String?) = synchronized(CustomTripDatabase.lock) {
        recoverCustomTrip()
        CustomTripDatabase(customContext).use { it.renameCurrent(dataDeviceId, name.orEmpty()) }
        recoverCustomTrip()
        prefs.edit().putString(deviceKey("custom_trip_name"), normalizeCustomTripName(name)).apply()
    }
    fun resetCustomTrip(vehicle: VehicleState?, name: String? = null) = synchronized(CustomTripDatabase.lock) {
        recoverCustomTrip()
        if (vehicle != null && dataDeviceId.isNotBlank()) {
            commitCustomTripReset(vehicle, name.orEmpty(), null, customTripGeneration())
            return@synchronized
        }
        val edit = prefs.edit()
        if (vehicle == null) {
            CustomTripDatabase(customContext).use {
                it.writableDatabase.delete("custom_reset_state", "device_id=?", arrayOf(dataDeviceId))
            }
            edit.remove(deviceKey("custom_base_distance"))
                .remove(deviceKey("custom_base_duration"))
                .remove(deviceKey("custom_base_fuel"))
                .remove(deviceKey("custom_sync_pending"))
                .remove(deviceKey("custom_generation"))
                .remove(deviceKey("custom_wire_token"))
                .remove(deviceKey("custom_sync_status"))
        } else {
            edit.putLong(deviceKey("custom_base_distance"), vehicle.totalDistanceM)
                .putLong(deviceKey("custom_base_duration"), vehicle.totalDurationS)
                .putLong(deviceKey("custom_base_fuel"), vehicle.totalFuelMl)
                .putBoolean(deviceKey("custom_sync_pending"), true)
        }
        edit.putString(deviceKey("custom_trip_name"), normalizeCustomTripName(name))
            .putLong(deviceKey("custom_reset_at"), System.currentTimeMillis()).apply()
    }
    fun customTrip(vehicle: VehicleState?): Triple<Long, Long, Long>? {
        recoverCustomTrip()
        vehicle ?: return null
        val distance = compatibleLongOrNull(deviceKey("custom_base_distance")) ?: run {
            resetCustomTrip(vehicle)
            vehicle.totalDistanceM
        }
        val duration = compatibleLongOrNull(deviceKey("custom_base_duration")) ?: vehicle.totalDurationS
        val fuel = compatibleLongOrNull(deviceKey("custom_base_fuel")) ?: vehicle.totalFuelMl
        return Triple(
            (vehicle.totalDistanceM - distance).coerceAtLeast(0L),
            (vehicle.totalDurationS - duration).coerceAtLeast(0L),
            (vehicle.totalFuelMl - fuel).coerceAtLeast(0L),
        )
    }
    fun customTripBaseline(): Triple<Long, Long, Long>? {
        recoverCustomTrip()
        val distance = compatibleLongOrNull(deviceKey("custom_base_distance")) ?: return null
        val duration = compatibleLongOrNull(deviceKey("custom_base_duration")) ?: return null
        val fuel = compatibleLongOrNull(deviceKey("custom_base_fuel")) ?: return null
        return Triple(distance.coerceAtLeast(0L), duration.coerceAtLeast(0L), fuel.coerceAtLeast(0L))
    }
    val pendingCustomTripSync: Boolean
        get() { recoverCustomTrip(); return compatibleBoolean(deviceKey("custom_sync_pending"), false) }
    val customTripSyncStatus: String
        get() { recoverCustomTrip(); return compatibleString(deviceKey("custom_sync_status"), "pending") ?: "pending" }
    fun customTripGeneration(): String {
        recoverCustomTrip()
        return compatibleString(deviceKey("custom_generation")) ?: "legacy:$customTripResetAtMs:${customTripBaseline()}"
    }
    fun commitCustomTripReset(vehicle: VehicleState, name: String, archive: CustomTripInterval?,
                              expectedGeneration: String, resetAtMs: Long = System.currentTimeMillis()): Boolean = synchronized(CustomTripDatabase.lock) {
        recoverCustomTrip()
        val saved = CustomTripDatabase(customContext).use { db ->
            db.archiveAndReset(dataDeviceId, expectedGeneration, customTripGeneration(), archive, name,
                Triple(vehicle.totalDistanceM, vehicle.totalDurationS, vehicle.totalFuelMl), resetAtMs)
        }
        recoverCustomTrip()
        saved
    }
    fun customTripSyncRequest(): CustomTripSyncRequest? = synchronized(CustomTripDatabase.lock) {
        recoverCustomTrip()
        val baseline = customTripBaseline() ?: return@synchronized null
        if (compatibleLongOrNull(deviceKey("custom_wire_token")) == null ||
            !CustomTripDatabase(customContext).use { it.hasCurrent(dataDeviceId, customTripGeneration()) }) {
            CustomTripDatabase(customContext).use { db ->
                db.archiveAndReset(dataDeviceId, customTripGeneration(), customTripGeneration(), null,
                    customTripName, baseline, customTripResetAtMs)
            }
            recoverCustomTrip()
        }
        CustomTripSyncRequest(customTripGeneration(), compatibleLongOrNull(deviceKey("custom_wire_token")) ?: return@synchronized null,
            baseline.first, baseline.second, baseline.third)
    }
    fun confirmCustomTripSync(request: CustomTripSyncRequest, actual: Triple<Long,Long,Long>?): Boolean = synchronized(CustomTripDatabase.lock) {
        recoverCustomTrip()
        if (customTripGeneration() != request.generation || customTripBaseline() != Triple(request.distanceM, request.durationS, request.fuelMl)) return@synchronized false
        val updated = CustomTripDatabase(customContext).use {
            it.updateSync(dataDeviceId, request, actual, if (actual == null) "legacy_sent" else "confirmed")
        }
        recoverCustomTrip()
        updated
    }
    fun saveRefuelMeta(meta: TripBleProtocol.RefuelMeta) {
        prefs.edit()
            .putLong(deviceKey("refuel_start"), meta.currentStartEpochS)
            .putLong(deviceKey("refuel_duration"), meta.currentDurationS)
            .putLong(deviceKey("refuel_distance"), meta.currentDistanceM)
            .putLong(deviceKey("refuel_fuel"), meta.currentFuelMl)
            .putInt(deviceKey("refuel_protocol"), meta.protocolVersion)
            .putLong(deviceKey("refuel_meta_at"), System.currentTimeMillis())
            .apply()
    }
    val refuelHistoryRevision: Int?
        get() {
            val key = deviceKey("refuel_history_revision")
            return if (prefs.contains(key)) compatibleInt(key, 0) else null
        }
    fun confirmRefuelHistoryRevision(revision: Int) {
        prefs.edit().putInt(deviceKey("refuel_history_revision"), revision and 0xffff).apply()
    }
    fun currentRefuelMeta(): TripBleProtocol.RefuelMeta? {
        val at = compatibleLongOrNull(deviceKey("refuel_meta_at")) ?: return null
        if (at <= 0L) return null
        return TripBleProtocol.RefuelMeta(
            count = 0, oldestId = 0, newestId = 0,
            currentStartEpochS = compatibleLongOrNull(deviceKey("refuel_start")) ?: 0L,
            currentDurationS = compatibleLongOrNull(deviceKey("refuel_duration")) ?: 0L,
            currentDistanceM = compatibleLongOrNull(deviceKey("refuel_distance")) ?: 0L,
            currentFuelMl = compatibleLongOrNull(deviceKey("refuel_fuel")) ?: 0L,
            historyRevision = refuelHistoryRevision ?: 0,
            protocolVersion = compatibleInt(deviceKey("refuel_protocol"), 1),
        )
    }
    val pendingRefuelReset: Boolean
        get() = compatibleBoolean(deviceKey("pending_refuel_reset"), false)
    fun requestRefuelReset() {
        if (address.isNotBlank()) prefs.edit().putBoolean(deviceKey("pending_refuel_reset"), true).apply()
    }
    fun confirmRefuelReset() {
        prefs.edit().remove(deviceKey("pending_refuel_reset")).apply()
    }
    val pendingRefuelDeleteId: Long?
        get() = compatibleLongOrNull(deviceKey("pending_refuel_delete_id"))?.takeIf { it > 0L }
    fun requestRefuelDelete(id: Long) {
        if (address.isNotBlank() && id > 0L) {
            prefs.edit().putLong(deviceKey("pending_refuel_delete_id"), id).apply()
        }
    }
    fun confirmRefuelDelete() {
        prefs.edit().remove(deviceKey("pending_refuel_delete_id")).apply()
    }
    val pendingRefuelDiscardOldestId: Long?
        get() = compatibleLongOrNull(deviceKey("pending_refuel_discard_oldest_id"))?.takeIf { it > 0L }
    fun requestRefuelDiscardOldest(id: Long) {
        if (address.isNotBlank() && id > 0L) {
            prefs.edit().putLong(deviceKey("pending_refuel_discard_oldest_id"), id).apply()
        }
    }
    fun confirmRefuelDiscardOldest() {
        prefs.edit().remove(deviceKey("pending_refuel_discard_oldest_id")).apply()
    }
    fun pendingDisplay(command: Int, device: String = dataDeviceId): String? =
        prefs.getString(deviceKey("pending_display_$command", device), null)

    fun queueDisplay(command: Int, value: String, device: String = dataDeviceId) {
        prefs.edit().putString(deviceKey("pending_display_$command", device), value).apply()
    }

    internal fun queueGaugeLayout(layout: GaugeLayout, startupPage: Int?, device: String) {
        prefs.edit().putString(deviceKey("pending_display_4", device), layout.encode()).apply {
            if (startupPage != null) putString(deviceKey("pending_display_2", device), startupPage.toString())
        }.apply()
    }

    fun adoptUnboundDisplay(device: String) {
        if (device.isBlank()) return
        val edit = prefs.edit()
        for (command in 1..4) {
            val local = pendingDisplay(command, "") ?: continue
            if (pendingDisplay(command, device) == null)
                edit.putString(deviceKey("pending_display_$command", device), local)
            edit.remove(deviceKey("pending_display_$command", ""))
        }
        edit.apply()
    }

    fun confirmDisplay(command: Int, value: String, device: String) {
        if (pendingDisplay(command, device) == value)
            prefs.edit().remove(deviceKey("pending_display_$command", device)).apply()
    }

    internal fun editorLayout(device: String): GaugeLayout {
        val settings = gaugeSettings()
        GaugeLayout.decode(pendingDisplay(4, device))?.let { return it }
        GaugeLayout.decode(prefs.getString(deviceKey("page_layout", device), null))?.let { return it }
        val defaults = GaugeLayout.default
        if (settings == null) return defaults
        val pages = if (settings.tpmsPageSupported) defaults.pages else defaults.pages - GaugeLayout.TPMS_PAGE
        val items = settings.tempDisplayItems + settings.infoDisplayItems +
            listOf(settings.needleItem, settings.chartItem) + defaults.items.drop(10)
        return GaugeLayout(pages, items).takeIf { it.valid } ?: defaults.copy(pages = pages)
    }
    internal fun cacheLayout(layout: GaugeLayout, device: String) {
        prefs.edit().putString(deviceKey("page_layout", device), layout.encode()).apply()
    }

    fun saveGaugeSettings(bytes: ByteArray) {
        prefs.edit().putString("gauge_settings_$address", Base64.encodeToString(bytes, Base64.NO_WRAP))
            .putLong("gauge_settings_at_$address", System.currentTimeMillis()).apply()
    }
    fun gaugeSettings(): TripBleProtocol.GaugeSettings? = try {
        prefs.getString("gauge_settings_$dataDeviceId", null)?.let {
            TripBleProtocol.parseGaugeSettings(Base64.decode(it, Base64.NO_WRAP))
        }
    } catch (_: RuntimeException) { null }
    val gaugeSettingsAt: Long get() = prefs.getLong("gauge_settings_at_$dataDeviceId", 0)
    fun saveFirmwareInfo(info: TripBleProtocol.FirmwareInfo) {
        prefs.edit().putString("firmware_version_$address", info.version)
            .putString("firmware_build_$address", info.buildTag)
            .putString("firmware_project_$address", info.project)
            .putString("firmware_board_$address", info.board)
            .putString("firmware_variant_$address", info.variant)
            .putString("firmware_lcd_$address", info.lcd)
            .putInt("firmware_screen_w_$address", info.screenWidth)
            .putInt("firmware_screen_h_$address", info.screenHeight)
            .putInt("firmware_bpp_$address", info.colorBits)
            .putInt("firmware_flash_mb_$address", info.flashMb)
            .putInt("firmware_ota_slots_$address", info.otaSlots)
            .putLong("firmware_at_$address", System.currentTimeMillis()).apply()
    }
    fun firmwareInfo(): TripBleProtocol.FirmwareInfo? {
        val version = firmwareVersion ?: return null
        return TripBleProtocol.FirmwareInfo(
            version, firmwareBuildTag ?: "local",
            compatibleString("firmware_project_$dataDeviceId", "") ?: "",
            compatibleString("firmware_board_$dataDeviceId", "") ?: "",
            compatibleString("firmware_variant_$dataDeviceId", "") ?: "",
            compatibleString("firmware_lcd_$dataDeviceId", "") ?: "",
            compatibleInt("firmware_screen_w_$dataDeviceId", -1),
            compatibleInt("firmware_screen_h_$dataDeviceId", -1),
            compatibleInt("firmware_bpp_$dataDeviceId", -1),
            compatibleInt("firmware_flash_mb_$dataDeviceId", -1),
            compatibleInt("firmware_ota_slots_$dataDeviceId", -1),
        )
    }
    val firmwareVersion: String? get() = compatibleString("firmware_version_$dataDeviceId")
    val firmwareBuildTag: String? get() = compatibleString("firmware_build_$dataDeviceId")
    val firmwareAt: Long get() = prefs.getLong("firmware_at_$dataDeviceId", 0)
    fun firmwareUpdate(stage: String, message: String, progress: Int = 0, target: String? = null) {
        val edit = prefs.edit().putString("ota_stage", stage).putString("ota_message", message)
            .putInt("ota_progress", progress.coerceIn(0, 100)).putLong("ota_at", System.currentTimeMillis())
        if (target != null) edit.putString("ota_target", target)
        edit.apply()
    }
    val firmwareUpdateStage: String get() = compatibleString("ota_stage", "idle") ?: "idle"
    val firmwareUpdateMessage: String get() = compatibleString("ota_message", "尚未检查更新") ?: "尚未检查更新"
    val firmwareUpdateProgress: Int get() = compatibleInt("ota_progress", 0).coerceIn(0, 100)
    val firmwareUpdateTarget: String? get() = compatibleString("ota_target")
    val firmwareUpdateActive: Boolean get() = firmwareUpdateStage in setOf(
        "checking", "preparing", "wifi", "uploading", "installing", "verifying")
    val bootMediaActive: Boolean get() = compatibleBoolean("boot_media_busy", false)
    val bootMediaProgress: Int get() = compatibleInt("boot_media_progress", 0)
    val bootMediaMessage: String get() = if (address == compatibleString("boot_media_address"))
        compatibleString("boot_media_status").orEmpty() else ""
    fun bootMediaUpdate(device: String, message: String, active: Boolean, progress: Int = 0) {
        prefs.edit().putString("boot_media_address", device).putString("boot_media_status", message)
            .putBoolean("boot_media_busy", active).putInt("boot_media_progress", progress).apply()
    }
    fun odometerCalibrationM(deviceId: String = dataDeviceId): Long? =
        deviceId.takeIf { it.isNotBlank() }
            ?.let { compatibleLongOrNull(odometerKey("odometer_calibration_m", it)) }
            ?.coerceAtLeast(0L)
    fun odometerAnchorTripId(deviceId: String = dataDeviceId): Long =
        deviceId.takeIf { it.isNotBlank() }
            ?.let { compatibleLongOrNull(odometerKey("odometer_anchor_trip", it)) }
            ?.coerceAtLeast(0L) ?: 0L
    fun calibrateOdometer(deviceId: String, distanceM: Long, anchorTripId: Long) {
        if (deviceId.isBlank()) return
        prefs.edit()
            .putLong(odometerKey("odometer_calibration_m", deviceId), distanceM.coerceAtLeast(0L))
            .putLong(odometerKey("odometer_anchor_trip", deviceId), anchorTripId.coerceAtLeast(0L))
            .apply()
    }
    val odometerDisplayEnabled: Boolean
        get() = dataDeviceId.takeIf { it.isNotBlank() }?.let {
            compatibleBoolean(odometerKey("odometer_display", it), true)
        } ?: true
    val pendingOdometerDisplay: Boolean?
        get() {
            val deviceId = address.takeIf { it.isNotBlank() } ?: return null
            val key = odometerKey("pending_odometer_display", deviceId)
            return if (prefs.contains(key)) compatibleBoolean(key, true) else null
        }
    val pendingGaugeOdometerCalibrationM: Long?
        get() = address.takeIf { it.isNotBlank() }?.let {
            compatibleLongOrNull(odometerKey("pending_gauge_odometer_m", it))
        }?.coerceIn(0L, 999_999_900L)
    fun requestOdometerDisplay(enabled: Boolean) {
        val deviceId = address.takeIf { it.isNotBlank() } ?: return
        prefs.edit()
            .putBoolean(odometerKey("odometer_display", deviceId), enabled)
            .putBoolean(odometerKey("pending_odometer_display", deviceId), enabled)
            .apply()
    }
    fun confirmOdometerDisplay(enabled: Boolean) {
        val deviceId = address.takeIf { it.isNotBlank() } ?: return
        val pending = pendingOdometerDisplay
        if (pending != null && pending != enabled) return
        val edit = prefs.edit().putBoolean(odometerKey("odometer_display", deviceId), enabled)
        if (pending == enabled) edit.remove(odometerKey("pending_odometer_display", deviceId))
        edit.apply()
    }
    fun adoptOdometerDisplayFromGauge(enabled: Boolean) {
        if (pendingOdometerDisplay == null) confirmOdometerDisplay(enabled)
    }
    fun requestGaugeOdometerCalibration(distanceM: Long) {
        val deviceId = address.takeIf { it.isNotBlank() } ?: return
        prefs.edit().putLong(
            odometerKey("pending_gauge_odometer_m", deviceId),
            distanceM.coerceIn(0L, 999_999_900L),
        ).apply()
    }
    fun confirmGaugeOdometerCalibration(distanceM: Long) {
        val deviceId = address.takeIf { it.isNotBlank() } ?: return
        val pending = pendingGaugeOdometerCalibrationM ?: return
        if (kotlin.math.abs(pending - distanceM) <= 100L) {
            prefs.edit().remove(odometerKey("pending_gauge_odometer_m", deviceId)).apply()
        }
    }
    fun recordTimeSync(verified: Boolean) {
        prefs.edit().putLong("time_at_$address", System.currentTimeMillis())
            .putBoolean("time_verified_$address", verified).apply()
    }
    val timeAt: Long get() = prefs.getLong("time_at_$dataDeviceId", 0)
    val timeVerified: Boolean get() = prefs.getBoolean("time_verified_$dataDeviceId", false)
}
