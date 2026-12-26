package com.brz.gauge.trips

import android.Manifest
import android.app.*
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.*
import android.content.pm.PackageManager
import android.os.*
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.abs

/** GATT callbacks and operations share one handler; only one request is in flight. */
@Suppress("DEPRECATION", "MissingPermission")
class TripSyncService : Service() {
    companion object {
        const val ACTION_SYNC_NOW = "com.brz.gauge.trips.SYNC_NOW"
        private const val ACTION_PAUSE_FOR_BOND = "com.brz.gauge.trips.PAUSE_FOR_BOND"
        const val ACTION_AUTOSTART = "com.brz.gauge.trips.AUTOSTART"
        const val ACTION_GAUGE_SIGNAL = "com.brz.gauge.trips.GAUGE_SIGNAL"
        const val ACTION_SET_BRIGHTNESS = "com.brz.gauge.trips.SET_BRIGHTNESS"
        const val ACTION_SET_REFUEL_THRESHOLD = "com.brz.gauge.trips.SET_REFUEL_THRESHOLD"
        const val ACTION_SET_VEHICLE_PROFILE = "com.brz.gauge.trips.SET_VEHICLE_PROFILE"
        const val ACTION_SET_ODOMETER_DISPLAY = "com.brz.gauge.trips.SET_ODOMETER_DISPLAY"
        const val ACTION_CALIBRATE_ODOMETER = "com.brz.gauge.trips.CALIBRATE_ODOMETER"
        const val ACTION_RESET_REFUEL_TRIP = "com.brz.gauge.trips.RESET_REFUEL_TRIP"
        const val ACTION_DELETE_REFUEL_NODE = "com.brz.gauge.trips.DELETE_REFUEL_NODE"
        const val ACTION_DISCARD_REFUEL_BEFORE_FIRST = "com.brz.gauge.trips.DISCARD_REFUEL_BEFORE_FIRST"
        const val ACTION_SYNC_CUSTOM_TRIP = "com.brz.gauge.trips.SYNC_CUSTOM_TRIP"
        const val ACTION_CHECK_FIRMWARE = "com.brz.gauge.trips.CHECK_FIRMWARE"
        const val ACTION_UPDATE_FIRMWARE = "com.brz.gauge.trips.UPDATE_FIRMWARE"
        private const val ACTION_BOOT_MEDIA = "com.brz.gauge.trips.BOOT_MEDIA"
        private const val EXTRA_BOOT_MEDIA = "boot_media"
        private const val EXTRA_GAUGE_ADDRESS = "gauge_address"
        private const val DEFAULT_BOOT_MEDIA = "default"
        const val ACTION_STATUS = "com.brz.gauge.trips.STATUS"
        const val EXTRA_STATUS = "status"
        const val EXTRA_UPDATED = "updated"
        const val EXTRA_BRIGHTNESS = "brightness"
        const val EXTRA_REFUEL_THRESHOLD_ML = "refuel_threshold_ml"
        const val EXTRA_VEHICLE_PROFILE = "vehicle_profile"
        const val EXTRA_ODOMETER_DISPLAY = "odometer_display"
        const val EXTRA_REFUEL_NODE_ID = "refuel_node_id"
        const val EXTRA_FIRMWARE_PACKAGE_ID = "firmware_package_id"
        const val EXTRA_START_REASON = "start_reason"
        private const val CHANNEL = "brz_trip_sync"
        private const val LOW_FUEL_CHANNEL = "brz_low_fuel"
        private const val NOTIFICATION = 86
        private const val LOW_FUEL_NOTIFICATION = 87
        private const val LOW_FUEL_PREF_PREFIX = "low_fuel_notified_"
        private const val LOG_TAG = "BRZ-TripSync"
        private const val CONNECT_TIMEOUT_MS = 25000L
        private const val OPERATION_TIMEOUT_MS = 12000L
        private const val FIRMWARE_SCAN_TIMEOUT_MS = 30000L
        private const val GATT_GAP_MS = 400L
        private const val FOREGROUND_CYCLE_MS = 15000L
        private const val BACKGROUND_CYCLE_MS = 30000L
        private const val MAX_OPERATION_RETRIES = 3
        private const val OTA_READY_RETRIES = 30
        @Volatile
        var running = false
            private set
        var foregroundUi = false
        @Volatile internal var runningForTransfer = false
        fun hasPermissions(context: Context): Boolean =
            (if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
             else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)).all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
        fun start(context: Context, manual: Boolean = false, reason: String? = null): Boolean {
            val state = AppState(context)
            if (!state.automatic || state.address.isEmpty() || !hasPermissions(context)) return false
            return try {
                // Vendor Bluetooth stacks may reject a PendingIntent scan even
                // while the foreground GATT path is usable.  Keep registration
                // inside the same guarded boundary as service startup.
                BackgroundBleWake.register(context)
                context.startForegroundService(Intent(context, TripSyncService::class.java).apply {
                    action = if (manual) ACTION_SYNC_NOW else ACTION_AUTOSTART
                    reason?.let { putExtra(EXTRA_START_REASON, it) }
                })
                true
            } catch (error: RuntimeException) {
                state.prefs.edit().putLong("service_start_failed_at", System.currentTimeMillis())
                    .putString("service_start_error", error.javaClass.simpleName).apply()
                state.status("系统限制后台启动，请打开应用并允许后台运行", false)
                false
            }
        }
        fun pauseForBond(context: Context): Boolean {
            return try {
                // Do not stop a service with a pending foreground-start request.
                context.startForegroundService(Intent(context, TripSyncService::class.java).apply {
                    action = ACTION_PAUSE_FOR_BOND
                })
                true
            } catch (_: RuntimeException) { false }
        }
        fun wakeFromGaugeSignal(
            context: Context,
            reason: String = "仪表通电广播",
            retryWithAlarm: Boolean = true,
        ): Boolean {
            val state = AppState(context)
            if (!state.automatic || state.address.isEmpty() || !hasPermissions(context)) return false
            return try {
                context.startForegroundService(Intent(context, TripSyncService::class.java).apply {
                    action = ACTION_GAUGE_SIGNAL
                    putExtra(EXTRA_START_REASON, reason)
                })
                true
            } catch (error: RuntimeException) {
                state.prefs.edit().putLong("wake_start_failed_at", System.currentTimeMillis())
                    .putString("wake_start_error", error.javaClass.simpleName).apply()
                state.status("已收到仪表信号，但系统限制后台启动；请允许后台运行", false)
                BackgroundBleWake.register(context, force = true)
                if (retryWithAlarm) ServiceWatchdogReceiver.scheduleRecovery(context)
                false
            }
        }
        fun setGaugeBootSetting(context: Context, command: Int, value: Int): Boolean {
            if (!TripBleProtocol.DisplaySetting(command, value).valid) return false
            val state = AppState(context)
            state.queueDisplay(command, value.toString())
            wakeDisplayQueue(context, state)
            return true
        }
        fun setBrightness(context: Context, percent: Int) = setGaugeBootSetting(context, 1, percent)

        fun wakeDisplayQueue(context: Context, state: AppState) {
            if (!state.connected || !state.automatic || !hasPermissions(context)) return
            runCatching {
                context.startForegroundService(Intent(context, TripSyncService::class.java).apply {
                    action = ACTION_SET_BRIGHTNESS
                })
            }
        }
        fun setRefuelThreshold(context: Context, litres: Int): Boolean {
            if (litres !in 5..20) return false
            val state = AppState(context)
            if (!state.automatic || state.address.isEmpty() || !state.connected ||
                !hasPermissions(context)) return false
            return try {
                context.startForegroundService(Intent(context, TripSyncService::class.java).apply {
                    action = ACTION_SET_REFUEL_THRESHOLD
                    putExtra(EXTRA_REFUEL_THRESHOLD_ML, litres * 1000)
                })
                true
            } catch (_: RuntimeException) { false }
        }
        fun setVehicleModel(context: Context, model: SupportedVehicleModel): Boolean {
            val state = AppState(context)
            state.requestVehicleModel(model)
            if (!state.automatic || state.address.isEmpty() || !hasPermissions(context)) return false
            return try {
                context.startForegroundService(Intent(context, TripSyncService::class.java).apply {
                    action = ACTION_SET_VEHICLE_PROFILE
                    putExtra(EXTRA_VEHICLE_PROFILE, model.profileIndex)
                })
                true
            } catch (_: RuntimeException) { false }
        }
        fun setOdometerDisplay(context: Context, enabled: Boolean): Boolean {
            val state = AppState(context)
            state.requestOdometerDisplay(enabled)
            if (!state.automatic || state.address.isEmpty() || !hasPermissions(context)) return false
            return try {
                context.startForegroundService(Intent(context, TripSyncService::class.java).apply {
                    action = ACTION_SET_ODOMETER_DISPLAY
                    putExtra(EXTRA_ODOMETER_DISPLAY, enabled)
                })
                true
            } catch (_: RuntimeException) { false }
        }
        fun calibrateGaugeOdometer(context: Context, distanceM: Long): Boolean {
            val state = AppState(context)
            state.requestGaugeOdometerCalibration(distanceM)
            if (!state.automatic || state.address.isEmpty() || !hasPermissions(context)) return false
            return try {
                context.startForegroundService(Intent(context, TripSyncService::class.java)
                    .setAction(ACTION_CALIBRATE_ODOMETER))
                true
            } catch (_: RuntimeException) { false }
        }
        fun resetRefuelTrip(context: Context): Boolean {
            val state = AppState(context)
            state.requestRefuelReset()
            if (!state.automatic || state.address.isEmpty() || !hasPermissions(context)) return false
            return try {
                context.startForegroundService(Intent(context, TripSyncService::class.java)
                    .setAction(ACTION_RESET_REFUEL_TRIP))
                true
            } catch (_: RuntimeException) { false }
        }
        fun deleteRefuelNode(context: Context, nodeId: Long): Boolean {
            if (nodeId <= 0L) return false
            val state = AppState(context)
            state.requestRefuelDelete(nodeId)
            if (!state.automatic || state.address.isEmpty() || !hasPermissions(context)) return false
            return try {
                context.startForegroundService(Intent(context, TripSyncService::class.java).apply {
                    action = ACTION_DELETE_REFUEL_NODE
                    putExtra(EXTRA_REFUEL_NODE_ID, nodeId)
                })
                true
            } catch (_: RuntimeException) { false }
        }
        fun discardRefuelBeforeFirstNode(context: Context, oldestId: Long): Boolean {
            if (oldestId <= 0L) return false
            val state = AppState(context)
            state.requestRefuelDiscardOldest(oldestId)
            if (!state.automatic || state.address.isEmpty() || !hasPermissions(context)) return false
            return try {
                context.startForegroundService(Intent(context, TripSyncService::class.java).apply {
                    action = ACTION_DISCARD_REFUEL_BEFORE_FIRST
                    putExtra(EXTRA_REFUEL_NODE_ID, oldestId)
                })
                true
            } catch (_: RuntimeException) { false }
        }
        fun syncCustomTripBaseline(context: Context): Boolean {
            val state = AppState(context)
            if (state.customTripBaseline() == null || !state.automatic ||
                state.address.isEmpty() || !hasPermissions(context)) return false
            return try {
                context.startForegroundService(Intent(context, TripSyncService::class.java)
                    .setAction(ACTION_SYNC_CUSTOM_TRIP))
                true
            } catch (_: RuntimeException) { false }
        }
        fun checkFirmware(context: Context): Boolean = startFirmwareAction(context, ACTION_CHECK_FIRMWARE)
        fun setBootMedia(context: Context, address: String, id: String?): Boolean {
            val state = AppState(context)
            if (!state.connected || !state.automatic || address.isEmpty() || address != state.address ||
                !hasPermissions(context) || state.firmwareUpdateActive || state.bootMediaActive) return false
            return try {
                context.startForegroundService(Intent(context, TripSyncService::class.java)
                    .setAction(ACTION_BOOT_MEDIA)
                    .putExtra(EXTRA_GAUGE_ADDRESS, address)
                    .putExtra(EXTRA_BOOT_MEDIA, id ?: DEFAULT_BOOT_MEDIA))
                true
            } catch (_: RuntimeException) { false }
        }
        fun updateFirmware(
            context: Context,
            packageId: String = EmbeddedFirmware.LATEST_PACKAGE_ID,
        ): Boolean = startFirmwareAction(context, ACTION_UPDATE_FIRMWARE, packageId)
        private fun startFirmwareAction(
            context: Context,
            actionName: String,
            packageId: String? = null,
        ): Boolean {
            val state = AppState(context)
            if (!state.automatic || state.address.isEmpty() || !hasPermissions(context) || state.bootMediaActive) return false
            return try {
                context.startForegroundService(Intent(context, TripSyncService::class.java).apply {
                    action = actionName
                    packageId?.let { putExtra(EXTRA_FIRMWARE_PACKAGE_ID, it) }
                })
                true
            } catch (_: RuntimeException) { false }
        }
    }
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var state: AppState
    private lateinit var database: TripDatabase
    private lateinit var refuelDatabase: RefuelIntervalDatabase
    private var adapter: BluetoothAdapter? = null
    private var gatt: BluetoothGatt? = null
    private var info: BluetoothGattService? = null
    private var ota: BluetoothGattService? = null
    private var connectionWakeLock: PowerManager.WakeLock? = null
    private var signalConnectWakeLock: PowerManager.WakeLock? = null
    private var notificationVehicle: VehicleState? = null
    private var scanning = false
    private var connected = false
    private var servicesReady = false
    private var autoConnectPending = false
    private var address = ""
    private var meta: TripBleProtocol.Meta? = null
    private var cursor = 0L
    private var control = 0
    private var refuelMeta: TripBleProtocol.RefuelMeta? = null
    private var refuelCursor = 0L
    private var refuelControl = 0
    private var refuelDeleteAwaitingRevision = false
    private var refuelDeleteVerifyAttempts = 0
    private val refuelSnapshot = mutableListOf<RefuelInterval>()
    private var refuelSnapshotMeta: TripBleProtocol.RefuelMeta? = null
    private var refuelVerifyingSnapshot = false
    private var refuelWindowReadyForMutation = false
    private var refuelMutationDeferred = false
    private var refuelMutationId: Long? = null
    private var refuelMutationCommand = 0
    private var refuelMutationRevision: Int? = null
    private var operation: UUID? = null
    private var operationPayload: ByteArray? = null
    private var operationRetries = 0
    private var operationIsOta = false
    private var mtuReady = false
    private var awaitingMtu = false
    private var busy = false
    private var lastHistoryMs = 0L
    private var lastClockMs = 0L
    private var retryMs = 2000L
    private var destroyed = false
    private var legacy = false
    private var settingsReadForConnection = false
    private var odometerReadForConnection = false
    private var refuelReadForConnection = false
    private var customTripSyncedForConnection = false
    private var customTripDeferredForConnection = false
    private var customTripRequest: CustomTripSyncRequest? = null
    private var customTripReceiptAttempts = 0
    private var customTripReceiptSupported = false
    private var manifestReadForConnection = false
    /* Only reuse identity data that was read on this exact GATT connection.
     * Persisted AppState data may describe the previous firmware after an
     * update, so it is intentionally not used to satisfy a manual scan. */
    private var firmwareInfoForConnection: TripBleProtocol.FirmwareInfo? = null
    private val displayDeferred = mutableSetOf<Int>()
    private var layoutWritten: GaugeLayout? = null
    private var artUpload: TpmsUpload? = null
    private var artChecked = ""
    private var artRetryAt = 0L
    private var artBreakAt = 0L
    private var artMtuRequested = false
    private var layoutChunk = 0
    private var layoutPendingValue: String? = null
    private fun layoutCharacteristic() = listOf(TripBleProtocol.PAGE_LAYOUT, TripBleProtocol.LEGACY_LAYOUT)
        .firstOrNull { info?.getCharacteristic(it) != null }
    private var layoutRead = false
    private var brightnessWriteValue: TripBleProtocol.DisplaySetting? = null
    private var brightnessVerificationValue: TripBleProtocol.DisplaySetting? = null
    private var pendingRefuelThresholdMl: Int? = null
    private var refuelThresholdWriteMl: Int? = null
    private var refuelThresholdVerificationMl: Int? = null
    private var vehicleProfileWriteValue: Int? = null
    private var vehicleProfileVerificationValue: Int? = null
    private var vehicleProfileDeferredForConnection = false
    private var odometerDeferredForConnection = false
    private var odometerDisplayVerificationValue: Boolean? = null
    private var odometerCalibrationVerificationM: Long? = null
    private var linkGeneration = 0L
    private var bluetoothReceiverRegistered = false
    private val firmwareExecutor = Executors.newSingleThreadExecutor()
    private val parkingExecutor = Executors.newSingleThreadExecutor()
    private var parkingSnapshot: ParkingSnapshot? = null
    private var parkingRefreshRunning = false
    private var parkingRefreshAt = -30_000L
    private var pendingFirmwareScan = false
    private var pendingFirmwareUpdate = false
    private var pendingFirmwarePackageId = EmbeddedFirmware.LATEST_PACKAGE_ID
    private var otaSessionActive = false
    private var otaStartCommandAttempted = false
    private var otaStartWriteQueued = false
    private var otaReadyRetries = 0
    private var otaWifiWorkerRetries = 0
    private var otaWifiUploader: FirmwareWifiUploader? = null
    private var preparedFirmware: GaugeUpload? = null
    private var bootRequest: String? = null
    private var bootAddress = ""
    private var expectedFirmwareVersion: String? = null
    private var otaAwaitingVerification = false
    private val timeout = Runnable {
        if (connected && operation != null) retryCurrentOperation("仪表响应较慢")
        else fail("连接超时，自动重试")
    }
    private val operationRetry = Runnable { issueOperation() }
    private val otaStatusPoll = Runnable { if (otaSessionActive && connected && operation == null) readOta(TripBleProtocol.OTA_STATUS) }
    private val firmwareScanTimeout = Runnable {
        if (pendingFirmwareScan) {
            finishManifestReadFailure("检查更新已超时")
        }
    }
    private val retry = Runnable { beginReconnect() }
    private val scanFallback = Runnable {
        if (scanning && !connected && !destroyed) {
            stopScan()
            startAutoConnect()
        }
    }
    private val autoConnectFallback = Runnable {
        if (!connected && gatt != null && !destroyed) {
            closeConnection()
            startScan()
        }
    }
    private val bondPause = BondConnectionPause()
    private val bondPauseExpired = Runnable {
        bondPause.resume()
        if (!destroyed && !otaSessionActive) beginReconnect()
    }
    private val cycle = Runnable { nextCycle() }
    private val bluetoothReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                BluetoothAdapter.STATE_ON -> {
                    BackgroundBleWake.register(this@TripSyncService, force = true)
                    handler.removeCallbacks(retry)
                    beginReconnect()
                }
                BluetoothAdapter.STATE_OFF -> fail("蓝牙已关闭；开启后自动恢复")
            }
        }
    }
    override fun onCreate() {
        super.onCreate()
        val notificationManager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.createNotificationChannels(listOf(
            NotificationChannel(CHANNEL, "车辆连接与自动授时", NotificationManager.IMPORTANCE_LOW),
            NotificationChannel(LOW_FUEL_CHANNEL, "低油量提醒", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "当预估剩余油量低于 25% 时提醒及时加油"
            },
        ))
        WaitingNotification.ensure(this)
        promoteForeground()
        runningForTransfer = true
        running = true
        state = AppState(this)
        database = TripDatabase(this)
        refuelDatabase = RefuelIntervalDatabase(this)
        adapter = (getSystemService(BLUETOOTH_SERVICE) as BluetoothManager).adapter
        connectionWakeLock = try {
            (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK, "$packageName:GaugeSync"
            ).apply { setReferenceCounted(false) }
        } catch (error: RuntimeException) {
            Log.w(LOG_TAG, "Unable to create gauge synchronization wake lock", error)
            null
        }
        signalConnectWakeLock = try {
            (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK, "$packageName:GaugeSignalConnect"
            ).apply { setReferenceCounted(false) }
        } catch (error: RuntimeException) {
            Log.w(LOG_TAG, "Unable to create gauge signal connection wake lock", error)
            null
        }
        try { BackgroundBleWake.register(this) } catch (_: RuntimeException) { }
        try { ServiceWatchdogReceiver.schedule(this) } catch (_: RuntimeException) { }
        otaAwaitingVerification = state.firmwareUpdateStage == "verifying"
        if (state.bootMediaActive) state.bootMediaUpdate(state.address,
            "上次传输中断，请在重连后检查开机画面", false)
        expectedFirmwareVersion = state.firmwareUpdateTarget
        if (state.firmwareUpdateStage == "checking") {
            state.firmwareUpdate("failed", "上次检查被系统中断，请重新扫描；正常数据未受影响")
        }
        if (state.firmwareUpdateStage in setOf("preparing", "wifi", "uploading", "installing")) {
            state.firmwareUpdate("failed",
                "上次更新流程被系统中断；未确认的镜像不会切换启动分区，原数据仍保留",
                state.firmwareUpdateProgress, expectedFirmwareVersion)
        }
        val filter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED)
        try {
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(bluetoothReceiver, filter, Context.RECEIVER_EXPORTED)
            else registerReceiver(bluetoothReceiver, filter)
            bluetoothReceiverRegistered = true
        } catch (_: RuntimeException) {
            bluetoothReceiverRegistered = false
        }
    }
    private fun promoteForeground() {
        startForeground(NOTIFICATION, notification(if (connected) "仪表已连接" else "等待仪表上电"))
        AppCrashDiagnostics.step("service.foreground-confirmed")
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Every delivered start must acknowledge its foreground request, even
        // when this instance already exists or rejects the requested work.
        promoteForeground()
        if (!state.automatic || !hasPermissions(this) || state.address.isEmpty()) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_PAUSE_FOR_BOND) {
            if (!otaSessionActive) {
                bondPause.begin(SystemClock.elapsedRealtime())
                handler.removeCallbacks(retry)
                stopScan()
                closeConnection()
                handler.removeCallbacks(bondPauseExpired)
                handler.postDelayed(bondPauseExpired, BondConnectionPause.DURATION_MS)
                publish("等待系统 LE 配对完成")
            }
            return START_STICKY
        }
        if (intent?.action == ACTION_SYNC_NOW) {
            bondPause.resume()
            handler.removeCallbacks(bondPauseExpired)
        } else if (bondPause.isPaused(SystemClock.elapsedRealtime())) {
            return START_STICKY
        }
        state.prefs.edit().putLong("service_started_at", System.currentTimeMillis())
            .putString("service_start_reason", intent?.getStringExtra(EXTRA_START_REASON)
                ?: when (intent?.action) {
                    ACTION_GAUGE_SIGNAL -> "仪表通电广播"
                    ACTION_SYNC_NOW -> "手动启动"
                    else -> "后台恢复"
                })
            .remove("service_start_error").apply()
        val gaugeSignalWake = intent?.action == ACTION_GAUGE_SIGNAL
        if (gatt != null && address != state.address) closeConnection()
        // During Wi-Fi upload the gauge deliberately releases Bluetooth. A
        // watchdog/service restart must not launch a competing BLE scan.
        if (!otaSessionActive) {
            if (gaugeSignalWake && !connected && (gatt == null || autoConnectPending)) {
                // A stale vendor autoConnect request is still represented by a
                // non-null GATT object. The fresh system scan result proves the
                // gauge is advertising now, so replace that request with an
                // immediate direct connection instead of ignoring the signal.
                // A direct connection already in flight owns its timeout; a
                // duplicate presence/scan signal must not tear down its handshake.
                if (gatt != null) closeConnection() else stopScan()
                connectFromGaugeSignal()
            } else if (gatt == null) {
                if (address != state.address) stopScan()
                beginReconnect()
            }
        }
        if (gaugeSignalWake && connected && servicesReady && !busy) {
            lastClockMs = 0
            handler.removeCallbacks(cycle)
            nextCycle()
        } else if (intent?.action == ACTION_SET_BRIGHTNESS) {
            if (connected && servicesReady && !busy && operation == null) nextCycle()
        } else if (intent?.action == ACTION_SET_REFUEL_THRESHOLD) {
            val requested = intent.getIntExtra(EXTRA_REFUEL_THRESHOLD_ML, -1)
            if (connected && servicesReady && requested in 5_000..20_000 && requested % 1_000 == 0) {
                requestRefuelThreshold(requested)
            } else {
                publish("自动加油识别阈值未修改 · 请先连接仪表")
            }
        } else if (intent?.action == ACTION_SET_VEHICLE_PROFILE) {
            val requested = intent.getIntExtra(EXTRA_VEHICLE_PROFILE, -1)
            val model = SupportedVehicleModel.fromProfileIndex(requested)
            if (model == null) {
                publish("车型未修改 · 不支持该车型")
            } else if (connected && servicesReady) {
                requestVehicleProfile(model.profileIndex)
            } else {
                publish("${model.title} 已保存在手机 · 连接仪表后自动同步")
            }
        } else if (intent?.action == ACTION_SET_ODOMETER_DISPLAY) {
            val enabled = intent.getBooleanExtra(EXTRA_ODOMETER_DISPLAY, state.odometerDisplayEnabled)
            if (connected && servicesReady) requestOdometerConfig(if (enabled) "里程显示已排队" else "隐藏里程已排队")
            else publish("里程显示设置已保存 · 连接仪表后自动同步")
        } else if (intent?.action == ACTION_CALIBRATE_ODOMETER) {
            if (connected && servicesReady) requestOdometerConfig("里程校准已排队")
            else publish("里程校准已保存 · 连接仪表后自动同步")
        } else if (intent?.action == ACTION_RESET_REFUEL_TRIP) {
            if (connected && servicesReady) requestRefuelReset()
            else publish("手动重置已排队 · 连接仪表后执行")
        } else if (intent?.action == ACTION_DELETE_REFUEL_NODE) {
            val nodeId = intent.getLongExtra(EXTRA_REFUEL_NODE_ID, 0L)
            if (nodeId > 0L && state.pendingRefuelDeleteId != nodeId) {
                state.requestRefuelDelete(nodeId)
            }
            if (connected && servicesReady) requestRefuelDelete()
            else publish("删除加油节点已排队 · 连接仪表后执行")
        } else if (intent?.action == ACTION_DISCARD_REFUEL_BEFORE_FIRST) {
            val nodeId = intent.getLongExtra(EXTRA_REFUEL_NODE_ID, 0L)
            if (nodeId > 0L && state.pendingRefuelDiscardOldestId != nodeId) {
                state.requestRefuelDiscardOldest(nodeId)
            }
            if (connected && servicesReady) requestRefuelDiscardOldest()
            else publish("删除第一个节点以前的数据已排队 · 连接仪表后执行")
        } else if (intent?.action == ACTION_SYNC_CUSTOM_TRIP) {
            customTripDeferredForConnection = false
            if (connected && servicesReady) requestCustomTripSync()
            else publish("自定义行程重置已保存 · 连接仪表后自动同步")
        } else if (intent?.action == ACTION_SYNC_NOW && connected && servicesReady && !busy) {
            lastClockMs = 0
            lastHistoryMs = 0
            handler.removeCallbacks(cycle)
            nextCycle()
        } else if (intent?.action == ACTION_BOOT_MEDIA) {
            val id = intent.getStringExtra(EXTRA_BOOT_MEDIA) ?: return START_STICKY
            val target = intent.getStringExtra(EXTRA_GAUGE_ADDRESS) ?: return START_STICKY
            if (bootRequest != null) return START_STICKY
            if (otaSessionActive || pendingFirmwareUpdate || pendingFirmwareScan || state.firmwareUpdateActive ||
                !connected || !servicesReady || address != target || address != state.address) {
                state.bootMediaUpdate(target, "请先连接目标仪表并等待当前操作完成", false)
                publish("开机画面未修改", true)
                return START_STICKY
            }
            bootRequest = id
            bootAddress = target
            pendingFirmwareUpdate = true
            state.bootMediaUpdate(target, "等待当前授时与数据同步完成…", true)
            publish("开机画面设置已排队", true)
            if (!busy && operation == null) {
                handler.removeCallbacks(cycle)
                continueAfterGattIdle { startPendingFirmwareUpdate() }
            }
        } else if (intent?.action == ACTION_CHECK_FIRMWARE && bootRequest == null) {
            pendingFirmwareScan = true
            handler.removeCallbacks(firmwareScanTimeout)
            handler.postDelayed(firmwareScanTimeout, FIRMWARE_SCAN_TIMEOUT_MS)
            state.firmwareUpdate("checking", "正在读取仪表固件与硬件信息…")
            publish("正在检查仪表固件更新…", true)
            if (connected && servicesReady && !busy && operation == null) {
                handler.removeCallbacks(cycle)
                startPendingFirmwareScan()
            }
        } else if (intent?.action == ACTION_UPDATE_FIRMWARE && bootRequest == null) {
            if (!connected || !servicesReady) {
                state.firmwareUpdate("failed", "仪表未连接，未开始更新")
                publish("固件未更新 · 请先连接仪表", true)
            } else {
                pendingFirmwarePackageId = intent.getStringExtra(EXTRA_FIRMWARE_PACKAGE_ID)
                    ?: EmbeddedFirmware.LATEST_PACKAGE_ID
                pendingFirmwareUpdate = true
                state.firmwareUpdate("preparing", "等待当前授时与数据同步完成…")
                publish("固件更新已排队 · 等待当前数据同步完成", true)
                if (!busy && operation == null) {
                    handler.removeCallbacks(cycle)
                    continueAfterGattIdle { startPendingFirmwareUpdate() }
                }
            }
        }
        return START_STICKY
    }
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (state.automatic) ServiceWatchdogReceiver.scheduleRecovery(this)
        super.onTaskRemoved(rootIntent)
    }
    override fun onDestroy() {
        destroyed = true
        running = false
        stopScan()
        closeConnection()
        otaWifiUploader?.cancel()
        otaWifiUploader = null
        firmwareExecutor.shutdownNow()
        parkingExecutor.shutdownNow()
        if (state.bootMediaActive) state.bootMediaUpdate(bootAddress, "传输已中断，请在重连后检查开机画面", false)
        if (state.firmwareUpdateStage == "checking") {
            state.firmwareUpdate("failed", "检查被中断，请重新扫描；正常数据未受影响")
        }
        if (state.firmwareUpdateStage in setOf("preparing", "wifi", "uploading", "installing")) {
            state.firmwareUpdate("failed", "更新被中断；原固件、设置和行程数据仍保留",
                state.firmwareUpdateProgress, expectedFirmwareVersion)
        }
        handler.removeCallbacksAndMessages(null)
        if (bluetoothReceiverRegistered) {
            try { unregisterReceiver(bluetoothReceiver) } catch (_: RuntimeException) { }
            bluetoothReceiverRegistered = false
        }
        database.close()
        refuelDatabase.close()
        runningForTransfer = false
        state.status("自动连接服务未运行", false)
        if (state.automatic) {
            BackgroundBleWake.register(this, force = true)
            ServiceWatchdogReceiver.scheduleRecovery(this)
        }
        super.onDestroy()
    }
    private fun refreshParkingSnapshot() {
        if (destroyed || !::state.isInitialized || parkingRefreshRunning) return
        val now = SystemClock.elapsedRealtime()
        if (now - parkingRefreshAt < 30_000L && parkingSnapshot?.deviceId == state.dataDeviceId) return
        parkingRefreshAt = now
        parkingRefreshRunning = true
        parkingExecutor.execute {
            val snapshot = try {
                val deviceId = state.dataDeviceId
                val trips = TripDatabase(this).use { it.allTrips() }
                    .filter { it.deviceId.equals(deviceId, true) }
                val calibration = state.odometerCalibrationM(deviceId)
                val vehicle = state.vehicle()
                val mileage = if (calibration != null || trips.isNotEmpty() || vehicle != null)
                    estimateHomeMileage(trips, deviceId, calibration, state.odometerAnchorTripId(deviceId),
                        vehicle, state.currentTripSnapshotArchived()) else null
                val source = state.rangeConsumptionSource
                val fuelAverage = if (source == RangeConsumptionSource.FUEL_RECORDS)
                    FuelDatabase(this).use { analyzeFuelRecords(it.allRecords()).historicalAverage } else null
                val consumption = selectRangeConsumption(source, state.rangeCorrectionFactor,
                    trips, vehicle?.average, fuelAverage)
                ParkingSnapshot(deviceId, mileage,
                    estimateRangeKm(state.tankLitres, state.effectiveFuelPercent(vehicle), consumption),
                    vehicle?.totalDistanceM)
            } catch (error: RuntimeException) {
                Log.w(LOG_TAG, "Parking summary unavailable; connection continues", error)
                null
            }
            handler.post {
                parkingRefreshRunning = false
                if (!destroyed && snapshot?.deviceId == state.dataDeviceId) {
                    parkingSnapshot = snapshot
                    if ((!connected || servicesReady) && !otaSessionActive && !pendingFirmwareUpdate && !pendingFirmwareScan) {
                        try { getSystemService(NotificationManager::class.java)
                            .notify(NOTIFICATION, notification(if (connected) "仪表已连接" else "等待仪表上电")) }
                        catch (_: RuntimeException) { }
                    }
                }
            }
        }
    }
    private fun notification(message: String): Notification {
        val vehicle = notificationVehicle
        val driving = vehicle?.takeIf {
            connected && !otaSessionActive && !pendingFirmwareUpdate && !pendingFirmwareScan && it.rpm > 0
        }?.let {
            val hours = it.currentDurationS / 3600L
            val minutes = it.currentDurationS % 3600L / 60L
            String.format(Locale.getDefault(),
                "驾驶中 %02d:%02d    已行驶 %.1f km",
                hours, minutes, it.currentDistanceM / 1000.0)
        }
        val parking = !connected && !otaSessionActive && !pendingFirmwareUpdate && !pendingFirmwareScan
        val showMileage = if (::state.isInitialized) state.odometerDisplayEnabled else false
        val snapshot = parkingSnapshot?.takeIf { ::state.isInitialized && it.deviceId == state.dataDeviceId }
        val parkingText = parkingNotificationText(showMileage, snapshot)
        val updating = otaSessionActive || pendingFirmwareUpdate || pendingFirmwareScan
        if (!updating) refreshParkingSnapshot()
        val connectedSummary = connected && servicesReady && !updating
        val text = if (parking) parkingText else if (connectedSummary)
            "${driving ?: message}\n${connectedNotificationText(showMileage, snapshot, vehicle)}"
        else message
        val builder = Notification.Builder(this, WaitingNotification.channel(CHANNEL, connected, otaSessionActive || pendingFirmwareUpdate || pendingFirmwareScan))
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(if (parking) "BRZ Garage · 停车中" else if (driving != null) "BRZ Garage · 驾驶状态" else if (connectedSummary) "BRZ Garage · 已连接" else "BRZ Garage · 自动连接")
            .setContentText(text)
            .setOnlyAlertOnce(true).setOngoing(true)
            .setContentIntent(PendingIntent.getActivity(
                this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
        if (parking) builder.setStyle(Notification.BigTextStyle().bigText("$parkingText\n仪表未连接 · 数据来自最近同步"))
        else if (connectedSummary) builder.setStyle(Notification.BigTextStyle().bigText(text))
        return builder.build()
    }
    private fun lowFuelNotification(fuelPercent: Double): Notification {
        val message = "剩余油量约 ${String.format(Locale.getDefault(), "%.0f", fuelPercent)}%，请及时加油"
        return Notification.Builder(this, LOW_FUEL_CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle("BRZ Garage · 低油量")
            .setContentText(message)
            .setStyle(Notification.BigTextStyle().bigText("$message。续航仅为估计结果，请合理规划加油。"))
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_REMINDER)
            .setContentIntent(PendingIntent.getActivity(
                this, LOW_FUEL_NOTIFICATION, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .build()
    }
    private fun updateLowFuelNotification(vehicle: VehicleState) {
        // NotificationManager is outside the data contract. Some vendor Android
        // builds throw here even after the permission check (disabled channel,
        // background policy, or a stale preference type from a development APK).
        // A low-fuel reminder must never terminate the GATT callback/process.
        try {
            val fuelPercent = state.effectiveFuelPercent(vehicle) ?: return
            val preferenceKey = LOW_FUEL_PREF_PREFIX + address
            val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            val alreadyNotified = try {
                state.prefs.getBoolean(preferenceKey, false)
            } catch (_: ClassCastException) {
                state.prefs.edit().remove(preferenceKey).apply()
                false
            }
            if (!isLowFuel(fuelPercent)) {
                if (alreadyNotified) {
                    state.prefs.edit().putBoolean(preferenceKey, false).apply()
                    manager.cancel(LOW_FUEL_NOTIFICATION)
                }
                return
            }
            if (alreadyNotified) return
            if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
            manager.notify(LOW_FUEL_NOTIFICATION, lowFuelNotification(fuelPercent))
            state.prefs.edit().putBoolean(preferenceKey, true).apply()
        } catch (error: RuntimeException) {
            Log.w(LOG_TAG, "Low-fuel notification rejected; BLE sync continues", error)
        }
    }
    private fun publish(message: String, updated: Boolean = false) {
        try {
            state.status(message, connected && servicesReady)
        } catch (error: RuntimeException) {
            Log.w(LOG_TAG, "Status cache rejected; BLE sync continues", error)
        }
        // Status delivery is auxiliary. A denied notification or a vendor
        // receiver race must not terminate the foreground BLE service.
        try {
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIFICATION, notification(message))
        } catch (_: RuntimeException) { }
        try {
            sendBroadcast(Intent(ACTION_STATUS).setPackage(packageName)
                .putExtra(EXTRA_STATUS, message).putExtra(EXTRA_UPDATED, updated))
        } catch (_: RuntimeException) { }
    }
    private fun startScan() {
        if (bondPause.isPaused(SystemClock.elapsedRealtime())) return
        if (destroyed || scanning || gatt != null || !state.automatic) return
        handler.removeCallbacks(retry)
        handler.removeCallbacks(autoConnectFallback)
        if (!hasPermissions(this)) { publish("附近设备权限已关闭，请重新授权"); return }
        if (adapter?.isEnabled != true) { publish("请开启蓝牙，之后自动连接仪表"); return }
        val scanner = adapter?.bluetoothLeScanner ?: return
        address = state.address
        if (!BluetoothAdapter.checkBluetoothAddress(address)) { publish("请先绑定自己的仪表"); return }
        try {
            scanner.startScan(listOf(ScanFilter.Builder().setDeviceAddress(address).build()),
                ScanSettings.Builder().setScanMode(
                    if (foregroundUi) ScanSettings.SCAN_MODE_LOW_LATENCY else ScanSettings.SCAN_MODE_BALANCED
                ).build(), scanCallback)
            scanning = true
            publish("正在查找绑定仪表 $address…")
            // HarmonyOS may throttle a scan even for a foreground service. Keep
            // the controller auto-connect path as an alternating fallback.
            handler.postDelayed(scanFallback, 15000)
        } catch (_: RuntimeException) { startAutoConnect() }
    }
    /**
     * Keep a controller-level auto-connect request pending while the car is off.
     * This is substantially more reliable than a long-running callback scan on
     * Huawei/HarmonyOS, where background scans can be delayed or suspended.
     * If a vendor stack does not honour autoConnect within 45 seconds, fall back
     * to a filtered balanced scan and a direct connection.
     */
    private fun startAutoConnect() {
        if (bondPause.isPaused(SystemClock.elapsedRealtime())) return
        if (destroyed || scanning || gatt != null || !state.automatic) return
        handler.removeCallbacks(retry)
        handler.removeCallbacks(autoConnectFallback)
        if (!hasPermissions(this)) { publish("附近设备权限已关闭，请重新授权"); return }
        if (adapter?.isEnabled != true) { publish("请开启蓝牙，之后自动连接仪表"); return }
        address = state.address
        if (!BluetoothAdapter.checkBluetoothAddress(address)) { publish("请先绑定自己的仪表"); return }
        try {
            val device = adapter?.getRemoteDevice(address) ?: run {
                startScan(); return
            }
            publish("等待仪表上电 · 系统自动重连已开启 ($address)")
            autoConnectPending = true
            busy = true
            gatt = device.connectGatt(this, true, callback,
                BluetoothDevice.TRANSPORT_LE, BluetoothDevice.PHY_LE_1M_MASK, handler)
            if (gatt == null) {
                autoConnectPending = false
                busy = false
                startScan()
            }
            else handler.postDelayed(autoConnectFallback, 30000)
        } catch (_: RuntimeException) {
            gatt = null
            fail("系统自动重连未启动，稍后重试")
        }
    }
    private fun beginReconnect() {
        if (otaSessionActive) return
        // Scan immediately. The previous 45-second autoConnect-first strategy
        // made a powered gauge appear unresponsive on several HarmonyOS builds.
        startScan()
    }
    private fun connectFromGaugeSignal() {
        if (bondPause.isPaused(SystemClock.elapsedRealtime())) return
        if (destroyed || gatt != null || !state.automatic) return
        stopScan()
        if (!hasPermissions(this)) { publish("已发现仪表，但附近设备权限已关闭"); return }
        if (adapter?.isEnabled != true) { publish("已发现仪表，但手机蓝牙未开启"); return }
        address = state.address
        if (!BluetoothAdapter.checkBluetoothAddress(address)) { publish("请先绑定自己的仪表"); return }
        try {
            val device = adapter?.getRemoteDevice(address) ?: run { beginReconnect(); return }
            acquireSignalConnectWakeLock()
            autoConnectPending = false
            busy = true
            publish("已收到仪表广播 · 直接连接并优先授时…")
            armConnectTimeout()
            gatt = device.connectGatt(this, false, callback,
                BluetoothDevice.TRANSPORT_LE, BluetoothDevice.PHY_LE_1M_MASK, handler)
            if (gatt == null) fail("仪表信号连接未启动，正在重新扫描")
        } catch (_: RuntimeException) {
            fail("仪表信号直连失败，正在重新扫描")
        }
    }
    private fun stopScan() {
        handler.removeCallbacks(scanFallback)
        if (!scanning) return
        scanning = false
        try { adapter?.bluetoothLeScanner?.stopScan(scanCallback) } catch (_: RuntimeException) { }
    }
    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            if (!scanning || gatt != null || result.device.address != address) return
            stopScan()
            autoConnectPending = false
            busy = true
            publish("已发现绑定仪表，连接中…")
            armConnectTimeout()
            try {
                gatt = result.device.connectGatt(this@TripSyncService, false, callback,
                    BluetoothDevice.TRANSPORT_LE, BluetoothDevice.PHY_LE_1M_MASK, handler)
                if (gatt == null) fail("蓝牙连接未启动，稍后重试")
            } catch (_: RuntimeException) { fail("蓝牙连接失败，稍后重试") }
        }
        override fun onScanFailed(errorCode: Int) {
            scanning = false
            handler.removeCallbacks(scanFallback)
            if (!destroyed && gatt == null) startAutoConnect()
        }
    }
    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (g !== gatt) return
            if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) {
                if (otaSessionActive && otaStartCommandAttempted && preparedFirmware != null) {
                    recoverOtaWifiAfterBleDrop("蓝牙握手中断")
                } else if (otaSessionActive) {
                    closeConnection()
                    failFirmwareUpdate("蓝牙连接中断，未开始写入")
                } else fail("仪表已断开，等待重新上电")
            } else if (newState == BluetoothProfile.STATE_CONNECTED) {
                handler.removeCallbacks(autoConnectFallback)
                handler.removeCallbacks(scanFallback)
                connected = true
                autoConnectPending = false
                servicesReady = false
                busy = true // Service discovery owns the sync queue until it completes.
                acquireConnectionWakeLock()
                releaseSignalConnectWakeLock()
                retryMs = 2000L
                publish("仪表已连接 · 准备自动授时")
                armConnectTimeout()
                if (!g.discoverServices()) fail("无法读取仪表服务")
            }
        }
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (g !== gatt) return
            if (servicesReady) return
            if (status != BluetoothGatt.GATT_SUCCESS) { fail("服务发现失败：$status"); return }
            info = g.getService(TripBleProtocol.INFO_SERVICE)
            if (info == null) { fail("仪表缺少授时服务，请升级固件"); return }
            if (info?.getCharacteristic(TripBleProtocol.TIME_SYNC) == null) {
                fail("仪表授时特征未发现，稍后重新连接")
                return
            }
            ota = g.getService(TripBleProtocol.OTA_SERVICE)
            legacy = info?.getCharacteristic(TripBleProtocol.VEHICLE_STATE) == null
            servicesReady = true
            syncClock() // 8-byte time goes first, before MTU negotiation or history.
        }
        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            if (g !== gatt || mtuReady || !awaitingMtu) return
            awaitingMtu = false
            mtuReady = true
            read(TripBleProtocol.TRIP_META)
        }
        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (g !== gatt || c.uuid != operation) return
            handler.removeCallbacks(timeout)
            if (status != BluetoothGatt.GATT_SUCCESS) {
                retryCurrentOperation("写入暂时失败：$status")
                return
            }
            if (operationIsOta) {
                completeOperation()
                publish("仪表更新热点正在启动…", true)
                handler.postDelayed(otaStatusPoll, 700)
                return
            }
            when (c.uuid) {
                TripBleProtocol.TPMS_ART -> {
                    completeOperation()
                    val upload = artUpload ?: return
                    when {
                        upload.sent -> continueAfterGattIdle { read(TripBleProtocol.TPMS_ART) }
                        SystemClock.elapsedRealtime() >= artBreakAt -> idle()
                        else -> write(TripBleProtocol.TPMS_ART, upload.next())
                    }
                }
                TripBleProtocol.TIME_SYNC -> {
                    completeOperation()
                    continueAfterGattIdle {
                        if (c.properties and BluetoothGattCharacteristic.PROPERTY_READ != 0) read(TripBleProtocol.TIME_SYNC)
                        else { state.recordTimeSync(false); afterClock() }
                    }
                }
                TripBleProtocol.TRIP_CONTROL -> {
                    completeOperation()
                    continueAfterGattIdle {
                        if (control == 1) read(TripBleProtocol.TRIP_DATA) else finishHistory()
                    }
                }
                TripBleProtocol.PAGE_LAYOUT, TripBleProtocol.LEGACY_LAYOUT -> {
                    completeOperation()
                    val layout = layoutWritten
                    if (c.uuid == TripBleProtocol.PAGE_LAYOUT && layout != null && layoutChunk < 7) {
                        layoutChunk++
                        continueAfterGattIdle { write(c.uuid, layout.chunk(layoutChunk)) }
                    } else continueAfterGattIdle { read(c.uuid) }
                }
                TripBleProtocol.BRIGHTNESS_CONTROL -> {
                    completeOperation()
                    brightnessVerificationValue = brightnessWriteValue
                    brightnessWriteValue = null
                    continueAfterGattIdle { read(gaugeSettingsCharacteristic()) }
                }
                TripBleProtocol.VEHICLE_PROFILE_CONTROL -> {
                    completeOperation()
                    vehicleProfileVerificationValue = vehicleProfileWriteValue
                    vehicleProfileWriteValue = null
                    continueAfterGattIdle { read(gaugeSettingsCharacteristic()) }
                }
                TripBleProtocol.ODOMETER_CONFIG -> {
                    completeOperation()
                    continueAfterGattIdle { read(TripBleProtocol.ODOMETER_CONFIG) }
                }
                TripBleProtocol.REFUEL_CONTROL -> {
                    completeOperation()
                    if (refuelControl == 1) {
                        continueAfterGattIdle { read(TripBleProtocol.REFUEL_DATA) }
                    } else if (refuelControl == 2) {
                        state.confirmRefuelReset()
                        handler.postDelayed({
                            if (connected && operation == null) read(TripBleProtocol.REFUEL_META)
                        }, 900L)
                    } else if (refuelControl == 3 || refuelControl == 5) {
                        refuelDeleteAwaitingRevision = true
                        refuelDeleteVerifyAttempts = 0
                        handler.postDelayed({
                            if (connected && operation == null) read(TripBleProtocol.REFUEL_META)
                        }, 900L)
                    } else if (refuelControl == 4) {
                        refuelThresholdVerificationMl = refuelThresholdWriteMl
                        refuelThresholdWriteMl = null
                        continueAfterGattIdle { read(gaugeSettingsCharacteristic()) }
                    }
                }
                TripBleProtocol.CUSTOM_TRIP_CONTROL -> {
                    finishCustomTripWrite()
                }
            }
        }
        @Deprecated("API 26–32 callback")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) =
            handleReadSafely(g, c.uuid, c.value ?: byteArrayOf(), status)
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) =
            handleReadSafely(g, c.uuid, value, status)
    }
    private fun handleReadSafely(g: BluetoothGatt, uuid: UUID, bytes: ByteArray, status: Int) {
        try {
            handleRead(g, uuid, bytes, status)
        } catch (error: RuntimeException) {
            // Settings/profile adoption and vendor notification code runs after
            // time sync, which made an exception here look like a clock crash.
            // Keep the process alive. Optional manifest failures stay on the
            // current link; required synchronization failures may reconnect.
            Log.e(LOG_TAG, "GATT read processing failed for $uuid", error)
            if (!destroyed) {
                if (otaSessionActive) failFirmwareUpdate("更新状态处理异常，原固件未被改写")
                else if (uuid == TripBleProtocol.MANIFEST) {
                    finishManifestReadFailure("固件信息处理异常（${error.javaClass.simpleName}）")
                }
                else fail("同步数据处理异常，稍后自动重试")
            }
        }
    }
    private fun syncClock() {
        val epoch = System.currentTimeMillis() / 1000
        if (epoch !in 1704067200L..4102444800L) { fail("手机日期异常，请开启系统自动日期与时间"); return }
        publish("正在给仪表授时…")
        write(TripBleProtocol.TIME_SYNC, TripBleProtocol.timePacket(epoch))
    }
    private fun afterClock() {
        lastClockMs = SystemClock.elapsedRealtime()
        publish(if (state.timeVerified) "仪表时间已回读校验" else "授时写入成功 · 旧固件不支持回读校验")
        // Do not gate synchronization on MTU negotiation. Several HarmonyOS
        // Bluetooth stacks return true from requestMtu() but never deliver
        // onMtuChanged(), leaving the app apparently frozen until timeout.
        // The gauge implements ATT Read Blob, so the default MTU can safely
        // carry the 40/48-byte history and 64-byte vehicle-state values in fragments.
        awaitingMtu = false
        mtuReady = true
        continueAfterGattIdle { read(TripBleProtocol.TRIP_META) }
    }
    private fun handleRead(g: BluetoothGatt, uuid: UUID, bytes: ByteArray, status: Int) {
        if (g !== gatt || operation != uuid) return
        handler.removeCallbacks(timeout)
        if (operationIsOta) {
            handleOtaStatus(bytes, status)
            return
        }
        if (status != BluetoothGatt.GATT_SUCCESS) {
            if (uuid == TripBleProtocol.MANIFEST) {
                finishManifestReadFailure("无法读取仪表固件信息（GATT $status）")
                return
            }
            retryCurrentOperation("读取暂时失败：$status")
            return
        }
        when (uuid) {
            TripBleProtocol.TPMS_ART -> receiveArtStatus(bytes)
            TripBleProtocol.CUSTOM_TRIP_CONTROL -> receiveCustomTripReceipt(bytes)
            TripBleProtocol.TIME_SYNC -> {
                val epoch = if (bytes.size == 8) ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).long else 0L
                if (epoch !in 1704067200L..4102444800L || abs(epoch - System.currentTimeMillis() / 1000) > 5) {
                    retryOperation("仪表时间回读校验失败")
                    return
                }
                completeOperation()
                state.recordTimeSync(true)
                afterClock()
            }
            TripBleProtocol.TRIP_META -> {
                meta = TripBleProtocol.parseMeta(bytes)
                val m = meta ?: run { retryOperation("行程元数据暂时不完整"); return }
                completeOperation()
                // Protocol 3 keeps a rolling history on the gauge.  Each phone
                // therefore resumes from its own durable database cursor rather
                // than the gauge-wide legacy ACK cursor.  A second phone may
                // advance the latter, but cannot create a gap on this phone.
                cursor = if (m.version >= 3) {
                    try {
                        if (database.needsTransferReconcile(address)) 0L else database.latestKnownId(address)
                    } catch (_: RuntimeException) { 0L }
                } else {
                    m.lastAckedId
                }
                if (m.version < 3 && m.overflowed) {
                    state.prefs.edit().putBoolean("overflow_$address", true).apply()
                }
                if (m.version >= 3 && cursor > 0L && m.oldestId > cursor + 1L) {
                    state.prefs.edit().putBoolean("overflow_$address", true).apply()
                }
                continueAfterGattIdle {
                    if (m.version >= 3) {
                        if (m.newestId == 0L || cursor >= m.newestId) finishHistory() else requestNext()
                    } else if (m.pendingCount == 0) {
                        finishHistory()
                    } else {
                        requestNext()
                    }
                }
            }
            TripBleProtocol.TRIP_DATA -> {
                val record = TripBleProtocol.parseRecord(address, bytes)
                if (record == null || record.tripId <= cursor || record.tripId > (meta?.newestId ?: 0)) {
                    retryOperation("行程数据暂时不完整，未发送 ACK")
                    return
                }
                val saved = try { database.upsert(record) } catch (_: RuntimeException) { false }
                if (!saved) {
                    completeOperation()
                    idle("手机保存失败，仪表记录已保留")
                    return
                }
                completeOperation()
                cursor = record.tripId
                state.markCurrentTripArchived(record)
                publish("已保存行程 #$cursor", true)
                continueAfterGattIdle {
                    if (cursor < (meta?.newestId ?: cursor)) requestNext() else {
                        control = 2
                        write(TripBleProtocol.TRIP_CONTROL, TripBleProtocol.controlPacket(TripBleProtocol.COMMAND_ACK, cursor))
                    }
                }
            }
            TripBleProtocol.VEHICLE_STATE -> {
                val previousVehicle = state.vehicle()
                val vehicle = VehicleState.parse(bytes)
                if (vehicle == null) {
                    retryOperation("车辆数据暂时不完整，保留上次数据")
                    return
                }
                completeOperation()
                notificationVehicle = vehicle
                state.saveVehicle(bytes)
                // Refresh the live calendar/list immediately without treating
                // every snapshot as a historical database change.
                try { sendBroadcast(Intent(ACTION_STATUS).setPackage(packageName)) } catch (_: RuntimeException) { }
                updateLowFuelNotification(vehicle)
                val previouslyActive = previousVehicle?.let {
                    it.currentDurationS > 0L || it.currentDistanceM > 0L || it.currentFuelMl > 0L
                } == true
                val nowInactive = vehicle.currentDurationS == 0L &&
                    vehicle.currentDistanceM == 0L && vehicle.currentFuelMl == 0L
                if (previouslyActive && nowInactive) {
                    // The gauge has just finalized the trip. Pull its newly
                    // queued history record now instead of waiting up to the
                    // regular 60-second history cycle.
                    lastHistoryMs = 0L
                    continueAfterGattIdle { read(TripBleProtocol.TRIP_META) }
                } else {
                    syncCustomTripBaselineOrContinue(vehicle)
                }
            }
            TripBleProtocol.REFUEL_META -> {
                val parsed = TripBleProtocol.parseRefuelMeta(bytes)
                if (parsed == null) {
                    retryOperation("加油以来数据暂时不完整")
                    return
                }
                completeOperation()
                receiveRefuelMeta(parsed)
            }
            TripBleProtocol.REFUEL_DATA -> {
                val record = TripBleProtocol.parseRefuelRecord(address, bytes)
                val window = refuelSnapshotMeta
                if (record == null || window == null || record.id <= refuelCursor ||
                    record.id !in window.oldestId..window.newestId || refuelSnapshot.size >= window.count) {
                    retryOperation("加油以来历史暂时不完整")
                    return
                }
                completeOperation()
                refuelSnapshot += record
                refuelCursor = record.id
                if (refuelCursor < window.newestId) {
                    refuelControl = 1
                    continueAfterGattIdle {
                        write(TripBleProtocol.REFUEL_CONTROL, TripBleProtocol.refuelControlPacket(1, refuelCursor))
                    }
                } else {
                    refuelVerifyingSnapshot = true
                    continueAfterGattIdle { read(TripBleProtocol.REFUEL_META) }
                }
            }
            TripBleProtocol.PAGE_LAYOUT, TripBleProtocol.LEGACY_LAYOUT -> {
                val layout = GaugeLayout.parse(bytes)
                val expected = layoutWritten
                val matches = expected == null || expected == layout ||
                    (uuid == TripBleProtocol.LEGACY_LAYOUT && expected.legacyPacket()?.contentEquals(bytes) == true)
                if (layout == null || !matches) {
                    retryBrightnessOperation("等待仪表确认页面编排")
                    return
                }
                completeOperation()
                state.cacheLayout(layout, address)
                if (expected != null) layoutPendingValue?.let { state.confirmDisplay(4, it, address) }
                layoutWritten = null
                readOdometerOrManifest("仪表页面已回读确认")
            }
            TripBleProtocol.GAUGE_SETTINGS, TripBleProtocol.GAUGE_SETTINGS_EXT -> {
                val parsed = TripBleProtocol.parseGaugeSettings(bytes)
                if (parsed == null) {
                    retryCurrentOperation("仪表设置快照暂时不完整")
                    return
                }
                val expectedBrightness = brightnessVerificationValue
                if (expectedBrightness != null && !expectedBrightness.matches(parsed)) {
                    retryBrightnessOperation("等待仪表保存${expectedBrightness.label}")
                    return
                }
                val expectedVehicleProfile = vehicleProfileVerificationValue
                if (expectedVehicleProfile != null && parsed.vehicleProfile != expectedVehicleProfile) {
                    retryVehicleProfileOperation("等待仪表应用车型")
                    return
                }
                val expectedRefuelThreshold = refuelThresholdVerificationMl
                if (expectedRefuelThreshold != null &&
                    parsed.refuelThresholdMl != expectedRefuelThreshold) {
                    retryRefuelThresholdOperation("等待仪表应用自动加油识别阈值")
                    return
                }
                completeOperation()
                state.saveGaugeSettings(bytes)
                brightnessVerificationValue = null
                vehicleProfileVerificationValue = null
                refuelThresholdVerificationMl = null
                val pendingProfile = state.pendingVehicleProfile
                if (expectedVehicleProfile != null) {
                    state.confirmVehicleProfile(expectedVehicleProfile)
                } else if (pendingProfile == parsed.vehicleProfile) {
                    state.confirmVehicleProfile(parsed.vehicleProfile)
                } else {
                    state.adoptVehicleProfileFromGauge(parsed.vehicleProfile)
                }
                if (expectedBrightness != null) {
                    state.confirmDisplay(expectedBrightness.command, expectedBrightness.value.toString(), address)
                    idle("${expectedBrightness.label}已保存 · 已由仪表回读确认" + if (expectedBrightness.command != 1) " · 下次上电生效" else "")
                } else if (expectedVehicleProfile != null) {
                    val name = SupportedVehicleModel.fromProfileIndex(expectedVehicleProfile)?.title ?: "车型"
                    idle("$name 已同步到仪表 · 已回读确认")
                } else if (expectedRefuelThreshold != null) {
                    idle("自动加油识别阈值已调整为 ${expectedRefuelThreshold / 1000} L · 已由仪表回读确认")
                } else {
                    val layoutId = layoutCharacteristic()
                    if (!layoutRead && layoutId != null) {
                        layoutRead = true
                        continueAfterGattIdle { read(layoutId) }
                    } else readOdometerOrManifest("已连接 · 仪表设置与固件版本已同步")
                }
            }
            TripBleProtocol.ODOMETER_CONFIG -> {
                val parsed = TripBleProtocol.parseOdometerConfig(bytes)
                if (parsed == null) {
                    retryOdometerOperation("里程设置回读暂时不完整")
                    return
                }
                val expectedDisplay = odometerDisplayVerificationValue
                val expectedCalibrationM = odometerCalibrationVerificationM
                if (expectedDisplay != null && parsed.displayEnabled != expectedDisplay) {
                    retryOdometerOperation("等待仪表应用里程显示设置")
                    return
                }
                val actualM = parsed.odometerX10Km * 100L
                if (expectedCalibrationM != null &&
                    (!parsed.calibrated || abs(actualM - expectedCalibrationM) > 100L)) {
                    retryOdometerOperation("等待仪表应用里程校准")
                    return
                }
                completeOperation()
                state.adoptOdometerDisplayFromGauge(parsed.displayEnabled)
                if (expectedDisplay != null) state.confirmOdometerDisplay(expectedDisplay)
                if (expectedCalibrationM != null) state.confirmGaugeOdometerCalibration(actualM)
                odometerDisplayVerificationValue = null
                odometerCalibrationVerificationM = null
                if (expectedDisplay != null) {
                    idle(if (expectedDisplay) "仪表设备信息页与 App 首页已显示里程" else "仪表设备信息页与 App 首页已隐藏里程")
                } else if (expectedCalibrationM != null) {
                    idle("仪表里程已同步校准 · 已回读确认")
                } else {
                    readManifestOrIdle("已连接 · 里程设置已同步")
                }
            }
            TripBleProtocol.MANIFEST -> {
                val parseResult = runCatching { TripBleProtocol.parseFirmwareInfo(bytes) }
                val parsed = parseResult.getOrNull()
                completeOperation()
                if (parsed != null) {
                    firmwareInfoForConnection = parsed
                    try {
                        state.saveFirmwareInfo(parsed)
                    } catch (error: RuntimeException) {
                        // The live value is sufficient for this scan. A vendor
                        // SharedPreferences failure must not poison GATT.
                        Log.w(LOG_TAG, "Firmware cache rejected; using live manifest", error)
                    }
                    when {
                        otaAwaitingVerification -> verifyInstalledFirmware(parsed)
                        pendingFirmwareScan -> finishFirmwareScan(parsed)
                        else -> idle("已连接 · 仪表设置与固件版本已同步")
                    }
                } else {
                    val parseError = parseResult.exceptionOrNull()
                    if (pendingFirmwareScan) {
                        finishManifestReadFailure(if (parseError == null)
                            "仪表固件信息格式无法识别"
                        else
                            "仪表固件信息解析失败（${parseError.javaClass.simpleName}）")
                    } else {
                        idle("已连接 · 固件版本格式无法识别，正常同步继续")
                    }
                }
            }
        }
    }
    private fun sameRefuelWindow(a: TripBleProtocol.RefuelMeta, b: TripBleProtocol.RefuelMeta) =
        a.historyRevision == b.historyRevision && a.count == b.count &&
            a.oldestId == b.oldestId && a.newestId == b.newestId

    private fun stopRefuelSnapshot(message: String) {
        refuelSnapshot.clear()
        refuelSnapshotMeta = null
        refuelVerifyingSnapshot = false
        refuelWindowReadyForMutation = false
        refuelMutationDeferred = true
        // Do not advance the revision or discard pending commands on a partial read.
        readSettingsAfterVehicle()
        publish(message, true)
    }

    private fun receiveRefuelMeta(parsed: TripBleProtocol.RefuelMeta) {
        if (refuelVerifyingSnapshot) {
            val before = refuelSnapshotMeta
            if (before == null || !sameRefuelWindow(before, parsed) || refuelSnapshot.size != parsed.count) {
                stopRefuelSnapshot("读取期间加油记录发生变化 · 已保留手机历史，稍后重试")
                return
            }
            val mutationSucceeded = refuelDeleteAwaitingRevision &&
                refuelMutationRevision != parsed.historyRevision &&
                refuelSnapshot.none { it.id == refuelMutationId }
            try {
                refuelDatabase.reconcileSnapshot(address, parsed, refuelSnapshot,
                    refuelMutationId.takeIf { mutationSucceeded && refuelMutationCommand == 3 },
                    refuelMutationId.takeIf { mutationSucceeded && refuelMutationCommand == 5 })
                state.confirmRefuelHistoryRevision(parsed.historyRevision)
                database.completeRefuelTransferReconcile(address)
            } catch (_: RefuelIntervalDatabase.UnresolvedLocalRevision) {
                stopRefuelSnapshot("手机修订暂时无法合并到完整区间 · 已保留历史，稍后重试")
                return
            } catch (_: RuntimeException) {
                stopRefuelSnapshot("加油历史保存失败 · 原有记录已保留，稍后重试")
                return
            }
            refuelVerifyingSnapshot = false
            refuelSnapshotMeta = null
            refuelSnapshot.clear()
            refuelWindowReadyForMutation = true
            refuelMutationDeferred = false
            if (refuelDeleteAwaitingRevision) {
                finishRefuelMutation(if (mutationSucceeded) {
                    if (refuelMutationCommand == 5) "第一个节点以前的数据已删除"
                    else "加油节点已删除 · 相邻区间已自动合并"
                } else "加油节点删除未生效 · 手机历史已保留")
            }
            refuelMeta = parsed
            state.saveRefuelMeta(parsed)
            readSettingsAfterVehicle()
            return
        }
        if (refuelDeleteAwaitingRevision && parsed.historyRevision == refuelMutationRevision) {
            if (refuelDeleteVerifyAttempts++ < 4) {
                handler.postDelayed({
                    if (connected && operation == null) read(TripBleProtocol.REFUEL_META)
                }, 600L)
                return
            }
            finishRefuelMutation("加油节点删除未生效 · 正常数据同步继续")
        }
        refuelMeta = parsed
        val needsRead = try {
            !refuelDatabase.matchesSnapshot(address, parsed) || database.needsRefuelTransferReconcile(address) ||
                refuelDeleteAwaitingRevision || state.pendingRefuelDeleteId != null || state.pendingRefuelDiscardOldestId != null
        } catch (_: RuntimeException) { true }
        if (!needsRead) {
            state.confirmRefuelHistoryRevision(parsed.historyRevision)
            state.saveRefuelMeta(parsed)
            readSettingsAfterVehicle()
            return
        }
        refuelSnapshot.clear()
        refuelSnapshotMeta = parsed
        refuelCursor = 0L
        refuelWindowReadyForMutation = false
        if (parsed.count == 0) {
            refuelVerifyingSnapshot = true
            continueAfterGattIdle { read(TripBleProtocol.REFUEL_META) }
        } else {
            refuelControl = 1
            continueAfterGattIdle {
                write(TripBleProtocol.REFUEL_CONTROL, TripBleProtocol.refuelControlPacket(1, 0L))
            }
        }
    }

    private fun finishRefuelMutation(message: String) {
        if (refuelMutationCommand == 3 && state.pendingRefuelDeleteId == refuelMutationId) state.confirmRefuelDelete()
        if (refuelMutationCommand == 5 && state.pendingRefuelDiscardOldestId == refuelMutationId) state.confirmRefuelDiscardOldest()
        refuelDeleteAwaitingRevision = false
        refuelDeleteVerifyAttempts = 0
        refuelMutationId = null
        refuelMutationCommand = 0
        refuelMutationRevision = null
        publish(message, true)
    }

    /** A fresh complete window decides whether a queued edit belongs to the
     * gauge or only to archived phone history. No stale cached bound is trusted. */
    private fun prepareRefuelMutation(nodeId: Long, discard: Boolean): Boolean {
        if (!refuelWindowReadyForMutation) {
            publish("正在确认仪表保留的加油记录…")
            continueAfterGattIdle { read(TripBleProtocol.REFUEL_META) }
            return true
        }
        val window = refuelMeta ?: return true
        refuelWindowReadyForMutation = false
        val records = try { refuelDatabase.all(address) } catch (_: RuntimeException) {
            stopRefuelSnapshot("加油历史读取失败 · 修改已保留，稍后重试")
            return true
        }
        if (records.none { it.id == nodeId }) {
            if (discard) state.confirmRefuelDiscardOldest() else state.confirmRefuelDelete()
            idle("该加油节点已不存在 · 无需重复删除")
            return true
        }
        if (window.count == 0 || nodeId < window.oldestId) {
            val success = try {
                if (discard) refuelDatabase.discardBeforeFirstNode(address, nodeId)
                else refuelDatabase.mergeAfterDeletedNode(address, nodeId, archiveOnly = true)
            } catch (_: RuntimeException) { false }
            if (success) {
                if (discard) state.confirmRefuelDiscardOldest() else state.confirmRefuelDelete()
                idle(if (discard) "手机历史数据已删除 · 仪表无对应记录"
                    else "手机历史节点已删除并合并 · 仪表无对应记录")
            } else stopRefuelSnapshot("手机历史修改未完成 · 原有记录已保留")
            return true
        }
        if (window.count == 0 || nodeId !in window.oldestId..window.newestId ||
            (discard && nodeId != window.oldestId)) {
            if (discard) state.confirmRefuelDiscardOldest() else state.confirmRefuelDelete()
            idle("无法确认该节点对应的仪表区间 · 未修改历史记录")
            return true
        }
        if (!discard && nodeId == window.newestId && records.any { it.id == nodeId && it.dataRevised }) {
            state.confirmRefuelDelete()
            idle("该区间含手机修订 · 请在下一次加油形成后续区间后删除")
            return true
        }
        refuelMutationId = nodeId
        refuelMutationCommand = if (discard) 5 else 3
        refuelMutationRevision = window.historyRevision
        return false
    }

    private fun readRefuelOrSettings() {
        val supported = info?.getCharacteristic(TripBleProtocol.REFUEL_META) != null
        if (supported && (!refuelReadForConnection || state.showSinceRefuelTrip)) {
            refuelReadForConnection = true
            continueAfterGattIdle { read(TripBleProtocol.REFUEL_META) }
        } else {
            refuelReadForConnection = true
            readSettingsAfterVehicle()
        }
    }
    private fun syncCustomTripBaselineOrContinue(vehicle: VehicleState) {
        if (state.customTripBaseline() == null) state.customTrip(vehicle)
        if ((customTripSyncedForConnection && !state.pendingCustomTripSync) ||
            customTripDeferredForConnection) {
            readRefuelOrSettings()
            return
        }
        if (!startPendingCustomTripSync()) readRefuelOrSettings()
    }
    private fun gaugeSettingsCharacteristic() =
        if (info?.getCharacteristic(TripBleProtocol.GAUGE_SETTINGS_EXT) != null) TripBleProtocol.GAUGE_SETTINGS_EXT
        else TripBleProtocol.GAUGE_SETTINGS

    private fun readSettingsAfterVehicle() {
        if (!settingsReadForConnection &&
            info?.getCharacteristic(gaugeSettingsCharacteristic()) != null) {
            settingsReadForConnection = true
            continueAfterGattIdle { read(gaugeSettingsCharacteristic()) }
        } else {
            settingsReadForConnection = true
            readManifestOrIdle()
        }
    }
    private fun readOdometerOrManifest(message: String? = null) {
        val supported = info?.getCharacteristic(TripBleProtocol.ODOMETER_CONFIG) != null
        if (!odometerReadForConnection && supported) {
            odometerReadForConnection = true
            continueAfterGattIdle { read(TripBleProtocol.ODOMETER_CONFIG) }
        } else {
            odometerReadForConnection = true
            readManifestOrIdle(message)
        }
    }
    /** Optional metadata is read only after vehicle/settings traffic is idle. */
    private fun readManifestOrIdle(message: String? = null) {
        val supported = info?.getCharacteristic(TripBleProtocol.MANIFEST) != null
        if (!manifestReadForConnection && supported) {
            manifestReadForConnection = true
            continueAfterGattIdle { read(TripBleProtocol.MANIFEST) }
        } else {
            manifestReadForConnection = true
            if (pendingFirmwareScan && !supported) {
                finishManifestReadFailure("当前仪表固件不支持固件信息扫描")
            } else {
                idle(message)
            }
        }
    }
    private fun requestNext() {
        control = 1
        write(TripBleProtocol.TRIP_CONTROL, TripBleProtocol.controlPacket(TripBleProtocol.COMMAND_CURSOR, cursor))
    }
    private fun finishHistory() {
        if ((meta?.version ?: 0) >= 3) database.completeTransferReconcile(address)
        lastHistoryMs = SystemClock.elapsedRealtime()
        if (legacy) idle() else read(TripBleProtocol.VEHICLE_STATE)
    }
    private fun startPendingDisplay(): Boolean {
        if (address.isBlank() || address != state.address || !settingsReadForConnection) return false
        state.adoptUnboundDisplay(address)
        val settings = state.gaugeSettings()
        // A newly added startup page must be present before its boot setting is written.
        for (command in listOf(1, 3, 4, 2)) {
            if (command in displayDeferred) continue
            val value = state.pendingDisplay(command, address) ?: continue
            if (command == 4) {
                val layout = GaugeLayout.decode(value) ?: continue
                if (layout.usesTpms && settings?.tpmsPageSupported != true) continue
                if (layout.usesFourSlots && settings?.fourSlotLayoutSupported != true) continue
                if (layout.usesThreeSlotGps && settings?.threeSlotGpsSupported != true) continue
                val layoutId = layoutCharacteristic() ?: continue
                val first = if (layoutId == TripBleProtocol.PAGE_LAYOUT) layout.chunk(0)
                    else layout.legacyPacket() ?: continue
                layoutChunk = 0
                layoutPendingValue = value
                layoutWritten = layout
                busy = true
                continueAfterGattIdle { write(layoutId, first) }
            } else {
                val setting = TripBleProtocol.DisplaySetting(command, value.toIntOrNull() ?: continue)
                if (!setting.valid || info?.getCharacteristic(TripBleProtocol.BRIGHTNESS_CONTROL) == null ||
                    (command != 1 && settings?.bootSettingsSupported != true)) continue
                if (command == 2 && setting.value > 8) {
                    if (settings?.anyStartupPageSupported != true) continue
                    if (setting.value == GaugeLayout.TPMS_PAGE && !settings.tpmsPageSupported) continue
                    if (setting.value != GaugeLayout.SYSTEM_PAGE && state.pendingDisplay(4, address) != null) continue
                }
                brightnessWriteValue = setting
                busy = true
                continueAfterGattIdle { write(TripBleProtocol.BRIGHTNESS_CONTROL, setting.packet()) }
            }
            return true
        }
        return false
    }
    private fun requestRefuelThreshold(thresholdMl: Int) {
        pendingRefuelThresholdMl = thresholdMl
        publish("自动加油识别阈值 ${thresholdMl / 1000} L 已排队 · 等待当前数据同步完成")
        if (!busy && operation == null) {
            handler.removeCallbacks(cycle)
            continueAfterGattIdle { startPendingRefuelThreshold() }
        }
    }
    private fun startPendingRefuelThreshold(): Boolean {
        val requested = pendingRefuelThresholdMl ?: return false
        val supported = info?.getCharacteristic(TripBleProtocol.REFUEL_CONTROL) != null &&
            state.gaugeSettings()?.refuelThresholdMl != null
        if (!supported) {
            pendingRefuelThresholdMl = null
            publish("阈值未修改 · 请先升级仪表固件", true)
            handler.postDelayed(cycle, if (foregroundUi) FOREGROUND_CYCLE_MS else BACKGROUND_CYCLE_MS)
            return true
        }
        pendingRefuelThresholdMl = null
        refuelThresholdWriteMl = requested
        refuelControl = 4
        publish("正在调整自动加油识别阈值为 ${requested / 1000} L…")
        write(TripBleProtocol.REFUEL_CONTROL, TripBleProtocol.refuelControlPacket(4, requested.toLong()))
        return true
    }
    private fun requestVehicleProfile(profileIndex: Int) {
        vehicleProfileDeferredForConnection = false
        val model = SupportedVehicleModel.fromProfileIndex(profileIndex) ?: return
        publish("${model.title} 已排队 · 等待当前数据同步完成")
        if (!busy && operation == null) {
            handler.removeCallbacks(cycle)
            continueAfterGattIdle { startPendingVehicleProfile() }
        }
    }
    private fun startPendingVehicleProfile(): Boolean {
        val requested = state.pendingVehicleProfile ?: return false
        if (vehicleProfileDeferredForConnection) return false
        val model = SupportedVehicleModel.fromProfileIndex(requested) ?: return false
        val supported = info?.getCharacteristic(TripBleProtocol.VEHICLE_PROFILE_CONTROL) != null
        if (!supported) {
            vehicleProfileDeferredForConnection = true
            publish("${model.title} 已保存在手机 · 请先升级仪表固件后再同步", true)
            handler.postDelayed(cycle, if (foregroundUi) FOREGROUND_CYCLE_MS else BACKGROUND_CYCLE_MS)
            return true
        }
        vehicleProfileWriteValue = requested
        publish("正在将车型同步为 ${model.title}…")
        write(TripBleProtocol.VEHICLE_PROFILE_CONTROL, TripBleProtocol.vehicleProfilePacket(requested))
        return true
    }
    private fun requestOdometerConfig(message: String) {
        odometerDeferredForConnection = false
        publish("$message · 等待当前数据同步完成")
        if (!busy && operation == null) {
            handler.removeCallbacks(cycle)
            continueAfterGattIdle { startPendingOdometerConfig() }
        }
    }
    private fun requestRefuelReset() {
        publish("手动重置已排队 · 等待当前同步完成")
        if (!busy && operation == null) {
            handler.removeCallbacks(cycle)
            continueAfterGattIdle { startPendingRefuelReset() }
        }
    }
    private fun requestCustomTripSync() {
        publish("自定义行程重置已排队 · 等待当前同步完成")
        if (!busy && operation == null) {
            handler.removeCallbacks(cycle)
            continueAfterGattIdle { startPendingCustomTripSync() }
        }
    }
    private fun startPendingCustomTripSync(): Boolean {
        val request = state.customTripSyncRequest() ?: return false
        val characteristic = info?.getCharacteristic(TripBleProtocol.CUSTOM_TRIP_CONTROL)
        if (characteristic == null) {
            customTripDeferredForConnection = true
            publish("手机已重置自定义行程 · 仪表固件升级后将自动同步", true)
            handler.postDelayed(cycle, if (foregroundUi) FOREGROUND_CYCLE_MS else BACKGROUND_CYCLE_MS)
            return true
        }
        customTripRequest = request
        customTripReceiptAttempts = 0
        customTripReceiptSupported = characteristic.properties and BluetoothGattCharacteristic.PROPERTY_READ != 0
        publish("正在把自定义行程起点同步到仪表…")
        write(TripBleProtocol.CUSTOM_TRIP_CONTROL,
            if (customTripReceiptSupported) TripBleProtocol.customTripConfirmedPacket(request)
            else TripBleProtocol.customTripBaselinePacket(request.distanceM, request.durationS, request.fuelMl))
        return true
    }
    private fun receiveCustomTripReceipt(bytes: ByteArray) {
        val receipt = TripBleProtocol.parseCustomTripReceipt(bytes)
        val request = customTripRequest
        completeOperation()
        if (request == null) { readRefuelOrSettings(); return }
        if (state.customTripGeneration() != request.generation) {
            customTripRequest = null
            customTripSyncedForConnection = false
            readRefuelOrSettings()
            return
        }
        if (receipt != null && receipt.durable && receipt.token == request.token &&
            receipt.distanceM <= request.distanceM && receipt.durationS <= request.durationS && receipt.fuelMl <= request.fuelMl) {
            val confirmed = state.confirmCustomTripSync(request, Triple(receipt.distanceM, receipt.durationS, receipt.fuelMl))
            customTripSyncedForConnection = confirmed
            customTripRequest = null
            publish(if (confirmed) "自定义行程起点已由仪表保存并确认" else "自定义起点已更新 · 等待同步最新起点", true)
            readRefuelOrSettings()
            return
        }
        if (++customTripReceiptAttempts < 5) {
            handler.postDelayed({ if (connected && operation == null) read(TripBleProtocol.CUSTOM_TRIP_CONTROL) }, 600L)
        } else {
            customTripDeferredForConnection = true
            customTripRequest = null
            publish("仪表尚未确认自定义起点 · 已保留待同步任务，下次连接重试", true)
            readRefuelOrSettings()
        }
    }
    private fun finishCustomTripWrite() {
        completeOperation()
        if (customTripReceiptSupported) {
            continueAfterGattIdle { read(TripBleProtocol.CUSTOM_TRIP_CONTROL) }
        } else {
            val accepted = customTripRequest?.let { state.confirmCustomTripSync(it, null) } == true
            // A late legacy write callback must not defer a newer queued reset.
            customTripDeferredForConnection = accepted
            customTripSyncedForConnection = false
            customTripRequest = null
            publish(if (accepted) "自定义起点已发送 · 旧固件不支持保存确认"
                else "自定义起点已更新 · 等待同步最新起点", true)
            continueAfterGattIdle { readRefuelOrSettings() }
        }
    }
    private fun requestRefuelDelete() {
        refuelWindowReadyForMutation = false
        refuelMutationDeferred = false
        publish("删除加油节点已排队 · 等待当前同步完成")
        if (!busy && operation == null) {
            handler.removeCallbacks(cycle)
            continueAfterGattIdle { startPendingRefuelDelete() }
        }
    }
    private fun startPendingRefuelDelete(): Boolean {
        val nodeId = state.pendingRefuelDeleteId ?: return false
        val supported = info?.getCharacteristic(TripBleProtocol.REFUEL_CONTROL) != null &&
            info?.getCharacteristic(TripBleProtocol.REFUEL_META) != null
        if (!supported) {
            state.confirmRefuelDelete()
            publish("加油节点未删除 · 请先升级仪表固件", true)
            handler.postDelayed(cycle, if (foregroundUi) FOREGROUND_CYCLE_MS else BACKGROUND_CYCLE_MS)
            return true
        }
        if (prepareRefuelMutation(nodeId, discard = false)) return true
        val protocolVersion = refuelMeta?.protocolVersion
        if (protocolVersion == null) {
            publish("正在确认仪表是否支持删除加油节点…")
            continueAfterGattIdle { read(TripBleProtocol.REFUEL_META) }
            return true
        }
        if (protocolVersion < 2) {
            state.confirmRefuelDelete()
            publish("加油节点未删除 · 请先将仪表升级到 3.2.4", true)
            handler.postDelayed(cycle, if (foregroundUi) FOREGROUND_CYCLE_MS else BACKGROUND_CYCLE_MS)
            return true
        }
        refuelControl = 3
        refuelDeleteAwaitingRevision = false
        refuelDeleteVerifyAttempts = 0
        publish("正在删除加油节点并合并相邻区间…")
        write(TripBleProtocol.REFUEL_CONTROL, TripBleProtocol.refuelControlPacket(3, nodeId))
        return true
    }
    private fun requestRefuelDiscardOldest() {
        refuelWindowReadyForMutation = false
        refuelMutationDeferred = false
        publish("删除第一个节点以前的数据已排队 · 等待当前同步完成")
        if (!busy && operation == null) {
            handler.removeCallbacks(cycle)
            continueAfterGattIdle { startPendingRefuelDiscardOldest() }
        }
    }
    private fun startPendingRefuelDiscardOldest(): Boolean {
        val nodeId = state.pendingRefuelDiscardOldestId ?: return false
        if (info?.getCharacteristic(TripBleProtocol.REFUEL_CONTROL) == null ||
            info?.getCharacteristic(TripBleProtocol.REFUEL_META) == null) {
            state.confirmRefuelDiscardOldest()
            publish("数据未删除 · 请先升级仪表固件", true)
            handler.postDelayed(cycle, if (foregroundUi) FOREGROUND_CYCLE_MS else BACKGROUND_CYCLE_MS)
            return true
        }
        if (prepareRefuelMutation(nodeId, discard = true)) return true
        if (!settingsReadForConnection) {
            publish("正在确认仪表是否支持删除第一个节点以前的数据…")
            settingsReadForConnection = true
            continueAfterGattIdle { read(gaugeSettingsCharacteristic()) }
            return true
        }
        if (state.gaugeSettings()?.refuelDiscardOldestSupported != true) {
            state.confirmRefuelDiscardOldest()
            publish("数据未删除 · 请先升级仪表固件", true)
            handler.postDelayed(cycle, if (foregroundUi) FOREGROUND_CYCLE_MS else BACKGROUND_CYCLE_MS)
            return true
        }
        if (refuelMeta == null || state.refuelHistoryRevision == null) {
            publish("正在确认第一个加油节点…")
            continueAfterGattIdle { read(TripBleProtocol.REFUEL_META) }
            return true
        }
        refuelControl = 5
        refuelDeleteAwaitingRevision = false
        refuelDeleteVerifyAttempts = 0
        publish("正在删除第一个节点以前的数据…")
        write(TripBleProtocol.REFUEL_CONTROL, TripBleProtocol.refuelControlPacket(5, nodeId))
        return true
    }
    private fun startPendingRefuelReset(): Boolean {
        if (!state.pendingRefuelReset) return false
        val supported = info?.getCharacteristic(TripBleProtocol.REFUEL_CONTROL) != null
        if (!supported) {
            publish("手动重置未执行 · 请先升级仪表固件", true)
            handler.postDelayed(cycle, if (foregroundUi) FOREGROUND_CYCLE_MS else BACKGROUND_CYCLE_MS)
            return true
        }
        refuelControl = 2
        publish("正在重置上次加油以来的统计…")
        write(TripBleProtocol.REFUEL_CONTROL, TripBleProtocol.refuelControlPacket(2))
        return true
    }
    private fun startPendingOdometerConfig(): Boolean {
        val pendingDisplay = state.pendingOdometerDisplay
        val pendingCalibrationM = state.pendingGaugeOdometerCalibrationM
        if (pendingDisplay == null && pendingCalibrationM == null) return false
        if (odometerDeferredForConnection) return false
        val supported = info?.getCharacteristic(TripBleProtocol.ODOMETER_CONFIG) != null
        if (!supported) {
            odometerDeferredForConnection = true
            publish("里程设置已保存在手机 · 请先升级仪表固件后再同步", true)
            handler.postDelayed(cycle, if (foregroundUi) FOREGROUND_CYCLE_MS else BACKGROUND_CYCLE_MS)
            return true
        }
        if (pendingDisplay != null) {
            odometerDisplayVerificationValue = pendingDisplay
            odometerCalibrationVerificationM = null
            publish(if (pendingDisplay) "正在开启仪表里程显示…" else "正在关闭仪表里程显示…")
            write(TripBleProtocol.ODOMETER_CONFIG,
                TripBleProtocol.odometerDisplayPacket(pendingDisplay))
        } else {
            val distanceM = pendingCalibrationM ?: return false
            odometerDisplayVerificationValue = null
            odometerCalibrationVerificationM = ((distanceM + 50L) / 100L) * 100L
            publish("正在同步校准仪表里程…")
            write(TripBleProtocol.ODOMETER_CONFIG,
                TripBleProtocol.odometerCalibrationPacket(distanceM))
        }
        return true
    }
    private fun finishFirmwareScan(device: TripBleProtocol.FirmwareInfo) {
        pendingFirmwareScan = false
        handler.removeCallbacks(firmwareScanTimeout)
        val result = runCatching {
            val metadata = EmbeddedFirmware.metadata(this)
            EmbeddedFirmware.assess(device, metadata) to metadata.device.version
        }
        result.onSuccess { (assessment, targetVersion) ->
            recordFirmwareUpdateSafely(
                if (assessment.updateAvailable) "available" else if (assessment.canUpdate) "available" else "current",
                assessment.message,
                target = targetVersion)
            idle(assessment.message)
        }.onFailure { error ->
            Log.e(LOG_TAG, "Embedded firmware assessment failed", error)
            recordFirmwareUpdateSafely("failed", "App 内置固件清单损坏，已禁止更新")
            idle("固件检查失败 · ${error.message ?: "内置清单不可用"}")
        }
    }

    private fun recordFirmwareUpdateSafely(
        stage: String,
        message: String,
        progress: Int = 0,
        target: String? = null,
    ) {
        try {
            state.firmwareUpdate(stage, message, progress, target)
        } catch (error: RuntimeException) {
            Log.w(LOG_TAG, "Firmware status cache rejected; BLE sync continues", error)
        }
    }
    /**
     * Firmware inspection is optional and must never own the vehicle/trip
     * transport. Reuse a manifest read on this connection when possible;
     * otherwise issue one isolated read after the normal GATT chain is idle.
     */
    private fun startPendingFirmwareScan(): Boolean {
        if (!pendingFirmwareScan) return false
        firmwareInfoForConnection?.let {
            finishFirmwareScan(it)
            return true
        }
        if (!connected || gatt == null) return false
        if (info?.getCharacteristic(TripBleProtocol.MANIFEST) == null) {
            finishManifestReadFailure("当前仪表固件不支持固件信息扫描")
            return true
        }
        read(TripBleProtocol.MANIFEST)
        return true
    }

    /** End only the optional manifest operation; keep the healthy GATT link. */
    private fun finishManifestReadFailure(reason: String) {
        val manualScan = pendingFirmwareScan
        pendingFirmwareScan = false
        handler.removeCallbacks(firmwareScanTimeout)
        if (operation == TripBleProtocol.MANIFEST && !operationIsOta) {
            completeOperation()
        }
        if (manualScan) {
            recordFirmwareUpdateSafely("failed", "$reason；正常授时、行程与车辆数据同步继续")
        }
        if (connected && operation == null) {
            busy = false
            idle(if (manualScan) "固件检查失败 · $reason；正常数据同步继续"
                 else "已连接 · 固件版本暂未读取，正常同步继续")
        } else if (manualScan) {
            publish("固件检查失败 · $reason；正常数据同步继续", true)
        }
    }
    private fun startPendingFirmwareUpdate() {
        if (!pendingFirmwareUpdate || otaSessionActive || operation != null) return
        pendingFirmwareUpdate = false
        bootRequest?.let { startBootMedia(it); return }
        val device = state.firmwareInfo()
        val metadata = try {
            EmbeddedFirmware.metadata(this, pendingFirmwarePackageId)
        } catch (error: RuntimeException) {
            failFirmwareUpdate("所选固件清单无法读取：${error.message ?: "格式错误"}")
            return
        }
        val assessment = if (metadata.isRollback)
            EmbeddedFirmware.assessRollback(device, metadata)
        else EmbeddedFirmware.assess(device, metadata)
        if (!assessment.canUpdate || !assessment.updateAvailable) {
            state.firmwareUpdate("failed", assessment.message, target = metadata.device.version)
            idle(assessment.message)
            return
        }
        if (ota?.getCharacteristic(TripBleProtocol.OTA_CONTROL) == null ||
            ota?.getCharacteristic(TripBleProtocol.OTA_STATUS) == null) {
            failFirmwareUpdate("仪表缺少安全 OTA 服务，未写入任何固件数据")
            return
        }
        otaSessionActive = true
        otaStartWriteQueued = false
        otaWifiWorkerRetries = 0
        busy = true
        expectedFirmwareVersion = metadata.device.version
        val operationName = if (metadata.isRollback) "回滚" else "更新"
        state.firmwareUpdate("preparing", "正在校验 App 内置${operationName}固件…", target = metadata.device.version)
        publish("正在校验${operationName}固件 v${metadata.device.version}…", true)
        firmwareExecutor.execute {
            val result = runCatching { EmbeddedFirmware.loadVerified(this, metadata) }
            handler.post {
                if (!otaSessionActive || destroyed) return@post
                result.onSuccess {
                    preparedFirmware = it
                    otaReadyRetries = 0
                    otaStartCommandAttempted = true
                    state.firmwareUpdate("preparing", "内置固件校验通过 · 正在启动仪表更新热点",
                        target = it.metadata.device.version)
                    writeOta(TripBleProtocol.OTA_CONTROL, TripBleProtocol.otaWifiStartPacket())
                }.onFailure {
                    failFirmwareUpdate(it.message ?: "内置固件完整性校验失败")
                }
            }
        }
    }
    private fun startBootMedia(id: String) {
        // Only use the manifest read over this live GATT connection. Cached firmware
        // names or versions do not prove that the media protocol is supported.
        val device = firmwareInfoForConnection
        if (!connected || !servicesReady || address != bootAddress || address != state.address ||
            device == null || ota?.getCharacteristic(TripBleProtocol.OTA_CONTROL) == null ||
            ota?.getCharacteristic(TripBleProtocol.OTA_STATUS) == null) {
            failFirmwareUpdate("无法读取仪表信息，请重新连接后重试")
            return
        }
        if (device.bootId == null) {
            failFirmwareUpdate("当前仪表固件不支持自定义开机画面，请先升级固件")
            return
        }
        otaSessionActive = true
        otaStartWriteQueued = false
        otaWifiWorkerRetries = 0
        busy = true
        state.bootMediaUpdate(bootAddress, "正在准备开机画面…", true)
        firmwareExecutor.execute {
            val upload = runCatching { BootMediaUpload(device,
                if (id == DEFAULT_BOOT_MEDIA) null else BootMediaStore(this).load(id)) }
            handler.post {
                if (destroyed || !otaSessionActive || bootRequest != id) return@post
                if (!connected || firmwareInfoForConnection !== device || address != state.address) {
                    failFirmwareUpdate("仪表连接已变化，请重新选择")
                    return@post
                }
                upload.onSuccess {
                    preparedFirmware = it
                    otaReadyRetries = 0
                    otaStartCommandAttempted = true
                    state.bootMediaUpdate(bootAddress, "正在启动仪表热点…", true)
                    writeOta(TripBleProtocol.OTA_CONTROL, TripBleProtocol.otaWifiStartPacket())
                }.onFailure { failFirmwareUpdate("无法校验手机素材，请重新导入") }
            }
        }
    }
    private fun otaProgress(stage: String, message: String, percent: Int? = null) {
        if (bootRequest != null) state.bootMediaUpdate(bootAddress, message, true, percent ?: state.bootMediaProgress)
        else state.firmwareUpdate(stage, message, percent ?: state.firmwareUpdateProgress, expectedFirmwareVersion)
    }
    private fun handleOtaStatus(bytes: ByteArray, status: Int) {
        if (status != BluetoothGatt.GATT_SUCCESS) {
            retryFirmwareOperation("读取更新热点状态失败：$status")
            return
        }
        val wifi = TripBleProtocol.parseOtaWifiInfo(bytes)
        completeOperation()
        if (wifi == null) {
            scheduleOtaStatusPoll("仪表更新状态暂时不完整")
            return
        }
        if (wifi.state.contains("error")) {
            if (wifi.message == "trip checkpoint failed") {
                failFirmwareUpdate("仪表未确认行程保存，已取消更新。请保持供电，待同步完成后重试。")
                return
            }
            if (wifi.message.equals("wifi start task unavailable", ignoreCase = true)) {
                if (otaWifiWorkerRetries < 2 && connected && otaSessionActive) {
                    otaWifiWorkerRetries++
                    otaStartWriteQueued = false
                    val attempt = otaWifiWorkerRetries
                    otaProgress("preparing", "仪表更新任务内存暂时不足 · 正在重新申请 $attempt/2")
                    publish("仪表更新任务内存暂时不足 · 正在安全重试 $attempt/2", true)
                    handler.postDelayed({
                        if (!destroyed && connected && otaSessionActive && operation == null) {
                            writeOta(TripBleProtocol.OTA_CONTROL, TripBleProtocol.otaWifiStartPacket())
                        }
                    }, 1200L * attempt)
                    return
                }
                failFirmwareUpdate(
                    "仪表当前固件的内部内存不足，未能启动 Wi‑Fi 更新任务。原固件和行程数据未被改写；请将仪表断电重启后立即重试，仍失败则需先通过 USB 烧录 v3.2.9 一次"
                )
                return
            }
            failFirmwareUpdate("仪表无法启动安全更新：${wifi.message.ifEmpty { wifi.state }}")
            return
        }
        if (wifi.state != "wifi-ready" || wifi.ssid.isBlank() || wifi.token.isBlank()) {
            scheduleOtaStatusPoll("仪表更新热点正在准备")
            return
        }
        val packageToUpload = preparedFirmware ?: run {
            failFirmwareUpdate("内置固件缓存丢失，更新未开始")
            return
        }
        startFirmwareWifiUpload(packageToUpload, wifi, false)
    }
    private fun startFirmwareWifiUpload(
        packageToUpload: GaugeUpload,
        wifi: TripBleProtocol.OtaWifiInfo,
        recoveredFromBle: Boolean,
    ) {
        if (otaWifiUploader != null || destroyed) return
        otaProgress("wifi", if (recoveredFromBle)
            "BLE 回调中断 · 正在直接寻找仪表更新热点"
            else "仪表热点已就绪 · 等待手机连接", 0)
        publish(if (recoveredFromBle) "蓝牙握手未返回 · 正在从更新热点恢复会话"
            else "仪表更新热点已就绪 · 正在切换 Wi‑Fi", true)
        if (gatt != null) closeConnection()
        try {
            otaWifiUploader = FirmwareWifiUploader(this, packageToUpload, wifi,
                object : FirmwareWifiUploader.Callback {
                    override fun onStatus(message: String) {
                        handler.post {
                            if (destroyed || preparedFirmware !== packageToUpload) return@post
                            otaProgress(if (message.contains("复核")) "wifi" else "uploading", message)
                            publish(message, true)
                        }
                    }
                    override fun onProgress(percent: Int) {
                        handler.post {
                            if (destroyed || preparedFirmware !== packageToUpload) return@post
                            val label = if (bootRequest != null) "开机画面" else "仪表固件"
                            otaProgress("uploading", "正在上传$label · $percent%", percent)
                            publish("正在上传$label · $percent%", true)
                        }
                    }
                    override fun onComplete() { handler.post {
                        if (!destroyed && preparedFirmware === packageToUpload) firmwareUploadAccepted()
                    } }
                    override fun onError(message: String) { handler.post {
                        if (!destroyed && preparedFirmware === packageToUpload) failFirmwareUpdate(message)
                    } }
                }).also { it.start() }
        } catch (error: RuntimeException) {
            failFirmwareUpdate(error.message ?: "无法启动 Wi‑Fi 固件传输")
        }
    }
    private fun recoverOtaWifiAfterBleDrop(reason: String) {
        val packageToUpload = preparedFirmware
        if (!otaSessionActive || !otaStartCommandAttempted || packageToUpload == null) {
            failFirmwareUpdate("$reason，原固件未被改写")
            return
        }
        handler.removeCallbacks(timeout)
        handler.removeCallbacks(operationRetry)
        handler.removeCallbacks(otaStatusPoll)
        completeOperation()
        busy = true
        if (gatt != null) closeConnection()
        /* Older firmware may already have accepted OTA1/4 and started its
         * SoftAP even though coexistence prevented the Android write callback.
         * Recover through the fixed bootstrap SSID/password and fetch the
         * per-session token from /ota/discover instead of declaring failure. */
        handler.postDelayed({
            if (!destroyed && otaSessionActive && otaWifiUploader == null) {
                startFirmwareWifiUpload(packageToUpload, FirmwareWifiUploader.recoveryInfo(), true)
            }
        }, 900L)
    }
    private fun scheduleOtaStatusPoll(message: String) {
        otaReadyRetries++
        if (otaReadyRetries > OTA_READY_RETRIES) {
            recoverOtaWifiAfterBleDrop("$message，BLE 状态等待超时")
            return
        }
        otaProgress("preparing", "$message…")
        handler.postDelayed(otaStatusPoll, 700)
    }
    private fun firmwareUploadAccepted() {
        otaWifiUploader = null
        preparedFirmware = null
        otaSessionActive = false
        otaStartCommandAttempted = false
        otaStartWriteQueued = false
        otaWifiWorkerRetries = 0
        bootRequest?.let { id ->
            val result = if (id == DEFAULT_BOOT_MEDIA) "已恢复默认图片" else "开机画面已写入"
            bootRequest = null
            state.bootMediaUpdate(bootAddress, result, false, 100)
            publish("$result · 仪表正在重启", true)
            handler.removeCallbacks(retry)
            handler.postDelayed({ if (!destroyed && gatt == null) beginReconnect() }, 5000)
            return
        }
        otaAwaitingVerification = true
        state.firmwareUpdate("verifying", "固件已完整送达 · 等待仪表写入、重启并回读版本", 100,
            expectedFirmwareVersion)
        publish("固件已校验接收 · 仪表写入备用分区并重启中", true)
        handler.removeCallbacks(retry)
        handler.postDelayed({ if (!destroyed && gatt == null) beginReconnect() }, 20_000)
    }
    private fun verifyInstalledFirmware(info: TripBleProtocol.FirmwareInfo) {
        otaAwaitingVerification = false
        val expected = expectedFirmwareVersion ?: state.firmwareUpdateTarget
        if (expected != null && info.version == expected) {
            state.firmwareUpdate("complete", "更新完成 · 仪表已运行 v$expected，原设置和行程数据已保留", 100, expected)
            expectedFirmwareVersion = null
            pendingFirmwarePackageId = EmbeddedFirmware.LATEST_PACKAGE_ID
            idle("仪表固件已更新到 v$expected · 已回读确认")
        } else {
            val actual = info.version
            state.firmwareUpdate("failed", "仪表重启后仍为 v$actual；可能已自动回滚，原数据未损坏", 100, expected)
            expectedFirmwareVersion = null
            pendingFirmwarePackageId = EmbeddedFirmware.LATEST_PACKAGE_ID
            idle("固件更新未生效或已安全回滚 · 当前 v$actual")
        }
    }
    private fun retryFirmwareOperation(message: String) {
        handler.removeCallbacks(timeout)
        handler.removeCallbacks(operationRetry)
        if (otaStartWriteQueued && operation == TripBleProtocol.OTA_CONTROL &&
            operationPayload != null) {
            /* A true return from Android's writeCharacteristic means the
             * OTA1/4 command entered its GATT queue. Older gauge firmware can
             * start Wi-Fi yet lose the completion callback. Never resend that
             * non-idempotent command: a duplicate used to make old firmware
             * reboot its already-running hotspot. */
            recoverOtaWifiAfterBleDrop("OTA 启动写入已提交，但蓝牙回调未返回")
            return
        }
        if (!otaSessionActive || !connected || operation == null) {
            if (otaSessionActive && otaStartCommandAttempted && preparedFirmware != null) {
                recoverOtaWifiAfterBleDrop("$message；蓝牙操作已结束")
            } else {
                failFirmwareUpdate("$message；原固件未被改写")
            }
            return
        }
        if (operationRetries >= MAX_OPERATION_RETRIES) {
            if (otaStartCommandAttempted && preparedFirmware != null) {
                recoverOtaWifiAfterBleDrop("$message；写入回调未返回")
            } else {
                failFirmwareUpdate("$message；连续失败，原固件未被改写")
            }
            return
        }
        operationRetries++
        publish("$message · 更新握手重试 $operationRetries/$MAX_OPERATION_RETRIES", true)
        handler.postDelayed(operationRetry, when (operationRetries) { 1 -> 800L; 2 -> 1500L; else -> 2500L })
    }
    private fun failFirmwareUpdate(message: String) {
        handler.removeCallbacks(otaStatusPoll)
        pendingFirmwareUpdate = false
        pendingFirmwarePackageId = EmbeddedFirmware.LATEST_PACKAGE_ID
        otaSessionActive = false
        otaStartCommandAttempted = false
        otaStartWriteQueued = false
        otaWifiWorkerRetries = 0
        preparedFirmware = null
        completeOperation()
        otaWifiUploader?.cancel()
        otaWifiUploader = null
        if (bootRequest != null) {
            bootRequest = null
            state.bootMediaUpdate(bootAddress, message, false)
            publish("开机画面设置已停止 · $message", true)
        } else {
            state.firmwareUpdate("failed", message, state.firmwareUpdateProgress, expectedFirmwareVersion)
            publish("固件更新已停止 · $message", true)
        }
        busy = false
        if (connected) handler.postDelayed(cycle, FOREGROUND_CYCLE_MS)
        else if (!destroyed && state.automatic) handler.postDelayed(retry, 5000)
    }
    private fun readOta(uuid: UUID) {
        if (operation != null) return
        operationIsOta = true
        operation = uuid
        operationPayload = null
        operationRetries = 0
        busy = true
        issueOperation()
    }
    private fun writeOta(uuid: UUID, bytes: ByteArray) {
        if (operation != null) return
        operationIsOta = true
        operation = uuid
        operationPayload = bytes.copyOf()
        operationRetries = 0
        busy = true
        issueOperation()
    }
    // Optional, last in the queue. Let pending user commands preempt a long
    // transfer at a packet boundary, including on links with the minimum MTU.
    private fun startArtwork(): Boolean {
        if (info?.getCharacteristic(TripBleProtocol.TPMS_ART) == null ||
            !settingsReadForConnection || address != state.address || state.pendingVehicleProfile != null ||
            !state.editorLayout(address).usesTpms || SystemClock.elapsedRealtime() < artRetryAt) return false
        val body = state.selectedVehicleModel.bodyName
        val key = TpmsArtwork.key(this, body)
        if (key == artChecked) return false
        var upload = artUpload
        if (upload == null || upload.key != key) {
            val pixels = TpmsArtwork.decode(TpmsArtwork.cached(this, body, key) ?: return false) ?: return false
            upload = TpmsUpload(key, body, pixels)
            artChecked = ""
            artUpload = upload
        }
        busy = true
        artBreakAt = SystemClock.elapsedRealtime() + 3000
        continueAfterGattIdle {
            if (upload.offset < 0 || upload.sent) read(TripBleProtocol.TPMS_ART)
            else write(TripBleProtocol.TPMS_ART, upload.next())
        }
        return true
    }

    private fun finishArtwork(verified: Boolean) {
        completeOperation()
        if (verified) artChecked = artUpload?.key.orEmpty()
        else artRetryAt = SystemClock.elapsedRealtime() + 60000
        artUpload = null
        idle()
    }

    private fun receiveArtStatus(bytes: ByteArray) {
        completeOperation()
        val upload = artUpload ?: return idle()
        if (bytes.size != 10 || bytes[0].toInt() != 1 || bytes[1].toInt() != upload.body)
            return finishArtwork(false)
        val status = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val flags = bytes[2].toInt()
        if (flags and 1 != 0) {
            if (++upload.polls > 8) return finishArtwork(false)
            return continueAfterGattIdle { read(TripBleProtocol.TPMS_ART) }
        }
        if (flags and 2 != 0 && status.getInt(4) == upload.crc) return finishArtwork(true)
        if (upload.sent) return finishArtwork(false)
        upload.capacity = status.getShort(8).toInt().coerceIn(20, 244)
        // Do not gate clock/history on MTU callbacks. Read back the actual
        // server limit even if the stack never calls onMtuChanged.
        if (upload.capacity < 244 && !artMtuRequested) {
            artMtuRequested = true
            if (runCatching { gatt?.requestMtu(247) == true }.getOrDefault(false))
                return continueAfterGattIdle { read(TripBleProtocol.TPMS_ART) }
        }
        write(TripBleProtocol.TPMS_ART, upload.next())
    }

    private fun idle(message: String? = null) {
        completeOperation()
        busy = false
        retryMs = 2000
        if (pendingFirmwareUpdate) {
            continueAfterGattIdle { startPendingFirmwareUpdate() }
            return
        }
        if (pendingFirmwareScan) {
            continueAfterGattIdle { startPendingFirmwareScan() }
            return
        }
        if (startPendingDisplay()) return
        if (pendingRefuelThresholdMl != null) {
            continueAfterGattIdle { startPendingRefuelThreshold() }
            return
        }
        if (state.pendingVehicleProfile != null && !vehicleProfileDeferredForConnection) {
            continueAfterGattIdle { startPendingVehicleProfile() }
            return
        }
        if ((state.pendingOdometerDisplay != null ||
                state.pendingGaugeOdometerCalibrationM != null) &&
            !odometerDeferredForConnection) {
            continueAfterGattIdle { startPendingOdometerConfig() }
            return
        }
        if (state.pendingCustomTripSync && !customTripDeferredForConnection) {
            continueAfterGattIdle { startPendingCustomTripSync() }
            return
        }
        if (state.pendingRefuelReset) {
            continueAfterGattIdle { startPendingRefuelReset() }
            return
        }
        if (state.pendingRefuelDiscardOldestId != null && !refuelMutationDeferred) {
            continueAfterGattIdle { startPendingRefuelDiscardOldest() }
            return
        }
        if (state.pendingRefuelDeleteId != null && !refuelMutationDeferred) {
            continueAfterGattIdle { startPendingRefuelDelete() }
            return
        }
        if (startArtwork()) return
        publish(message ?: if (legacy) "已连接 · 历史已同步；车辆首页数据需升级仪表固件" else "已连接 · 自动授时与行程同步正常", true)
        handler.removeCallbacks(cycle)
        handler.postDelayed(cycle, if (foregroundUi) FOREGROUND_CYCLE_MS else BACKGROUND_CYCLE_MS)
    }
    private fun nextCycle() {
        if (!connected || !servicesReady || busy || destroyed) return
        busy = true
        val now = SystemClock.elapsedRealtime()
        if (lastClockMs == 0L || now - lastClockMs >= 600000) syncClock()
        else if (lastHistoryMs == 0L || now - lastHistoryMs >= 60000) read(TripBleProtocol.TRIP_META)
        else if (!legacy) read(TripBleProtocol.VEHICLE_STATE)
        else idle()
    }
    private fun armConnectTimeout() {
        handler.removeCallbacks(timeout)
        handler.postDelayed(timeout, CONNECT_TIMEOUT_MS)
    }
    private fun read(uuid: UUID) {
        if (!servicesReady || operation != null) return
        operation = uuid
        operationPayload = null
        operationRetries = 0
        busy = true
        issueOperation()
    }
    private fun write(uuid: UUID, bytes: ByteArray) {
        if (!servicesReady || operation != null) return
        operation = uuid
        operationPayload = bytes.copyOf()
        operationRetries = 0
        busy = true
        issueOperation()
    }
    private fun issueOperation() {
        handler.removeCallbacks(operationRetry)
        val uuid = operation ?: return
        val c = (if (operationIsOta) ota else info)?.getCharacteristic(uuid)
        val g = gatt
        if (!connected || c == null || g == null) {
            if (otaSessionActive) failFirmwareUpdate("仪表安全 OTA 服务不可用，未写入固件")
            else if (uuid == TripBleProtocol.MANIFEST) {
                finishManifestReadFailure("仪表固件信息服务暂不可用")
            }
            else fail("仪表服务不可用，稍后重新连接")
            return
        }
        try {
            val payload = operationPayload
            val started = if (payload == null) {
                g.readCharacteristic(c)
            } else if (Build.VERSION.SDK_INT >= 33) {
                g.writeCharacteristic(c, payload, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothStatusCodes.SUCCESS
            } else {
                c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                c.value = payload
                g.writeCharacteristic(c)
            }
            if (started) {
                if (operationIsOta && uuid == TripBleProtocol.OTA_CONTROL && payload != null) {
                    otaStartWriteQueued = true
                }
                handler.removeCallbacks(timeout)
                handler.postDelayed(timeout, OPERATION_TIMEOUT_MS)
            } else {
                retryCurrentOperation(if (payload == null) "读取队列繁忙" else "写入队列繁忙")
            }
        } catch (_: RuntimeException) {
            retryCurrentOperation("手机蓝牙栈暂时繁忙")
        }
    }
    private fun retryCurrentOperation(message: String) {
        when {
            operationIsOta || otaSessionActive -> retryFirmwareOperation(message)
            operation == TripBleProtocol.TPMS_ART -> finishArtwork(false)
            operation == TripBleProtocol.MANIFEST -> retryManifestOperation(message)
            operation == TripBleProtocol.PAGE_LAYOUT || operation == TripBleProtocol.LEGACY_LAYOUT || operation == TripBleProtocol.BRIGHTNESS_CONTROL || brightnessVerificationValue != null ->
                retryBrightnessOperation(message)
            (operation == TripBleProtocol.REFUEL_CONTROL && refuelControl == 4) ||
                refuelThresholdVerificationMl != null -> retryRefuelThresholdOperation(message)
            operation == TripBleProtocol.VEHICLE_PROFILE_CONTROL || vehicleProfileVerificationValue != null ->
                retryVehicleProfileOperation(message)
            operation == TripBleProtocol.ODOMETER_CONFIG ||
                odometerDisplayVerificationValue != null ||
                odometerCalibrationVerificationM != null -> retryOdometerOperation(message)
            operation == TripBleProtocol.REFUEL_META ||
                operation == TripBleProtocol.REFUEL_CONTROL ||
            operation == TripBleProtocol.REFUEL_DATA -> retryRefuelOperation(message)
            operation == TripBleProtocol.CUSTOM_TRIP_CONTROL -> retryCustomTripOperation(message)
            else -> retryOperation(message)
        }
    }
    /** Manifest failures are isolated: retry locally, then resume normal sync. */
    private fun retryManifestOperation(message: String) {
        handler.removeCallbacks(timeout)
        handler.removeCallbacks(operationRetry)
        if (!connected || operation != TripBleProtocol.MANIFEST) {
            finishManifestReadFailure(message)
            return
        }
        if (operationRetries >= MAX_OPERATION_RETRIES) {
            finishManifestReadFailure("$message；固件信息读取失败")
            return
        }
        operationRetries++
        val delayMs = when (operationRetries) { 1 -> 800L; 2 -> 1500L; else -> 2500L }
        publish("$message · 固件检查重试 $operationRetries/$MAX_OPERATION_RETRIES")
        handler.postDelayed(operationRetry, delayMs)
    }
    /** A settings failure must never tear down healthy vehicle/trip transport. */
    private fun retryBrightnessOperation(message: String) {
        handler.removeCallbacks(timeout)
        handler.removeCallbacks(operationRetry)
        if (!connected || operation == null) return
        if (operationRetries >= MAX_OPERATION_RETRIES) {
            (brightnessWriteValue ?: brightnessVerificationValue)?.let { displayDeferred.add(it.command) }
            if (operation == TripBleProtocol.PAGE_LAYOUT || operation == TripBleProtocol.LEGACY_LAYOUT) displayDeferred.add(4)
            layoutWritten = null
            completeOperation()
            brightnessWriteValue = null
            brightnessVerificationValue = null
            idle("$message；仪表设置未确认，车辆数据同步继续")
            return
        }
        operationRetries++
        val delayMs = when (operationRetries) { 1 -> 800L; 2 -> 1500L; else -> 2500L }
        publish("$message · 仪表设置操作重试 $operationRetries/$MAX_OPERATION_RETRIES")
        handler.postDelayed(operationRetry, delayMs)
    }
    private fun retryRefuelThresholdOperation(message: String) {
        handler.removeCallbacks(timeout)
        handler.removeCallbacks(operationRetry)
        if (!connected || operation == null) return
        if (operationRetries >= MAX_OPERATION_RETRIES) {
            completeOperation()
            refuelThresholdWriteMl = null
            refuelThresholdVerificationMl = null
            idle("$message；阈值未确认，车辆数据同步继续")
            return
        }
        operationRetries++
        val delayMs = when (operationRetries) { 1 -> 800L; 2 -> 1500L; else -> 2500L }
        publish("$message · 阈值操作重试 $operationRetries/$MAX_OPERATION_RETRIES")
        handler.postDelayed(operationRetry, delayMs)
    }
    /** Vehicle setting failures are isolated from normal time/trip/OBD synchronization. */
    private fun retryVehicleProfileOperation(message: String) {
        handler.removeCallbacks(timeout)
        handler.removeCallbacks(operationRetry)
        if (!connected || operation == null) return
        if (operationRetries >= MAX_OPERATION_RETRIES) {
            completeOperation()
            vehicleProfileWriteValue = null
            vehicleProfileVerificationValue = null
            vehicleProfileDeferredForConnection = true
            idle("$message；车型本次未确认，车辆数据同步继续")
            return
        }
        operationRetries++
        val delayMs = when (operationRetries) { 1 -> 800L; 2 -> 1500L; else -> 2500L }
        publish("$message · 车型操作重试 $operationRetries/$MAX_OPERATION_RETRIES")
        handler.postDelayed(operationRetry, delayMs)
    }
    private fun retryOdometerOperation(message: String) {
        handler.removeCallbacks(timeout)
        handler.removeCallbacks(operationRetry)
        if (!connected || operation == null) return
        if (operationRetries >= MAX_OPERATION_RETRIES) {
            completeOperation()
            odometerDisplayVerificationValue = null
            odometerCalibrationVerificationM = null
            odometerDeferredForConnection = true
            idle("$message；里程设置本次未确认，车辆数据同步继续")
            return
        }
        operationRetries++
        val delayMs = when (operationRetries) { 1 -> 800L; 2 -> 1500L; else -> 2500L }
        publish("$message · 里程设置重试 $operationRetries/$MAX_OPERATION_RETRIES")
        handler.postDelayed(operationRetry, delayMs)
    }
    private fun retryRefuelOperation(message: String) {
        handler.removeCallbacks(timeout)
        handler.removeCallbacks(operationRetry)
        if (!connected || operation == null) return
        if (operationRetries >= MAX_OPERATION_RETRIES) {
            completeOperation()
            refuelMeta = null
            stopRefuelSnapshot("$message；加油以来数据本次未同步，正常车辆采集继续")
            return
        }
        operationRetries++
        val delayMs = when (operationRetries) { 1 -> 800L; 2 -> 1500L; else -> 2500L }
        publish("$message · 加油以来同步重试 $operationRetries/$MAX_OPERATION_RETRIES")
        handler.postDelayed(operationRetry, delayMs)
    }
    private fun retryCustomTripOperation(message: String) {
        handler.removeCallbacks(timeout)
        handler.removeCallbacks(operationRetry)
        if (!connected || operation != TripBleProtocol.CUSTOM_TRIP_CONTROL) return
        if (operationRetries >= MAX_OPERATION_RETRIES) {
            completeOperation()
            customTripDeferredForConnection = true
            readRefuelOrSettings()
            publish("$message；自定义行程本次未同步，正常车辆采集继续", true)
            return
        }
        operationRetries++
        handler.postDelayed(operationRetry, 500L * operationRetries)
    }
    private fun retryOperation(message: String) {
        handler.removeCallbacks(timeout)
        handler.removeCallbacks(operationRetry)
        if (!connected || operation == null) {
            fail("$message，等待重新连接")
            return
        }
        if (operationRetries >= MAX_OPERATION_RETRIES) {
            fail("$message；连续失败，重新连接手机链路")
            return
        }
        operationRetries++
        val delayMs = when (operationRetries) {
            1 -> 800L
            2 -> 1500L
            else -> 2500L
        }
        publish("$message · 保持连接重试 $operationRetries/$MAX_OPERATION_RETRIES")
        handler.postDelayed(operationRetry, delayMs)
    }
    private fun completeOperation() {
        handler.removeCallbacks(timeout)
        handler.removeCallbacks(operationRetry)
        operation = null
        operationPayload = null
        operationRetries = 0
        operationIsOta = false
    }
    private fun continueAfterGattIdle(action: () -> Unit) {
        val generation = linkGeneration
        handler.postDelayed({
            if (!destroyed && connected && generation == linkGeneration && operation == null) action()
        }, GATT_GAP_MS)
    }
    private fun acquireConnectionWakeLock() {
        try {
            connectionWakeLock?.let { if (!it.isHeld) it.acquire() }
        } catch (error: RuntimeException) {
            /* The foreground GATT service still works while the screen is on;
             * keep synchronization alive even if a vendor rejects wake locks. */
            Log.w(LOG_TAG, "Unable to hold gauge synchronization wake lock", error)
        }
    }
    private fun acquireSignalConnectWakeLock() {
        try {
            signalConnectWakeLock?.let { if (!it.isHeld) it.acquire(CONNECT_TIMEOUT_MS + 5_000L) }
        } catch (error: RuntimeException) {
            Log.w(LOG_TAG, "Unable to hold gauge signal connection wake lock", error)
        }
    }
    private fun releaseSignalConnectWakeLock() {
        try {
            signalConnectWakeLock?.let { if (it.isHeld) it.release() }
        } catch (error: RuntimeException) {
            Log.w(LOG_TAG, "Unable to release gauge signal connection wake lock", error)
        }
    }
    private fun releaseConnectionWakeLock() {
        try {
            connectionWakeLock?.let { if (it.isHeld) it.release() }
        } catch (error: RuntimeException) {
            Log.w(LOG_TAG, "Unable to release gauge synchronization wake lock", error)
        }
    }
    private fun closeConnection() {
        if (bootRequest != null && pendingFirmwareUpdate) {
            pendingFirmwareUpdate = false
            bootRequest = null
            state.bootMediaUpdate(bootAddress, "仪表连接已中断，请重新应用", false)
        }
        handler.removeCallbacks(timeout)
        handler.removeCallbacks(operationRetry)
        handler.removeCallbacks(cycle)
        handler.removeCallbacks(autoConnectFallback)
        handler.removeCallbacks(scanFallback)
        handler.removeCallbacks(otaStatusPoll)
        val old = gatt
        gatt = null
        linkGeneration++
        connected = false
        servicesReady = false
        autoConnectPending = false
        releaseSignalConnectWakeLock()
        releaseConnectionWakeLock()
        busy = false
        completeOperation()
        info = null
        ota = null
        notificationVehicle = null
        meta = null
        refuelMeta = null
        refuelSnapshot.clear()
        refuelSnapshotMeta = null
        refuelVerifyingSnapshot = false
        refuelWindowReadyForMutation = false
        refuelMutationDeferred = false
        refuelMutationId = null
        refuelMutationCommand = 0
        refuelMutationRevision = null
        refuelCursor = 0L
        refuelControl = 0
        refuelDeleteAwaitingRevision = false
        refuelDeleteVerifyAttempts = 0
        mtuReady = false
        awaitingMtu = false
        settingsReadForConnection = false
        odometerReadForConnection = false
        refuelReadForConnection = false
        customTripSyncedForConnection = false
        customTripDeferredForConnection = false
        customTripRequest = null
        customTripReceiptAttempts = 0
        customTripReceiptSupported = false
        manifestReadForConnection = false
        firmwareInfoForConnection = null
        layoutRead = false
        layoutWritten = null
        artUpload = null
        artChecked = ""
        artRetryAt = 0L
        artMtuRequested = false
        displayDeferred.clear()
        brightnessWriteValue = null
        brightnessVerificationValue = null
        pendingRefuelThresholdMl = null
        refuelThresholdWriteMl = null
        refuelThresholdVerificationMl = null
        vehicleProfileWriteValue = null
        vehicleProfileVerificationValue = null
        vehicleProfileDeferredForConnection = false
        odometerDeferredForConnection = false
        odometerDisplayVerificationValue = null
        odometerCalibrationVerificationM = null
        lastHistoryMs = 0
        lastClockMs = 0
        try { old?.disconnect(); old?.close() } catch (_: RuntimeException) { }
    }
    private fun fail(message: String) {
        if (pendingFirmwareScan) {
            pendingFirmwareScan = false
            handler.removeCallbacks(firmwareScanTimeout)
            state.firmwareUpdate("failed", "检查更新因连接中断而结束；正常连接恢复后数据同步继续")
        }
        stopScan()
        closeConnection()
        try { BackgroundBleWake.register(this, force = true) } catch (_: RuntimeException) { }
        publish(message)
        handler.removeCallbacks(retry)
        if (!destroyed && state.automatic) handler.postDelayed(retry, retryMs)
        retryMs = (retryMs * 2).coerceAtMost(30000)
    }
}
