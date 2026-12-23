package com.brz.gauge.trips

import android.Manifest
import android.annotation.SuppressLint
import android.app.*
import android.bluetooth.*
import android.bluetooth.le.*
import android.companion.*
import android.content.*
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.*
import android.provider.Settings
import android.text.InputFilter
import android.text.InputType
import android.util.Log
import android.util.TypedValue
import android.view.*
import android.widget.*
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.roundToLong

private const val FEEDBACK_ISSUES_URL = "https://github.com/sisi4376/BRZ-Garage/issues/new"

@Suppress("DEPRECATION", "MissingPermission")
class MainActivity : Activity() {
    private data class HomeStatsViews(
        val distance: TextView,
        val duration: TextView,
        val average: TextView,
        val fuelHint: TextView,
        val content: LinearLayout,
    )

    private lateinit var state: AppState
    private lateinit var database: TripDatabase
    private lateinit var fuelDatabase: FuelDatabase
    private lateinit var expenseDatabase: ExpenseDatabase
    private lateinit var refuelDatabase: RefuelIntervalDatabase
    private lateinit var customTripDatabase: CustomTripDatabase
    private lateinit var tripAdapter: TripAdapter
    private lateinit var content: FrameLayout
    private lateinit var navigation: LinearLayout
    private lateinit var statusText: TextView
    private lateinit var rangeText: TextView
    private lateinit var historyEmptyText: TextView
    private lateinit var odometerText: TextView
    private lateinit var fuelText: TextView
    private lateinit var fuelBar: ProgressBar
    private lateinit var dataAge: TextView
    private var rangeExplanation = ""
    private lateinit var currentStats: TextView
    private lateinit var totalStats: TextView
    private var sinceRefuelStats: TextView? = null
    private var customStats: TextView? = null
    private var refinedCurrentStats: HomeStatsViews? = null
    private var refinedTotalStats: HomeStatsViews? = null
    private var refinedSinceRefuelStats: HomeStatsViews? = null
    private var refinedCustomStats: HomeStatsViews? = null
    private var homeConnectionChip: TextView? = null
    private var homeStatusDot: View? = null
    private lateinit var clockText: TextView
    private lateinit var countText: TextView
    private var homeVehicleHero: Vehicle3DView? = null
    private val bindingCompletion = BindingCompletion()
    private val handler = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private var trips = emptyList<TripRecord>()
    private var fuelRecords = emptyList<FuelRecord>()
    private var fuelLoading = false
    private var fuelLoaded = false
    private var assetHistoryRecords=emptyList<ExpenseRecord>()
    private var expenseRecords: List<ExpenseRecord>
        get() = effectiveAssetLedger(assetHistoryRecords)
        set(value) { assetHistoryRecords=value }
    private var expenseLoading = false
    private var expenseLoaded = false
    private var refuelIntervals = emptyList<RefuelInterval>()
    private var refuelLoading = false
    private var customTripIntervals = emptyList<CustomTripInterval>()
    private var customTripLoading = false
    private var customTripResetInFlight = false
    private var tab = 0
    private var accountingSection = 0
    private var settingsSection = 0
    private var calendarYear = LocalDate.now().year
    private var bindAfterPermission = false
    private var updateAfterWifiPermission = false
    private var firmwarePackagePendingPermission = EmbeddedFirmware.LATEST_PACKAGE_ID
    private var fallbackStop: (() -> Unit)? = null
    private var historyLoading = false
    private var historyRevisionMode = false
    private var historyRefresh: ((List<TripRecord>) -> Unit)? = null
    private var appInitialized = false
    private var showingFirstRunNotice = false
    private var showingLegalNotice = false
    private var showingGaugeSettings = false
    private var showingVehicleSettings = false
    private var showingVehicle3D = false
    private var fromVehicleDetails = false
    private var showingFeedback = false
    private var showingFirmwareUpdate = false
    private var showingAppUpdate = false
    private var showingTripDetail = false
    private var showingRefuelDetail = false
    private var showingCustomTripDetail = false
    private var tripDetailReturnTab = 1
    private var refuelRevisionMode = false
    private var customTripRevisionMode = false
    private var currentScrollView: ScrollView? = null
    private val pageScrollPositions = mutableMapOf<Int, Int>()
    private var pendingScrollRestoreKey: Int? = null
    private var renderedHomeVehicleProfile: Int? = null
    private var homeRebuildPosted = false
    private var statusReceiverRegistered = false
    private var appUpdateChecking = false
    private var appUpdateCheck: AppUpdateCheck? = null
    private var appUpdateCheckError: String? = null
    private var appUpdateInstallAfterPermission = false
    private var appUpdatePromptedDownloadId = -1L
    private var appUpdatePollScheduled = false
    private var appUpdateLastStatus: AppDownloadStatus? = null
    private var appUpdateLastProgress = -1
    // Keep the two small decoded hero bitmaps for the Activity lifetime.  Do not
    // manually recycle the previous one while replacing the page: a settings
    // snapshot can change ZD8 -> ZC6 during an active draw traversal, and some
    // Android/HarmonyOS renderers then throw "trying to use a recycled bitmap".
    // Dropping this map in onDestroy lets the runtime reclaim the native pixels
    // only after detached ImageViews can no longer draw them.
    private val vehicleHeroBitmaps = mutableMapOf<Int, Bitmap>()
    private val ink = Color.rgb(24, 29, 39)
    private val muted = Color.rgb(109, 119, 132)
    private val accent = Color.rgb(220, 49, 86)
    private val pageColor = Color.rgb(244, 245, 247)
    private val lowFuelYellow = Color.rgb(255, 209, 102)
    private val showTripAccelerationDetails = false
    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val updated = intent?.getBooleanExtra(TripSyncService.EXTRA_UPDATED, false) == true
            // Do not rebuild the ZD8/ZC6 page re-entrantly from a BLE status
            // broadcast. Huawei renderers may still be traversing the old view.
            handler.post { refreshAfterStatus(updated) }
        }
    }
    private val refresh = object : Runnable {
        override fun run() { refreshHome(); updateHistory(); handler.postDelayed(this, 5000) }
    }
    private val appUpdatePoll = object : Runnable {
        override fun run() {
            appUpdatePollScheduled = false
            refreshAppUpdateDownload()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureSystemBars()
        state = AppState(this)
        val root = column().apply { setBackgroundColor(pageColor) }
        // Respect system bars on edge-to-edge Android 15+ and retain gesture navigation space.
        root.setOnApplyWindowInsetsListener { v, insets ->
            v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            insets
        }
        content = FrameLayout(this)
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
        navigation = LinearLayout(this).apply { setPadding(dp(12), dp(6), dp(12), dp(10)); elevation = dp(4).toFloat(); setBackgroundColor(Color.WHITE) }
        root.addView(navigation)
        setContentView(root)
        tab = (savedInstanceState?.getInt("tab") ?: 0).coerceIn(0, 3)
        historyRevisionMode = savedInstanceState?.getBoolean("history_revision_mode") ?: false
        accountingSection = savedInstanceState?.getInt("accounting_section") ?: 0
        accountingYear = savedInstanceState?.getInt("accounting_year",LocalDate.now().year) ?: LocalDate.now().year
        accountingMonth = savedInstanceState?.getInt("accounting_month",LocalDate.now().monthValue) ?: LocalDate.now().monthValue
        showingAccountingIncome = savedInstanceState?.getBoolean("accounting_income") ?: false
        showingAccountingAssets = savedInstanceState?.getBoolean("accounting_assets") ?: false
        fixedSection = savedInstanceState?.getString("accounting_fixed_section").orEmpty().takeIf { it in fixedKinds.keys }.orEmpty()
        dailyIncome = savedInstanceState?.getBoolean("accounting_daily_income") ?: false
        ledgerStatisticsReturn = savedInstanceState?.getInt("accounting_statistics_return") ?: 0
        calendarYear = savedInstanceState?.getInt("calendar_year") ?: LocalDate.now().year
        if (!state.hasAcceptedCurrentUserNotice) {
            userNoticePage(firstRun = true)
            return
        }
        initializeApp(savedInstanceState)
    }
    private fun vehicleMaintenanceKinds(): List<MaintenanceServiceKind> = MaintenanceServiceKind.entries.filter {
        if (state.selectedVehicleModel.isAutomatic) it != MaintenanceServiceKind.MANUAL_TRANSMISSION_OIL
        else it != MaintenanceServiceKind.AUTOMATIC_TRANSMISSION_OIL
    }

    private fun initializeApp(savedInstanceState: Bundle? = null) {
        if (appInitialized) return
        appInitialized = true
        showingFirstRunNotice = false
        showingLegalNotice = savedInstanceState?.getBoolean("legal_notice_page") ?: false
        if (state.firmwareUpdateStage == "checking" && !TripSyncService.running) {
            state.firmwareUpdate("failed", "上次检查已中断，请重新扫描；正常数据未受影响")
        }
        database = TripDatabase(this)
        fuelDatabase = FuelDatabase(this)
        expenseDatabase = ExpenseDatabase(this)
        refuelDatabase = RefuelIntervalDatabase(this)
        customTripDatabase = CustomTripDatabase(this)
        tripAdapter = TripAdapter(this, { reviseTripTime(it) }, { confirmDeleteTrip(it) },
            { showTripDetails(it, current = it.tripId == 0L, returnTab = 1) })
        showingGaugeSettings = savedInstanceState?.getBoolean("gauge_settings_page") ?: false
        showingVehicleSettings = savedInstanceState?.getBoolean("vehicle_settings_page") ?: false
        showingVehicle3D = savedInstanceState?.getBoolean("vehicle_3d_page") ?: false
        fromVehicleDetails = savedInstanceState?.getBoolean("vehicle_3d_details") ?: false
        showingFeedback = savedInstanceState?.getBoolean("feedback_page") ?: false
        showingFirmwareUpdate = savedInstanceState?.getBoolean("firmware_update_page") ?: false
        showingAppUpdate = savedInstanceState?.getBoolean("app_update_page") ?: false
        when {
            showingLegalNotice -> userNoticePage(firstRun = false)
            showingAppUpdate -> appUpdatePage()
            showingFirmwareUpdate -> firmwareUpdatePage()
            showingFeedback -> feedbackPage()
            showingVehicle3D -> vehicle3DPage(fromVehicleDetails)
            showingVehicleSettings -> vehicleSettingsPage()
            showingGaugeSettings -> gaugeSettingsPage()
            else -> showTab(tab)
        }
        permissions(false)
        loadTrips()
        loadFuelRecords()
        loadExpenseRecords()
        loadRefuelIntervals()
        loadCustomTripIntervals()
    }
    private fun configureSystemBars() {
        window.statusBarColor = pageColor
        window.navigationBarColor = pageColor
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or
            View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        if (Build.VERSION.SDK_INT >= 28) window.navigationBarDividerColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("tab", tab)
        outState.putBoolean("history_revision_mode", historyRevisionMode)
        outState.putInt("accounting_section", accountingSection)
        outState.putInt("accounting_year",accountingYear)
        outState.putInt("accounting_month",accountingMonth)
        outState.putBoolean("accounting_income",showingAccountingIncome)
        outState.putBoolean("accounting_assets",showingAccountingAssets)
        outState.putString("accounting_fixed_section",fixedSection)
        outState.putBoolean("accounting_daily_income",dailyIncome)
        outState.putInt("accounting_statistics_return",ledgerStatisticsReturn)
        outState.putInt("calendar_year", calendarYear)
        outState.putBoolean("legal_notice_page", showingLegalNotice)
        outState.putBoolean("gauge_settings_page", showingGaugeSettings)
        outState.putBoolean("vehicle_settings_page", showingVehicleSettings)
        outState.putBoolean("vehicle_3d_page", showingVehicle3D)
        outState.putBoolean("vehicle_3d_details", fromVehicleDetails)
        outState.putBoolean("feedback_page", showingFeedback)
        outState.putBoolean("firmware_update_page", showingFirmwareUpdate)
        outState.putBoolean("app_update_page", showingAppUpdate)
        super.onSaveInstanceState(outState)
    }
    @Deprecated("Android framework callback retained for Android 8+ compatibility")
    @SuppressLint("GestureBackNavigation")
    override fun onBackPressed() {
        when {
            showingFirstRunNotice -> confirmDeclineUserNotice()
            showingLegalNotice -> showTab(3)
            showingTripDetail -> showTab(tripDetailReturnTab)
            showingRefuelDetail -> showTab(0)
            showingCustomTripDetail -> showTab(0)
            showingFirmwareUpdate -> showTab(3)
            showingAppUpdate -> showTab(3)
            showingFeedback -> showTab(3)
            showingVehicle3D -> leaveVehicle3D()
            showingVehicleSettings -> showTab(3)
            showingGaugeSettings -> showTab(3)
            showingAccountingAssets -> { showingAccountingAssets=false; showTab(2) }
            showingAccountingIncome -> { showingAccountingIncome=false; showTab(2) }
            showingLedgerNotifications -> showTab(3)
            tab == 2 && refinedAccounting && (fixedSection.isNotEmpty() || accountingSection == accountingStatisticsIndex) -> {
                fixedSection = ""; accountingSection = if (accountingSection == accountingStatisticsIndex) ledgerStatisticsReturn else 1; showTab(2)
            }
            else -> super.onBackPressed()
        }
    }
    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    override fun onStart() {
        super.onStart()
        startAcceptedRuntime()
    }
    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private fun startAcceptedRuntime() {
        if (!appInitialized || !state.hasAcceptedCurrentUserNotice) return
        TripSyncService.foregroundUi = true
        if (!statusReceiverRegistered) {
            val filter = IntentFilter(TripSyncService.ACTION_STATUS)
            try {
                if (Build.VERSION.SDK_INT >= 33) registerReceiver(statusReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
                else registerReceiver(statusReceiver, filter)
                statusReceiverRegistered = true
            } catch (_: RuntimeException) {
                statusReceiverRegistered = false
                state.status("系统暂时无法注册状态回调，请重新打开应用", false)
            }
        }
        handler.removeCallbacks(refresh)
        handler.post(refresh)
        try { BackgroundBleWake.register(this) } catch (_: RuntimeException) { }
        try { ServiceWatchdogReceiver.schedule(this) } catch (_: RuntimeException) { }
        TripSyncService.start(this)
        resumeAppUpdateDownloadPolling()
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (appInitialized && intent.getBooleanExtra("open_bookkeeping", false)) {
            intent.removeExtra("open_bookkeeping"); showTab(2)
        }
    }
    override fun onResume() {
        super.onResume()
        homeVehicleHero?.resumePresentation()
        if (!appInitialized || !state.hasAcceptedCurrentUserNotice) return
        LedgerReminderJob.refresh(this)
        if (intent.getBooleanExtra("open_bookkeeping", false)) { intent.removeExtra("open_bookkeeping"); showTab(2) }
        if (showingLedgerNotifications) ledgerNotificationSettings()
        refreshAppUpdateUi()
        if (appUpdateInstallAfterPermission &&
            (Build.VERSION.SDK_INT < 26 || packageManager.canRequestPackageInstalls())) {
            appUpdateInstallAfterPermission = false
            handler.post { requestInstallDownloadedUpdate() }
        }
    }
    override fun onPause() {
        homeVehicleHero?.pausePresentation()
        super.onPause()
    }
    override fun onStop() {
        TripSyncService.foregroundUi = false
        if (statusReceiverRegistered) {
            try { unregisterReceiver(statusReceiver) } catch (_: RuntimeException) { }
            statusReceiverRegistered = false
        }
        handler.removeCallbacks(refresh)
        handler.removeCallbacks(appUpdatePoll)
        appUpdatePollScheduled = false
        super.onStop()
    }
    override fun onDestroy() {
        homeVehicleHero?.dispose()
        homeVehicleHero = null
        fallbackStop?.invoke()
        handler.removeCallbacksAndMessages(null)
        vehicleHeroBitmaps.clear()
        if (appInitialized) {
            io.execute {
                database.close(); fuelDatabase.close(); expenseDatabase.close()
                refuelDatabase.close(); customTripDatabase.close()
            }
        }
        io.shutdown()
        super.onDestroy()
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun label(value: String, size: Float = 14f, color: Int = ink, bold: Boolean = false) = TextView(this).apply {
        text = value; textSize = size; setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setLineSpacing(dp(3).toFloat(), 1f)
    }
    private fun rounded(color: Int, radius: Int = 22) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
    }
    private fun add(parent: LinearLayout, view: View, top: Int = 0) {
        parent.addView(view, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) })
    }
    private fun button(text: String, action: () -> Unit) = Button(this).apply {
        this.text = text; isAllCaps = false; textSize = 14f; setTextColor(ink)
        backgroundTintList = android.content.res.ColorStateList.valueOf(Color.rgb(233, 237, 242))
        minHeight = dp(46)
        setOnClickListener { action() }
    }
    private fun EditText.refineDialogField(): EditText = apply {
        textSize = 15f
        setTextColor(ink)
        setHintTextColor(Color.rgb(150, 158, 170))
        minHeight = dp(52)
        setPadding(dp(14), dp(11), dp(14), dp(11))
        background = rounded(Color.rgb(247, 248, 251), 13).apply {
            setStroke(dp(1), Color.rgb(218, 223, 231))
        }
    }
    private fun card(parent: LinearLayout, title: String): LinearLayout = column().apply {
        background = rounded(Color.WHITE); setPadding(dp(20), dp(18), dp(20), dp(18))
        add(this, label(title, 13f, muted, true))
        add(parent, this, 14)
    }
    private fun page(title: String, subtitle: String, titleEnd: View? = null): LinearLayout {
        val body = column().apply { setPadding(dp(22), dp(22), dp(22), dp(24)) }
        val heading = label(title, 30f, ink, true)
        if (titleEnd == null) {
            add(body, heading)
        } else {
            heading.apply {
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setAutoSizeTextTypeUniformWithConfiguration(20, 30, 1, TypedValue.COMPLEX_UNIT_SP)
            }
            add(body, LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                isBaselineAligned = false
                addView(heading, LinearLayout.LayoutParams(0, -2, 1f))
                addView(titleEnd, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(10) })
            })
        }
        add(body, label(subtitle, 12f, muted), 5)
        val pageKey = currentPageKey()
        val scroll = ScrollView(this).apply { isFillViewport = true; addView(body) }
        currentScrollView = scroll
        content.addView(scroll)
        val restoreY = pageScrollPositions[pageKey] ?: 0
        if (restoreY > 0) {
            pendingScrollRestoreKey = pageKey
            scroll.viewTreeObserver.addOnGlobalLayoutListener(object : ViewTreeObserver.OnGlobalLayoutListener {
                override fun onGlobalLayout() {
                    if (currentScrollView !== scroll) {
                        if (scroll.viewTreeObserver.isAlive)
                            scroll.viewTreeObserver.removeOnGlobalLayoutListener(this)
                        return
                    }
                    val childHeight = scroll.getChildAt(0)?.height ?: 0
                    val maxScroll = (childHeight - scroll.height).coerceAtLeast(0)
                    scroll.scrollTo(0, restoreY.coerceAtMost(maxScroll))
                    pageScrollPositions[pageKey] = scroll.scrollY
                    pendingScrollRestoreKey = null
                    if (scroll.viewTreeObserver.isAlive)
                        scroll.viewTreeObserver.removeOnGlobalLayoutListener(this)
                }
            })
        }
        scroll.setOnScrollChangeListener { _, _, scrollY, _, _ ->
            if (pendingScrollRestoreKey != pageKey) pageScrollPositions[pageKey] = scrollY
        }
        return body
    }
    private fun currentPageKey(): Int = when {
        tab == 2 && showingAccountingAssets -> 27
        tab == 2 && showingAccountingIncome -> 26
        showingLedgerNotifications -> 16
        tab == 2 && fixedSection.isNotEmpty() -> 20 + fixedKinds.keys.indexOf(fixedSection)
        tab == 2 && accountingSection == accountingStatisticsIndex -> 25
        showingFirstRunNotice -> 12
        showingLegalNotice -> 11
        showingTripDetail -> 5
        showingRefuelDetail -> 6
        showingCustomTripDetail -> 7
        showingVehicle3D -> 17
        showingVehicleSettings -> 8
        showingGaugeSettings -> 4
        showingFeedback -> 9
        showingFirmwareUpdate -> 10
        showingAppUpdate -> 13
        tab == 2 -> 100 + (if(refinedAccounting) 10 else 0) + accountingSection
        else -> tab
    }
    private fun rememberCurrentScroll() {
        val pageKey = currentPageKey()
        currentScrollView?.let {
            // A replacement page reports scrollY=0 until its first layout.
            // Do not let rapid firmware-status broadcasts overwrite the last
            // real position before the pending restoration has run.
            if (pendingScrollRestoreKey != pageKey || it.scrollY > 0 ||
                pageScrollPositions[pageKey] == null) {
                pageScrollPositions[pageKey] = it.scrollY
            }
        }
        currentScrollView = null
    }
    private fun showTab(index: Int) {
        rememberCurrentScroll()
        if (index != 2) { showingAccountingIncome=false; showingAccountingAssets=false }
        showingLedgerNotifications = false
        showingGaugeSettings = false
        showingVehicleSettings = false
        showingVehicle3D = false
        showingFeedback = false
        showingFirmwareUpdate = false
        showingAppUpdate = false
        showingFirstRunNotice = false
        showingLegalNotice = false
        showingTripDetail = false
        showingRefuelDetail = false
        showingCustomTripDetail = false
        tab = index
        historyRefresh = null
        content.removeAllViews()
        navigation.removeAllViews()
        navigation.visibility = View.VISIBLE
        val tabs = listOf(
            Triple("车辆", SettingsIconView.Icon.VEHICLE, bookkeepingFuel),
            Triple("行程", SettingsIconView.Icon.TRIP, bookkeepingStats),
            Triple("记账", SettingsIconView.Icon.ACCOUNTING, bookkeepingDaily),
            Triple("设置", SettingsIconView.Icon.SETTINGS, bookkeepingMaintenance),
        )
        tabs.forEachIndexed { i, item ->
            navigation.addView(bottomNavigationItem(item.first, item.second, item.third,
                selected = i == index) { showTab(i) }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        when (index) { 0 -> home(); 1 -> history(); 2 -> bookkeeping(); else -> settings() }
    }

    private fun bottomNavigationItem(
        title: String,
        icon: SettingsIconView.Icon,
        color: Int,
        selected: Boolean,
        action: () -> Unit,
    ): LinearLayout = column().apply {
        gravity = Gravity.CENTER
        minimumHeight = dp(58)
        setPadding(0, dp(4), 0, dp(3))
        isClickable = true
        isFocusable = true
        contentDescription = title
        setOnClickListener { action() }

        val indicator = FrameLayout(this@MainActivity).apply {
            if (selected) background = rounded(soften(color), 15)
            addView(SettingsIconView(this@MainActivity).apply {
                this.icon = icon
                iconColor = if (selected) color else muted
            }, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
        }
        addView(indicator, LinearLayout.LayoutParams(dp(50), dp(30)))
        addView(label(title, 11f, if (selected) color else muted, selected).apply {
            gravity = Gravity.CENTER
            setSingleLine(true)
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })
    }
    private fun usesRefinedHome(): Boolean = state.prefs.getBoolean("refined_home_ui", true)

    private fun setRefinedHome(enabled: Boolean) {
        state.prefs.edit().putBoolean("refined_home_ui", enabled).apply()
        toast(if (enabled) "已启用新版首页" else "已回退到经典首页")
    }

    private fun home() {
        if (usesRefinedHome()) homeRefined() else homeClassic()
    }

    private fun vehicleHeader(subtitle: String): LinearLayout {
        val status = label("", 11f, muted, true).apply {
            setPadding(dp(11), dp(6), dp(11), dp(6))
            maxLines = 1
        }
        homeConnectionChip = status
        return page(state.vehicleDisplayName, subtitle, status)
    }

    private fun homeDivider(parent: LinearLayout) {
        parent.addView(View(this).apply { setBackgroundColor(Color.rgb(218, 224, 232)) },
            LinearLayout.LayoutParams(-1, (resources.displayMetrics.density * .5f).roundToInt().coerceAtLeast(1)))
    }

    private fun homeStatsCard(
        parent: LinearLayout,
        title: String,
        color: Int,
        trailingText: String? = null,
        flat: Boolean = false,
        action: (() -> Unit)? = null,
    ): HomeStatsViews {
        if (flat) homeDivider(parent)
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            if (!flat) {
                background = rounded(Color.WHITE)
                elevation = dp(1).toFloat()
            }
            if (action != null) {
                isClickable = true
                isFocusable = true
                setOnClickListener { action() }
            }
        }
        if (!flat) card.addView(View(this).apply { background = rounded(color, 3) },
            LinearLayout.LayoutParams(dp(3), dp(66)).apply { marginStart = dp(1) })
        val content = column().apply {
            if (flat) setPadding(0, dp(14), 0, dp(17))
            else setPadding(dp(13), dp(12), dp(13), dp(13))
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(label(title, if (flat) 14f else 12f, if (flat) ink else color, true).apply {
            setSingleLine(true)
            ellipsize = android.text.TextUtils.TruncateAt.END
            setAutoSizeTextTypeUniformWithConfiguration(10, if (flat) 14 else 12, 1, TypedValue.COMPLEX_UNIT_SP)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (trailingText != null) head.addView(label(trailingText, 12f, muted, true))
        if (action != null) head.addView(label("›", 22f, if (flat) muted else color, true).apply {
            gravity = if (flat) Gravity.END or Gravity.CENTER_VERTICAL else Gravity.CENTER
            contentDescription = "查看详情"
        }, LinearLayout.LayoutParams(dp(28), dp(28)))
        add(content, head)

        fun metric(name: String, alignment: Int): Triple<LinearLayout, TextView, TextView> {
            val align = if (flat) alignment else Gravity.CENTER_HORIZONTAL
            val value = label("—", 13f, if (flat) ink else color, true).apply {
                setSingleLine(true)
                gravity = align
                ellipsize = android.text.TextUtils.TruncateAt.END
                if (flat) {
                    setHorizontallyScrolling(false)
                    setAutoSizeTextTypeUniformWithConfiguration(10, 16, 1, TypedValue.COMPLEX_UNIT_SP)
                } else setAutoSizeTextTypeUniformWithConfiguration(9, 13, 1, TypedValue.COMPLEX_UNIT_SP)
            }
            val hint = label("", 9f, muted).apply {
                setSingleLine(true)
                gravity = align
                ellipsize = android.text.TextUtils.TruncateAt.END
                setAutoSizeTextTypeUniformWithConfiguration(8, 9, 1, TypedValue.COMPLEX_UNIT_SP)
            }
            return Triple(column().apply {
                if (!flat) {
                    background = rounded(Color.rgb(247, 248, 251), 12)
                    setPadding(dp(6), dp(9), dp(6), dp(9))
                }
                add(this, label(name, 10f, muted, true).apply {
                    setSingleLine(true)
                    gravity = align
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setAutoSizeTextTypeUniformWithConfiguration(9, if (flat) 11 else 10, 1, TypedValue.COMPLEX_UNIT_SP)
                })
                add(this, value, 4)
                add(this, hint, 2)
            }, value, hint)
        }
        val distance = metric("里程", Gravity.START)
        val duration = metric("驾驶时长", Gravity.CENTER_HORIZONTAL)
        val average = metric("平均油耗", Gravity.END)
        val metrics = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        metrics.addView(distance.first, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(3) })
        metrics.addView(duration.first, LinearLayout.LayoutParams(0, -2, 1f).apply {
            marginStart = dp(3); marginEnd = dp(3)
        })
        metrics.addView(average.first, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(3) })
        add(content, metrics, if (flat) 12 else 8)
        card.addView(content, LinearLayout.LayoutParams(0, -2, 1f))
        add(parent, card, if (flat) 0 else 10)
        return HomeStatsViews(distance.second, duration.second, average.second, average.third, content)
    }

    private fun homeDetailBackAction(text: String, color: Int = bookkeepingFuel, action: () -> Unit): TextView =
        label("‹  $text", 12f, color, true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(40)
            setPadding(dp(14), dp(9), dp(14), dp(9))
            background = rounded(soften(color), 14)
            isClickable = true
            isFocusable = true
            setOnClickListener { action() }
        }

    private fun homeDetailBackPill(
        body: LinearLayout,
        text: String,
        color: Int = bookkeepingFuel,
        action: () -> Unit,
    ) {
        body.addView(homeDetailBackAction(text, color, action), 0,
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) })
    }

    private fun homeDetailAction(
        text: String,
        color: Int,
        filled: Boolean = false,
        action: () -> Unit,
    ): TextView = label(text, 12f, if (filled) Color.WHITE else color, true).apply {
        gravity = Gravity.CENTER
        minHeight = dp(44)
        setPadding(dp(13), dp(10), dp(13), dp(10))
        background = rounded(if (filled) color else soften(color), 14)
        if (filled) elevation = dp(1).toFloat()
        isClickable = true
        isFocusable = true
        setOnClickListener { action() }
    }

    private fun homeDetailNote(text: String, color: Int): TextView = label(text, 11f, muted).apply {
        setPadding(dp(13), dp(11), dp(13), dp(11))
        background = rounded(soften(color, .92f), 14)
    }

    private fun homeDuration(seconds: Long): String =
        String.format(Locale.US, "%02d:%02d", seconds / 3600, seconds / 60 % 60)

    private fun updateHomeStats(
        views: HomeStatsViews?,
        distanceM: Long?,
        durationS: Long?,
        fuelMl: Long?,
    ) {
        views ?: return
        if (distanceM == null || durationS == null || fuelMl == null) {
            views.distance.text = "—"
            views.duration.text = "—"
            views.average.text = "—"
            views.fuelHint.text = "等待数据"
            return
        }
        views.distance.text = fmt("%.1f km", distanceM / 1000.0)
        views.duration.text = homeDuration(durationS)
        views.average.text = if (distanceM > 0L) fmt("%.1f L/100km", fuelMl.toDouble() / distanceM * 100.0) else "—"
        views.fuelHint.text = fmt("消耗 %.2f L", fuelMl / 1000.0)
    }

    private val lightVehicleStage: Boolean
        get() = state.show3DVehicle && getSharedPreferences("vehicle_appearance", MODE_PRIVATE)
            .getBoolean(Vehicle3DView.LIGHT_STAGE, false)

    // Keep native text above the extended image. Only the non-overlapping
    // part of the WebView contributes to the page's measured height.
    private fun vehicleHeaderSpace(body: LinearLayout, light: Boolean): Int {
        if (!light) return 0
        for (i in 0 until body.childCount) body.getChildAt(i).translationZ = 1f
        return if (state.odometerDisplayEnabled) 120 else 94
    }

    private fun vehicleBackground(light: Boolean) = if (light) rounded(pageColor, 24)
        else GradientDrawable(GradientDrawable.Orientation.TL_BR,
            intArrayOf(Color.rgb(37, 50, 70), Color.rgb(15, 21, 32))).apply { cornerRadius = dp(24).toFloat() }

    // Span the whole page with the touch surface as well as the drawing.
    // Return the page inset to the holder so chips and fuel rows stay aligned.
    private fun layoutVehicleStage(
        body: LinearLayout, holder: LinearLayout, vehicle: Vehicle3DView, light: Boolean, inset: Int,
    ) {
        val pageInset = if (light) body.paddingLeft else 0
        val contentInset = pageInset + dp(inset)
        body.clipToPadding = !light
        holder.clipToPadding = !light
        holder.setPadding(contentInset, holder.paddingTop, contentInset, holder.paddingBottom)
        (holder.layoutParams as LinearLayout.LayoutParams).apply {
            leftMargin = -pageInset
            rightMargin = -pageInset
        }
        (vehicle.layoutParams as LinearLayout.LayoutParams).apply {
            leftMargin = if (light) -contentInset else 0
            rightMargin = leftMargin
        }
        holder.requestLayout()
    }

    private fun addRangeCaption(hero: LinearLayout, light: Boolean, classic: Boolean) {
        val size = if (classic || light) 11f else 10f
        dataAge = label("连接仪表后显示车辆数据", size, when {
            light -> muted
            classic -> Color.rgb(173, 190, 209)
            else -> Color.rgb(174, 189, 208)
        })
        if (!light) {
            add(hero, dataAge, if (classic) 12 else 9)
            if (classic) add(hero, label("续航仅为估计结果，请合理规划加油。", 11f, dataAge.currentTextColor), 10)
            return
        }
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(40)
            addView(dataAge, LinearLayout.LayoutParams(0, -2, 1f))
            addView(label("续航说明  ›", 11f, Color.rgb(66, 94, 118), true),
                LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
            isFocusable = true
            setOnClickListener {
                AlertDialog.Builder(this@MainActivity).setTitle("续航说明")
                    .setMessage(rangeExplanation).setPositiveButton("知道了", null).show()
            }
        }
        add(hero, row)
    }

    private fun homeRefined() {
        val model = state.selectedVehicleModel
        renderedHomeVehicleProfile = model.profileIndex
        sinceRefuelStats = null
        customStats = null
        val body = vehicleHeader(model.homeSubtitle)

        odometerText = label("", 13f, ink, true)
        add(body, odometerText, 9)

        val light = lightVehicleStage
        val hero = column().apply {
            background = vehicleBackground(light)
            setPadding(dp(18), if (light) 0 else dp(14), dp(18), dp(17))
            if (!light) elevation = dp(2).toFloat()
        }
        val headerSpace = vehicleHeaderSpace(body, light)
        add(body, hero, if (light) 8 - headerSpace else 17)
        val heroView = (homeVehicleHero ?: Vehicle3DView(this)).apply {
            (parent as? android.view.ViewGroup)?.removeView(this)
            setHeaderSpace(headerSpace)
            set3DEnabled(state.show3DVehicle)
            loadVehicleHero(this, model)
            showInstalledPlate(
                state.customLicensePlate?.let { LicensePlateGenerator.parse(it).plate },
                state.showCustomLicensePlate,
            )
        }
        homeVehicleHero = heroView
        hero.addView(heroView, LinearLayout.LayoutParams(-1, dp(if (state.show3DVehicle) 188 else 228) + dp(headerSpace)).apply {
            topMargin = dp(2); bottomMargin = dp(if (state.show3DVehicle) 8 else 1)
        })
        layoutVehicleStage(body, hero, heroView, light, if (light) 0 else 18)

        val rangeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
        }
        val rangeCopy = column()
        add(rangeCopy, label("预估剩余续航", 11f, if (light) muted else Color.rgb(174, 189, 208)))
        rangeText = label("— km", 42f, if (light) ink else Color.WHITE, true)
        add(rangeCopy, rangeText, 1)
        rangeRow.addView(rangeCopy, LinearLayout.LayoutParams(0, -2, 1f))
        fuelText = label("剩余油量暂不可用", 12f, if (light) Color.rgb(69, 83, 101) else Color.rgb(209, 221, 234), true).apply {
            gravity = Gravity.END
        }
        rangeRow.addView(fuelText, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(10) })
        add(hero, rangeRow)
        fuelBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 10000
            progressTintList = android.content.res.ColorStateList.valueOf(bookkeepingFuel)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(if (light) Color.rgb(222, 227, 234) else Color.rgb(60, 76, 96))
        }
        hero.addView(fuelBar, LinearLayout.LayoutParams(-1, dp(6)).apply { topMargin = dp(10) })
        addRangeCaption(hero, light, classic = false)

        refinedCurrentStats = homeStatsCard(body, "本次行程 · 仪表统计", bookkeepingFuel, flat = light) {
            state.vehicle()?.let { showCurrentTripDetails(it) }
        }
        refinedTotalStats = homeStatsCard(body, "累计驾驶 · 自仪表开始记录", bookkeepingStats, flat = light)
        refinedSinceRefuelStats = if (state.showSinceRefuelTrip) {
            homeStatsCard(body, "上次加油以来 · 仪表自动判断", bookkeepingMaintenance, flat = light) {
                showRefuelDetails()
            }
        } else null
        refinedCustomStats = if (state.showCustomTrip) {
            homeStatsCard(body, customTripTitle(state.customTripName), bookkeepingDaily, flat = light) {
                showCustomTripDetails()
            }
        } else null

        if (light) homeDivider(body)
        val connection = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            if (light) setPadding(0, dp(18), 0, dp(14))
            else {
                setPadding(dp(16), dp(14), dp(12), dp(14))
                background = rounded(Color.WHITE)
                elevation = dp(1).toFloat()
            }
        }
        val statusDot = View(this).apply { background = rounded(Color.rgb(40, 185, 120), 10) }
        homeStatusDot = statusDot
        connection.addView(statusDot, LinearLayout.LayoutParams(dp(10), dp(10)).apply { marginEnd = dp(12) })
        val statusCopy = column()
        statusText = label("", 13f, ink, true)
        clockText = label("", 10f, muted)
        add(statusCopy, statusText)
        add(statusCopy, clockText, 4)
        connection.addView(statusCopy, LinearLayout.LayoutParams(0, -2, 1f))
        connection.addView(label(if (state.address.isEmpty()) "绑定仪表" else "立即同步", 11f, ink, true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(38)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = rounded(Color.rgb(233, 237, 242), 12)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                if (state.address.isEmpty()) permissions(true) else {
                    state.automatic = true
                    permissions(false)
                    if (!TripSyncService.start(this@MainActivity, true)) showTab(3)
                }
            }
        }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(10) })
        add(body, connection, if (light) 0 else 10)
        refreshHome()
    }

    private fun homeClassic() {
        refinedCurrentStats = null
        refinedTotalStats = null
        refinedSinceRefuelStats = null
        refinedCustomStats = null
        homeStatusDot = null
        val model = state.selectedVehicleModel
        renderedHomeVehicleProfile = model.profileIndex
        val body = vehicleHeader(model.homeSubtitle)
        odometerText = label("", 14f, ink, true)
        add(body, odometerText, 8)
        val light = lightVehicleStage
        val secondary = if (light) muted else Color.rgb(173, 190, 209)
        val hero = column().apply {
            background = vehicleBackground(light)
            setPadding(dp(22), if (light) 0 else dp(20), dp(22), dp(20))
        }
        val headerSpace = vehicleHeaderSpace(body, light)
        add(body, hero, if (light) 8 - headerSpace else 22)
        val heroView = (homeVehicleHero ?: Vehicle3DView(this)).apply {
            (parent as? android.view.ViewGroup)?.removeView(this)
            setHeaderSpace(headerSpace)
            set3DEnabled(state.show3DVehicle)
            loadVehicleHero(this, model)
            showInstalledPlate(
                state.customLicensePlate?.let { LicensePlateGenerator.parse(it).plate },
                state.showCustomLicensePlate,
            )
        }
        homeVehicleHero = heroView
        hero.addView(heroView, LinearLayout.LayoutParams(-1, dp(if (state.show3DVehicle) 188 else 228) + dp(headerSpace)).apply {
            topMargin = dp(4)
            bottomMargin = dp(if (state.show3DVehicle) 8 else 4)
        })
        layoutVehicleStage(body, hero, heroView, light, if (light) 0 else 22)
        add(hero, label("预估剩余续航", 13f, secondary))
        rangeText = label("— km", 48f, if (light) ink else Color.WHITE, true)
        add(hero, rangeText, 2)
        fuelText = label("剩余油量暂不可用", 14f, if (light) Color.rgb(69, 83, 101) else Color.rgb(209, 221, 234))
        add(hero, fuelText, 8)
        fuelBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 10000; progressTintList = android.content.res.ColorStateList.valueOf(Color.rgb(238, 89, 126))
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(if (light) Color.rgb(222, 227, 234) else Color.rgb(60, 76, 96))
        }
        hero.addView(fuelBar, LinearLayout.LayoutParams(-1, dp(6)).apply { topMargin = dp(13) })
        addRangeCaption(hero, light, classic = true)
        fun section(title: String): LinearLayout {
            if (!light) return card(body, title)
            homeDivider(body)
            return column().apply {
                setPadding(0, dp(18), 0, dp(18))
                add(this, label(title, 14f, ink, true))
                add(body, this)
            }
        }
        val currentCard = section("本次行程 · 仪表统计")
        currentStats = label("", 18f, ink, true); add(currentCard, currentStats, 12)
        currentCard.isClickable = true
        currentCard.setOnClickListener { state.vehicle()?.let { showCurrentTripDetails(it) } }
        totalStats = label("", 15f, ink, true); add(section("累计驾驶 · 自仪表开始记录"), totalStats, 12)
        sinceRefuelStats = null
        if (state.showSinceRefuelTrip) {
            val refuelCard = section("上次加油以来 · 仪表自动判断")
            sinceRefuelStats = label("", 15f, ink, true).also { add(refuelCard, it, 12) }
            refuelCard.isClickable = true
            refuelCard.setOnClickListener { showRefuelDetails() }
        }
        customStats = null
        if (state.showCustomTrip) {
            val customCard = section(customTripTitle(state.customTripName))
            customStats = label("", 15f, ink, true).also { add(customCard, it, 12) }
            customCard.isClickable = true
            customCard.setOnClickListener { showCustomTripDetails() }
        }
        val connection = section("仪表状态")
        statusText = label("", 14f, ink, true); add(connection, statusText, 8)
        clockText = label("", 12f, muted); add(connection, clockText, 8)
        add(connection, button(if (state.address.isEmpty()) "绑定我的仪表" else "立即连接 / 同步") {
            if (state.address.isEmpty()) permissions(true) else {
                state.automatic = true; permissions(false)
                if (!TripSyncService.start(this, true)) showTab(3)
            }
        }, 12)
        refreshHome()
    }

    /** Decode the large source artwork at half resolution for the 190 dp card. */
    private fun loadVehicleHero(
        view: Vehicle3DView,
        model: SupportedVehicleModel,
    ) {
        val resourceId = when (model.body) {
            BrzBody.ZD8 -> R.drawable.brz_zd8_hero
            BrzBody.ZC6 -> R.drawable.brz_zc6_hero
        }
        val decoded = vehicleHeroBitmaps[resourceId] ?: try {
            BitmapFactory.decodeResource(resources, resourceId, BitmapFactory.Options().apply {
                inSampleSize = 2
                inPreferredConfig = Bitmap.Config.ARGB_8888
            })?.also { vehicleHeroBitmaps[resourceId] = it }
        } catch (_: RuntimeException) {
            null
        } catch (_: OutOfMemoryError) {
            vehicleHeroBitmaps.clear()
            null
        }
        try {
            view.setVehicleArtwork(decoded, model)
        } catch (error: RuntimeException) {
            vehicleHeroBitmaps.remove(resourceId)
            Log.w("BRZ-MainActivity", "Vehicle artwork rejected by renderer", error)
        } catch (error: OutOfMemoryError) {
            vehicleHeroBitmaps.clear()
            Log.w("BRZ-MainActivity", "Vehicle artwork exceeded renderer memory", error)
        }
    }
    private fun refreshAfterStatus(updated: Boolean) {
        if (isFinishing || isDestroyed) return
        try {
            if (!state.firmwareUpdateActive) window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (updated) { loadTrips(); loadRefuelIntervals() }
            if (updated && showingCustomTripDetail) showCustomTripDetails()
            else if (updated && showingFirmwareUpdate) firmwareUpdatePage()
            else if (updated && showingAppUpdate) Unit
            else if (updated && showingVehicle3D) Unit
            else if (updated && showingVehicleSettings) vehicleSettingsPage()
            else if (updated && showingGaugeSettings) gaugeSettingsPage()
            else if (updated && showingFeedback) Unit
            else if (updated && showingLegalNotice) Unit
            else if (updated && tab == 3) showTab(3)
            else refreshHome()
            updateHistory()
        } catch (error: RuntimeException) {
            Log.e("BRZ-MainActivity", "Post-sync UI refresh failed", error)
        } catch (error: OutOfMemoryError) {
            vehicleHeroBitmaps.clear()
            Log.e("BRZ-MainActivity", "Post-sync UI refresh ran out of memory", error)
        }
    }
    private fun scheduleHomeRebuild() {
        if (homeRebuildPosted) return
        homeRebuildPosted = true
        handler.post {
            homeRebuildPosted = false
            if (isFinishing || isDestroyed || tab != 0 ||
                renderedHomeVehicleProfile == state.selectedVehicleModel.profileIndex) return@post
            try {
                showTab(0)
            } catch (error: RuntimeException) {
                renderedHomeVehicleProfile = state.selectedVehicleModel.profileIndex
                Log.e("BRZ-MainActivity", "Vehicle page rebuild failed", error)
            } catch (error: OutOfMemoryError) {
                vehicleHeroBitmaps.clear()
                renderedHomeVehicleProfile = state.selectedVehicleModel.profileIndex
                Log.e("BRZ-MainActivity", "Vehicle page rebuild ran out of memory", error)
            }
        }
    }
    private fun refreshHome() {
        if (tab != 0 || !::rangeText.isInitialized) return
        if (renderedHomeVehicleProfile != state.selectedVehicleModel.profileIndex) {
            scheduleHomeRebuild()
            return
        }
        val v = state.vehicle()
        homeVehicleHero?.showInstalledPlate(
            state.customLicensePlate?.let { LicensePlateGenerator.parse(it).plate },
            state.showCustomLicensePlate,
        )
        val mileage = estimateHomeMileage(trips, state.dataDeviceId,
            state.odometerCalibrationM(), state.odometerAnchorTripId(), v,
            state.currentTripSnapshotArchived())
        odometerText.text = homeMileageLabel(mileage)
        odometerText.visibility = if (state.odometerDisplayEnabled) View.VISIBLE else View.GONE
        val effectiveFuel = state.effectiveFuelPercent(v)
        val manualFuel = v?.fuelPercent == null && state.lastGaugeFuelPercent() == null &&
            state.manualFuelPercent != null
        val rangeSource = state.rangeConsumptionSource
        val rangeConsumption = selectRangeConsumption(
            source = rangeSource,
            correctionFactor = state.rangeCorrectionFactor,
            trips = trips.filter { state.dataDeviceId.isEmpty() || it.deviceId.equals(state.dataDeviceId, true) },
            gaugeHistoricalAverage = v?.average,
            fuelRecordAverage = if (fuelLoaded) analyzeFuelRecords(fuelRecords).historicalAverage else null,
        )
        val now = System.currentTimeMillis()
        val recentService = now - state.prefs.getLong("status_at", 0) in 0..65000
        statusText.text = if (!state.automatic) "自动连接已暂停"
            else if (state.address.isEmpty()) "首次使用，请绑定自己的仪表"
            else if (recentService) state.prefs.getString("status", "等待仪表上电")
            else "当前离线 · 打开连接页检查后台运行权限"
        val light = lightVehicleStage
        homeConnectionChip?.apply {
            val connected = state.connected
            text = if (connected) "●  仪表已连接" else "○  仪表离线"
            setTextColor(if (connected) Color.rgb(19, 114, 80) else Color.rgb(81, 96, 114))
            background = rounded(if (connected) Color.rgb(222, 241, 232) else Color.rgb(230, 234, 240), 16)
        }
        homeStatusDot?.background = rounded(when {
            state.connected -> Color.rgb(40, 185, 120)
            recentService -> bookkeepingFuel
            else -> Color.rgb(174, 183, 195)
        }, 10)
        clockText.text = if (state.timeAt == 0L) "尚未收到成功授时记录"
            else "上次授时 ${date(state.timeAt)} · " + if (state.timeVerified) "已回读校验" else "仅写入确认（旧固件）"
        rangeText.text = estimateRangeKm(state.tankLitres, effectiveFuel, rangeConsumption)?.let { "$it km" } ?: "— km"
        rangeText.setTextColor(if (isLowFuel(effectiveFuel)) {
            if (light) Color.rgb(159, 83, 0) else lowFuelYellow
        } else if (light) ink else Color.WHITE)
        fuelText.text = effectiveFuel?.let {
            if (usesRefinedHome()) fmt("剩余 %.0f%%%s\n约 %.1f L", it,
                if (manualFuel) " · App 估算" else "", state.tankLitres * it / 100.0)
            else fmt("剩余 %.0f%%   ·   约 %.1f L%s", it, state.tankLitres * it / 100.0,
                if (manualFuel) "   ·   App 估算" else "")
        } ?: if (usesRefinedHome()) "油量暂不可用" else "车辆未提供油量 · 可在连接页设置当前油量"
        fuelBar.progress = effectiveFuel?.let { (it * 100).toInt().coerceIn(0, 10000) } ?: 0
        fuelBar.visibility = if (effectiveFuel == null) View.INVISIBLE else View.VISIBLE
        val rangeBasis = rangeConsumption?.let {
            val correction = if (it.source == RangeConsumptionSource.FUEL_RECORDS) ""
                else "，续航计算 ×${fmt("%.2f", it.correctionFactor)}"
            "${it.source.title} ${fmt("%.2f", it.displayedLitresPer100Km)} L/100km$correction"
        } ?: "${rangeSource.title}暂无有效样本"
        val fuelAt = state.lastGaugeFuelAt()
        val fuelUpdateText = if (fuelAt > 0L && now - fuelAt in 0..20_000L) "已更新 · ${date(fuelAt)}"
            else if (fuelAt > 0L) "未更新 · 上次更新 ${date(fuelAt)}"
            else "未更新 · 尚未收到油量"
        val freshness = if (v == null) "尚未收到车辆数据 · 需要配套新版仪表固件" else fuelUpdateText
        val basis = "按 ${fmt("%.0f", state.tankLitres)} L油箱 · $rangeBasis"
        val notice = "续航仅为估计结果，请合理规划加油。"
        rangeExplanation = "$basis\n\n$notice"
        dataAge.text = if (light) freshness else "$freshness\n$basis" + if (usesRefinedHome()) "\n$notice" else ""
        if (usesRefinedHome()) {
            updateHomeStats(refinedCurrentStats, v?.currentDistanceM, v?.currentDurationS, v?.currentFuelMl)
            updateHomeStats(refinedTotalStats, v?.totalDistanceM, v?.totalDurationS, v?.totalFuelMl)
        } else if (v == null) {
            currentStats.text = "— km    ·    — 分钟\n消耗燃油 — L\n平均油耗 —"
            totalStats.text = "— km    ·    — 小时\n累计消耗 — L\n平均油耗 —"
        } else {
            val currentAverage = if (v.average != null && v.currentDistanceM >= 100L)
                v.currentFuelMl.toDouble() / v.currentDistanceM * 100.0 else null
            currentStats.text = fmt(
                "%.1f km    ·    %s\n消耗燃油 %.2f L\n平均油耗 %s",
                v.currentDistanceM / 1000.0, duration(v.currentDurationS), v.currentFuelMl / 1000.0,
                currentAverage?.let { fmt("%.1f L/100km", it) } ?: "—"
            )
            totalStats.text = fmt(
                "%.1f km    ·    %s\n累计消耗 %.2f L\n平均油耗 %s",
                v.totalDistanceM / 1000.0, duration(v.totalDurationS), v.totalFuelMl / 1000.0,
                v.average?.let { fmt("%.1f L/100km", it) } ?: "—"
            )
        }
        val since = state.currentRefuelMeta()
        if (usesRefinedHome()) {
            updateHomeStats(refinedSinceRefuelStats, since?.currentDistanceM, since?.currentDurationS,
                since?.currentFuelMl)
            val custom = state.customTrip(v)
            updateHomeStats(refinedCustomStats, custom?.first, custom?.second, custom?.third)
        } else {
            sinceRefuelStats?.text = if (since == null) {
                "等待仪表同步加油以来统计"
            } else statsText(since.currentDistanceM, since.currentDurationS, since.currentFuelMl)
            customStats?.text = state.customTrip(v)?.let { statsText(it.first, it.second, it.third) }
                ?: "等待车辆数据"
        }
    }

    private fun statsText(distanceM: Long, durationS: Long, fuelMl: Long): String {
        val average = if (distanceM > 0) fuelMl.toDouble() / distanceM * 100.0 else null
        return fmt("%.1f km    ·    %s\n消耗燃油 %.2f L\n平均油耗 %s",
            distanceM / 1000.0, duration(durationS), fuelMl / 1000.0,
            average?.let { fmt("%.1f L/100km", it) } ?: "—")
    }
    private fun history() {
        val body = column().apply { setPadding(0, dp(22), 0, dp(8)) }
        val list = ListView(this).apply {
            divider = null
            dividerHeight = dp(10)
            clipToPadding = false
            setPadding(dp(22), 0, dp(22), dp(18))
            isVerticalScrollBarEnabled = false
        }
        content.addView(list, FrameLayout.LayoutParams(-1, -1))
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val heading = column().apply {
            add(this, label("驾驶足迹", 30f, ink, true))
            add(this, label("按每日里程回看驾驶节奏 · 数据仅保存在本机", 12f, muted), 5)
        }
        header.addView(heading, LinearLayout.LayoutParams(0, -2, 1f))
        val revisionToggle = label("", 12f, muted, true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(40)
            setPadding(dp(14), dp(9), dp(14), dp(9))
            isClickable = true
            isFocusable = true
        }
        fun refreshRevisionToggle() {
            revisionToggle.text = if (historyRevisionMode) "完成修订" else "修订记录"
            revisionToggle.setTextColor(if (historyRevisionMode) Color.WHITE else bookkeepingMaintenance)
            revisionToggle.background = rounded(if (historyRevisionMode) bookkeepingMaintenance
                else soften(bookkeepingMaintenance), 14)
        }
        revisionToggle.setOnClickListener {
            historyRevisionMode = !historyRevisionMode
            tripAdapter.setRevisionMode(historyRevisionMode)
            refreshRevisionToggle()
        }
        refreshRevisionToggle()
        header.addView(revisionToggle, LinearLayout.LayoutParams(-2, dp(40)).apply {
            marginStart = dp(10)
        })
        add(body, header)
        countText = label("", 12f, muted); add(body, countText, 7)

        val initialRows = drivingHistory(trips, state.dataDeviceId, state.vehicle(), state.currentTripSnapshotArchived())
        val vehicleTrips = initialRows.filter { state.dataDeviceId.isBlank() || it.deviceId == state.dataDeviceId }
        val totalCard = card(body, "驾驶总览")
        fun renderTotals(vehicleTrips: List<TripRecord>) {
            if (totalCard.childCount > 1) totalCard.removeViews(1, totalCard.childCount - 1)
            val totalDistance = vehicleTrips.sumOf { it.distanceM }
            val totalDuration = vehicleTrips.sumOf { it.durationS }
            val totalFuel = vehicleTrips.sumOf { it.fuelMl }
            val totalAverageFuel = totalDistance.takeIf { it > 0L }?.let {
                totalFuel.toDouble() / it * 100.0
            }
            val activeDays = vehicleTrips.filter { it.hasValidTime }.map {
                Instant.ofEpochSecond(it.startEpochS).atZone(ZoneId.systemDefault()).toLocalDate()
            }.distinct().size
            addMetricPair(totalCard,
                bookkeepingMetric("累计里程", fmt("%.1f km", totalDistance / 1000.0), bookkeepingFuel),
                bookkeepingMetric("驾驶日", "$activeDays 天", ink))
            addMetricPair(totalCard,
                bookkeepingMetric("行程记录", "${vehicleTrips.size} 次", ink),
                bookkeepingMetric("驾驶时长", durationDetailed(totalDuration), ink))
            addMetricPair(totalCard,
                bookkeepingMetric("平均每次行程", if (vehicleTrips.isEmpty()) "—" else
                    fmt("%.1f km", totalDistance / 1000.0 / vehicleTrips.size), bookkeepingFuel),
                bookkeepingMetric("总平均油耗", totalAverageFuel?.let {
                    fmt("%.1f L/100km", it)
                } ?: "—", bookkeepingFuel, "累计消耗 ${fmt("%.2f L", totalFuel / 1000.0)}"), 10)

        }
        renderTotals(vehicleTrips)
        var dayActivities = drivingDays(vehicleTrips)
        var years = dayActivities.map { it.date.year }.distinct().sorted()
        if (years.isNotEmpty() && calendarYear !in years) calendarYear = years.last()
        val calendarCard = card(body, "驾驶日历")
        val yearControls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        fun yearButton(symbol: String, target: Int?): TextView = label(symbol, 22f,
            if (target == null) Color.rgb(190, 197, 207) else bookkeepingFuel, true).apply {
            gravity = Gravity.CENTER
            isEnabled = target != null
            background = rounded(if (target == null) Color.rgb(244, 246, 249)
                else soften(bookkeepingFuel), 14)
            setOnClickListener { target?.let { calendarYear = it; showTab(1) } }
        }
        fun renderYears() {
            yearControls.removeAllViews()
            yearControls.addView(yearButton("‹", years.lastOrNull { it < calendarYear }),
                LinearLayout.LayoutParams(dp(48), dp(40)))
            yearControls.addView(label("${calendarYear} 年", 16f, ink, true).apply { gravity = Gravity.CENTER },
                LinearLayout.LayoutParams(0, -2, 1f))
            yearControls.addView(yearButton("›", years.firstOrNull { it > calendarYear }),
                LinearLayout.LayoutParams(dp(48), dp(40)))
        }
        renderYears()
        add(calendarCard, yearControls, 7)
        val selectedDay = label("点击日期方格查看当天统计", 12f, muted).apply {
            background = rounded(Color.rgb(247, 248, 251), 13)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        val calendar = DrivingCalendarView(this).apply {
            submit(calendarYear, dayActivities)
            setOnDaySelected { date, activity ->
                selectedDay.text = if (activity == null) "$date · 当天没有驾驶记录" else
                    "$date · ${activity.trips} 次 · ${fmt("%.1f km", activity.distanceM / 1000.0)} · " +
                        durationDetailed(activity.durationS) + " · " + fmt("%.2f L", activity.fuelMl / 1000.0)
            }
        }
        add(calendarCard, HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(calendar)
            post { fullScroll(View.FOCUS_RIGHT) }
        }, 9)
        val calendarLegend = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            contentDescription = "每日里程颜色图例，从零公里到一百公里以上"
        }
        calendarLegend.addView(label("0km", 11f, muted))
        calendarLegend.addView(View(this).apply { background = rounded(DrivingCalendarView.EMPTY_COLOR, 3) },
            LinearLayout.LayoutParams(dp(13), dp(13)).apply { leftMargin = dp(5) })
        DrivingCalendarView.ACTIVITY_COLORS.forEach { color ->
            calendarLegend.addView(View(this).apply { background = rounded(color, 3) },
            LinearLayout.LayoutParams(dp(13), dp(13)).apply { leftMargin = dp(5) })
        }
        calendarLegend.addView(label("100km+", 11f, bookkeepingFuel, true),
            LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(4) })
        add(calendarCard, calendarLegend, 8)
        add(calendarCard, selectedDay, 6)
        add(calendarCard, label("包含当前驾驶，随仪表快照更新；按开始日期统计，时间未知的行程仅计入总览。", 11f, muted), 6)

        add(body, label("历史驾驶记录", 19f, ink, true), 22)
        add(body, label("点击记录卡查看里程、油耗与驾驶表现", 11f, muted), 4)
        historyEmptyText = label("还没有同步行程\n仪表连接后会自动保存到手机", 15f, muted).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(34), 0, dp(30))
            background = rounded(Color.WHITE, 18)
        }
        add(body, historyEmptyText, 4)
        list.addHeaderView(body, null, false)
        list.adapter = tripAdapter
        var previousRows: List<TripRecord>? = null
        var previousDevice = state.dataDeviceId
        historyRefresh = { rows ->
            if (previousRows != rows || previousDevice != state.dataDeviceId) {
                previousRows = rows
                previousDevice = state.dataDeviceId
                val vehicleRows = rows.filter { state.dataDeviceId.isBlank() || it.deviceId == state.dataDeviceId }
                renderTotals(vehicleRows)
                dayActivities = drivingDays(vehicleRows)
                years = dayActivities.map { it.date.year }.distinct().sorted()
                if (years.isNotEmpty() && calendarYear !in years) calendarYear = years.last()
                renderYears()
                calendar.submit(calendarYear, dayActivities)
            }
        }
        updateHistory()
    }
    private fun updateHistory() {
        if (!appInitialized || tab != 1 || showingTripDetail || showingLegalNotice) return
        // Adopt archive evidence already on this phone before the user can
        // revise/delete that row, including after upgrading from an older app.
        val vehicle = state.vehicle()
        currentDrivingRecord(state.dataDeviceId, vehicle)?.let { current ->
            trips.firstOrNull { archivedCurrentDriving(it, current) }?.let(state::markCurrentTripArchived)
        }
        // Display live data only; it never enters the archived trip database.
        val rows = drivingHistory(trips, state.dataDeviceId, vehicle, state.currentTripSnapshotArchived())
        tripAdapter.submit(rows, state.connected)
        tripAdapter.setRevisionMode(historyRevisionMode)
        historyRefresh?.invoke(rows)
        if (::countText.isInitialized) {
            if (::historyEmptyText.isInitialized) {
                historyEmptyText.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
            }
            val valid = trips.count { it.hasValidTime && !it.timeInconsistent }
            countText.text = "${trips.size} 次已归档 · $valid 次时间完整" +
                (if (rows.any { it.tripId == 0L }) {
                    if (state.connected) " · 1 次当前驾驶" else " · 1 次未归档缓存"
                } else "") + " · 记录仅保存在本机" +
                if (state.prefs.getBoolean("overflow_${state.address}", false)) "\n仪表曾发生队列溢出，部分旧行程可能缺失" else ""
        }
    }

    private fun showCurrentTripDetails(vehicle: VehicleState) {
        val start = vehicle.currentStartEpochS.takeIf { it in 1704067200L..4102444800L }
            ?: vehicle.epochS.takeIf { it in 1704067200L..4102444800L }
                ?.let { (it - vehicle.currentDurationS).coerceAtLeast(0L) } ?: 0L
        val end = vehicle.epochS.takeIf { it >= start } ?: 0L
        val averageX100 = if (vehicle.currentDistanceM > 0)
            (vehicle.currentFuelMl.toDouble() / vehicle.currentDistanceM * 10_000.0).roundToInt()
        else 0
        showTripDetails(TripRecord(
            deviceId = state.dataDeviceId, tripId = 0, startEpochS = start, endEpochS = end,
            durationS = vehicle.currentDurationS, distanceM = vehicle.currentDistanceM,
            fuelMl = vehicle.currentFuelMl, avgL100X100 = averageX100,
            flags = if (start > 0L && end >= start) 1 else 0,
            maxSpeedKmh = vehicle.maxSpeedKmh, maxRpm = vehicle.maxRpm,
            maxAccelX100 = vehicle.maxAccelX100, maxDecelX100 = vehicle.maxDecelX100,
        ), current = true)
    }

    private fun showTripDetails(trip: TripRecord, current: Boolean = false, returnTab: Int = if (current) 0 else 1) {
        rememberCurrentScroll()
        showingGaugeSettings = false
        showingVehicleSettings = false
        showingTripDetail = true
        showingRefuelDetail = false
        showingCustomTripDetail = false
        tripDetailReturnTab = returnTab
        content.removeAllViews()
        navigation.removeAllViews()
        navigation.visibility = View.GONE

        val subtitle = if (current) { if (state.connected) "正在进行 · 数据来自仪表实时快照" else "未归档缓存 · 等待连接后更新" } else if (trip.hasValidTime) {
            val start = Instant.ofEpochSecond(trip.startEpochS).atZone(ZoneId.systemDefault())
            start.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")) + " · #${trip.displayId}"
        } else "时间未知 · #${trip.displayId}"
        val body = page("行程详情", subtitle)
        homeDetailBackPill(body, if (returnTab == 0) "返回首页" else "返回驾驶足迹",
            bookkeepingFuel) {
            showTab(returnTab)
        }
        settingsSubpageHero(
            body,
            SettingsIconView.Icon.TRIP,
            if (current) "本次行程" else "行程 #${trip.displayId}",
            if (trip.hasValidTime) subtitle.substringBefore(" · #") else "时间信息尚不完整",
            "${fmt("%.1f km", trip.distanceM / 1000.0)} · ${durationDetailed(trip.durationS)}",
            bookkeepingFuel,
        )
        if (!current) {
            val actions = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            actions.addView(homeDetailAction("修订测试数据", bookkeepingMaintenance) {
                reviseTripData(trip)
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(4) })
            if (!trip.isLocalSplit) actions.addView(
                homeDetailAction("手动拆分这条行程", bookkeepingFuel) { splitTripRecord(trip) },
                LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(4) })
            add(body, actions, 8)
        }
        if (!current && trip.dataRevised) {
            val revisionText = if (trip.isLocalSplit)
                "由行程 #${trip.splitParentId} 手动拆分 · 不会写回仪表"
            else "测试数据已手动修订 · 不会写回仪表"
            add(body, label(revisionText, 11f, bookkeepingMaintenance, true).apply {
                gravity = Gravity.CENTER
                background = rounded(soften(bookkeepingMaintenance), 13)
                setPadding(dp(12), dp(9), dp(12), dp(9))
            }, 10)
        }

        val overview = homeStatsCard(body,
            if (current) "本次行程 · 实时快照" else "行程概览", bookkeepingFuel)
        updateHomeStats(overview, trip.distanceM, trip.durationS, trip.fuelMl)
        add(overview.content, label(
            "平均时速 ${trip.averageSpeedKmh?.let { fmt("%.1f km/h", it) } ?: "旧记录未采集"}",
            11f, muted), 7)

        val performance = card(body, "速度与转速")
        addMetricPair(performance,
            tripDetailMetric("最高速度", trip.maxSpeedKmh?.let { "$it km/h" }, bookkeepingFuel),
            tripDetailMetric("最高转速", trip.maxRpm?.let { "$it rpm" }), 10)
        add(performance, label(
            if (trip.hasDrivingDetails) "极值由仪表在行程中实时统计。"
            else "该行程来自旧版记录，仪表当时尚未采集速度与转速极值。",
            11f, muted), 10)

        if (showTripAccelerationDetails) {
            val acceleration = card(body, "纵向加速度")
            addMetricPair(acceleration,
                tripDetailMetric("最大加速", trip.maxAccelX100?.let { fmt("%+.2f m/s²", it / 100.0) },
                    bookkeepingFuel),
                tripDetailMetric("最大减速", trip.maxDecelX100?.let { fmt("%+.2f m/s²", it / 100.0) },
                    bookkeepingMaintenance), 10)
            add(acceleration, label(
                "根据 OBD 车速变化和采样间隔估算，并过滤超过约 3 g 的异常跳变；仅供驾驶回顾，不作为专业性能或事故分析数据。",
                11f, muted), 10)
        }

        val fuel = card(body, "燃油表现")
        addMetricPair(fuel,
            tripDetailMetric("平均油耗", fmt("%.1f L/100km", trip.avgL100X100 / 100.0),
                bookkeepingFuel),
            tripDetailMetric("消耗燃油", fmt("%.2f L", trip.fuelMl / 1000.0)), 10)

        val timing = card(body, "时间记录")
        if (trip.hasValidTime) {
            val zone = ZoneId.systemDefault()
            val dateFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd")
            val timeFormat = DateTimeFormatter.ofPattern("HH:mm:ss")
            fun detailedTime(epochS: Long): String {
                val value = Instant.ofEpochSecond(epochS).atZone(zone)
                return "${dateFormat.format(value)}\n${timeFormat.format(value)}"
            }
            add(timing, tripDetailMetric("开始", detailedTime(trip.startEpochS)), 10)
            add(timing, tripDetailMetric("结束", detailedTime(trip.endEpochS)), 8)
            if (current) add(timing, label("本次行程结束后，最终记录会同步到驾驶足迹。", 11f, muted), 8)
            else if (trip.timeRevised) add(timing, label("时间由用户手动修订", 11f, accent, true), 8)
            else if (trip.timeInconsistent) add(timing, label("时间跨度与驾驶时长不一致，请核实", 11f, accent, true), 8)
        } else {
            add(timing, label("升级前记录或该次行程未完成手机授时，因此没有可靠的开始/结束时间。", 13f, muted), 10)
        }
    }

    private fun tripDetailMetric(name: String, value: String?, color: Int = ink): LinearLayout =
        bookkeepingMetric(name, value ?: "旧记录未采集", if (value == null) muted else color)

    private fun showCustomTripDetails() {
        if (!showingCustomTripDetail) customTripRevisionMode = false
        rememberCurrentScroll()
        showingGaugeSettings = false
        showingVehicleSettings = false
        showingTripDetail = false
        showingRefuelDetail = false
        showingCustomTripDetail = true
        content.removeAllViews()
        navigation.removeAllViews()
        navigation.visibility = View.GONE
        val currentTitle = customTripTitle(state.customTripName)
        val body = page("自定义行程", "$currentTitle · 名称仅保存在手机")
        homeDetailBackPill(body, "返回首页", bookkeepingDaily) { showTab(0) }

        val stats = state.customTrip(state.vehicle())
        settingsSubpageHero(
            body,
            SettingsIconView.Icon.TRIP,
            currentTitle,
            "可独立重置并保留历史区间",
            stats?.let { "${fmt("%.1f km", it.first / 1000.0)} · ${durationDetailed(it.second)}" }
                ?: "等待仪表数据",
            bookkeepingDaily,
        )
        val current = homeStatsCard(body, "当前 · $currentTitle", bookkeepingDaily)
        if (stats == null) updateHomeStats(current, null, null, null)
        else updateHomeStats(current, stats.first, stats.second, stats.third)
        val startedAt = state.customTripResetAtMs
        add(current.content, label(if (startedAt > 0L) "开始于 ${date(startedAt)}" else "等待起始时间",
            11f, muted), 7)

        add(body, homeDetailAction(if (customTripRevisionMode) "完成修订" else "修订记录",
            bookkeepingDaily, filled = customTripRevisionMode) {
            customTripRevisionMode = !customTripRevisionMode
            showCustomTripDetails()
        }, 12)
        if (customTripRevisionMode) {
            val controls = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            controls.addView(homeDetailAction("修改名称", bookkeepingDaily) {
                showCustomTripNameDialog(reset = false)
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(4) })
            controls.addView(homeDetailAction("重置并归档", bookkeepingDaily, filled = true) {
                val vehicle = state.vehicle()
                if (vehicle == null) toast("尚未收到车辆数据")
                else showCustomTripNameDialog(reset = true, vehicle = vehicle)
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(4) })
            add(body, controls, 8)
        }
        add(body, homeDetailNote(when (state.customTripSyncStatus) {
            "confirmed" -> "当前起点已由仪表保存并确认"
            "legacy_sent" -> "当前起点已发送 · 旧固件不支持保存确认，升级仪表后可确认"
            else -> "手机起点已保存 · 等待仪表同步确认"
        }, bookkeepingDaily), 8)
        add(body, homeDetailNote(
            "重置时会先把当前区间保存到下方历史，再从仪表当前累计值开始新的区间；自定义名称不会发送到仪表。",
            bookkeepingDaily), 8)

        add(body, label("历次自定义行程", 19f, ink, true), 22)
        add(body, label("已完成并归档的自定义统计区间", 11f, muted), 3)
        if (customTripLoading) add(body, homeDetailNote("正在读取…", bookkeepingDaily), 10)
        else if (customTripIntervals.isEmpty()) add(body,
            homeDetailNote("暂无已完成的自定义行程", bookkeepingDaily), 10)
        else customTripIntervals.forEach { interval ->
            val format = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
            fun time(epoch: Long): String = if (epoch in 1704067200L..4102444800L)
                format.format(Instant.ofEpochSecond(epoch).atZone(ZoneId.systemDefault())) else "时间未知"
            val item = homeStatsCard(body, customTripTitle(interval.name), bookkeepingDaily)
            updateHomeStats(item, interval.distanceM, interval.durationS, interval.fuelMl)
            add(item.content, label("${time(interval.startEpochS)}\n至 ${time(interval.endEpochS)}",
                11f, muted), 7)
        }
    }

    private fun showCustomTripNameDialog(reset: Boolean, vehicle: VehicleState? = null) {
        val expectedGeneration = state.customTripGeneration()
        val form = column().apply { setPadding(dp(20), dp(4), dp(20), 0) }
        val presets = listOf("", "上次保养以来", "上次洗车以来", "上次长途以来")
        val group = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        val currentName = state.customTripName
        var selectedName: String? = null
        presets.forEachIndexed { index, value ->
            group.addView(RadioButton(this).apply {
                id = View.generateViewId()
                tag = value
                text = if (value.isEmpty()) "不设置名称" else value
                isChecked = if (reset) index == 0 else currentName == value
            })
        }
        val customOption = RadioButton(this).apply {
            id = View.generateViewId()
            tag = "__custom__"
            text = "自己输入"
            isChecked = !reset && currentName.isNotEmpty() && currentName !in presets
        }
        group.addView(customOption)
        add(form, group, 4)
        val customInput = EditText(this).apply {
            hint = "最多 $MAX_CUSTOM_TRIP_NAME_LENGTH 个字符"
            isSingleLine = true
            filters = arrayOf(InputFilter.LengthFilter(MAX_CUSTOM_TRIP_NAME_LENGTH))
            setText(if (customOption.isChecked) currentName else "")
            visibility = if (customOption.isChecked) View.VISIBLE else View.GONE
        }.refineDialogField()
        add(form, customInput, 4)
        group.setOnCheckedChangeListener { radioGroup, checkedId ->
            val value = radioGroup.findViewById<RadioButton>(checkedId)?.tag as? String
            selectedName = value
            customInput.visibility = if (value == "__custom__") View.VISIBLE else View.GONE
            if (value == "__custom__") customInput.requestFocus()
        }
        selectedName = if (customOption.isChecked) "__custom__" else
            presets.firstOrNull { if (reset) it.isEmpty() else it == currentName } ?: ""
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (reset) "重置后的自定义行程名称" else "修改自定义行程名称")
            .setMessage(if (reset) "直接确认将不设置名称，并把当前区间归入历史。以最近一次收到的车辆累计值为分界；离线时不是点击当下的实时数据。" else
                "名称只影响 App 显示，不会同步到仪表。")
            .setView(form)
            .setNegativeButton("取消", null)
            .setPositiveButton(if (reset) "重置" else "保存", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val chosen = if (selectedName == "__custom__") normalizeCustomTripName(customInput.text.toString())
                    else normalizeCustomTripName(selectedName)
                if (selectedName == "__custom__" && chosen.isEmpty()) {
                    toast("请输入名称，或选择“不设置名称”")
                    return@setOnClickListener
                }
                dialog.dismiss()
                if (reset) archiveAndResetCustomTrip(vehicle ?: return@setOnClickListener, chosen, expectedGeneration)
                else {
                    state.setCustomTripName(chosen)
                    toast(if (chosen.isEmpty()) "已恢复显示“自定义行程”" else "名称已修改为 $chosen")
                    if (showingCustomTripDetail) showCustomTripDetails()
                }
            }
        }
        dialog.show()
    }

    private fun archiveAndResetCustomTrip(vehicle: VehicleState, newName: String, expectedGeneration: String) {
        if (customTripResetInFlight) return
        if (state.customTripGeneration() != expectedGeneration) {
            toast("该区间已重置，请查看最新记录")
            return
        }
        val hadBaseline = state.customTripBaseline() != null
        val stats = if (hadBaseline) state.customTrip(vehicle) else null
        val oldName = state.customTripName
        val endEpochS = vehicle.epochS.takeIf { it in 1704067200L..4102444800L }
            ?: (state.vehicleAt / 1000L).takeIf { it > 0 } ?: (System.currentTimeMillis() / 1000L)
        val fallbackStart = endEpochS - (stats?.second ?: 0L)
        val startEpochS = (state.customTripResetAtMs / 1000L).takeIf { it in 1..endEpochS }
            ?: fallbackStart.coerceAtLeast(0L)
        fun finishReset() {
            TripSyncService.syncCustomTripBaseline(this)
            loadCustomTripIntervals()
            toast(if (state.connected) "自定义行程已归档并重置 · 正在同步到仪表"
                else "自定义行程已归档并重置 · 下次连接时同步到仪表")
            if (showingCustomTripDetail) showCustomTripDetails()
        }
        val record = if (!hadBaseline || stats == null) null else CustomTripInterval(deviceId = state.dataDeviceId, name = oldName,
            startEpochS = startEpochS, endEpochS = endEpochS,
            durationS = stats.second, distanceM = stats.first, fuelMl = stats.third)
        customTripResetInFlight = true
        io.execute {
            val saved = try { state.commitCustomTripReset(vehicle, newName, record, expectedGeneration, endEpochS * 1000L) } catch (_: RuntimeException) { false }
            runOnUiThread {
                customTripResetInFlight = false
                if (isDestroyed) return@runOnUiThread
                if (saved) finishReset() else toast("自定义行程尚未完成更新，请重新打开页面确认；不会重复归档")
            }
        }
    }

    private fun loadCustomTripIntervals() {
        if (customTripLoading || isDestroyed || !::customTripDatabase.isInitialized) return
        customTripLoading = true
        val deviceId = state.dataDeviceId
        io.execute {
            val result = try { customTripDatabase.all(deviceId) } catch (_: RuntimeException) { null }
            runOnUiThread {
                customTripLoading = false
                if (!isDestroyed && result != null) {
                    customTripIntervals = result
                    if (showingCustomTripDetail) showCustomTripDetails()
                }
            }
        }
    }

    private fun showRefuelDetails() {
        if (!showingRefuelDetail) refuelRevisionMode = false
        rememberCurrentScroll()
        showingGaugeSettings = false
        showingVehicleSettings = false
        showingTripDetail = false
        showingRefuelDetail = true
        showingCustomTripDetail = false
        content.removeAllViews()
        navigation.removeAllViews()
        navigation.visibility = View.GONE
        val body = page("上次加油以来", "按当前识别阈值连续确认并独立记录")
        homeDetailBackPill(body, "返回首页", bookkeepingMaintenance) { showTab(0) }

        val meta = state.currentRefuelMeta()
        settingsSubpageHero(
            body,
            SettingsIconView.Icon.FUEL,
            "上次加油以来",
            "由仪表自动识别或手动重置",
            meta?.let { "${fmt("%.1f km", it.currentDistanceM / 1000.0)} · ${durationDetailed(it.currentDurationS)}" }
                ?: "等待仪表数据",
            bookkeepingMaintenance,
        )
        val current = homeStatsCard(body, "当前 · 上次重置以来", bookkeepingMaintenance)
        if (meta == null) updateHomeStats(current, null, null, null)
        else updateHomeStats(current, meta.currentDistanceM, meta.currentDurationS, meta.currentFuelMl)

        val controls = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        controls.addView(homeDetailAction(if (refuelRevisionMode) "完成修订" else "修订记录",
            bookkeepingMaintenance, filled = refuelRevisionMode) {
            refuelRevisionMode = !refuelRevisionMode
            showRefuelDetails()
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(4) })
        if (refuelRevisionMode) controls.addView(homeDetailAction("手动重置", bookkeepingMaintenance, filled = true) {
            confirmManualRefuelReset()
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(4) })
        add(body, controls, 12)
        val refuelThresholdText = state.gaugeSettings()?.refuelThresholdMl?.let {
            "当前设置为 ${it / 1000} L"
        } ?: "默认值为 10 L；连接仪表后显示实际设置"
        add(body, homeDetailNote(
            "仪表连续多次确认油位升幅达到阈值后，会建立新重置点。$refuelThresholdText，可在“设置 → 我的车辆 → 车辆设置”中调整。这里的记录与手动加油记录完全独立。",
            bookkeepingMaintenance,
        ), 8)

        if (refuelRevisionMode) refuelIntervals.minByOrNull { it.id }?.let { oldest ->
            add(body, homeDetailAction("删除第一个节点以前的数据", bookkeepingMaintenance) {
                confirmDiscardBeforeFirstRefuelNode(oldest)
            }, 10)
        }

        add(body, label("历次加油以来", 19f, ink, true), 22)
        add(body, label("每个加油节点之间的独立统计", 11f, muted), 3)
        if (refuelLoading) add(body, homeDetailNote("正在读取…", bookkeepingMaintenance), 10)
        else if (refuelIntervals.isEmpty()) add(body,
            homeDetailNote("暂无已完成的加油以来区间", bookkeepingMaintenance), 10)
        else refuelIntervals.forEachIndexed { index, interval ->
            val dateText = interval.endEpochS.takeIf { it in 1704067200L..4102444800L }?.let {
                DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").format(
                    Instant.ofEpochSecond(it).atZone(ZoneId.systemDefault()))
            } ?: "时间未知"
            val reason = when {
                interval.automatic -> "自动识别加油" + if (interval.detectedAddedMl > 0)
                    fmt(" · 约 +%.1f L", interval.detectedAddedMl / 1000.0) else ""
                interval.manual -> "手动重置"
                else -> "重置记录"
            }
            val mileage = interval.odometerX10Km.takeIf { interval.automatic && it in 1 until 0xFFFF_FFFFL }
            val item = homeStatsCard(body, reason, bookkeepingMaintenance,
                trailingText = mileage?.let { "${it / 10}km" })
            updateHomeStats(item, interval.distanceM, interval.durationS, interval.fuelMl)
            add(item.content, label(dateText, 11f, muted), 7)
            if (interval.dataRevised) add(item.content,
                label("测试数据已在手机端修订", 11f, accent, true), 6)
            if (refuelRevisionMode) {
                add(item.content, homeDetailAction("修订测试数据", bookkeepingMaintenance) {
                    reviseRefuelInterval(interval)
                }, 8)
            }
            if (refuelRevisionMode) add(item.content,
                homeDetailAction(if (index == 0) "删除最近加油节点" else "删除此加油节点",
                    bookkeepingMaintenance) {
                    confirmDeleteRefuelNode(interval)
                }, 6)
        }
    }

    private fun confirmDeleteRefuelNode(interval: RefuelInterval) {
        val newestId = refuelIntervals.maxOfOrNull { it.id }
        val mergeTarget = if (interval.id == newestId) "当前尚未结束的区间"
            else "下一个加油节点对应的区间"
        AlertDialog.Builder(this)
            .setTitle("删除这个加油节点？")
            .setMessage("删除后，该节点前的行程数据会合并到$mergeTarget。连接后会先确认仪表保留范围：仍在仪表中的节点会同步删除，更早的节点只修改本机历史。操作无法撤销；不会影响普通行程和手动加油记录。")
            .setNegativeButton("取消", null)
            .setPositiveButton("删除并合并") { _, _ ->
                val started = TripSyncService.deleteRefuelNode(this, interval.id)
                toast(if (started) "删除已排队，等待仪表确认" else
                    "删除已排队，连接仪表后执行")
            }.show()
    }

    private fun confirmDiscardBeforeFirstRefuelNode(oldest: RefuelInterval) {
        AlertDialog.Builder(this)
            .setTitle("删除第一个节点以前的数据？")
            .setMessage("这会永久删除最早一次重置点之前累计的加油以来数据，保留之后的区间和当前累计。连接后会先确认仪表保留范围：更早的历史只在本机删除，仍在仪表中的记录会同步删除。数据不会合并到下一段，且无法撤销；普通行程和手动加油记录不受影响。")
            .setNegativeButton("取消", null)
            .setPositiveButton("确认删除") { _, _ ->
                val started = TripSyncService.discardRefuelBeforeFirstNode(this, oldest.id)
                toast(if (started) "删除已排队，等待仪表确认" else
                    "删除已排队，连接仪表后执行")
            }.show()
    }

    private fun confirmManualRefuelReset() {
        AlertDialog.Builder(this).setTitle("手动重置上次加油以来？")
            .setMessage("仪表会保存当前区间并从现在重新累计。不会清除普通行程、累计驾驶或手动加油记录。")
            .setNegativeButton("取消", null)
            .setPositiveButton("确认重置") { _, _ ->
                val started = TripSyncService.resetRefuelTrip(this)
                toast(if (started) "重置已排队，等待仪表确认" else "已排队，连接仪表后执行")
            }.show()
    }

    private fun reviseRefuelInterval(interval: RefuelInterval) {
        val form = column().apply { setPadding(dp(20), dp(4), dp(20), 0) }
        fun field(title: String, value: String): EditText {
            add(form, label(title, 12f, muted, true), 10)
            return EditText(this).apply {
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                setText(value); form.addView(this)
            }.refineDialogField()
        }
        val distance = field("区间里程（km）", fmt("%.1f", interval.distanceM / 1000.0))
        val minutes = field("驾驶时长（分钟）", fmt("%.1f", interval.durationS / 60.0))
        val fuel = field("消耗燃油（L）", fmt("%.2f", interval.fuelMl / 1000.0))
        val dialog = AlertDialog.Builder(this).setTitle("修订测试数据")
            .setMessage("仅修改手机中的显示记录，不会写回仪表。")
            .setView(form).setNegativeButton("取消", null).setPositiveButton("保存", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val km = distance.text.toString().replace(',', '.').toDoubleOrNull()
                val min = minutes.text.toString().replace(',', '.').toDoubleOrNull()
                val litres = fuel.text.toString().replace(',', '.').toDoubleOrNull()
                if (km == null || min == null || litres == null || km < 0 || min < 0 || litres < 0) {
                    toast("请输入有效的非负数值")
                } else {
                    io.execute {
                        val saved = refuelDatabase.revise(interval.copy(
                            distanceM = (km * 1000).roundToLong(),
                            durationS = (min * 60).roundToLong(),
                            fuelMl = (litres * 1000).roundToLong()))
                        runOnUiThread { if (saved) { dialog.dismiss(); loadRefuelIntervals() } else toast("修订失败") }
                    }
                }
            }
        }
        dialog.show()
    }

    private fun loadRefuelIntervals() {
        if (refuelLoading || isDestroyed || !::refuelDatabase.isInitialized) return
        refuelLoading = true
        val deviceId = state.dataDeviceId
        io.execute {
            val result = try { refuelDatabase.all(deviceId) } catch (_: RuntimeException) { null }
            runOnUiThread {
                refuelLoading = false
                if (!isDestroyed && result != null) {
                    refuelIntervals = result
                    if (showingRefuelDetail) showRefuelDetails() else refreshHome()
                }
            }
        }
    }

    private fun durationDetailed(seconds: Long): String {
        val hours = seconds / 3600
        val minutes = seconds / 60 % 60
        val secs = seconds % 60
        return fmt("%02d:%02d:%02d", hours, minutes, secs)
    }

    private fun reviseTripData(trip: TripRecord) {
        val editor = column().apply { setPadding(dp(20), dp(2), dp(20), dp(8)) }
        fun numberField(title: String, value: String, signed: Boolean = false): EditText {
            add(editor, label(title, 12f, muted), 7)
            return EditText(this).apply {
                setText(value)
                selectAll()
                isSingleLine = true
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or
                    if (signed) InputType.TYPE_NUMBER_FLAG_SIGNED else 0
                editor.addView(this, LinearLayout.LayoutParams(-1, -2))
            }.refineDialogField()
        }
        val distance = numberField("行程里程（km，0～10000）", fmt("%.3f", trip.distanceM / 1000.0))
        val duration = numberField("驾驶时长（秒，1～604800）", trip.durationS.toString())
        val fuel = numberField("消耗燃油（L，0～1000）", fmt("%.3f", trip.fuelMl / 1000.0))
        val averageFuel = numberField("平均油耗（L/100km，留空则自动计算）",
            trip.avgL100X100.takeIf { it in 0..10_000 }?.let { fmt("%.2f", it / 100.0) } ?: "")
        val maxSpeed = numberField("最高速度（km/h，旧记录可留空）", trip.maxSpeedKmh?.toString() ?: "")
        val maxRpm = numberField("最高转速（rpm，旧记录可留空）", trip.maxRpm?.toString() ?: "")
        val maxAccel = numberField("最大加速（m/s²，旧记录可留空）",
            trip.maxAccelX100?.let { fmt("%.2f", it / 100.0) } ?: "", true)
        val maxDecel = numberField("最大减速（m/s²，旧记录可留空）",
            trip.maxDecelX100?.let { fmt("%.2f", it / 100.0) } ?: "", true)
        val scroller = ScrollView(this).apply { addView(editor) }
        val content = column().apply { setPadding(dp(8), 0, dp(8), dp(8)) }
        content.addView(scroller, LinearLayout.LayoutParams(-1,
            minOf(dp(460), (resources.displayMetrics.heightPixels * 0.55f).toInt())))
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        lateinit var dialog: AlertDialog
        lateinit var saveButton: Button
        editor.addView(homeDetailAction("查看 OBD 轮询自检结果", bookkeepingFuel) {
            showTripPollHealth(trip)
        }, 0)
        fun saveRevision() {
            fun decimal(field: EditText) = field.text.toString().replace(',', '.').toDoubleOrNull()
            val distanceKm = decimal(distance)
            val durationS = duration.text.toString().toLongOrNull()
            val fuelL = decimal(fuel)
            val enteredAverage = decimal(averageFuel)
            val speed = maxSpeed.text.toString().trim().takeIf { it.isNotEmpty() }?.toIntOrNull()
            val rpm = maxRpm.text.toString().trim().takeIf { it.isNotEmpty() }?.toIntOrNull()
            val accel = maxAccel.text.toString().trim().takeIf { it.isNotEmpty() }?.replace(',', '.')?.toDoubleOrNull()
            val decel = maxDecel.text.toString().trim().takeIf { it.isNotEmpty() }?.replace(',', '.')?.toDoubleOrNull()
            val calculatedAverage = if (distanceKm != null && fuelL != null && distanceKm > 0.0)
                fuelL / distanceKm * 100.0 else 0.0
            val average = enteredAverage ?: calculatedAverage
            val valid = distanceKm != null && distanceKm.isFinite() && distanceKm in 0.0..10_000.0 &&
                durationS != null && durationS in 1L..604_800L &&
                fuelL != null && fuelL.isFinite() && fuelL in 0.0..1_000.0 &&
                average.isFinite() && average in 0.0..100.0 &&
                (speed == null || speed in 0..500) && (rpm == null || rpm in 0..20_000) &&
                (accel == null || accel.isFinite() && accel in 0.0..30.0) &&
                (decel == null || decel.isFinite() && decel in -30.0..0.0)
            if (!valid) {
                toast("请检查输入值及标注的范围")
                return
            }
            val revised = trip.copy(
                durationS = durationS!!,
                distanceM = (distanceKm!! * 1000.0).roundToLong(),
                fuelMl = (fuelL!! * 1000.0).roundToLong(),
                avgL100X100 = (average * 100.0).roundToLong().toInt(),
                maxSpeedKmh = speed,
                maxRpm = rpm,
                maxAccelX100 = accel?.let { (it * 100.0).roundToLong().toInt() },
                maxDecelX100 = decel?.let { (it * 100.0).roundToLong().toInt() },
                dataRevised = true,
            )
            saveButton.isEnabled = false
            io.execute {
                val saved = try { database.reviseData(revised) } catch (_: RuntimeException) { false }
                runOnUiThread {
                    if (!isDestroyed) {
                        if (saved) {
                            trips = trips.map { if (it.deviceId == revised.deviceId && it.tripId == revised.tripId) revised else it }
                            tripAdapter.submit(trips)
                            dialog.dismiss()
                            showTripDetails(revised)
                            toast("测试数据已修订")
                        } else {
                            saveButton.isEnabled = true
                            toast("数据修订失败，请重试")
                        }
                    }
                }
            }
        }
        actions.addView(button("取消") { dialog.dismiss() }, LinearLayout.LayoutParams(0, -2, 1f))
        saveButton = button("保存") { saveRevision() }
        actions.addView(saveButton, LinearLayout.LayoutParams(0, -2, 1f))
        add(content, actions, 8)
        dialog = AlertDialog.Builder(this)
            .setTitle("修订行程 #${trip.displayId} 测试数据")
            .setMessage("仅修改手机本地副本，不写回仪表。相同行程再次同步时仍保留修订值。时间请使用行程列表的“修订”模式修改。")
            .setView(content)
            .create()
        dialog.show()
    }

    private fun showTripPollHealth(trip: TripRecord) {
        // A full-screen child page keeps the revision editor (including unsaved
        // input) alive underneath. Both system Back and the pill close only it.
        val detail = android.app.Dialog(this, android.R.style.Theme_Material_Light_NoActionBar)
        val body = column().apply { setPadding(dp(20), dp(24), dp(20), dp(24)) }
        homeDetailBackPill(body, "返回修订测试数据", bookkeepingFuel) { detail.dismiss() }
        add(body, label("OBD 轮询自检", 24f, ink, true), 16)
        add(body, label("行程 #${trip.displayId} · 随行程同步的采集记录", 12f, muted), 6)
        val explanation = when {
            !trip.hasPollHealth -> "这条行程没有自检记录。旧固件或升级前的行程不会补记为失败。"
            trip.isLocalSplit -> "此记录继承原始完整行程的自检结果，无法按拆分时刻细分。"
            else -> "标记表示本行程采集期间至少收到一次可解析的响应；不代表始终在线或数值始终准确。"
        }
        add(body, label(explanation, 13f, muted), 12)
        for (item in PollHealth.items) {
            val status = PollHealth.status(trip, item)
            val color = when (status) {
                PollHealth.Status.RECEIVED -> bookkeepingFuel
                PollHealth.Status.REQUESTED -> bookkeepingMaintenance
                else -> muted
            }
            val row = card(body, "${item.title} · ${item.request}")
            add(row, label(status.text, 14f, color, true), 4)
        }
        add(body, label("未请求可能是车型不适用、支持检查未通过或行程太短；未收到响应不等于车辆不支持。挡位响应仅证明 A4 有返回，不保证能识别具体挡数。自检不会额外探测车辆。", 12f, muted), 14)
        detail.setContentView(ScrollView(this).apply { addView(body) })
        detail.show()
        detail.window?.setLayout(-1, -1)
    }

    private fun splitTripRecord(trip: TripRecord) {
        if (trip.tripId <= 0L || trip.durationS < 2L || trip.distanceM < 2L) {
            toast("这条行程的数据不足以拆分")
            return
        }
        val zone = ZoneId.systemDefault()
        val initialEnd = if (trip.hasValidTime)
            Instant.ofEpochSecond(trip.endEpochS).atZone(zone)
        else Instant.now().atZone(zone)
        val initialStart = if (trip.hasValidTime)
            Instant.ofEpochSecond(trip.startEpochS).atZone(zone)
        else initialEnd.minusSeconds(trip.durationS)
        val initialBoundary = initialStart.plusSeconds(
            ((initialEnd.toEpochSecond() - initialStart.toEpochSecond()) / 2L).coerceAtLeast(1L)
        )
        data class Selection(var date: LocalDate, var hour: Int, var minute: Int)
        fun selection(value: java.time.ZonedDateTime) =
            Selection(value.toLocalDate(), value.hour, value.minute)
        val firstStart = selection(initialStart)
        val firstEnd = selection(initialBoundary)
        val secondStart = selection(initialBoundary)
        val secondEnd = selection(initialEnd)
        val editor = column().apply { setPadding(dp(20), dp(2), dp(20), dp(8)) }
        add(editor, label(
            "输入第一段的里程、驾驶时长和燃油，第二段会自动使用原行程的剩余值。两段时间可分别设置；原行程会由 #${trip.tripId}-A 和 #${trip.tripId}-B 取代。",
            12f, muted), 8)

        fun numberField(title: String, value: String): EditText {
            add(editor, label(title, 12f, muted), 7)
            return EditText(this).apply {
                setText(value)
                selectAll()
                isSingleLine = true
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                editor.addView(this, LinearLayout.LayoutParams(-1, -2))
            }.refineDialogField()
        }
        val firstDistance = numberField("第一段里程（km）", fmt("%.3f", trip.distanceM / 2000.0))
        val firstDuration = numberField("第一段驾驶时长（秒）", (trip.durationS / 2L).toString())
        val firstFuel = numberField("第一段消耗燃油（L）", fmt("%.3f", trip.fuelMl / 2000.0))

        fun addDateTimeRows(prefix: String, value: Selection) {
            val dateButton = button(value.date.format(DateTimeFormatter.ofPattern("yyyy-MM-dd"))) { }
            dateButton.setOnClickListener {
                DatePickerDialog(this@MainActivity, { _, year, month, day ->
                    value.date = LocalDate.of(year, month + 1, day)
                    dateButton.text = value.date.format(DateTimeFormatter.ofPattern("yyyy-MM-dd"))
                }, value.date.year, value.date.monthValue - 1, value.date.dayOfMonth).show()
            }
            val timeButton = button(fmt("%02d:%02d", value.hour, value.minute)) { }
            timeButton.setOnClickListener {
                TimePickerDialog(this@MainActivity, { _, hour, minute ->
                    value.hour = hour
                    value.minute = minute
                    timeButton.text = fmt("%02d:%02d", hour, minute)
                }, value.hour, value.minute, true).show()
            }
            add(editor, LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(label("${prefix}日期", 14f, ink, true), LinearLayout.LayoutParams(0, -2, 1f))
                addView(dateButton, LinearLayout.LayoutParams(dp(150), -2))
            }, 4)
            add(editor, LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(label("${prefix}时间", 14f, ink, true), LinearLayout.LayoutParams(0, -2, 1f))
                addView(timeButton, LinearLayout.LayoutParams(dp(150), -2))
            }, 4)
        }
        add(editor, label("第一段时间", 14f, ink, true), 16)
        addDateTimeRows("开始", firstStart)
        addDateTimeRows("结束", firstEnd)
        add(editor, label("第二段时间", 14f, ink, true), 16)
        addDateTimeRows("开始", secondStart)
        addDateTimeRows("结束", secondEnd)

        val scroller = ScrollView(this).apply { addView(editor) }
        val content = column().apply { setPadding(dp(8), 0, dp(8), dp(8)) }
        content.addView(scroller, LinearLayout.LayoutParams(-1,
            minOf(dp(480), (resources.displayMetrics.heightPixels * 0.56f).toInt())))
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        lateinit var dialog: AlertDialog
        actions.addView(button("取消") { dialog.dismiss() }, LinearLayout.LayoutParams(0, -2, 1f))
        val confirmButton = button("确定拆分") {}
        actions.addView(confirmButton, LinearLayout.LayoutParams(0, -2, 1f))
        add(content, actions, 8)
        confirmButton.setOnClickListener {
                fun decimal(field: EditText) = field.text.toString().replace(',', '.').toDoubleOrNull()
                fun epoch(value: Selection) = value.date.atTime(value.hour, value.minute)
                    .atZone(zone).toEpochSecond()
                val distanceKm = decimal(firstDistance)
                val durationS = firstDuration.text.toString().toLongOrNull()
                val fuelL = decimal(firstFuel)
                val distanceM = distanceKm?.takeIf { it.isFinite() }?.let { (it * 1000.0).roundToLong() }
                val fuelMl = fuelL?.takeIf { it.isFinite() }?.let { (it * 1000.0).roundToLong() }
                if (distanceM == null || distanceM !in 1L until trip.distanceM ||
                    durationS == null || durationS !in 1L until trip.durationS ||
                    fuelMl == null || fuelMl !in 0L..trip.fuelMl) {
                    toast("第一段数值必须小于原行程总值，时长和里程需大于 0")
                    return@setOnClickListener
                }
                val firstStartS = epoch(firstStart)
                val firstEndS = epoch(firstEnd)
                val secondStartS = epoch(secondStart)
                val secondEndS = epoch(secondEnd)
                val secondDurationS = trip.durationS - durationS
                if (firstStartS !in 1704067200L..4102444800L ||
                    secondEndS !in 1704067200L..4102444800L ||
                    firstEndS < firstStartS || secondStartS < firstEndS || secondEndS < secondStartS) {
                    toast("请检查两段时间，时间不能倒序或重叠")
                    return@setOnClickListener
                }
                if (firstEndS - firstStartS + 59L < durationS ||
                    secondEndS - secondStartS + 59L < secondDurationS) {
                    toast("每段起止时间跨度不能短于该段驾驶时长")
                    return@setOnClickListener
                }
                val secondDistanceM = trip.distanceM - distanceM
                val secondFuelMl = trip.fuelMl - fuelMl
                fun average(distance: Long, fuel: Long): Int = if (distance > 0L)
                    (fuel.toDouble() / distance * 10_000.0).roundToInt().coerceIn(0, 10_000) else 0
                val first = trip.copy(
                    tripId = TripRecord.localSplitId(trip.tripId, 1),
                    startEpochS = firstStartS, endEpochS = firstEndS,
                    durationS = durationS, distanceM = distanceM, fuelMl = fuelMl,
                    avgL100X100 = average(distanceM, fuelMl), flags = trip.flags or 1,
                    timeRevised = true, dataRevised = true,
                    maxSpeedKmh = null, maxRpm = null, maxAccelX100 = null, maxDecelX100 = null,
                )
                val second = trip.copy(
                    tripId = TripRecord.localSplitId(trip.tripId, 2),
                    startEpochS = secondStartS, endEpochS = secondEndS,
                    durationS = secondDurationS, distanceM = secondDistanceM, fuelMl = secondFuelMl,
                    avgL100X100 = average(secondDistanceM, secondFuelMl), flags = trip.flags or 1,
                    timeRevised = true, dataRevised = true,
                    maxSpeedKmh = null, maxRpm = null, maxAccelX100 = null, maxDecelX100 = null,
                )
                val preview = "#${trip.tripId}-A：${fmt("%.3f km", distanceM / 1000.0)} · ${durationDetailed(durationS)} · ${fmt("%.3f L", fuelMl / 1000.0)}\n" +
                    "#${trip.tripId}-B：${fmt("%.3f km", secondDistanceM / 1000.0)} · ${durationDetailed(secondDurationS)} · ${fmt("%.3f L", secondFuelMl / 1000.0)}\n\n" +
                    "两段合计与原行程完全一致。拆分后不能自动还原，请确认。"
                AlertDialog.Builder(this)
                    .setTitle("确认拆分行程 #${trip.tripId}")
                    .setMessage(preview)
                    .setNegativeButton("返回修改", null)
                    .setPositiveButton("确认拆分") { _, _ ->
                        io.execute {
                            val saved = try { database.splitTrip(trip, first, second) }
                            catch (_: RuntimeException) { false }
                            runOnUiThread {
                                if (!isDestroyed) {
                                    if (saved) {
                                        dialog.dismiss()
                                        toast("行程 #${trip.tripId} 已拆分为 A、B 两段")
                                        showingTripDetail = false
                                        showTab(1)
                                        loadTrips()
                                    } else toast("拆分失败，请重试")
                                }
                            }
                        }
                    }
                    .show()
        }
        dialog = AlertDialog.Builder(this)
            .setTitle("拆分行程 #${trip.displayId}")
            .setMessage("速度、转速和加减速极值无法从合并数据中可靠分摊，拆分后将留空。")
            .setView(content)
            .create()
        dialog.show()
    }

    private fun reviseTripTime(trip: TripRecord) {
        val zone = ZoneId.systemDefault()
        val initialEnd = if (trip.hasValidTime)
            Instant.ofEpochSecond(trip.endEpochS).atZone(zone)
        else Instant.now().atZone(zone)
        val initialStart = if (trip.hasValidTime)
            Instant.ofEpochSecond(trip.startEpochS).atZone(zone)
        else initialEnd.minusSeconds(trip.durationS)
        data class Selection(var date: LocalDate, var hour: Int, var minute: Int)
        val startSelection = Selection(initialStart.toLocalDate(), initialStart.hour, initialStart.minute)
        val endSelection = Selection(initialEnd.toLocalDate(), initialEnd.hour, initialEnd.minute)
        val editor = column().apply { setPadding(dp(20), dp(2), dp(20), dp(2)) }
        add(editor, label("开始和结束时间可分别修订；结束不能早于开始，时间跨度不能明显短于仪表记录的驾驶时长。", 12f, muted), 8)
        fun addDateTimeRows(prefix: String, selection: Selection) {
            val dateButton = button(selection.date.format(DateTimeFormatter.ofPattern("yyyy-MM-dd"))) { }
            dateButton.setOnClickListener {
                DatePickerDialog(this@MainActivity, { _, year, month, day ->
                    selection.date = LocalDate.of(year, month + 1, day)
                    dateButton.text = selection.date.format(DateTimeFormatter.ofPattern("yyyy-MM-dd"))
                }, selection.date.year, selection.date.monthValue - 1,
                    selection.date.dayOfMonth).show()
            }
            val timeButton = button(fmt("%02d:%02d", selection.hour, selection.minute)) { }
            timeButton.setOnClickListener {
                TimePickerDialog(this@MainActivity, { _, hour, minute ->
                    selection.hour = hour
                    selection.minute = minute
                    timeButton.text = fmt("%02d:%02d", selection.hour, selection.minute)
                }, selection.hour, selection.minute, true).show()
            }
            add(editor, LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(label("${prefix}日期", 15f, ink, true), LinearLayout.LayoutParams(0, -2, 1f))
                addView(dateButton, LinearLayout.LayoutParams(dp(150), -2))
            }, 4)
            add(editor, LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(label("${prefix}时间", 15f, ink, true), LinearLayout.LayoutParams(0, -2, 1f))
                addView(timeButton, LinearLayout.LayoutParams(dp(150), -2))
            }, 4)
        }
        addDateTimeRows("开始", startSelection)
        addDateTimeRows("结束", endSelection)
        val dialog = AlertDialog.Builder(this)
            .setTitle("修订行程 #${trip.displayId} 时间")
            .setView(editor)
            .setNegativeButton("取消", null)
            .setPositiveButton("保存", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val start = startSelection.date
                    .atTime(startSelection.hour, startSelection.minute)
                    .atZone(zone).toEpochSecond()
                val end = endSelection.date
                    .atTime(endSelection.hour, endSelection.minute)
                    .atZone(zone).toEpochSecond()
                if (end < start) {
                    toast("结束时间不能早于开始时间")
                    return@setOnClickListener
                }
                if (end - start + 59L < trip.durationS) {
                    toast("起止时间跨度不能短于驾驶时长 ${durationDetailed(trip.durationS)}")
                    return@setOnClickListener
                }
                io.execute {
                    val saved = try { database.reviseTime(trip.deviceId, trip.tripId, start, end) }
                    catch (_: RuntimeException) { false }
                    runOnUiThread {
                        if (!isDestroyed) {
                            if (saved) {
                                dialog.dismiss()
                                toast("行程开始和结束时间已修订")
                                loadTrips()
                            }
                            else toast("时间修订失败，请重试")
                        }
                    }
                }
            }
        }
        dialog.show()
    }

    private fun confirmDeleteTrip(trip: TripRecord) {
        AlertDialog.Builder(this)
            .setTitle("删除行程 #${trip.displayId}？")
            .setMessage("该行程会从手机历史中永久删除，仪表中的其他行程不受影响。")
            .setNegativeButton("取消", null)
            .setPositiveButton("删除") { _, _ ->
                io.execute {
                    val deleted = try { database.deleteTrip(trip.deviceId, trip.tripId) }
                    catch (_: RuntimeException) { false }
                    runOnUiThread {
                        if (!isDestroyed) {
                            if (deleted) { toast("行程已删除"); loadTrips() }
                            else toast("删除失败，请重试")
                        }
                    }
                }
            }
            .show()
    }
    private fun loadTrips() {
        if (historyLoading || isDestroyed) return
        historyLoading = true
        io.execute {
            val result = try { database.allTrips() } catch (_: RuntimeException) { null }
            runOnUiThread {
                historyLoading = false
                if (!isDestroyed && result != null) { trips = result; updateHistory(); refreshHome() }
            }
        }
    }
    private fun currentMileageEstimate(records: List<TripRecord> = trips): MileageEstimate =
        estimateMileage(records, state.dataDeviceId, state.odometerCalibrationM(), state.odometerAnchorTripId())

    private fun calibrateMileage() {
        val deviceId = state.address
        if (deviceId.isBlank()) {
            toast("请先绑定仪表，再校准里程")
            return
        }
        io.execute {
            val records = try { database.allTrips() } catch (_: RuntimeException) { null }
            runOnUiThread {
                if (!isDestroyed && records != null) showMileageCalibration(deviceId, records)
                else if (!isDestroyed) toast("暂时无法读取行程，请稍后重试")
            }
        }
    }

    private fun showMileageCalibration(deviceId: String, records: List<TripRecord>) {
        val estimate = estimateMileage(records, deviceId,
            state.odometerCalibrationM(deviceId), state.odometerAnchorTripId(deviceId))
        val entry = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(fmt("%.1f", estimate.distanceM / 1000.0))
            selectAll()
        }.refineDialogField()
        val dialog = AlertDialog.Builder(this)
            .setTitle("手动校准车辆里程")
            .setMessage("请输入车辆当前里程。保存后会先更新 App，并在正常同步空闲时校准仪表；不会暂停或重置 OBD 采集与行程统计。")
            .setView(entry)
            .setNegativeButton("取消", null)
            .setPositiveButton("保存", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val km = entry.text.toString().replace(',', '.').toDoubleOrNull()
                if (km == null || !km.isFinite() || km !in 0.0..999999.9) {
                    toast("请输入 0～999999.9 km")
                } else {
                    val distanceM = (km * 1000.0).roundToLong()
                    state.calibrateOdometer(deviceId, distanceM, newestTripId(records, deviceId))
                    val started = TripSyncService.calibrateGaugeOdometer(this@MainActivity, distanceM)
                    trips = records
                    dialog.dismiss()
                    showTab(3)
                    toast(if (started) "App 已校准，仪表校准已排队同步"
                        else "App 已校准，连接仪表后自动同步")
                }
            }
        }
        dialog.show()
    }
    private val bookkeepingFuel = Color.rgb(54, 143, 181)
    private val bookkeepingMaintenance = Color.rgb(218, 70, 111)
    private val bookkeepingDaily = Color.rgb(225, 145, 47)
    private val bookkeepingStats = Color.rgb(86, 92, 169)

    private fun bookkeepingColor(section: Int): Int = when (section) {
        0 -> bookkeepingFuel
        1 -> bookkeepingMaintenance
        2 -> bookkeepingDaily
        else -> bookkeepingStats
    }

    private fun dailyExpenseColor(kind: DailyExpenseKind): Int = when (kind) {
        DailyExpenseKind.PARKING -> Color.rgb(66, 109, 190)
        DailyExpenseKind.TOLL -> Color.rgb(46, 142, 119)
        DailyExpenseKind.CARE -> Color.rgb(35, 145, 170)
        DailyExpenseKind.REPAIR -> Color.rgb(202, 72, 78)
        DailyExpenseKind.ACCESSORY -> Color.rgb(222, 122, 50)
        DailyExpenseKind.INSURANCE -> Color.rgb(139, 88, 176)
        DailyExpenseKind.INSPECTION, DailyExpenseKind.PAPERWORK -> Color.rgb(184, 91, 102)
        DailyExpenseKind.VIOLATION -> Color.rgb(211, 78, 55)
        DailyExpenseKind.OTHER -> Color.rgb(105, 115, 130)
    }

    private fun soften(color: Int, whiteRatio: Float = .88f): Int {
        fun channel(value: Int) = (value + (255 - value) * whiteRatio).roundToInt().coerceIn(0, 255)
        return Color.rgb(channel(Color.red(color)), channel(Color.green(color)), channel(Color.blue(color)))
    }

    private fun primaryBookkeepingAction(text: String, color: Int, action: () -> Unit): TextView =
        label(text, 15f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(52)
            setPadding(dp(18), dp(14), dp(18), dp(14))
            background = rounded(color, 17)
            elevation = dp(2).toFloat()
            isClickable = true
            isFocusable = true
            setOnClickListener { action() }
        }

    private fun bookkeepingMetric(title: String, value: String, color: Int = ink,
                                  hint: String? = null): LinearLayout = column().apply {
        background = rounded(Color.rgb(247, 248, 251), 15)
        setPadding(dp(14), dp(13), dp(14), dp(13))
        add(this, label(title, 11f, muted, true))
        add(this, label(value, 20f, color, true), 5)
        hint?.let { add(this, label(it, 10f, muted), 3) }
    }

    private fun addMetricPair(parent: LinearLayout, left: LinearLayout, right: LinearLayout,
                              top: Int = 10) {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(left, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(5) })
        row.addView(right, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(5) })
        add(parent, row, top)
    }

    private fun bookkeepingEmpty(parent: LinearLayout, title: String, detail: String) {
        val empty = column().apply {
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(26), dp(18), dp(24))
        }
        add(empty, label("—", 28f, Color.rgb(196, 202, 212), true).apply {
            gravity = Gravity.CENTER
        })
        add(empty, label(title, 15f, ink, true).apply { gravity = Gravity.CENTER }, 8)
        add(empty, label(detail, 11f, muted).apply { gravity = Gravity.CENTER }, 5)
        add(parent, empty, 5)
    }

    private fun bookkeepingMonthDivider(
        parent: LinearLayout,
        month: YearMonth,
        count: Int,
        amount: Double,
        color: Int,
        first: Boolean,
        amountText: String? = null,
    ) {
        val divider = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(6), dp(2), dp(3))
        }
        divider.addView(label("${month.year}年${month.monthValue}月", 13f, color, true))
        divider.addView(View(this).apply {
            background = rounded(Color.rgb(224, 228, 235), 1)
        }, LinearLayout.LayoutParams(0, dp(1), 1f).apply {
            marginStart = dp(10)
            marginEnd = dp(10)
        })
        divider.addView(label("$count 笔  ·  ${amountText ?: fmt("¥%.2f", amount)}", 10f, muted, true))
        add(parent, divider, if (first) 9 else 17)
    }

    private var accountingYear = LocalDate.now().year
    private var accountingMonth = LocalDate.now().monthValue
    private var showingAccountingAssets = false
    private var showingAccountingIncome = false
    private fun inAccountingYear(day: Long) = LocalDate.ofEpochDay(day).year == accountingYear
    private val accountingStatisticsIndex: Int get() = if(refinedAccounting) 4 else 3
    private var ledgerStatisticsReturn = 0
    private var showingLedgerNotifications = false
    private var fixedSection = ""
    private var dailyIncome = false
    private var maintenanceFilter = 0
    private val refinedAccounting: Boolean get() = state.prefs.getBoolean("refined_accounting_ui", false)

    private fun addAccountingModeSwitch(body: LinearLayout) {
        val heading=body.getChildAt(0); body.removeView(heading)
        (heading as? TextView)?.apply { setSingleLine(true); ellipsize=android.text.TextUtils.TruncateAt.END }
        val row=LinearLayout(this).apply { gravity=Gravity.CENTER_VERTICAL }
        row.addView(heading,LinearLayout.LayoutParams(0,-2,1f))
        row.addView(label((if(refinedAccounting) "精细版" else "精简版")+" ▾",12f,bookkeepingStats,true).apply {
            setPadding(dp(12),dp(10),dp(12),dp(10)); background=rounded(soften(bookkeepingStats),13)
            isClickable=true; isFocusable=true; contentDescription="切换精简版或精细版"
            setOnClickListener {
                rememberCurrentScroll(); currentScrollView=null
                val fromRefined=refinedAccounting
                val next=if(!fromRefined && showingAccountingAssets) 2 else if(!fromRefined && showingAccountingIncome) 3
                    else accountingSectionAfterSwitch(accountingSection,fromRefined,fixedSection)
                state.prefs.edit().putBoolean("refined_accounting_ui",!fromRefined).apply()
                if(showingAccountingIncome) dailyIncome=true
                val keepAsset=fromRefined && accountingSection==2
                val keepIncome=fromRefined && accountingSection==3 && dailyIncome
                ledgerStatisticsReturn=accountingSectionAfterSwitch(ledgerStatisticsReturn,fromRefined).coerceAtMost(if(fromRefined) 2 else 3)
                accountingSection=next; fixedSection=""; showingAccountingIncome=keepIncome; showingAccountingAssets=keepAsset
                showTab(2)
            }
        })
        body.addView(row,0)
    }

    private fun bookkeeping() {
        if(showingAccountingAssets && !refinedAccounting) {
            val body=page("资产 / 配件","持有清单与完整历史")
            addAccountingModeSwitch(body)
            homeDetailBackPill(body,"返回用车记账",bookkeepingStats) { showingAccountingAssets=false; showTab(2) }
            renderAccountingPeriod(body); renderAssets(body)
            if(!expenseLoaded && !expenseLoading) loadExpenseRecords()
            return
        }
        if (showingAccountingIncome && !refinedAccounting) {
            val body=page("收入记录","收入分类与历史明细")
            addAccountingModeSwitch(body)
            homeDetailBackPill(body,"返回用车记账",bookkeepingDaily) { showingAccountingIncome=false; showTab(2) }
            renderAccountingPeriod(body)
            add(body,primaryBookkeepingAction("＋  记录收入",bookkeepingDaily) { editLedgerRecord(null,"income",true) },10)
            val records=expenseRecords.filter { it.income && inAccountingYear(it.dateEpochDay) }
            renderDailyBreakdown(body,records,true)
            renderExpenseList(card(body,"$accountingYear 年收入记录"),records,"该年还没有收入记录")
            return
        }
        if (refinedAccounting && (fixedSection.isNotEmpty() || accountingSection == accountingStatisticsIndex)) {
            val statistics = accountingSection == accountingStatisticsIndex
            val body = page(if (statistics) "账本统计" else fixedKinds[fixedSection].orEmpty(),
                if (statistics) "月度趋势与分类明细" else "费用记录与车辆事项")
            addAccountingModeSwitch(body)
            homeDetailBackPill(body, "返回用车记账", bookkeepingStats) {
                fixedSection = ""; accountingSection = if (statistics) ledgerStatisticsReturn else 1; showTab(2)
            }
            renderAccountingPeriod(body)
            if (statistics) renderExpenseStatistics(body) else renderFixedSection(body)
            if (!expenseLoaded && !expenseLoading) loadExpenseRecords()
            if (!fuelLoaded && !fuelLoading) loadFuelRecords()
            return
        }
        val body = page("用车记账", "轻扫或点击切换栏目 · 数据仅保存在本机")
        addAccountingModeSwitch(body)
        renderAccountingPeriod(body)
        if (refinedAccounting) renderLedgerOverview(body)
        val sectionTitles = if (refinedAccounting) listOf("加油", "固定开销", "资产", "日常")
            else listOf("加油", "保养/维修", "日常", "统计")
        val tabs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = rounded(Color.rgb(232, 235, 241), 18)
        }
        sectionTitles.forEachIndexed { index, title ->
            val selected = index == accountingSection
            tabs.addView(label(title, 13f, if (selected) Color.WHITE else muted, selected).apply {
                gravity = Gravity.CENTER
                minHeight = dp(42)
                setPadding(dp(4), dp(10), dp(4), dp(10))
                background = if (selected) rounded(bookkeepingColor(index), 14) else null
                if (selected) elevation = dp(1).toFloat()
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    if (accountingSection != index) {
                        accountingSection = index
                        showTab(2)
                    }
                }
            }, LinearLayout.LayoutParams(0, dp(42), 1f).apply {
                if (index > 0) marginStart = dp(2)
            })
        }
        add(body, tabs, 14)

        val position = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        repeat(sectionTitles.size) { index ->
            position.addView(View(this).apply {
                background = rounded(if (index == accountingSection) bookkeepingColor(index)
                    else Color.rgb(211, 216, 225), 3)
            }, LinearLayout.LayoutParams(dp(if (index == accountingSection) 20 else 6), dp(4)).apply {
                if (index > 0) marginStart = dp(5)
            })
        }
        add(body, position, 8)
        when (accountingSection) {
            0 -> renderFuelSection(body)
            1 -> if (refinedAccounting) renderFixedSection(body) else renderMaintenanceSection(body)
            2 -> if (refinedAccounting) renderAssets(body) else renderDailyExpenseSection(body)
            3 -> if(refinedAccounting) renderRefinedDaily(body) else renderExpenseStatistics(body)
            else -> renderExpenseStatistics(body)
        }
        attachAccountingSwipe()
        content.alpha = 0f
        content.animate().alpha(1f).setDuration(150L).start()
        if (!expenseLoaded && !expenseLoading) loadExpenseRecords()
        if (!fuelLoaded && !fuelLoading) loadFuelRecords()
    }

    private fun attachAccountingSwipe() {
        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
                val start = e1 ?: return false
                val dx = e2.x - start.x
                val dy = e2.y - start.y
                if (kotlin.math.abs(dx) < dp(80) || kotlin.math.abs(dx) < kotlin.math.abs(dy) * 1.25f ||
                    kotlin.math.abs(velocityX) < 250f) return false
                val next = if (dx < 0) accountingSection + 1 else accountingSection - 1
                if (next !in 0..3) return false
                fixedSection = ""
                accountingSection = next
                showTab(2)
                return true
            }
        })
        currentScrollView?.setOnTouchListener { _, event ->
            detector.onTouchEvent(event)
            false
        }
    }

    private fun renderFuelSection(body: LinearLayout) {
        add(body, primaryBookkeepingAction("＋  记录一次加油", bookkeepingFuel) {
            editFuelRecord(null)
        }, 16)

        val analysis = analyzeFuelRecords(fuelRecords)
        val measuredLitres = analysis.measuredLitres
        val measuredDistance = analysis.measuredDistanceKm
        val intervalById = analysis.points.associate { it.recordId to it.litresPer100Km }
        val statisticalRecords = fuelRecords.filter { !it.draft }
        val totalLitres = statisticalRecords.sumOf { it.litres }
        val totalCost = fuelRecords.sumOf { it.cost }
        val totalAverage = analysis.historicalAverage
        val currentMonth = YearMonth.of(accountingYear,accountingMonth)
        val monthRecords = fuelRecords.filter {
            YearMonth.from(LocalDate.ofEpochDay(it.dateEpochDay)) == currentMonth
        }
        val monthCost = monthRecords.sumOf { it.cost }
        val monthLitres = monthRecords.filter { !it.draft }.sumOf { it.litres }
        val summary = card(body, "加油概览")
        addMetricPair(summary,
            bookkeepingMetric("${accountingMonth} 月花费", fmt("¥%.2f", monthCost), bookkeepingFuel,
                "${monthRecords.size} 条记录"),
            bookkeepingMetric("${accountingMonth} 月加油", fmt("%.2f L", monthLitres), ink,
                if (monthRecords.any { it.draft }) "含暂存记录" else "已计入口径"))
        addMetricPair(summary,
            bookkeepingMetric("累计花费", fmt("¥%.2f", totalCost)),
            bookkeepingMetric("累计加油", fmt("%.2f L", totalLitres)))

        val average = column().apply {
            background = rounded(soften(bookkeepingFuel), 15)
            setPadding(dp(15), dp(13), dp(15), dp(13))
        }
        add(average, label("历史平均油耗", 11f, bookkeepingFuel, true))
        add(average, label(totalAverage?.let { fmt("%.2f L/100km", it) } ?: "等待有效区间",
            23f, if (totalAverage == null) muted else bookkeepingFuel, true), 4)
        if (totalAverage != null) {
            add(average, label(fmt("统计用油 %.2f L  ·  统计里程 %.1f km", measuredLitres,
                measuredDistance), 11f, muted), 4)
        }
        add(summary, average, 10)
        add(summary, label("第一次加满只建立里程基准，不计算油耗。从第二次开始，本次加油量视为此前区间的消耗量；未满时同时累计油量和里程，到下一次加满再合并计算。最新一条若已加满，也正常计入历史油耗。", 11f, muted), 12)

        val chartCard = card(body, "平均油耗变化 · 蓝色虚线为历史均值")
        val selectedFuelIds = fuelRecords.filter { inAccountingYear(it.dateEpochDay) }.map { it.id }.toSet()
        val chart = FuelChartView(this).apply { submit(analysis.points.filter { it.recordId in selectedFuelIds }, analysis.historicalAverage) }
        chartCard.addView(chart, LinearLayout.LayoutParams(-1, dp(220)).apply { topMargin = dp(10) })

        val visibleFuelRecords=fuelRecords.filter { inAccountingYear(it.dateEpochDay) }
        val listCard = card(body, "加油记录")
        if (!fuelLoaded || fuelLoading) add(listCard, label("正在读取…", 14f, muted), 12)
        else if (visibleFuelRecords.isEmpty()) bookkeepingEmpty(listCard, "还没有加油记录",
            "点击上方按钮，录入第一次加油")
        else visibleFuelRecords.forEachIndexed { index, record ->
            val date = LocalDate.ofEpochDay(record.dateEpochDay)
            val month = YearMonth.from(date)
            val previousMonth = visibleFuelRecords.getOrNull(index - 1)?.let {
                YearMonth.from(LocalDate.ofEpochDay(it.dateEpochDay))
            }
            if (month != previousMonth) {
                val monthGroup = visibleFuelRecords.filter {
                    YearMonth.from(LocalDate.ofEpochDay(it.dateEpochDay)) == month
                }
                bookkeepingMonthDivider(listCard, month, monthGroup.size,
                    monthGroup.sumOf { it.cost }, bookkeepingFuel, index == 0)
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = rounded(Color.rgb(247, 248, 251), 16)
                setPadding(dp(12), dp(12), dp(12), dp(12))
                isClickable = true
                isFocusable = true
                setOnClickListener { editFuelRecord(record) }
            }
            val dateBadge = column().apply {
                gravity = Gravity.CENTER
                background = rounded(soften(bookkeepingFuel), 13)
                setPadding(dp(8), dp(7), dp(8), dp(7))
            }
            add(dateBadge, label("${date.monthValue}月", 10f, bookkeepingFuel, true).apply {
                gravity = Gravity.CENTER
            })
            add(dateBadge, label(date.dayOfMonth.toString(), 19f, bookkeepingFuel, true).apply {
                gravity = Gravity.CENTER
            }, 1)
            row.addView(dateBadge, LinearLayout.LayoutParams(dp(50), -2).apply { marginEnd = dp(12) })

            val detail = column()
            val stateText = when {
                record.draft -> "暂存，不参与统计"
                !record.fullTank -> "未加满 · 等待合并"
                else -> "已加满"
            }
            add(detail, label(stateText, 13f, ink, true))
            add(detail, label(buildString {
                append(fmt("%.1f km", record.odometerKm))
                append(if (record.litres > 0.0) fmt("  ·  %.2f L", record.litres) else "  ·  加油量未填")
                intervalById[record.id]?.let { append(fmt("\n区间油耗 %.2f L/100km", it)) }
            }, 11f, muted), 4)
            row.addView(detail, LinearLayout.LayoutParams(0, -2, 1f))

            val amount = column().apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }
            add(amount, label(if (!record.draft || record.cost > 0.0) fmt("¥%.2f", record.cost)
                else "花费未填", 14f, bookkeepingFuel, true).apply { gravity = Gravity.END })
            add(amount, label("›", 22f, Color.rgb(168, 175, 186)).apply { gravity = Gravity.END }, 2)
            row.addView(amount, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(10) })
            add(listCard, row, 9)
        }
        add(body, label("加油记录保存在手机本机，不写入仪表，也不会影响主页使用仪表 lifetime 数据计算的续航。", 11f, muted), 18)
        if (!fuelLoaded && !fuelLoading) loadFuelRecords()
    }

    private fun expenseDeviceId(): String = state.dataDeviceId.ifBlank { "local" }

    private fun renderMaintenanceSection(body: LinearLayout) {
        renderNextMaintenance(body)
        add(body, primaryBookkeepingAction("＋  记录保养", bookkeepingMaintenance) {
            editExpenseRecord(null, ExpenseCategory.MAINTENANCE)
        }, 16)
        add(body, button("＋  记录维修") { editExpenseRecord(null, ExpenseCategory.MAINTENANCE, true) }, 8)
        val maintenance = expenseRecords.filter { it.isMaintenance }
        val year = accountingYear
        val yearRecords = maintenance.filter { LocalDate.ofEpochDay(it.dateEpochDay).year == year }
        val overview = card(body, "保养/维修概览")
        addMetricPair(overview,
            bookkeepingMetric("$year 年保养/维修花费", fmt("¥%.2f", yearRecords.sumOf { it.amount }),
                bookkeepingMaintenance),
            bookkeepingMetric("累计保养记录", "${maintenance.size} 笔", ink))

        val currentKm = if (state.odometerDisplayEnabled)
            currentMileageEstimate().distanceM / 1000.0 else null
        val dueStates = calculateMaintenanceDueStates(maintenance, currentKm, LocalDate.now()).filter { it.kind in vehicleMaintenanceKinds() }
        val tireKinds = setOf(MaintenanceServiceKind.TIRE_REPLACEMENT)
        val projects = dueStates.filter { it.kind !in tireKinds }
        val tires = dueStates.filter { it.kind in tireKinds }
        addMaintenanceTrackingCard(body, "保养项目跟踪", projects)
        addMaintenanceTrackingCard(body, "轮胎寿命", tires)
        add(overview, label(fmt("保养 ¥%.2f   ·   维修 ¥%.2f", yearRecords.filter { !it.isRepair }.sumOf { it.amount },
            yearRecords.filter { it.isRepair }.sumOf { it.amount }), 12f, muted), 8)
        add(body, button("筛选：" + listOf("全部", "保养", "维修")[maintenanceFilter]) {
            AlertDialog.Builder(this).setTitle("历史记录").setItems(arrayOf("全部", "保养", "维修")) { _, which ->
                maintenanceFilter = which; showTab(2)
            }.show()
        }, 12)
        val list = card(body, "保养/维修历史")
        renderExpenseList(list, maintenance.filter { maintenanceFilter == 0 || it.isRepair == (maintenanceFilter == 2) }, "还没有记录")
    }

    private fun addMaintenanceTrackingCard(body: LinearLayout, title: String, items: List<MaintenanceDueState>) {
        val overdue = items.count { it.status == MaintenanceDueStatus.OVERDUE }
        val dueSoon = items.count { it.status == MaintenanceDueStatus.DUE_SOON }
        val missingKm = items.count { it.status == MaintenanceDueStatus.MISSING_ODOMETER }
        val schedule = card(body, title)
        val tire = items.singleOrNull()?.takeIf { it.kind == MaintenanceServiceKind.TIRE_REPLACEMENT }
        val nextDate = items.mapNotNull { it.dueDate }.minOrNull()
        val summary = if (tire != null) tire.kmSinceService?.takeIf { it >= 0 }?.let {
            fmt("本轮胎已行驶 %.0f km",it)
        } ?: "本轮胎已行驶里程待补充" else when {
            overdue > 0 -> "$overdue 项已到或超期"
            dueSoon > 0 -> "$dueSoon 项即将到期"
            nextDate != null -> "下次保养：$nextDate"
            else -> "下次保养时间待补充"
        }
        add(schedule,label(summary,18f,if(overdue>0 || dueSoon>0) bookkeepingMaintenance else ink,true),9)
        if(tire != null && (overdue>0 || dueSoon>0)) add(schedule,label(if(overdue>0) "轮胎更换已到或超期" else "轮胎更换即将到期",12f,bookkeepingMaintenance,true),5)
        if(missingKm>0) add(schedule,label("$missingKm 项缺里程",12f,muted),5)
        items.forEach { addMaintenanceDueRow(schedule, it) }
    }

    private fun addMaintenanceDueRow(parent: LinearLayout, state: MaintenanceDueState) {
        val isTire = state.kind == MaintenanceServiceKind.TIRE_REPLACEMENT
        val initialFromZero = state.lastRecord == null && state.dueOdometerKm != null
        val color = when (state.status) {
            MaintenanceDueStatus.OVERDUE -> Color.rgb(198, 48, 75)
            MaintenanceDueStatus.DUE_SOON -> Color.rgb(224, 132, 38)
            MaintenanceDueStatus.MISSING_ODOMETER -> Color.rgb(224, 132, 38)
            MaintenanceDueStatus.OK -> Color.rgb(43, 139, 111)
            MaintenanceDueStatus.TRACKED -> bookkeepingMaintenance
            MaintenanceDueStatus.UNTRACKED -> Color.rgb(126, 134, 148)
        }
        val statusText = when {
            initialFromZero && state.status == MaintenanceDueStatus.OVERDUE -> "首次已到"
            initialFromZero && state.status == MaintenanceDueStatus.DUE_SOON -> "首次将到"
            initialFromZero && state.status == MaintenanceDueStatus.OK -> "首次计划"
            state.status == MaintenanceDueStatus.OVERDUE -> "已超期"
            state.status == MaintenanceDueStatus.DUE_SOON -> "即将到期"
            state.status == MaintenanceDueStatus.MISSING_ODOMETER -> "缺里程"
            state.status == MaintenanceDueStatus.OK -> "正常"
            state.status == MaintenanceDueStatus.TRACKED -> "已跟踪"
            else -> "未跟踪"
        }
        val item = column().apply {
            background = rounded(Color.rgb(247, 248, 251), 15)
            setPadding(dp(13), dp(12), dp(13), dp(12))
        }
        val heading = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titles = column()
        add(titles, label(state.kind.title, 14f, ink, true))
        add(titles, label("${state.kind.action} · ${state.kind.intervalLabel()}", 10f, muted), 3)
        heading.addView(titles, LinearLayout.LayoutParams(0, -2, 1f))
        heading.addView(label(statusText, 10f, color, true).apply {
            gravity = Gravity.CENTER
            background = rounded(soften(color), 11)
            setPadding(dp(9), dp(5), dp(9), dp(5))
        })
        add(item, heading)
        if (state.lastRecord == null) {
            if (state.dueOdometerKm != null && state.kmRemaining != null) {
                val timing = when {
                    state.kmRemaining < 0.0 -> if (isTire) "超出 ${fmt("%.0f km", -state.kmRemaining)}" else "已超过首次阈值 ${fmt("%.0f km", -state.kmRemaining)}"
                    state.kmRemaining == 0.0 -> if (isTire) "已到期" else "已到首次保养阈值"
                    else -> if (isTire) "剩余 ${fmt("%.0f km", state.kmRemaining)}" else "距首次保养还剩 ${fmt("%.0f km", state.kmRemaining)}"
                }
                add(item, label(timing, 12f, color, true), 8)
                if (!isTire) add(item, label("从 0 km 起算 · 首次阈值 ${fmt("%.0f km", state.dueOdometerKm)}",
                    10f, muted), 4)
                val progress = ((state.dueOdometerKm - state.kmRemaining) /
                    state.dueOdometerKm.coerceAtLeast(1.0)).coerceIn(0.0, 1.0)
                add(item, ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                    max = 1000
                    this.progress = (progress * 1000).roundToInt()
                    progressTintList = android.content.res.ColorStateList.valueOf(color)
                    progressBackgroundTintList = android.content.res.ColorStateList.valueOf(Color.rgb(226, 231, 237))
                }, 7)
            } else {
                add(item, label(if (isTire) "里程未显示" else "开启里程显示后，将从 0 km 计算首次保养阈值", 11f, muted), 8)
            }
        } else {
            val timing = buildList {
                state.daysRemaining?.let {
                    add(when {
                        it < 0 -> "超期 ${-it} 天"
                        it == 0L -> "今天到期"
                        else -> "剩余 $it 天"
                    })
                }
                state.kmRemaining?.let {
                    add(if (it < 0.0) "超出 ${fmt("%.0f km", -it)}" else "剩余 ${fmt("%.0f km", it)}")
                }
            }.joinToString("  ·  ").ifBlank {
                if (state.status == MaintenanceDueStatus.MISSING_ODOMETER) "已记录，需要补充当时里程" else "已记录"
            }
            add(item, label(timing, 12f, color, true), 8)
            val lastDate = LocalDate.ofEpochDay(state.lastRecord.dateEpochDay)
            val due = buildString {
                append("上次 $lastDate")
                state.lastRecord.odometerKm?.let { append(" · ${fmt("%.0f km", it)}") }
                state.dueDate?.let { append("    预计 $it") }
                state.dueOdometerKm?.let { append(" / ${fmt("%.0f km", it)}") }
            }
            add(item, label(due, 10f, muted), 4)
            val totalDays = state.dueDate?.let { ChronoUnit.DAYS.between(lastDate, it).coerceAtLeast(1) }
            val dateProgress = if (totalDays != null && state.daysRemaining != null)
                ((totalDays - state.daysRemaining).toDouble() / totalDays).coerceIn(0.0, 1.0) else 0.0
            val intervalKm = state.kind.intervalKm?.toDouble()
            val kmProgress = if (state.kmRemaining != null && intervalKm != null)
                ((intervalKm - state.kmRemaining) / intervalKm).coerceIn(0.0, 1.0) else 0.0
            add(item, ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 1000
                progress = (maxOf(dateProgress, kmProgress) * 1000).roundToInt()
                progressTintList = android.content.res.ColorStateList.valueOf(color)
                progressBackgroundTintList = android.content.res.ColorStateList.valueOf(Color.rgb(226, 231, 237))
            }, 7)
        }
        if (state.kind == MaintenanceServiceKind.TIRE_REPLACEMENT) {
            val usage = buildList {
                state.daysSinceService?.let { add(if (it >= 0) "已使用 $it 天" else "更换日期晚于今天，请核对") }
                state.kmSinceService?.let {
                    add(if (it >= 0.0) "${if (state.lastRecord == null) "已行驶" else "更换后已行驶"} ${fmt("%.0f km", it)}"
                        else "当前里程小于更换时里程，请核对")
                }
            }.joinToString(" · ")
            if (usage.isNotBlank()) add(item, label(usage, 11f, muted), 5)
        }
        add(parent, item, 9)
    }

    private fun renderDailyExpenseSection(body: LinearLayout) {
        add(body, primaryBookkeepingAction("＋  记录日常花费", bookkeepingDaily) {
            editExpenseRecord(null, ExpenseCategory.DAILY)
        }, 16)
        add(body, button("收入记录 ›") { dailyIncome = true; renderIncomeDialog() }, 8)
        add(body, button("资产清单与完整历史 ›") { showingAccountingAssets=true; showTab(2) }, 6)
        val daily = expenseRecords.filter { !it.income && !it.isMaintenance && !it.isAssetExit }
        val currentMonth = YearMonth.of(accountingYear,accountingMonth)
        val monthRecords = daily.filter {
            YearMonth.from(LocalDate.ofEpochDay(it.dateEpochDay)) == currentMonth
        }
        val monthTotal = monthRecords.sumOf { it.amount }
        val year = currentMonth.year
        val yearRecords = daily.filter { LocalDate.ofEpochDay(it.dateEpochDay).year == year }
        val yearTotal = yearRecords.sumOf { it.amount }
        val summary = card(body, "${accountingMonth} 月概览")
        addMetricPair(summary,
            bookkeepingMetric("${accountingMonth} 月日常花费", fmt("¥%.2f", monthTotal), bookkeepingDaily),
            bookkeepingMetric("$year 年日常花费", fmt("¥%.2f", yearTotal), ink,
                "${yearRecords.size} 笔记录"))
        add(summary, label("停车、通行、车辆洗护、配件用品、保险、证件手续、年审、违章及其他；维修统一在保养/维修中记录。", 12f, muted), 7)

        val slices = DailyExpenseKind.entries.map { kind ->
            DailyExpenseSlice(kind.title,
                yearRecords.filter { DailyExpenseKind.fromTitle(it.title) == kind }.sumOf { it.amount },
                dailyExpenseColor(kind))
        }
        val breakdown = card(body, "$year 年小类花费")
        add(breakdown, DailyExpenseBreakdownView(this).apply { submit(slices) }, 6)
        DailyExpenseKind.entries.forEachIndexed { index, kind ->
            val records = yearRecords.filter { DailyExpenseKind.fromTitle(it.title) == kind }
            val amount = records.sumOf { it.amount }
            val percent = if (yearTotal > 0.0) amount / yearTotal else 0.0
            val color = dailyExpenseColor(kind)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            row.addView(ImageView(this).apply {
                setImageResource(kind.iconRes)
                imageTintList = android.content.res.ColorStateList.valueOf(color)
                contentDescription = kind.title
            }, LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(8) })
            row.addView(label("${kind.title}  ·  ${records.size} 笔", 12f, ink, true),
                LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(label("${fmt("¥%.2f", amount)}  ·  ${(percent * 100).roundToInt()}%",
                12f, color, true))
            add(breakdown, row, if (index == 0) 7 else 11)
            add(breakdown, ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 1000
                progress = (percent * 1000).roundToInt()
                progressTintList = android.content.res.ColorStateList.valueOf(color)
                progressBackgroundTintList = android.content.res.ColorStateList.valueOf(Color.rgb(232, 236, 241))
            }, 3)
        }
        val list = card(body, "最近记录")
        renderExpenseList(list, daily, "还没有日常花费记录")
    }

    private fun renderExpenseList(parent: LinearLayout, allRecords: List<ExpenseRecord>, empty: String,
        filterYear: Boolean = true, onRecordClick: ((ExpenseRecord) -> Unit)? = null) {
        val records=allRecords.filter { !filterYear || inAccountingYear(it.dateEpochDay) }
        if (!expenseLoaded || expenseLoading) {
            add(parent, label("正在读取…", 13f, muted), 10)
            return
        }
        if (records.isEmpty()) {
            bookkeepingEmpty(parent, empty, "点击上方按钮添加第一条记录")
            return
        }
        records.forEachIndexed { index, record ->
            val kind = record.takeIf { it.category == ExpenseCategory.DAILY }
                ?.let { DailyExpenseKind.fromTitle(it.title) }
            val color = kind?.let(::dailyExpenseColor) ?: bookkeepingMaintenance
            val iconRes = kind?.iconRes ?: R.drawable.ic_expense_accessory
            val date = LocalDate.ofEpochDay(record.dateEpochDay)
            val month = YearMonth.from(date)
            val previousMonth = records.getOrNull(index - 1)?.let {
                YearMonth.from(LocalDate.ofEpochDay(it.dateEpochDay))
            }
            if (month != previousMonth) {
                val monthGroup = records.filter {
                    YearMonth.from(LocalDate.ofEpochDay(it.dateEpochDay)) == month
                }
                val activeGroup=monthGroup.filter { row -> !row.isAssetEvent || expenseRecords.any { it.transferId==row.transferId } }
                bookkeepingMonthDivider(parent, month, monthGroup.size,
                    activeGroup.sumOf { it.amount },
                    if (record.category == ExpenseCategory.DAILY) bookkeepingDaily
                    else bookkeepingMaintenance,
                    index == 0,
                    if(monthGroup.any { it.isAssetEvent }) fmt("有效净支出 ¥%.2f",activeGroup.sumOf { if(it.income) -it.amount else it.amount })
                    else if(monthGroup.any { it.income } && monthGroup.any { !it.income })
                        fmt("净支出 ¥%.2f",activeGroup.sumOf { if(it.income) -it.amount else it.amount }) else null)
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = rounded(Color.rgb(247, 248, 251), 16)
                setPadding(dp(12), dp(12), dp(12), dp(12))
                isClickable = true
                isFocusable = true
                setOnClickListener { if(onRecordClick != null) onRecordClick(record) else if(record.isAssetEvent) viewAssetEvent(record) else editExpenseRecord(record, if (record.isMaintenance) ExpenseCategory.MAINTENANCE else record.category, record.isRepair) }
            }
            val dateBadge = column().apply {
                gravity = Gravity.CENTER
                background = rounded(soften(color), 13)
                setPadding(dp(8), dp(7), dp(8), dp(7))
            }
            add(dateBadge, label("${date.monthValue}月", 10f, color, true).apply {
                gravity = Gravity.CENTER
            })
            add(dateBadge, label(date.dayOfMonth.toString(), 19f, color, true).apply {
                gravity = Gravity.CENTER
            }, 1)
            row.addView(dateBadge, LinearLayout.LayoutParams(dp(50), -2).apply { marginEnd = dp(12) })
            val details = column()
            val titleRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            titleRow.addView(ImageView(this).apply {
                setImageResource(iconRes)
                imageTintList = android.content.res.ColorStateList.valueOf(color)
                contentDescription = record.title
            }, LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(7) })
            val heading = if(record.isAssetEvent)
                (if(record.isAssetCancellation) "撤销" else if(record.isAsset) "登记" else if(record.income) "出售" else "移除") + " · " + assetLabel(record) +
                    (if(assetHistoryRecords.any { it.isAssetCancellation && it.assetRef==record.transferId }) "（已撤销）" else "")
            else if (record.category == ExpenseCategory.MAINTENANCE)
                record.resolvedMaintenanceType().title else record.title
            titleRow.addView(label(heading, 14f, ink, true), LinearLayout.LayoutParams(0, -2, 1f))
            add(details, titleRow)
            if (record.category == ExpenseCategory.MAINTENANCE) {
                add(details, label(record.title, 12f, muted), 4)
            }
            val detailText = buildString {
                record.odometerKm?.let { append(fmt("%.1f km", it)) }
                if (record.note.isNotBlank()) {
                    if (isNotEmpty()) append("  ·  ")
                    append(record.note)
                }
            }
            val subtitle = listOf(record.itemName, record.party, detailText).filter { it.isNotBlank() }.joinToString(" · ")
            if (subtitle.isNotBlank()) add(details, label(subtitle, 11f, muted), 4)
            row.addView(details, LinearLayout.LayoutParams(0, -2, 1f))
            val amount = column().apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }
            add(amount, label((if (record.income) "+" else "") + fmt("¥%.2f", record.amount), 15f, color, true).apply {
                gravity = Gravity.END
            })
            add(amount, label("›", 22f, Color.rgb(168, 175, 186)).apply { gravity = Gravity.END }, 2)
            row.addView(amount, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(10) })
            add(parent, row, 9)
        }
    }

    private fun expenseSummariesFor(months: List<YearMonth>): List<MonthlyExpenseSummary> =
        months.map { month ->
            val fuel = fuelRecords.filter { it.cost > 0.0 && YearMonth.from(LocalDate.ofEpochDay(it.dateEpochDay)) == month }
                .sumOf { it.cost }
            summarizeExpenseMonth(month,fuel,expenseRecords,refinedAccounting)
        }

    private fun monthlyExpenseSummaries(): List<MonthlyExpenseSummary> {
        val now = YearMonth.of(accountingYear,12)
        return expenseSummariesFor((11 downTo 0).map { now.minusMonths(it.toLong()) })
    }

    private fun allMonthlyExpenseSummaries(): List<MonthlyExpenseSummary> {
        val recordedMonths = buildList {
            fuelRecords.forEach { add(YearMonth.from(LocalDate.ofEpochDay(it.dateEpochDay))) }
            expenseRecords.forEach { add(YearMonth.from(LocalDate.ofEpochDay(it.dateEpochDay))) }
        }
        val first = recordedMonths.minOrNull() ?: return emptyList()
        val last = maxOf(YearMonth.now(), recordedMonths.maxOrNull() ?: first)
        val count = ChronoUnit.MONTHS.between(first, last).toInt().coerceAtLeast(0)
        return expenseSummariesFor((0..count).map { first.plusMonths(it.toLong()) })
    }

    private fun renderExpenseStatistics(body: LinearLayout) {
        val months = monthlyExpenseSummaries()
        val allMonths = allMonthlyExpenseSummaries().filter { it.month.year==accountingYear }
        val current = months.firstOrNull { it.month.monthValue==accountingMonth } ?: MonthlyExpenseSummary(YearMonth.of(accountingYear,accountingMonth), 0.0, 0.0, 0.0)
        val year = accountingYear
        val annual = months.filter { it.month.year == year }
        val annualFuel = annual.sumOf { it.fuel }
        val annualMaintenance = annual.sumOf { it.maintenance }
        val annualDaily = annual.sumOf { it.daily }
        val annualAssets = annual.sumOf { it.assets }
        val annualIncome = annual.sumOf { it.income }
        val annualTotal = annual.sumOf { it.total }
        val annualNet = annualTotal - annualIncome

        val overview = column().apply {
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.rgb(82, 88, 164), Color.rgb(109, 82, 159))).apply {
                cornerRadius = dp(22).toFloat()
            }
            setPadding(dp(20), dp(18), dp(20), dp(19))
            elevation = dp(2).toFloat()
        }
        add(overview, label("${accountingMonth} 月净支出", 12f, Color.rgb(224, 225, 246), true))
        add(overview, label(fmt("¥%.2f", current.netExpense), 31f, Color.WHITE, true), 6)
        add(overview, label(fmt("%d 年净支出  ¥%.2f", year, annualNet), 14f,
            Color.rgb(239, 236, 250), true), 8)
        add(overview,label(fmt("${accountingMonth} 月支出 ¥%.2f · 收入 ¥%.2f",current.total,current.income),11f,Color.WHITE),6)
        add(overview,label(fmt("全年支出 ¥%.2f · 收入 ¥%.2f",annualTotal,annualIncome),11f,Color.rgb(211,208,237)),5)
        add(body, overview, 16)

        val chartCard = card(body, "月度支出构成")
        chartCard.addView(BookkeepingChartView(this).apply { submit(months) },
            LinearLayout.LayoutParams(-1, dp(220)).apply { topMargin = dp(10) })
        val legend = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        (listOf("加油" to bookkeepingFuel, (if (refinedAccounting) "固定开销" else "保养/维修") to bookkeepingMaintenance,
            "日常" to bookkeepingDaily) + if(refinedAccounting) listOf("资产" to bookkeepingStats) else emptyList()).forEachIndexed { index, (title, color) ->
            legend.addView(label("●  $title", 11f, color, true), LinearLayout.LayoutParams(-2, -2).apply {
                if (index > 0) marginStart = dp(18)
            })
        }
        add(chartCard, legend, 6)

        val breakdown = card(body, "$year 年分类构成")
        fun categoryRow(title: String, amount: Double, color: Int) {
            val percentage = if (annualTotal <= 0.0) 0 else (amount / annualTotal * 100).roundToInt()
            val header = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            header.addView(label("●  $title", 13f, color, true), LinearLayout.LayoutParams(0, -2, 1f))
            header.addView(label("${fmt("¥%.2f", amount)}  ·  $percentage%", 13f, ink, true))
            add(breakdown, header, 12)
            add(breakdown, ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 1000
                progress = if (annualTotal <= 0.0) 0 else (amount / annualTotal * 1000).roundToInt()
                progressTintList = android.content.res.ColorStateList.valueOf(color)
                progressBackgroundTintList = android.content.res.ColorStateList.valueOf(Color.rgb(232, 236, 241))
            }, 4)
        }
        categoryRow("加油", annualFuel, bookkeepingFuel)
        categoryRow((if (refinedAccounting) "固定开销" else "保养/维修"), annualMaintenance, bookkeepingMaintenance)
        categoryRow("日常", annualDaily, bookkeepingDaily)
        if(refinedAccounting) categoryRow("资产",annualAssets,bookkeepingStats)

        val monthlyDetails = card(body, "全部月度明细")
        if (allMonths.isEmpty()) {
            bookkeepingEmpty(monthlyDetails, "还没有记账记录", "添加记录后会从首个记账月份开始统计")
        }
        allMonths.asReversed().forEachIndexed { index, month ->
            val item = column().apply {
                background = rounded(if (index == 0) soften(bookkeepingStats)
                    else Color.rgb(247, 248, 251), 15)
                setPadding(dp(13), dp(12), dp(13), dp(12))
            }
            val heading = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            heading.addView(label("${month.month.year}年${month.month.monthValue}月", 14f,
                if (index == 0) bookkeepingStats else ink, true),
                LinearLayout.LayoutParams(0, -2, 1f))
            heading.addView(label(fmt("合计  ¥%.2f", month.total), 14f,
                if (index == 0) bookkeepingStats else ink, true))
            add(item, heading)
            val categories = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            (listOf(
                Triple("加油", month.fuel, bookkeepingFuel),
                Triple((if (refinedAccounting) "固定开销" else "保养/维修"), month.maintenance, bookkeepingMaintenance),
                Triple("日常", month.daily, bookkeepingDaily),
            ) + if(refinedAccounting) listOf(Triple("资产",month.assets,bookkeepingStats)) else emptyList()).forEach { (title, amount, color) ->
                val metric = column().apply {
                    gravity = Gravity.CENTER
                    add(this, label("● $title", 10f, color, true).apply { gravity = Gravity.CENTER })
                    add(this, label(fmt("¥%.2f", amount), 12f, ink, true).apply {
                        gravity = Gravity.CENTER
                    }, 3)
                }
                categories.addView(metric, LinearLayout.LayoutParams(0, -2, 1f))
            }
            add(item, categories, 9)
            add(item,label(fmt("收入 ¥%.2f · 净支出 ¥%.2f",month.income,month.netExpense),12f,ink,true),9)
            add(monthlyDetails, item, if (index == 0) 10 else 8)
        }
    }

    private fun editExpenseRecord(existing: ExpenseRecord?, category: ExpenseCategory, repair: Boolean = existing?.isRepair == true) {
        if (category != ExpenseCategory.MAINTENANCE) {
            editLedgerRecord(existing, existing?.section ?: "daily", existing?.income ?: false)
            return
        }
        var selectedDate = existing?.let { LocalDate.ofEpochDay(it.dateEpochDay) } ?: LocalDate.now()
        val form = column().apply { setPadding(dp(22), dp(4), dp(22), 0) }
        add(form, label("日期", 12f, muted, true), 10)
        val dateButton = button(selectedDate.toString()) { }
        add(form, dateButton, 4)
        dateButton.setOnClickListener {
            DatePickerDialog(this, { _, year, month, day ->
                selectedDate = LocalDate.of(year, month + 1, day)
                dateButton.text = selectedDate.toString()
            }, selectedDate.year, selectedDate.monthValue - 1, selectedDate.dayOfMonth).show()
        }
        fun field(title: String, value: String, decimal: Boolean = false): EditText {
            add(form, label(title, 12f, muted, true), 10)
            return EditText(this).apply {
                if (decimal) inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                setText(value)
                form.addView(this, LinearLayout.LayoutParams(-1, -2))
            }.refineDialogField()
        }
        val suggestedKm = if (category == ExpenseCategory.MAINTENANCE && state.odometerDisplayEnabled)
            currentMileageEstimate().distanceM / 1000.0 else null
        val odometer = if (category == ExpenseCategory.MAINTENANCE) field(
            "当时车辆里程（km；用于推荐项目和里程提醒）",
            existing?.odometerKm?.let { fmt("%.1f", it) } ?: suggestedKm?.let { fmt("%.1f", it) } ?: "", true
        ) else null
        val automaticMaintenanceKinds = if (category == ExpenseCategory.MAINTENANCE && existing == null && !repair) {
            suggestedKm?.let { recommendedMaintenanceKinds(it).filter { kind -> kind in vehicleMaintenanceKinds() }.toSet() } ?: setOf(
                MaintenanceServiceKind.ENGINE_OIL,
                MaintenanceServiceKind.ENGINE_OIL_FILTER,
                MaintenanceServiceKind.FUEL_ADDITIVE,
            )
        } else emptySet()
        val selectedMaintenanceKinds = vehicleMaintenanceKinds().map { kind ->
            existing?.takeIf { category == ExpenseCategory.MAINTENANCE }?.let { kind.matches(it.title) }
                ?: (kind in automaticMaintenanceKinds)
        }.toBooleanArray()
        val maintenanceTypeSpinner = if (category == ExpenseCategory.MAINTENANCE) {
            add(form, label("记录类型（列表标题）", 12f, muted, true), 10)
            Spinner(this).apply {
                adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_item,
                    MaintenanceRecordType.entries.map { it.title }).also {
                    it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
                }
                val initialType = existing?.resolvedMaintenanceType() ?: if (repair) MaintenanceRecordType.REPAIR else ExpenseRecord(
                    deviceId = "", dateEpochDay = selectedDate.toEpochDay(), category = category,
                    amount = 0.0, title = automaticMaintenanceKinds.joinToString("、") { it.recordTitle }
                ).resolvedMaintenanceType()
                setSelection(initialType.ordinal)
                form.addView(this, LinearLayout.LayoutParams(-1, dp(52)))
            }
        } else null
        val maintenanceSelector = if (category == ExpenseCategory.MAINTENANCE) {
            add(form, label("保养项目（可多选）", 12f, muted, true), 10)
            lateinit var selector: TextView
            fun refreshSelector() {
                val selected = vehicleMaintenanceKinds().filterIndexed { index, _ ->
                    selectedMaintenanceKinds[index]
                }
                selector.text = when {
                    selected.isEmpty() -> "选择保养项目"
                    selected.size <= 2 -> selected.joinToString("、") { it.title }
                    else -> "${selected.take(2).joinToString("、") { it.title }} 等 ${selected.size} 项"
                }
            }
            selector = button("") { }.apply {
                setOnClickListener {
                    val pending = selectedMaintenanceKinds.copyOf()
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("本次完成了哪些项目？")
                        .setMultiChoiceItems(
                            vehicleMaintenanceKinds().map { "${it.action} · ${it.title}" }.toTypedArray(),
                            pending,
                        ) { _, which, checked -> pending[which] = checked }
                        .setNegativeButton("取消", null)
                        .setPositiveButton("完成") { _, _ ->
                            pending.copyInto(selectedMaintenanceKinds)
                            refreshSelector()
                        }
                        .show()
                }
                form.addView(this, LinearLayout.LayoutParams(-1, -2))
            }
            refreshSelector()
            add(form, button("快捷：仅记录轮胎更换") {
                selectedMaintenanceKinds.fill(false)
                selectedMaintenanceKinds[vehicleMaintenanceKinds().indexOf(MaintenanceServiceKind.TIRE_REPLACEMENT)] = true
                maintenanceTypeSpinner?.setSelection(MaintenanceRecordType.TIRES.ordinal)
                refreshSelector()
            }, 5)
            add(form, button("按填写里程推荐项目") {
                val km = odometer?.text?.toString()?.trim()?.replace(',', '.')?.toDoubleOrNull()
                if (km == null || !km.isFinite() || km < 0.0) {
                    toast("请先填写有效的保养里程")
                } else {
                    val recommended = recommendedMaintenanceKinds(km).filter { it in vehicleMaintenanceKinds() }
                    selectedMaintenanceKinds.fill(false)
                    vehicleMaintenanceKinds().forEachIndexed { index, kind ->
                        selectedMaintenanceKinds[index] = kind in recommended
                    }
                    refreshSelector()
                    toast("已按 ${fmt("%.0f km", km)} 推荐，可继续手动调整")
                }
            }, 5)
            add(form, label("新记录会按当前里程自动推荐；修改里程后可重新推荐，再手动增删项目。一次保养只统计一笔金额。A保 / B保仅作分类，不强制限定项目；其他维修可取消推荐项目并填写维修内容。", 11f, muted), 5)
            selector
        } else null
        val customMaintenanceValue = existing?.takeIf { category == ExpenseCategory.MAINTENANCE }
            ?.title?.split("、")
            ?.filter { title -> MaintenanceServiceKind.fromRecordTitle(title) == null }
            ?.joinToString("、").orEmpty()
        val customMaintenanceTitle = if (category == ExpenseCategory.MAINTENANCE) {
            field("其他项目名称（可选）", customMaintenanceValue)
        } else null
        val existingDailyKind = existing?.takeIf { category == ExpenseCategory.DAILY }
            ?.let { DailyExpenseKind.matchTitle(it.title) }
        val categorySpinner = if (category == ExpenseCategory.DAILY) {
            add(form, label("花费分类", 12f, muted, true), 10)
            Spinner(this).apply {
                adapter = ArrayAdapter(
                    this@MainActivity,
                    android.R.layout.simple_spinner_item,
                    DailyExpenseKind.entries.map { it.title },
                ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
                setSelection((existingDailyKind ?: DailyExpenseKind.OTHER).ordinal)
                form.addView(this, LinearLayout.LayoutParams(-1, dp(52)))
            }
        } else null
        val serviceName = field(if (repair) "维修内容" else "项目补充说明（可选）", existing?.itemName.orEmpty())
        val serviceParty = field("门店（可选）", existing?.party.orEmpty())
        val amount = field("金额（元，可填 0）", existing?.let { fmt("%.2f", it.amount) } ?: "", true)
        val initialDetail = if (category == ExpenseCategory.DAILY && existing != null && existingDailyKind == null) {
            listOf(existing.title, existing.note).filter { it.isNotBlank() }.joinToString(" · ")
        } else existing?.note.orEmpty()
        val detail = field(if (category == ExpenseCategory.DAILY) "详细（可选）" else "备注（可选）",
            initialDetail)
        val dialog = AlertDialog.Builder(this)
            .setTitle((if (existing == null) "记录" else "编辑") + if (repair) "维修" else "保养")
            .setView(ScrollView(this).apply { addView(form) })
            .setNegativeButton("取消", null)
            .setPositiveButton("保存", null)
            .apply { if (existing != null) setNeutralButton("删除", null) }
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = if (category == ExpenseCategory.MAINTENANCE) {
                    buildList {
                        vehicleMaintenanceKinds().forEachIndexed { index, kind ->
                            if (selectedMaintenanceKinds[index]) add(kind.recordTitle)
                        }
                        customMaintenanceTitle?.text?.toString()?.trim()
                            ?.takeIf { it.isNotEmpty() }?.let(::add)
                    }.distinct().joinToString("、").ifBlank { if (repair) "维修" else "" }
                } else DailyExpenseKind.entries[
                    categorySpinner?.selectedItemPosition ?: DailyExpenseKind.OTHER.ordinal
                ].title
                val paid = amount.text.toString().replace(',', '.').toDoubleOrNull()
                val kmText = odometer?.text?.toString()?.trim().orEmpty()
                val km = kmText.takeIf { it.isNotEmpty() }?.replace(',', '.')?.toDoubleOrNull()
                if (name.isEmpty() || paid == null || !paid.isFinite() || paid < 0.0 ||
                    (kmText.isNotEmpty() && (km == null || !km.isFinite() || km < 0.0))) {
                    toast("请选择项目并填写有效金额；保养里程可留空")
                    return@setOnClickListener
                }
                saveExpenseRecord(ExpenseRecord(existing?.id ?: 0L, existing?.deviceId ?: expenseDeviceId(),
                    selectedDate.toEpochDay(), category, paid, name, detail.text.toString(), km,
                    maintenanceTypeSpinner?.let { MaintenanceRecordType.entries[it.selectedItemPosition] },
                    ledgerKind = if (repair) "repair" else existing?.ledgerKind.orEmpty(),
                    income = existing?.income ?: false, dueEpochDay = existing?.dueEpochDay,
                    startEpochDay = existing?.startEpochDay, party = serviceParty.text.toString(),
                    itemName = serviceName.text.toString()))
                dialog.dismiss()
            }
            if (existing != null) dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                AlertDialog.Builder(this).setTitle("删除这条${category.title}记录？")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("删除") { _, _ -> deleteExpenseRecord(existing) ; dialog.dismiss() }
                    .show()
            }
        }
        dialog.show()
    }

    private val fixedKinds = linkedMapOf("maintenance" to "保养/维修", "insurance" to "保险",
        "inspection" to "年审", "paperwork" to "证件手续")

    private fun renderAssets(body: LinearLayout) {
        val held = heldLedgerAssets(expenseRecords)
        add(body,primaryBookkeepingAction("＋  登记资产",bookkeepingStats) { editLedgerRecord(null,"asset") },14)
        val overview=card(body,"资产概览")
        addMetricPair(overview,bookkeepingMetric("当前持有","${held.size} 件",bookkeepingStats),
            bookkeepingMetric("登记成本",fmt("¥%.2f",held.sumOf { it.amount }),bookkeepingMaintenance))
        add(overview,label("当前清单跨年份展示；历史按上方年份筛选。登记成本不代表当前市值。",11f,muted),6)
        renderExpenseList(card(body,"持有清单"),held,"暂无持有资产",filterYear=false) { root ->
            AlertDialog.Builder(this).setTitle(assetLabel(root)).setItems(arrayOf("查看登记","出售（记录收入）","移除（不产生收入）")) { _,which ->
                when(which) { 0 -> viewAssetEvent(root); 1 -> editAssetExit(null,root,true); else -> editAssetExit(null,root,false) }
            }.setNegativeButton("取消",null).show()
        }
        val history=assetHistoryRecords.filter { it.isAssetEvent }.sortedWith(compareByDescending<ExpenseRecord> { it.dateEpochDay }.thenByDescending { it.id })
        renderExpenseList(card(body,"$accountingYear 年资产全部历史"),history,"该年暂无资产记录")
    }

    private fun viewAssetEvent(record: ExpenseRecord) {
        val cancelled=assetHistoryRecords.any { it.isAssetCancellation && it.assetRef==record.transferId }
        val action=when { record.isAssetCancellation -> "旧版撤销记录"; record.isAsset -> "资产登记"; record.income -> "出售资产"; else -> "移除资产" }
        val text=listOf(assetLabel(record),"$action · ${LocalDate.ofEpochDay(record.dateEpochDay)}",
            (if(record.income) "收入 " else "金额 ")+fmt("¥%.2f",record.amount),record.note,
            if(cancelled) "该事件已在旧版撤销；仍可选择彻底删除原记录。" else "正常出售或移除保留历史；撤销并删除会彻底删除选中的记录。").filter { it.isNotBlank() }.joinToString("\n\n")
        AlertDialog.Builder(this).setTitle(action).setMessage(text).setNegativeButton("关闭",null)
            .apply {
                if(record.isAssetCancellation) setPositiveButton("查看原记录") { _,_ ->
                    assetHistoryRecords.firstOrNull { it.transferId==record.assetRef }?.let { viewAssetEvent(it) }
                } else setPositiveButton("撤销并删除") { _,_ ->
                    if(record.isAsset && assetHistoryRecords.any { it.isAssetExit && it.assetRef==record.transferId }) {
                        toast("请先撤销并删除该资产的处置记录，再删除登记")
                    } else AlertDialog.Builder(this@MainActivity).setTitle("彻底删除这条记录？")
                        .setMessage(if(record.isAsset) "删除此登记后，资产不再持有，该笔购入支出也会删除。此操作不可撤销。"
                            else "删除这次处置及关联收入，资产恢复持有。原购买登记保留。此操作不可撤销。")
                        .setNegativeButton("取消",null).setPositiveButton("彻底删除") { _,_ -> deleteExpenseRecord(record) }.show()
                }
            }.show()
    }

    private fun assetLabel(record: ExpenseRecord): String = record.itemName.ifBlank { record.note.ifBlank { "配件用品 · ${LocalDate.ofEpochDay(record.dateEpochDay)}" } }

    private fun chooseAssetExit(root: ExpenseRecord) {
        AlertDialog.Builder(this).setTitle(assetLabel(root)).setItems(arrayOf("出售（记录收入）","移除（不产生收入）")) { _,which ->
            editAssetExit(null,root,which==0)
        }.setNegativeButton("取消",null).show()
    }

    private fun editAssetExit(existing: ExpenseRecord?, asset: ExpenseRecord? = null, sale: Boolean = existing?.income == true) {
        if(existing != null) { viewAssetEvent(existing); return }
        val root=asset ?: return
        val form=column().apply { setPadding(dp(22),dp(8),dp(22),dp(8)) }
        add(form,label(assetLabel(root),18f,ink,true),6)
        var date=LocalDate.now()
        val pick=button(date.toString()) {}
        add(form,label("处置日期",12f,muted,true),10); add(form,pick,4)
        pick.setOnClickListener { DatePickerDialog(this,{ _,y,m,d -> date=LocalDate.of(y,m+1,d); pick.text=date.toString() },date.year,date.monthValue-1,date.dayOfMonth).show() }
        fun field(title: String,value: String,decimal: Boolean=false): EditText {
            add(form,label(title,12f,muted,true),10)
            return EditText(this).apply {
                if(decimal) inputType=InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                setText(value); form.addView(this,LinearLayout.LayoutParams(-1,-2))
            }.refineDialogField()
        }
        val amount=if(sale) field("出售收入（元，可填 0）","",true) else null
        val note=field("备注（可选）","")
        val dialog=AlertDialog.Builder(this).setTitle(if(sale) "出售资产" else "移除资产")
            .setView(ScrollView(this).apply { addView(form) }).setNegativeButton("取消",null).setPositiveButton("保存",null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val paid=if(sale) amount?.text?.toString()?.replace(',','.')?.toDoubleOrNull() else 0.0
                if(paid==null || !paid.isFinite() || paid<0 || paid>1e12) { amount?.error="请填写有效收入"; return@setOnClickListener }
                if(date.toEpochDay()<root.dateEpochDay) { toast("请核对资产及处置日期，不能早于登记日期"); return@setOnClickListener }
                val base=ExpenseRecord(deviceId=root.deviceId,dateEpochDay=date.toEpochDay(),category=ExpenseCategory.DAILY,
                    amount=paid,title=if(sale) "配件出售" else "资产移除",ledgerKind=if(sale) "asset_sale" else "asset_retire",income=sale,
                    itemName=assetLabel(root),assetRef=root.transferId)
                saveExpenseRecord(base.copy(dateEpochDay=date.toEpochDay(),amount=paid,note=note.text.toString()))
                dialog.dismiss()
            }

        }
        dialog.show()
    }

    private fun renderAccountingPeriod(body: LinearLayout) {
        val years=(assetHistoryRecords.map { LocalDate.ofEpochDay(it.dateEpochDay).year } +
            fuelRecords.map { LocalDate.ofEpochDay(it.dateEpochDay).year } + LocalDate.now().year + accountingYear).distinct().sortedDescending()
        val row=LinearLayout(this).apply { gravity=Gravity.CENTER_VERTICAL }
        fun periodPill(text: String, action: () -> Unit) = label(text,12f,bookkeepingStats,true).apply {
            setPadding(dp(12),dp(8),dp(12),dp(8)); background=rounded(soften(bookkeepingStats),12)
            minHeight=dp(36); gravity=Gravity.CENTER; isClickable=true; isFocusable=true; setOnClickListener { action() }
        }
        row.addView(periodPill("$accountingYear 年 ▾") {
            AlertDialog.Builder(this).setTitle("选择账本年份").setItems(years.map { "$it 年" }.toTypedArray()) { _,which -> accountingYear=years[which]; showTab(2) }.show()
        })
        row.addView(periodPill("${accountingMonth} 月 ▾") {
            AlertDialog.Builder(this).setTitle("选择账本月份").setItems((1..12).map { "$it 月" }.toTypedArray()) { _,which -> accountingMonth=which+1; showTab(2) }.show()
        },LinearLayout.LayoutParams(-2,-2).apply { marginStart=dp(8) })
        add(body,row,8)
    }

    private fun renderLedgerOverview(body: LinearLayout) {
        val row=LinearLayout(this)
        listOf(false,true).forEach { annual ->
            fun inPeriod(day: Long): Boolean { val date=LocalDate.ofEpochDay(day); return date.year==accountingYear && (annual || date.monthValue==accountingMonth) }
            val records=expenseRecords.filter { inPeriod(it.dateEpochDay) }
            val fuel = fuelRecords.filter { inPeriod(it.dateEpochDay) }.sumOf { it.cost }
            val outgoing=records.filter { !it.income }.sumOf { it.amount } + fuel
            val incoming=records.filter { it.income }.sumOf { it.amount }
            val overview=column().apply {
                setPadding(dp(10),dp(8),dp(10),dp(8)); background=rounded(Color.WHITE,18)
                isClickable=true; isFocusable=true; contentDescription=if(annual) "查看年度账本统计" else "查看月度账本统计"
                setOnClickListener { ledgerStatisticsReturn=accountingSection.coerceAtMost(3); accountingSection=accountingStatisticsIndex; showTab(2) }
            }
            add(overview,label((if(annual) "$accountingYear 年账本" else "${accountingMonth} 月账本")+"  ›",12f,bookkeepingStats,true))
            fun metric(title: String,value: Double,color: Int) {
                val line=LinearLayout(this).apply { gravity=Gravity.CENTER_VERTICAL }
                line.addView(label(title,11f,muted),LinearLayout.LayoutParams(0,-2,1f))
                line.addView(label(fmt("¥%.2f",value),13f,color,true))
                add(overview,line,2)
            }
            metric("支出",outgoing,bookkeepingMaintenance); metric("收入",incoming,bookkeepingDaily)
            metric("净支出",outgoing-incoming,ink)
            metric("非固资净支出", nonAssetNetExpense(records, fuel), ink)
            row.addView(overview,LinearLayout.LayoutParams(0,-2,1f).apply { if(annual) marginStart=dp(10) })
        }
        add(body,row,6)
        val held = heldLedgerAssets(expenseRecords)
        val assets = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12),dp(9),dp(12),dp(9))
            background = rounded(Color.WHITE,18)
        }
        assets.addView(label("固定资产",13f,ink,true), LinearLayout.LayoutParams(0,-2,1f))
        assets.addView(label("数目：${held.size}",12f,muted))
        assets.addView(label(fmt("价值：¥%.2f",held.sumOf { it.amount }),12f,ink,true),
            LinearLayout.LayoutParams(-2,-2).apply { marginStart = dp(12) })
        add(body,assets,5)
    }

    private fun renderFixedSection(body: LinearLayout) {
        if (fixedSection.isNotEmpty()) {
            if (fixedSection == "maintenance") { renderMaintenanceSection(body); return }
            val records = expenseRecords.filter { it.section == fixedSection && !it.income }
            add(body, primaryBookkeepingAction("＋  记录${fixedKinds[fixedSection]}", bookkeepingMaintenance) {
                editLedgerRecord(null, fixedSection)
            }, 14)
            val overview = card(body, fixedKinds[fixedSection] ?: "固定开销")
            add(overview, label(fmt("$accountingYear 年支出  ¥%.2f", records.filter {
                LocalDate.ofEpochDay(it.dateEpochDay).year == accountingYear }.sumOf { it.amount }), 22f, ink, true), 8)
            if (fixedSection == "inspection") {
                val registration = state.vehicleRegistration()
                settingsListGroup(body, listOf(settingsListRow(SettingsIconView.Icon.VEHICLE, "初次注册日期",
                    registration?.registeredDay?.let { LocalDate.ofEpochDay(it).toString() } ?: "设置后自动估计年审时间",
                    bookkeepingFuel, action = { editVehicleRegistration() })))
            }
            if (fixedSection in setOf("insurance", "inspection")) {
                renderDeadlineTracking(body, records, false)
            }
            renderExpenseList(card(body, "历史记录"), records, "还没有记录")
            return
        }
        val year = accountingYear
        val overview = card(body, "固定开销")
        add(overview, label(fmt("%d 年累计  ¥%.2f", year, expenseRecords.filter {
            it.section in fixedKinds.keys && !it.income && LocalDate.ofEpochDay(it.dateEpochDay).year == year }.sumOf { it.amount }), 22f, ink, true), 8)
        val colors = listOf(bookkeepingMaintenance, bookkeepingStats, bookkeepingFuel, bookkeepingDaily, bookkeepingMaintenance)
        fixedKinds.entries.toList().chunked(2).forEach { entries ->
            val row = LinearLayout(this)
            entries.forEach { entry ->
                val index = fixedKinds.keys.indexOf(entry.key)
                val tile = column().apply {
                    setPadding(dp(13),dp(10),dp(13),dp(10)); background=rounded(Color.WHITE,20)
                    isClickable=true; isFocusable=true
                    setOnClickListener { fixedSection=entry.key; showTab(2) }
                }
                val records=expenseRecords.filter { it.section==entry.key && !it.income }
                add(tile,label(entry.value + "  ›",14f,colors[index],true))
                add(tile,label(fmt("¥%.2f",records.filter { LocalDate.ofEpochDay(it.dateEpochDay).year==year }.sumOf { it.amount }),17f,ink,true),5)
                add(tile,label("$year 年 · ${records.count { inAccountingYear(it.dateEpochDay) }} 笔",11f,muted),4)
                row.addView(tile,LinearLayout.LayoutParams(0,-2,1f).apply { if(row.childCount>0) marginStart=dp(10) })
            }
            add(body,row,7)
        }
        renderDeadlineTracking(body, expenseRecords.filter { it.section in setOf("insurance", "inspection") }, true)
        renderExpenseList(card(body, "最近记录"), expenseRecords.filter { it.section in fixedKinds.keys && inAccountingYear(it.dateEpochDay) }.take(8), "还没有固定开销")
    }

    private fun renderDeadlineTracking(body: LinearLayout, records: List<ExpenseRecord>, compact: Boolean) {
        val panel = card(body, if (compact) "待办与到期" else "到期跟踪")
        val latest = deadlineTracks(records.map {
            if (it.deviceId == "local") it.copy(deviceId = expenseDeviceId()) else it
        }, LocalDate.now(), if (compact || fixedSection == "inspection")
            state.vehicleRegistrations().filterKeys { it == expenseDeviceId() } else emptyMap())
        if (latest.isEmpty()) add(panel, label("尚未设置 · 可记录费用为 0 的办理事项并设置下次日期", 12f, muted), 9)
        latest.forEach { track ->
            // Resolve the original row so editing a pre-binding record preserves its device identity.
            val record = records.firstOrNull { it.id == track.record.id &&
                (it.deviceId == track.record.deviceId || it.deviceId == "local") } ?: track.record
            val days = track.dueDay?.minus(LocalDate.now().toEpochDay())
            val status = track.status
            val color = when { days == null -> muted; days < 0 -> Color.rgb(198,48,75)
                days <= 30 -> Color.rgb(224,132,38); else -> bookkeepingDaily }
            val row = column().apply {
                setPadding(dp(14), dp(12), dp(14), dp(12)); background = rounded(soften(color), 15)
                setOnClickListener {
                    if (track.fromVehicleInfo) editVehicleRegistration() else editLedgerRecord(record, record.section)
                }
            }
            add(row, label(listOf(fixedKinds[record.section].orEmpty(), record.itemName).filter { it.isNotBlank() }.joinToString(" · "), 14f, ink, true))
            add(row, label(status, 22f, color, true), 6)
            track.dueDay?.let { add(row, label((if (record.section == "insurance") "本保单保障到期 " else "检验 / 办理有效期止 ") + LocalDate.ofEpochDay(it), 12f, muted), 6) }
            if (track.detail.isNotBlank()) add(row, label(track.detail, 11f, muted), 6)
            val start = record.startEpochDay.takeIf { record.section != "inspection" }
            val due = track.dueDay
            if (start != null && due != null && due > start) add(row, ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 1000; progress = ((LocalDate.now().toEpochDay() - start).toDouble() / (due - start) * 1000).toInt().coerceIn(0,1000)
                progressTintList = android.content.res.ColorStateList.valueOf(color)
            }, 8)
            add(row, button(if (record.section == "insurance") "记录续保" else "已办结 · 更新有效期") {
                if (track.fromVehicleInfo) editVehicleRegistration(completed = true)
                else editLedgerRecord(null, record.section, template = record)
            }, 8)
            add(panel, row, 10)
        }
    }

    private fun renderRefinedDaily(body: LinearLayout) {
        val switches=LinearLayout(this).apply { setPadding(dp(4),dp(4),dp(4),dp(4)); background=rounded(Color.rgb(232,235,241),18) }
        listOf("支出","收入").forEachIndexed { i,title ->
            val selected=dailyIncome==(i==1)
            switches.addView(label(title,13f,if(selected) Color.WHITE else muted,true).apply {
                gravity=Gravity.CENTER; minHeight=dp(42); background=if(selected) rounded(bookkeepingDaily,14) else null
                setOnClickListener { dailyIncome=i==1; showTab(2) }
            },LinearLayout.LayoutParams(0,dp(42),1f))
        }
        add(body,switches,14)
        add(body, primaryBookkeepingAction(if (dailyIncome) "＋  记录收入" else "＋  记录支出", bookkeepingDaily) {
            editLedgerRecord(null, "daily", dailyIncome)
        }, 12)
        val records = expenseRecords.filter { if (dailyIncome) it.income else !it.income && !it.isFixed }
        renderDailyBreakdown(body, records, dailyIncome)
        renderExpenseList(card(body, if (dailyIncome) "收入记录" else "日常支出"), records, "还没有记录")
    }

    private fun renderDailyBreakdown(body: LinearLayout, records: List<ExpenseRecord>, income: Boolean) {
        val year=accountingYear
        val annual=records.filter { LocalDate.ofEpochDay(it.dateEpochDay).year==year }
        val colors=listOf(bookkeepingDaily,bookkeepingFuel,bookkeepingMaintenance,bookkeepingStats,
            Color.rgb(211,139,64),Color.rgb(123,147,87),Color.rgb(133,122,162))
        val grouped=annual.groupBy { it.title }
        val ordered=if(income) (listOf("他人付款","报销","补贴","保险赔付","配件出售","其他收入")+grouped.keys).distinct()
            else grouped.keys.toList()
        val slices=ordered.mapIndexed { i,title -> DailyExpenseSlice(title,grouped[title].orEmpty().sumOf { it.amount },colors[i%colors.size]) }
        val panel=card(body,"$year 年"+if(income) "收入构成" else "日常支出构成")
        panel.addView(DailyExpenseBreakdownView(this).apply { submit(slices,if(income) "年度收入" else "年度日常") },
            LinearLayout.LayoutParams(-1,dp(184)).apply { topMargin=dp(8) })
        val total=slices.sumOf { it.amount }
        slices.filter { it.amount>0 }.forEach { slice ->
            val row=LinearLayout(this)
            row.addView(label("● ${slice.title}",12f,slice.color,true),LinearLayout.LayoutParams(0,-2,1f))
            row.addView(label(fmt("¥%.2f · %.0f%%",slice.amount,if(total>0) slice.amount/total*100 else 0.0),12f,ink,true))
            add(panel,row,9)
        }
    }

    private fun ledgerNotificationSettings() {
        content.removeAllViews(); showingLedgerNotifications=true
        val body=page("通知管理","管理系统通知权限与用车到期提醒")
        settingsBackPill(body) { showTab(3) }
        settingsSubpageHero(body,SettingsIconView.Icon.ACCOUNTING,"通知管理","年审 · 保险 · 保养",
            "按需开启，关闭后停止发送对应通知",bookkeepingMaintenance)
        val options = NotificationPreferences.read(this)
        fun toggle(key: String, title: String, detail: String, checked: Boolean) =
            settingsSwitchRow(SettingsIconView.Icon.AUTOSTART, title, detail, bookkeepingStats, checked) {
                NotificationPreferences.set(this, key, it)
                ledgerNotificationSettings()
            }
        val manager=getSystemService(android.app.NotificationManager::class.java)
        settingsListGroup(body,listOf(settingsListRow(SettingsIconView.Icon.DISPLAY,"系统通知设置",
            if(manager.areNotificationsEnabled()) "已允许通知 · 管理通知权限、声音与显示方式" else "系统通知已关闭 · 点击前往开启",
            bookkeepingStats,action={
                startActivity(Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE,packageName))
            })))
        settingsListGroup(body,listOf(
            toggle("inspection","年审提醒","年审办理窗口及到期提醒",options.inspection),
            toggle("insurance","保险提醒","保险续保及到期提醒",options.insurance),
            toggle("maintenance","保养提醒","按保养记录计算的到期提醒",options.maintenance)))
        add(body,label("分项开关控制对应提醒是否发送；接收通知还需在系统设置中允许通知。",12f,muted),8)
        val detail=card(body,"提醒规则")
        add(detail,label("到期前30、7、3天及当天在通知栏提醒。记录续保或完成保养后，根据新周期更新提醒。",13f,ink),10)
        add(detail,label("年审按车辆注册资料估计，并可用实际检验有效期校准。后台送达时间受系统通知与省电设置影响。",12f,muted),8)
    }

    private fun renderIncomeDialog() {
        showingAccountingIncome=true
        showTab(2)
    }

    private fun renderNextMaintenance(body: LinearLayout) {
        val now = LocalDate.now()
        val km = if (state.odometerDisplayEnabled) currentMileageEstimate().distanceM / 1000.0 else null
        val states = calculateMaintenanceDueStates(expenseRecords, km, now).filter { it.kind in vehicleMaintenanceKinds() }.filter { it.kind != MaintenanceServiceKind.TIRE_REPLACEMENT }
        val distance = states.filter { it.kmRemaining != null }.minByOrNull { it.kmRemaining!! }
        val time = states.filter { it.daysRemaining != null }.minByOrNull { it.daysRemaining!! }
        val overdue = (distance?.kmRemaining ?: 1.0) < 0 || (time?.daysRemaining ?: 1) < 0
        val soon = (distance?.kmRemaining ?: Double.MAX_VALUE) <= 1000 || (time?.daysRemaining ?: Long.MAX_VALUE) <= 30
        val color = if (overdue) Color.rgb(198,48,75) else if (soon) Color.rgb(224,132,38) else bookkeepingMaintenance
        val panel = column().apply {
            setPadding(dp(20),dp(20),dp(20),dp(20)); background = rounded(soften(color),22)
        }
        add(panel, label("距离下次保养", 14f, ink, true))
        val distanceText = distance?.kmRemaining?.let { if (it < 0) fmt("已超出 %.0f km", -it) else fmt("还剩 %.0f km", it) } ?: "里程待补充"
        val timeText = time?.dueDate?.let { date ->
            val days = ChronoUnit.DAYS.between(now, date)
            val months = if (days >= 0) ChronoUnit.MONTHS.between(now, date) else ChronoUnit.MONTHS.between(date, now)
            if (days == 0L) "今天到期" else (if (days < 0) "已超期 " else "还剩 ") +
                if (months > 0) "$months 个月" else "${kotlin.math.abs(days)} 天"
        } ?: "时间待补充"
        add(panel, label(distanceText, 29f, color, true), 10)
        add(panel, label("/  $timeText", 25f, color, true), 3)
        add(panel, label("里程或时间，以先到者为准", 12f, muted), 8)
        distance?.let { add(panel, label("里程最近：${it.kind.title} · 预计 ${fmt("%.0f km", it.dueOdometerKm ?: 0.0)}", 11f, muted), 6) }
        time?.let { add(panel, label("时间最近：${it.kind.title} · ${it.dueDate}", 11f, muted), 4) }
        if (time == null) add(panel, label("记录实际保养日期后可计算剩余时间", 11f, muted), 5)
        add(body, panel, 16)
    }

    private fun editLedgerRecord(existing: ExpenseRecord?, section: String, income: Boolean = existing?.income ?: false, template: ExpenseRecord? = null) {
        if(existing?.isAssetEvent==true) { viewAssetEvent(existing); return }
        val form = column().apply { setPadding(dp(22), dp(8), dp(22), dp(8)) }
        var fieldParent = form
        fun field(title: String, value: String, decimal: Boolean = false): EditText {
            add(fieldParent, label(title, 12f, muted, true), 10)
            return EditText(this).apply {
                if (decimal) inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                setText(value); fieldParent.addView(this, LinearLayout.LayoutParams(-1, -2))
            }.refineDialogField()
        }
        var date = existing?.dateEpochDay?.let(LocalDate::ofEpochDay) ?: LocalDate.now()
        var onAccountingDateChanged: ((LocalDate) -> Unit)? = null
        val dateButton = button(date.toString()) {}
        add(form, label("记账日期", 12f, muted, true)); add(form, dateButton, 4)
        dateButton.setOnClickListener { DatePickerDialog(this, { _, y, m, d -> date = LocalDate.of(y,m+1,d); dateButton.text = date.toString(); onAccountingDateChanged?.invoke(date) }, date.year,date.monthValue-1,date.dayOfMonth).show() }
        val refinedDailyExpense = refinedAccounting && !income && section == "daily"
        val kinds = when {
            income -> listOf("他人付款", "报销", "补贴", "保险赔付", "配件出售", "其他收入")
            refinedDailyExpense -> listOf("停车", "通行", "车辆洗护", "违章", "其他")
            else -> listOf("停车", "通行", "车辆洗护", "违章", "其他", "保险", "年审", "证件手续", "配件用品")
        }
        val initialTitle = existing?.title ?: when(section) { "insurance" -> "保险"; "inspection" -> "年审"; "paperwork" -> "证件手续"; "asset" -> "配件用品"; else -> kinds.first() }
        val assetRegistration = refinedAccounting && !income && section == "asset"
        val lockedCategory = !income && (section in fixedKinds.keys || section == "asset")
        val options = if (lockedCategory) listOf(initialTitle) else if (initialTitle in kinds) kinds else kinds + initialTitle
        add(form, label(if (income) "收入分类" else "支出分类", 12f, muted, true), 10)
        val spinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_item, options).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
            isEnabled = !lockedCategory
            setSelection(options.indexOf(initialTitle).coerceAtLeast(0)); form.addView(this, LinearLayout.LayoutParams(-1, dp(52)))
        }
        val amount = field("金额（元，可填 0）", existing?.let { fmt("%.2f", it.amount) }.orEmpty(), true)
        val note = field("备注（可选）", existing?.note.orEmpty())
        val more = column().apply { visibility = if (refinedAccounting || section in setOf("insurance", "inspection")) View.VISIBLE else View.GONE }
        if (!income && !refinedDailyExpense && !assetRegistration) add(form, button("更多信息 · 名称、门店与到期日期") { more.visibility = if (more.visibility == View.VISIBLE) View.GONE else View.VISIBLE }, 10)
        if (!income && !refinedDailyExpense && !assetRegistration) add(form, more, 4)
        fieldParent = if(assetRegistration) form else more
        val name = field(if(assetRegistration) "资产名称" else "项目名称 / 险种 / 配件名称（可选）", existing?.itemName ?: template?.itemName.orEmpty())
        fieldParent = more
        val inspection = initialTitle == "年审"
        val insurance = initialTitle == "保险"
        val dynamicInsurance = !income && !lockedCategory && !refinedDailyExpense
        val insuranceFields=column().apply { visibility=if(insurance) View.VISIBLE else View.GONE }
        add(more,insuranceFields,0)
        if (insurance || dynamicInsurance) {
            add(insuranceFields, label("默认从投保 / 保障开始日期计算一年期终止日；提前续保预填上一保单到期次日，已过期时从本次日期预填。付款日期与实际起保日期可分别修改，交强险、商业险独立追踪。", 11f, muted), 3)
            add(insuranceFields, label("交强险应及时续保，未投保不得上路；商业险按合同约定。App提前提醒不代表法定宽限期，短期保单也应按实际日期填写。", 11f, muted), 4)
            add(insuranceFields, button("交强险") { name.setText("交强险") }, 4)
            add(insuranceFields, button("商业险") { name.setText("商业险") }, 4)
        }
        val party = field("门店 / 保险公司 / 收付款对象（可选）", existing?.party ?: template?.party.orEmpty())
        val registration = state.vehicleRegistration()
        if (inspection && registration != null) add(more, label("注册资料已从车辆信息读取；当前年检以车辆信息中的有效期追踪。办结后请在车辆信息更新，费用记录单独保存。", 11f, muted), 5)
        var linkedToPayment = insurance && existing == null && (template?.dueEpochDay ?: Long.MIN_VALUE) < date.toEpochDay()
        var autoInsuranceEnd = insurance && (existing == null || existing.dueEpochDay == null ||
            (existing.startEpochDay != null && existing.dueEpochDay == annualInsuranceEnd(LocalDate.ofEpochDay(existing.startEpochDay)).toEpochDay()))
        var start = existing?.startEpochDay ?: when {
            insurance && existing == null -> insuranceRenewalStart(date, template?.dueEpochDay?.let(LocalDate::ofEpochDay)).toEpochDay()
            inspection && registration != null -> registration.registeredDay
            inspection && template?.itemName == PRIVATE_INSPECTION -> template.startEpochDay
            else -> null
        }
        var due = existing?.dueEpochDay ?: when {
            insurance && start != null -> annualInsuranceEnd(LocalDate.ofEpochDay(start!!)).toEpochDay()
            inspection && registration != null -> registration.inspectionDueDay
            else -> null
        }
        fun optionalDate(title: String, initial: Long?, update: (Long?) -> Unit): Button {
            add(insuranceFields, label(title, 12f, muted, true), 10)
            val pick = button(initial?.let { LocalDate.ofEpochDay(it).toString() } ?: "未设置") {}
            var value = initial
            pick.setOnClickListener {
                val current = runCatching { LocalDate.parse(pick.text.toString()) }.getOrNull() ?: date
                DatePickerDialog(this, { _, y, m, d -> value = LocalDate.of(y,m+1,d).toEpochDay(); update(value); pick.text = LocalDate.ofEpochDay(value!!).toString() }, current.year,current.monthValue-1,current.dayOfMonth).show()
            }
            add(insuranceFields,pick,4)
            add(insuranceFields,button("清除日期") { value = null; update(null); pick.text = "未设置" },2)
            return pick
        }
        if (insurance || dynamicInsurance) {
            var duePicker: Button? = null
            val startPick = optionalDate(if (inspection) "初次注册日期（从车辆信息读取，可核对）" else "投保 / 保障开始日期（提前续保填实际生效日）", start) {
                start = it; linkedToPayment = false
                if (autoInsuranceEnd) {
                    due = it?.let { day -> annualInsuranceEnd(LocalDate.ofEpochDay(day)).toEpochDay() }
                    duePicker?.text = due?.let { day -> LocalDate.ofEpochDay(day).toString() } ?: "未设置"
                }
            }
            val duePick = optionalDate(if (inspection) "交管12123检验有效期止（选该月任一天，按月末追踪）" else "本保单保障终止日期（自动预填，可按保单修改）", due) {
                due = it; autoInsuranceEnd = false
            }
            duePicker = duePick
            if (insurance || dynamicInsurance) {
                add(insuranceFields, button("按开始日期自动计算一年期终止日") {
                    start = start ?: date.toEpochDay(); autoInsuranceEnd = true
                    due = annualInsuranceEnd(LocalDate.ofEpochDay(start!!)).toEpochDay()
                    startPick.text = LocalDate.ofEpochDay(start!!).toString(); duePick.text = LocalDate.ofEpochDay(due!!).toString()
                }, 4)
                add(insuranceFields, label("终止日默认按开始日加1个日历年再减1天；短期、特殊保单请直接修改终止日期，具体起止时刻以保单为准。", 11f, muted), 5)
                onAccountingDateChanged = { payment ->
                    if (linkedToPayment && options[spinner.selectedItemPosition]=="保险") {
                        val begin = insuranceRenewalStart(payment, template?.dueEpochDay?.let(LocalDate::ofEpochDay))
                        start = begin.toEpochDay(); startPick.text = begin.toString()
                        if (autoInsuranceEnd) { due = annualInsuranceEnd(begin).toEpochDay(); duePick.text = LocalDate.ofEpochDay(due!!).toString() }
                    }
                }
            }
            if (inspection) {
                add(insuranceFields, label("第2/4/8年免上线领标，第6/10年上线，10年后每年上线。有效期优先；逾期不会自动跳至下一周期。办理窗口包含到期当月共3个月，领标仍需有效交强险及车船税凭证。", 11f, muted), 6)
                if (template?.dueEpochDay != null) add(insuranceFields, button("按已办结周期填入下次日期参考值") {
                    val registered = start?.let(LocalDate::ofEpochDay)
                    val next = if (name.text.toString() == PRIVATE_INSPECTION && registered != null)
                        nextInspectionDue(registered, LocalDate.ofEpochDay(template.dueEpochDay)) else null
                    if (next == null) toast("先确认适用常规规则并填写初次注册日期；特殊周期请手填")
                    else { due = next.toEpochDay(); duePick.text = next.toString() }
                }, 4)
                add(insuranceFields, label("记录费用不等于已完成年检；请在办结后核对并更新交管12123显示的新有效期。", 11f, muted), 6)
            }
            if(dynamicInsurance) {
                fun refreshInsuranceFields() {
                    val selected=options[spinner.selectedItemPosition]=="保险"
                    insuranceFields.visibility=if(selected) View.VISIBLE else View.GONE
                    if(selected) {
                        more.visibility=View.VISIBLE
                        if(start==null) {
                            start=date.toEpochDay(); due=annualInsuranceEnd(date).toEpochDay()
                            autoInsuranceEnd=true; linkedToPayment=true
                        }
                        startPick.text=start?.let { LocalDate.ofEpochDay(it).toString() } ?: "未设置"
                        duePick.text=due?.let { LocalDate.ofEpochDay(it).toString() } ?: "未设置"
                    } else {
                        start=existing?.startEpochDay; due=existing?.dueEpochDay
                        autoInsuranceEnd=false; linkedToPayment=false
                    }
                }
                spinner.onItemSelectedListener=object: android.widget.AdapterView.OnItemSelectedListener {
                    override fun onItemSelected(parent: android.widget.AdapterView<*>?,view: View?,position: Int,id: Long) { refreshInsuranceFields() }
                    override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
                }
                refreshInsuranceFields()
            }
        }
        val dialog = AlertDialog.Builder(this).setTitle((if (existing == null) "记录" else "编辑") + if (income) "收入" else "支出")
            .setView(ScrollView(this).apply { addView(form) }).setNegativeButton("取消",null).setPositiveButton("保存",null)
            .apply { if(existing != null) setNeutralButton("删除",null) }.create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if(assetRegistration && name.text.toString().isBlank()) { name.error="请填写资产名称"; return@setOnClickListener }
                val paid = amount.text.toString().replace(',','.').toDoubleOrNull()
                if(paid == null || !paid.isFinite() || paid < 0 || paid > 1e12) { amount.error = "请填写有效金额"; return@setOnClickListener }
                if(start != null && due != null && due!! < start!!) { toast("到期日期不能早于开始日期"); return@setOnClickListener }
                val title = options[spinner.selectedItemPosition]
                val kind = if(income) "income" else when(title) { "保险" -> "insurance"; "年审" -> "inspection"; "证件手续" -> "paperwork"; "配件用品", "车辆配件" -> "asset"; else -> "daily" }
                if (kind == "insurance" && !insurance && !dynamicInsurance && existing == null) {
                    start = start ?: date.toEpochDay()
                    due = due ?: annualInsuranceEnd(LocalDate.ofEpochDay(start!!)).toEpochDay()
                }
                if (start != null && due != null && due!! < start!!) { toast("终止日期不能早于开始日期"); return@setOnClickListener }
                if (listOfNotNull(start,due).any { it !in -36525L..47482L }) { toast("日期需在1900至2099年范围内"); return@setOnClickListener }
                if (kind == "insurance" && name.text.toString().isBlank() && existing == null) { name.error = "请选择交强险、商业险或填写其他险种"; more.visibility = View.VISIBLE; return@setOnClickListener }
                if (kind == "inspection" && name.text.toString() == PRIVATE_INSPECTION && start == null) { toast("请填写行驶证初次注册日期"); return@setOnClickListener }
                if (kind == "inspection" && start != null && start!! > LocalDate.now().toEpochDay()) { toast("初次注册日期不能在未来"); return@setOnClickListener }
                if (kind == "inspection") due = due?.let { YearMonth.from(LocalDate.ofEpochDay(it)).atEndOfMonth().toEpochDay() }
                val base = existing ?: ExpenseRecord(deviceId=template?.deviceId ?: expenseDeviceId(),dateEpochDay=date.toEpochDay(),category=ExpenseCategory.DAILY,amount=0.0,title=title)
                saveExpenseRecord(base.copy(dateEpochDay=date.toEpochDay(),amount=paid,title=title,note=note.text.toString(),ledgerKind=kind,income=income,
                    dueEpochDay=due,startEpochDay=start,party=party.text.toString(),itemName=name.text.toString()))
                dialog.dismiss()
            }
            if(existing != null) dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                AlertDialog.Builder(this).setTitle("删除这条记录？").setMessage("两个记账模式中都会删除；到期跟踪会按剩余历史重新计算。")
                    .setNegativeButton("取消",null).setPositiveButton("删除") { _,_ -> deleteExpenseRecord(existing); dialog.dismiss() }.show()
            }
        }
        dialog.show()
    }

    private fun saveExpenseRecord(record: ExpenseRecord) {
        io.execute {
            val ok = try { expenseDatabase.save(record) != -1L } catch (_: RuntimeException) { false }
            val result = if (ok) try { expenseDatabase.allForVehicle(state.dataDeviceId) } catch (_: RuntimeException) { null } else null
            runOnUiThread {
                if (!isDestroyed && result != null) {
                    expenseRecords = result; expenseLoaded = true
                    LedgerReminderJob.refresh(this)
                    if (tab == 2) showTab(2)
                } else if (!isDestroyed) toast("保存失败，请重试")
            }
        }
    }

    private fun deleteExpenseRecord(record: ExpenseRecord) {
        if(record.isAssetCancellation) { viewAssetEvent(record); return }
        if(record.isAsset && assetHistoryRecords.any { it.isAssetExit && it.assetRef==record.transferId }) {
            toast("请先撤销并删除处置记录，再删除登记"); return
        }
        io.execute {
            val ok = try { expenseDatabase.delete(record.deviceId, record.id) } catch (_: RuntimeException) { false }
            val result = if (ok) try { expenseDatabase.allForVehicle(state.dataDeviceId) } catch (_: RuntimeException) { null } else null
            runOnUiThread {
                if (!isDestroyed && result != null) {
                    expenseRecords = result; expenseLoaded = true
                    LedgerReminderJob.refresh(this)
                    if (tab == 2) showTab(2)
                } else if (!isDestroyed) toast("删除失败，请重试")
            }
        }
    }

    private fun loadExpenseRecords() {
        if (expenseLoading || isDestroyed || !::expenseDatabase.isInitialized) return
        expenseLoading = true
        val device = state.dataDeviceId
        io.execute {
            val result = try { expenseDatabase.allForVehicle(device) } catch (_: RuntimeException) { null }
            runOnUiThread {
                expenseLoading = false
                if (!isDestroyed && result != null) {
                    expenseRecords = result; expenseLoaded = true
                    LedgerReminderJob.refresh(this)
                    if (tab == 2) showTab(2)
                }
            }
        }
    }

    private fun editFuelRecord(existing: FuelRecord?) {
        var selectedDate = existing?.let { LocalDate.ofEpochDay(it.dateEpochDay) } ?: LocalDate.now()
        val form = column().apply { setPadding(dp(22), dp(4), dp(22), 0) }
        val dateButton = button(selectedDate.format(DateTimeFormatter.ISO_LOCAL_DATE)) { }
        fun field(title: String, value: String): EditText {
            add(form, label(title, 12f, muted, true), 12)
            return EditText(this).apply {
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                setText(value)
                form.addView(this, LinearLayout.LayoutParams(-1, -2))
            }.refineDialogField()
        }
        add(form, label("日期", 12f, muted, true), 12)
        add(form, dateButton, 4)
        dateButton.setOnClickListener {
            DatePickerDialog(this, { _, year, month, day ->
                selectedDate = LocalDate.of(year, month + 1, day)
                dateButton.text = selectedDate.format(DateTimeFormatter.ISO_LOCAL_DATE)
            }, selectedDate.year, selectedDate.monthValue - 1, selectedDate.dayOfMonth).show()
        }
        val suggestedOdometer = existing?.odometerKm ?: if (state.odometerDisplayEnabled)
            floor(currentMileageEstimate().distanceM / 1000.0)
        else fuelRecords.maxOfOrNull { it.odometerKm }
        val odometer = field("车辆里程（km）", suggestedOdometer?.let { fmt("%.0f", it) } ?: "")
        val litres = field("加油量（L，可暂不填写）", existing?.let {
            if (it.litres > 0.0) fmt("%.2f", it.litres) else ""
        } ?: "")
        val cost = field("花费（元，可暂不填写）", existing?.let {
            if (!it.draft || it.cost > 0.0) fmt("%.2f", it.cost) else ""
        } ?: "")
        val notFull = CheckBox(this).apply {
            text = "未满（本次只记录，等下次加满后再计算区间油耗）"
            textSize = 13f
            isChecked = existing?.fullTank == false
        }
        add(form, notFull, 10)
        val dialog = AlertDialog.Builder(this).setTitle(if (existing == null) "记录加油" else "编辑加油记录")
            .setView(form).setNegativeButton("取消", null)
            .setPositiveButton("保存", null)
            .apply { if (existing != null) setNeutralButton("删除", null) }
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val km = odometer.text.toString().replace(',', '.').toDoubleOrNull()
                val amount = litres.text.toString().replace(',', '.').toDoubleOrNull()
                val paid = cost.text.toString().replace(',', '.').toDoubleOrNull()
                if (km == null || km < 0 || (amount != null && amount < 0) || (paid != null && paid < 0)) {
                    toast("请填写有效的车辆里程；加油量和花费可留空")
                } else {
                    val draft = amount == null || amount <= 0.0 || paid == null
                    saveFuelRecord(FuelRecord(existing?.id ?: 0, selectedDate.toEpochDay(), km,
                        amount ?: 0.0, paid ?: 0.0, !notFull.isChecked, draft))
                    dialog.dismiss()
                }
            }
            if (existing != null) dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                AlertDialog.Builder(this).setTitle("删除这条加油记录？")
                    .setMessage("删除后将重新计算总平均油耗和曲线。")
                    .setNegativeButton("取消", null).setPositiveButton("删除") { _, _ -> deleteFuelRecord(existing.id); dialog.dismiss() }.show()
            }
        }
        dialog.show()
    }

    private fun saveFuelRecord(record: FuelRecord) {
        io.execute {
            val ok = try { fuelDatabase.save(record) != -1L } catch (_: RuntimeException) { false }
            val result = if (ok) try { fuelDatabase.allRecords() } catch (_: RuntimeException) { null } else null
            runOnUiThread { if (!isDestroyed) { if (result != null) { fuelRecords = result; fuelLoaded = true; if (tab == 2) showTab(2) } else toast("保存失败，请重试") } }
        }
    }

    private fun deleteFuelRecord(id: Long) {
        io.execute {
            val result = try { fuelDatabase.delete(id); fuelDatabase.allRecords() } catch (_: RuntimeException) { null }
            runOnUiThread { if (!isDestroyed) { if (result != null) { fuelRecords = result; fuelLoaded = true; if (tab == 2) showTab(2) } else toast("删除失败，请重试") } }
        }
    }

    private fun loadFuelRecords() {
        if (fuelLoading || isDestroyed) return
        fuelLoading = true
        io.execute {
            val result = try { fuelDatabase.allRecords() } catch (_: RuntimeException) { null }
            runOnUiThread {
                fuelLoading = false
                if (!isDestroyed && result != null) {
                    fuelRecords = result; fuelLoaded = true
                    if (tab == 2) showTab(2)
                    else refreshHome()
                }
            }
        }
    }
    private fun settings() {
        if (state.prefs.getBoolean("grouped_settings_ui", true)) settingsGrouped()
        else settingsLegacy()
    }

    private fun switchSettingsLayout(grouped: Boolean) {
        state.prefs.edit().putBoolean("grouped_settings_ui", grouped).apply()
        settingsSection = 0
        currentScrollView?.scrollTo(0, 0)
        pageScrollPositions[3] = 0
        showTab(3)
        toast(if (grouped) "已切换到分组设置页" else "已回退到经典设置页")
    }

    private fun changeSettingsSection(section: Int) {
        settingsSection = section.coerceIn(0, 2)
        currentScrollView?.scrollTo(0, 0)
        pageScrollPositions[3] = 0
        showTab(3)
    }

    private fun settingsListRow(
        icon: SettingsIconView.Icon,
        title: String,
        detail: String,
        color: Int,
        value: String? = null,
        action: (() -> Unit)? = null,
    ): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(68)
        val iconView = SettingsIconView(this@MainActivity).apply {
            this.icon = icon
            iconColor = color
            contentDescription = title
            setPadding(dp(7), dp(7), dp(7), dp(7))
            background = rounded(soften(color), 12)
        }
        addView(iconView, LinearLayout.LayoutParams(dp(38), dp(38)).apply {
            marginEnd = dp(12)
        })
        val copy = column()
        add(copy, label(title, 14f, ink, true))
        add(copy, label(detail, 11f, muted), 4)
        addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        value?.let {
            addView(label(it, 11f, color, true).apply { gravity = Gravity.END },
                LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        }
        if (action != null) {
            addView(label("›", 22f, Color.rgb(168, 175, 186)).apply { gravity = Gravity.CENTER },
                LinearLayout.LayoutParams(dp(22), -1).apply { marginStart = dp(4) })
            isClickable = true
            isFocusable = true
            setOnClickListener { action() }
        }
    }

    private fun settingsSwitchRow(
        icon: SettingsIconView.Icon,
        title: String,
        detail: String,
        color: Int,
        checked: Boolean,
        onChanged: (Boolean) -> Unit,
    ): LinearLayout = settingsListRow(icon, title, detail, color).apply {
        val toggle = Switch(this@MainActivity).apply {
            isChecked = checked
            showText = false
            trackTintList = android.content.res.ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(color, Color.rgb(211, 216, 225)),
            )
            thumbTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
            setOnCheckedChangeListener { _, enabled -> onChanged(enabled) }
        }
        addView(toggle, LinearLayout.LayoutParams(dp(48), dp(36)).apply { marginStart = dp(8) })
    }

    private fun settingsListGroup(body: LinearLayout, rows: List<View>) {
        val group = column().apply {
            background = rounded(Color.WHITE)
            setPadding(dp(14), dp(3), dp(14), dp(3))
        }
        rows.forEachIndexed { index, row ->
            if (index > 0) group.addView(View(this).apply {
                background = ColorDrawable(Color.rgb(233, 237, 242))
            }, LinearLayout.LayoutParams(-1, dp(1)).apply { marginStart = dp(50) })
            group.addView(row, LinearLayout.LayoutParams(-1, -2))
        }
        add(body, group, 12)
    }

    private fun settingsBackPill(body: LinearLayout, text: String = "返回设置", action: () -> Unit) {
        val back = label("‹  $text", 12f, bookkeepingStats, true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(38)
            setPadding(dp(13), dp(8), dp(13), dp(8))
            background = rounded(soften(bookkeepingStats), 13)
            isClickable = true
            isFocusable = true
            setOnClickListener { action() }
        }
        body.addView(back, 0, LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = dp(16)
        })
    }

    private fun settingsSubpageHero(
        body: LinearLayout,
        icon: SettingsIconView.Icon,
        title: String,
        detail: String,
        status: String,
        color: Int,
    ) {
        fun darken(channel: Int) = (channel * .72f).roundToInt().coerceIn(0, 255)
        val darker = Color.rgb(darken(Color.red(color)), darken(Color.green(color)), darken(Color.blue(color)))
        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(17), dp(18), dp(17))
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(color, darker)).apply { cornerRadius = dp(22).toFloat() }
            elevation = dp(2).toFloat()
        }
        hero.addView(SettingsIconView(this).apply {
            this.icon = icon
            iconColor = Color.WHITE
            contentDescription = title
            background = rounded(Color.argb(42, 255, 255, 255), 15)
        }, LinearLayout.LayoutParams(dp(52), dp(52)).apply { marginEnd = dp(14) })
        val copy = column()
        add(copy, label(title, 18f, Color.WHITE, true))
        add(copy, label(detail, 11f, Color.argb(220, 255, 255, 255)), 5)
        copy.addView(label(status, 10f, Color.WHITE, true).apply {
            setPadding(dp(9), dp(5), dp(9), dp(5))
            background = rounded(Color.argb(35, 255, 255, 255), 11)
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(7) })
        hero.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        add(body, hero, 12)
    }

    private fun settingsReadOnlyRow(parent: LinearLayout, name: String, value: String?, valueColor: Int? = null) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(52)
        }
        row.addView(label(name, 13f, ink, true), LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(label(value ?: "等待仪表数据", 12f,
            if (value == null) muted else valueColor ?: ink,
            valueColor != null && value != null).apply {
            gravity = Gravity.END
            maxWidth = dp(190)
        }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(14) })
        parent.addView(row, LinearLayout.LayoutParams(-1, -2))
        parent.addView(View(this).apply { background = ColorDrawable(Color.rgb(236, 239, 244)) },
            LinearLayout.LayoutParams(-1, dp(1)))
    }

    private fun updateAutomaticConnection(enabled: Boolean) {
        if (enabled) {
            if (state.address.isEmpty()) {
                state.automatic = false
                toast("请先绑定自己的仪表")
                return
            }
            state.automatic = true
            if (!TripSyncService.hasPermissions(this)) {
                permissions(false)
                return
            }
            if (GaugePresenceObserver.isSupported(this) &&
                !GaugePresenceObserver.hasAssociation(this, state.address)) {
                state.automatic = false
                toast("需要确认系统伴生关联，才能获得最高级后台 BLE 唤醒资格")
                bindGauge(state.address)
                return
            }
            observePresence()
            BackgroundBleWake.register(this, force = true)
            ServiceWatchdogReceiver.schedule(this)
            TripSyncService.start(this, reason = "系统伴生 BLE 已授权")
        } else {
            state.automatic = false
            BackgroundBleWake.cancel(this)
            ServiceWatchdogReceiver.cancel(this)
            stopService(Intent(this, TripSyncService::class.java))
            stopPresence()
        }
    }

    private fun requestSystemBlePrivilege() {
        if (state.address.isEmpty()) {
            toast("请先绑定自己的仪表")
            return
        }
        if (!GaugePresenceObserver.isSupported(this)) {
            state.automatic = true
            BackgroundBleWake.register(this, force = true)
            TripSyncService.start(this, reason = "系统不支持伴生设备 · 使用 BLE 兼容唤醒")
            toast("当前系统不提供伴生设备资格，已启用最高可用的 BLE 兼容唤醒")
            return
        }
        if (!GaugePresenceObserver.hasAssociation(this, state.address)) {
            toast("请在系统界面确认当前仪表")
            bindGauge(state.address)
            return
        }
        state.automatic = true
        val presenceReady = GaugePresenceObserver.start(this)
        val scanReady = BackgroundBleWake.register(this, force = true)
        ServiceWatchdogReceiver.schedule(this)
        val serviceReady = TripSyncService.start(this, reason = "重新激活系统伴生 BLE")
        toast("伴生资格有效；设备出现唤醒${if (presenceReady) "已启用" else "待系统恢复"}；" +
            "BLE 广播${if (scanReady) "已注册" else "注册失败"}；连接服务${if (serviceReady) "已启动" else "被系统限制"}")
    }

    private fun settingsGrouped() {
        settingsSection = settingsSection.coerceIn(0, 2)
        val body = page("设置", "连接、显示与仪表功能")
        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(bookkeepingStats, Color.rgb(109, 82, 159))).apply {
                cornerRadius = dp(24).toFloat()
            }
            setPadding(dp(18), dp(17), dp(14), dp(17))
            elevation = dp(2).toFloat()
        }
        hero.addView(SettingsIconView(this).apply {
            icon = SettingsIconView.Icon.VEHICLE
            iconColor = Color.WHITE
            contentDescription = "当前车辆"
            background = rounded(Color.argb(42, 255, 255, 255), 16)
        }, LinearLayout.LayoutParams(dp(54), dp(54)).apply { marginEnd = dp(14) })
        val vehicleCopy = column()
        add(vehicleCopy, label(state.vehicleDisplayName, 18f, Color.WHITE, true))
        add(vehicleCopy, label("${state.selectedVehicleModel.title}  ·  " +
            fmt("%.0f km", currentMileageEstimate().distanceM / 1000.0),
            11f, Color.rgb(225, 224, 246)), 6)
        add(vehicleCopy, label(if (state.connected) "●  SkyGauge 已连接" else "○  仪表未连接",
            11f, if (state.connected) Color.rgb(204, 248, 229) else Color.rgb(231, 222, 239), true), 7)
        hero.addView(vehicleCopy, LinearLayout.LayoutParams(0, -2, 1f))
        add(body, hero, 18)

        val sectionTitles = listOf("车辆", "驾驶", "应用")
        val sectionColors = listOf(bookkeepingFuel, bookkeepingDaily, bookkeepingMaintenance)
        val tabs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = rounded(Color.rgb(232, 235, 241), 18)
        }
        sectionTitles.forEachIndexed { index, title ->
            val selected = settingsSection == index
            tabs.addView(label(title, 13f, if (selected) Color.WHITE else muted, selected).apply {
                gravity = Gravity.CENTER
                minHeight = dp(42)
                background = if (selected) rounded(sectionColors[index], 14) else null
                if (selected) elevation = dp(1).toFloat()
                isClickable = true
                isFocusable = true
                setOnClickListener { if (settingsSection != index) changeSettingsSection(index) }
            }, LinearLayout.LayoutParams(0, dp(42), 1f).apply {
                if (index > 0) marginStart = dp(2)
            })
        }
        add(body, tabs, 13)

        when (settingsSection) {
            0 -> renderVehicleSettingsOverview(body)
            1 -> renderDrivingSettingsOverview(body)
            else -> renderAppSettingsOverview(body)
        }
    }

    private fun vehicle3DSettingsRow() = settingsListRow(
        SettingsIconView.Icon.DISPLAY, "3D 车辆", "展示背景、车漆与外饰配件",
        bookkeepingFuel, value = if (state.show3DVehicle) "已开启" else "已关闭",
        action = { vehicle3DPage(showingVehicleSettings) },
    )

    private fun leaveVehicle3D() {
        if (fromVehicleDetails) vehicleSettingsPage() else showTab(3)
    }

    private fun vehicle3DPage(fromDetails: Boolean) {
        rememberCurrentScroll()
        showingVehicle3D = true
        fromVehicleDetails = fromDetails
        showingVehicleSettings = false
        tab = 3
        content.removeAllViews()
        navigation.removeAllViews()
        navigation.visibility = View.GONE
        val model = state.selectedVehicleModel
        val prefs = getSharedPreferences("vehicle_appearance", MODE_PRIVATE)
        val body = page("3D 车辆", "Subaru BRZ ${model.bodyName} · 按车型保存外观")
        settingsBackPill(body, if (fromDetails) "返回车辆设置" else "返回设置") { leaveVehicle3D() }
        val displayRows = mutableListOf<View>(settingsSwitchRow(
            SettingsIconView.Icon.DISPLAY, "显示 3D 车辆", "关闭后首页显示 2D 车辆图片",
            bookkeepingFuel, state.show3DVehicle,
        ) { enabled ->
            state.show3DVehicle = enabled
            homeVehicleHero?.set3DEnabled(enabled)
            vehicle3DPage(fromDetails)
        })
        val stage = column().apply { setPadding(dp(8), dp(8), dp(8), dp(8)) }
        fun updateStage(light: Boolean) {
            stage.background = rounded(if (light) pageColor else Color.rgb(24, 35, 52))
            layoutVehicleStage(body, stage, stage.getChildAt(0) as Vehicle3DView, light, 8)
        }
        if (state.show3DVehicle) {
            displayRows.add(settingsSwitchRow(
                SettingsIconView.Icon.VEHICLE, "明亮背景", "与 App 页面使用相同底色",
                bookkeepingFuel, lightVehicleStage,
            ) { enabled ->
                prefs.edit().putBoolean(Vehicle3DView.LIGHT_STAGE, enabled).apply()
                updateStage(enabled)
                homeVehicleHero?.refreshAppearance()
            })
        }
        settingsListGroup(body, displayRows)
        if (state.show3DVehicle) {
            val preview = homeVehicleHero ?: Vehicle3DView(this).also { homeVehicleHero = it }
            (preview.parent as? ViewGroup)?.removeView(preview)
            preview.setHeaderSpace(0)
            preview.set3DEnabled(true)
            loadVehicleHero(preview, model)
            preview.showInstalledPlate(state.customLicensePlate?.let { LicensePlateGenerator.parse(it).plate },
                state.showCustomLicensePlate)
            stage.addView(preview, LinearLayout.LayoutParams(-1, dp(180)))
            add(body, stage, 12)
            updateStage(lightVehicleStage)
        }
        val colors = listOf("拉力蓝" to "#155dcc", "珍珠白" to "#e7e9e8", "烈焰红" to "#b91930",
            "石墨灰" to "#565d66", "曜石黑" to "#141a22", "冰银" to "#a4b1bf")
        val trimKey = "${model.bodyName}_trim"
        val trim = runCatching { org.json.JSONObject(prefs.getString(trimKey, "{}") ?: "{}") }.getOrDefault(org.json.JSONObject())
        val zd8 = model.bodyName == "ZD8"
        val panel = column()
        val sections = listOf("车漆", "外饰", "版本")
        val china = if (zd8) listOf("自选外观" to "stock", "锋芒限量版" to "cn26yellow")
        else listOf("2013 款" to "cn13", "2015 款" to "cn15",
            "2017 type-S" to "cn17s", "2017 type-RS" to "cn17rs",
            "2017 黄色特装版" to "cn17yellow", "2020 type-RS" to "cn20rs")
        if (china.none { it.second == trim.optString("edition") }) {
            trim.put("edition", china.first().second)
        }
        fun yellowEdition() = trim.optString("edition") == (if (zd8) "cn26yellow" else "cn17yellow")
        val editionName = if (zd8) "锋芒限量版" else "黄色特装版"
        val tabs = LinearLayout(this)
        add(body, tabs, 14)
        add(body, panel)
        fun saveTrim() {
            prefs.edit().putString(trimKey, trim.toString()).apply()
            homeVehicleHero?.refreshAppearance()
        }
        fun options(panel: LinearLayout, title: String, key: String, choices: List<Pair<String, String>>, columns: Int, changed: (() -> Unit)? = null) {
            val group = card(panel, title)
            val paint = key == "color" || key == "finish"
            val field = "${model.bodyName}_$key"
            val buttons = mutableListOf<Pair<TextView, String>>()
            fun mark(current: String) {
                buttons.forEach { (chip, value) ->
                    chip.isSelected = current.equals(value, true)
                    chip.setTextColor(if (chip.isSelected) bookkeepingFuel else ink)
                    chip.background = rounded(if (chip.isSelected) soften(bookkeepingFuel) else Color.rgb(245,247,250), 13).apply {
                        if (chip.isSelected) setStroke(dp(1), bookkeepingFuel)
                    }
                }
            }
            choices.chunked(columns).forEach { line ->
                val row = LinearLayout(this)
                line.forEach { (title, value) ->
                    val chip = label(title, 13f, ink, true).apply {
                        gravity = Gravity.CENTER
                        isFocusable = true
                        minHeight = dp(50)
                        if (value.startsWith("#")) {
                            val swatch = rounded(Color.parseColor(value), 10).apply {
                                setBounds(0, 0, dp(17), dp(17))
                                setStroke(dp(1), Color.argb(36, 22, 43, 68))
                            }
                            setCompoundDrawablesRelative(swatch, null, null, null)
                            compoundDrawablePadding = dp(4)
                            setPadding(dp(7), dp(5), dp(7), dp(5))
                        }
                        setOnClickListener {
                            if (paint) {
                                prefs.edit().putString(field, value).apply()
                                homeVehicleHero?.refreshAppearance()
                            } else {
                                trim.put(key, value)
                                saveTrim()
                            }
                            mark(value)
                            changed?.invoke()
                        }
                    }
                    buttons.add(chip to value)
                    row.addView(chip, LinearLayout.LayoutParams(0, -2, 1f).apply {
                        if (row.childCount > 0) marginStart = dp(6)
                    })
                }
                add(group, row, 8)
            }
            val selected = if (paint) prefs.getString(field, null) else trim.optString(key, choices.first().second)
            mark(selected ?: choices.first().second)
        }
        fun section(index: Int) {
            panel.removeAllViews()
            for (i in sections.indices) {
                val tab = tabs.getChildAt(i) as TextView
                tab.isSelected = i == index
                tab.setTextColor(if (tab.isSelected) Color.WHITE else muted)
                tab.background = rounded(if (tab.isSelected) Color.rgb(31, 47, 68) else Color.TRANSPARENT, 15)
            }
            if (index == 0) {
                if (yellowEdition()) {
                    settingsListGroup(panel, listOf(settingsListRow(SettingsIconView.Icon.VEHICLE,
                        editionName, if (zd8) "竞速黄 · STI Sport" else "专属亮黄色车漆", bookkeepingFuel,
                        value = "切换版本", action = { section(2) })))
                } else {
                    options(panel, "车身颜色", "color", colors + (if (zd8) "竞速黄" to "#ffd442" else "亮黄色" to "#ffd025"), 3)
                }
                options(panel, "漆面质感", "finish", listOf("亮面" to "gloss", "哑光" to "satin"), 2)
                return
            }
            fun part(key: String, title: String, detail: String, initial: String, off: String, on: String): Boolean {
                val installed = trim.optString(key, initial) != off
                settingsListGroup(panel, listOf(settingsSwitchRow(
                    SettingsIconView.Icon.VEHICLE, title, detail, bookkeepingFuel, installed
                ) { enabled ->
                    if (!enabled) trim.put(key + "Saved", trim.optString(key, initial))
                    trim.put(key, if (enabled) trim.optString(key + "Saved", on) else off)
                    saveTrim()
                    section(index)
                }))
                return installed
            }
            if (index == 1) {
                if (part("caliper", "卡钳改色", "前后轮同步，关闭后恢复默认颜色", "stock", "stock", "#f2af17"))
                    options(panel, "卡钳颜色", "caliper", listOf(
                        "赛道红" to "#bc1513", "明黄" to "#f2af17", "橙色" to "#ed6017",
                        "竞速蓝" to "#165cc7", "钛银" to "#a4adb6", "炭黑" to "#25292f",
                    ), 3)
                val shades = listOf("亮黑" to "black", "冰银" to "silver", "樱桃红" to "red")
                if (yellowEdition()) {
                    settingsListGroup(panel, listOf(settingsListRow(SettingsIconView.Icon.VEHICLE,
                        "黑色镜壳与鲨鱼鳍", editionName, bookkeepingFuel,
                        value = "切换版本", action = { section(2) })))
                } else if (part("mirror", "改色后视镜壳", if (zd8) "拆下后随车身颜色" else "关闭后随版本",
                    "body", "body", "black")) {
                    options(panel, "镜壳颜色", "mirror", shades, 3)
                }
                if (zd8 && !yellowEdition() && part("fin", "鲨鱼鳍天线", "拆下后保留平整车顶", "body", "off", "body"))
                    options(panel, "天线颜色", "fin", listOf("随车身" to "body") + shades, 4)
            } else if (!zd8) {
                options(panel, "中国大陆 · ZC6", "edition", china, 2)
            } else {
                options(panel, "中国大陆 · ZD8", "edition", china, 2) { section(index) }
                if (yellowEdition()) {
                    settingsListGroup(panel, listOf(settingsListRow(SettingsIconView.Icon.VEHICLE,
                        "2026 STI Sport · 锋芒限量版", "竞速黄 · 黑色 18 英寸轮毂 · 黑色 BRZ 尾标",
                        bookkeepingFuel, value = "车漆", action = { section(0) })))
                    return
                }
                fun badge(key: String, title: String, detail: String) = settingsSwitchRow(
                    SettingsIconView.Icon.VEHICLE, title, detail, bookkeepingFuel, trim.optString(key) == "on"
                ) { enabled ->
                    trim.put(key, if (enabled) "on" else "off")
                    saveTrim()
                }
                settingsListGroup(panel, listOf(
                    badge("front", "前格栅 STI 标识", "安装在前格栅一侧"),
                    badge("rear", "车尾 STI 标识", "拆下后恢复 SUBARU 字标"),
                ))
                if (part("wheel", "type RS 轮毂", "18 英寸 · 15 辐，拆下后恢复原车轮毂", "stock", "stock", "black"))
                    options(panel, "轮毂颜色", "wheel", listOf("亮黑" to "black", "枪灰" to "gunmetal", "银色" to "silver"), 3)
            }
            if (zd8 && !yellowEdition()) {
                val presets = card(panel, "快速搭配 · 保留车漆和卡钳颜色")
                val row = LinearLayout(this)
                listOf("原车", "STI Sport", "type RS").forEachIndexed { i, name ->
                    row.addView(button(name) {
                        val shade = if (i == 0) "body" else "black"
                        val mark = if (i == 0) "off" else "on"
                        trim.put("mirror", shade).put("fin", shade).put("front", mark).put("rear", mark)
                            .put("wheel", if (i == 2) "black" else "stock")
                        saveTrim()
                        section(index)
                    }.apply { textSize = 12f; setPadding(0, 0, 0, 0) },
                        LinearLayout.LayoutParams(0, -2, 1f).apply { if (i > 0) marginStart = dp(5) })
                }
                add(presets, row, 6)
            }
        }
        sections.forEachIndexed { index, name ->
            tabs.addView(label(name, 14f, ink, true).apply {
                gravity = Gravity.CENTER
                isFocusable = true
                setOnClickListener { section(index) }
            }, LinearLayout.LayoutParams(0, dp(46), 1f))
        }
        section(0)
        settingsListGroup(body, listOf(settingsListRow(SettingsIconView.Icon.VEHICLE, "模型来源与许可",
            "Subaru BRZ ${model.bodyName} · CC BY 4.0", bookkeepingFuel, action = { showModelCredits(model) })))
    }

    private fun showModelCredits(model: SupportedVehicleModel) {
        val id = if (model.bodyName == "ZD8") "2e8aca0407ae44d2802bc34761054a69" else "321a9ece66bb4616872892c01d279542"
        val credits = TextView(this).apply {
            text = "Subaru BRZ (${model.bodyName})\nMona x Supercars / GT Cars: Hyperspeed\nhttps://sketchfab.com/Car2022\n\nhttps://sketchfab.com/3d-models/$id\n\nCC BY 4.0\nhttps://creativecommons.org/licenses/by/4.0/\n\n修改：清理辅助几何、合并 GLB、替换车漆、添加前后车牌与可拆装外饰。\nThree.js 0.160.1 · MIT；原始许可随 App 内置。"
            textSize = 13f; setPadding(dp(20), dp(12), dp(20), dp(12))
            autoLinkMask = android.text.util.Linkify.WEB_URLS
            movementMethod = android.text.method.LinkMovementMethod.getInstance()
        }
        AlertDialog.Builder(this).setTitle("3D 模型署名").setView(credits)
            .setPositiveButton("关闭", null).show()
    }

    private fun renderVehicleSettingsOverview(body: LinearLayout) {
        settingsListGroup(body, listOf(
            settingsListRow(SettingsIconView.Icon.VEHICLE, "车型与车辆名称", state.selectedVehicleModel.title,
                bookkeepingFuel, action = { vehicleSettingsPage() }),
            settingsListRow(SettingsIconView.Icon.GAUGE, "我的仪表",
                if (state.address.isEmpty()) "尚未绑定" else "${state.address} · 点击更换或重新绑定",
                bookkeepingMaintenance, action = { permissions(true) }),
            settingsListRow(SettingsIconView.Icon.PLATE, "自定义车牌", "生成车牌并安装到首页车辆",
                bookkeepingFuel, action = {
                    startActivity(Intent(this, LicensePlateGeneratorActivity::class.java))
                }),
            settingsListRow(SettingsIconView.Icon.MILEAGE, "手动校准里程",
                fmt("当前估算 %.1f km", currentMileageEstimate().distanceM / 1000.0),
                bookkeepingStats, action = { calibrateMileage() }),
            settingsSwitchRow(SettingsIconView.Icon.DISPLAY, "新版首页界面", "关闭后恢复 3.9.0 经典首页布局",
                bookkeepingFuel, usesRefinedHome()) { setRefinedHome(it) },
            vehicle3DSettingsRow(),
            settingsSwitchRow(SettingsIconView.Icon.DISPLAY, "显示车辆里程", "同步到仪表设备信息页和 App 首页",
                bookkeepingStats, state.odometerDisplayEnabled) { checked ->
                val started = TripSyncService.setOdometerDisplay(this, checked)
                if (::odometerText.isInitialized)
                    odometerText.visibility = if (checked) View.VISIBLE else View.GONE
                toast(if (started) "里程显示设置已排队同步" else "设置已保存，连接仪表后自动同步")
            },
        ))
        settingsListGroup(body, listOf(
            settingsListRow(SettingsIconView.Icon.FUEL, "油箱与续航估算",
                fmt("油箱 %.1f L · %s", state.tankLitres, state.rangeConsumptionSource.title),
                bookkeepingFuel, action = { vehicleSettingsPage() }),
        ))
        add(body, label("常用入口已经归入对应栏目，无需先经过“常用”中转。",
            11f, muted), 9)
    }

    private fun renderDrivingSettingsOverview(body: LinearLayout) {
        settingsListGroup(body, listOf(
            settingsSwitchRow(SettingsIconView.Icon.FUEL, "显示上次加油以来", "首页行程卡片",
                bookkeepingDaily, state.showSinceRefuelTrip) { state.showSinceRefuelTrip = it },
            settingsSwitchRow(SettingsIconView.Icon.TRIP, "显示自定义行程", "首页行程卡片",
                bookkeepingDaily, state.showCustomTrip) {
                state.showCustomTrip = it
                if (it) state.customTrip(state.vehicle())
            },
            settingsListRow(SettingsIconView.Icon.TRIP, "自定义行程名称", customTripTitle(state.customTripName),
                bookkeepingDaily, action = { showCustomTripNameDialog(reset = false) }),
            settingsListRow(SettingsIconView.Icon.TRIP, "自定义行程与历史", "查看、归档或重置当前区间",
                bookkeepingDaily, action = { showCustomTripDetails() }),
        ))

    }

    private fun renderAppSettingsOverview(body: LinearLayout) {
        settingsListGroup(body,listOf(settingsListRow(SettingsIconView.Icon.ACCOUNTING,"通知管理",
            "系统通知设置与年审、保险、保养提醒",bookkeepingMaintenance,action={ ledgerNotificationSettings() })))
        val appDetail = when {
            appUpdateChecking -> "正在检查最新版本…"
            appUpdateCheckError != null -> appUpdateCheckError!!
            appUpdateCheck != null -> appUpdateCheck!!.message
            else -> "当前 v${BuildConfig.VERSION_NAME} · 查看版本与下载安装"
        }
        val firmwareDetail = when {
            state.firmwareUpdateActive -> state.firmwareUpdateMessage
            state.firmwareUpdateStage == "available" -> state.firmwareUpdateMessage
            state.firmwareUpdateStage == "failed" -> state.firmwareUpdateMessage
            state.firmwareVersion != null -> "仪表 v${state.firmwareVersion} · 查看更新与回滚"
            else -> "等待连接仪表后读取版本"
        }
        settingsListGroup(body, listOf(
            settingsListRow(SettingsIconView.Icon.UPDATE, "App 更新", appDetail, bookkeepingStats,
                action = { appUpdatePage() }),
            settingsListRow(SettingsIconView.Icon.LEGACY, "数据迁移", "导出完整数据包，或导入并合并旧设备记录",
                bookkeepingStats, action = { openDataTransfer() }),
            settingsListRow(SettingsIconView.Icon.FIRMWARE, "仪表固件更新", firmwareDetail, bookkeepingMaintenance,
                action = { firmwareUpdatePage() }),
            settingsListRow(SettingsIconView.Icon.GAUGE, "仪表设置", "查看固件信息和显示参数",
                bookkeepingMaintenance, action = { gaugeSettingsPage() }),
        ))
        settingsListGroup(body, listOf(
            settingsSwitchRow(SettingsIconView.Icon.AUTOSTART, "开机自启 / 自动连接", "恢复后台服务并等待仪表上电",
                bookkeepingFuel, state.automatic) { updateAutomaticConnection(it) },
            settingsListRow(SettingsIconView.Icon.BLUETOOTH, "系统级 BLE 唤醒",
                when {
                    state.address.isEmpty() -> "尚未绑定仪表"
                    !GaugePresenceObserver.isSupported(this) -> "系统不支持伴生设备 · 使用兼容唤醒"
                    GaugePresenceObserver.hasAssociation(this, state.address) -> "伴生关联有效 · 可从后台启动连接"
                    else -> "需要系统确认 · 点击获取后台启动资格"
                }, bookkeepingFuel, action = { requestSystemBlePrivilege() }),
            settingsListRow(SettingsIconView.Icon.FEEDBACK, "问题反馈", "报告异常、提出建议并附带脱敏诊断信息",
                bookkeepingStats, action = { feedbackPage() }),
            settingsListRow(SettingsIconView.Icon.LEGAL, "使用须知与版权", "安全边界、数据权限、开源许可与非官方声明",
                bookkeepingStats, action = { userNoticePage(firstRun = false) }),
            settingsListRow(SettingsIconView.Icon.LEGACY, "切换到经典设置页", "完整保留原有设置界面与全部入口",
                muted, action = { switchSettingsLayout(false) }),
        ))
        add(body, label("新版与经典版共用同一份设置数据，切换界面不会重置车辆、行程或记账记录。",
            11f, muted), 9)
    }

    private fun openDataTransfer() {
        startActivityForResult(Intent(this, DataTransferActivity::class.java), 202)
    }

    private fun requestGroupedFirmwareCheck() {
        if (!state.connected) {
            toast("请保持仪表上电，等待连接后再扫描")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("确认已停车")
            .setMessage("检查固件信息时，仪表可能暂时无法采集 OBD 数据或记录行程。请勿在行驶中操作。")
            .setPositiveButton("已停车，开始检查") { _, _ ->
                if (!TripSyncService.checkFirmware(this)) toast("无法启动固件扫描，请检查附近设备权限")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun appUpdatePage() {
        rememberCurrentScroll()
        showingTripDetail = false
        showingRefuelDetail = false
        showingCustomTripDetail = false
        showingVehicleSettings = false
        showingGaugeSettings = false
        showingFeedback = false
        showingFirmwareUpdate = false
        showingFirstRunNotice = false
        showingLegalNotice = false
        showingAppUpdate = true
        tab = 3
        content.removeAllViews()
        navigation.removeAllViews()
        navigation.visibility = View.GONE

        val body = page("App 更新", "版本检查、安装包下载与安装")
        settingsBackPill(body) { showTab(3) }
        settingsSubpageHero(
            body,
            SettingsIconView.Icon.UPDATE,
            "BRZ Garage",
            "当前版本 v${BuildConfig.VERSION_NAME}",
            "自主选择更新 · 覆盖安装保留数据",
            bookkeepingStats,
        )
        appUpdateCard(body)
        resumeAppUpdateDownloadPolling()
    }

    private fun firmwareUpdatePage() {
        rememberCurrentScroll()
        showingTripDetail = false
        showingRefuelDetail = false
        showingCustomTripDetail = false
        showingVehicleSettings = false
        showingGaugeSettings = false
        showingFeedback = false
        showingFirmwareUpdate = true
        showingAppUpdate = false
        tab = 3
        content.removeAllViews()
        navigation.removeAllViews()
        navigation.visibility = View.GONE

        val body = page("仪表固件更新", "版本检查、安全 OTA 与历史版本回滚")
        settingsBackPill(body) { showTab(3) }
        settingsSubpageHero(
            body,
            SettingsIconView.Icon.FIRMWARE,
            "SkyGauge",
            state.firmwareVersion?.let { "当前固件 v$it" } ?: "等待读取固件版本",
            when {
                state.firmwareUpdateActive -> state.firmwareUpdateMessage
                state.connected -> "● 仪表已连接"
                else -> "○ 仪表未连接"
            },
            bookkeepingMaintenance,
        )
        firmwareUpdateCard(body)
    }

    private fun settingsLegacy() {
        val body = page("设置", "连接、显示与仪表功能")
        settingsListGroup(body,listOf(settingsListRow(SettingsIconView.Icon.ACCOUNTING,"通知管理",
            "系统通知设置与年审、保险、保养提醒",bookkeepingMaintenance,action={ ledgerNotificationSettings() })))
        val style = card(body, "设置页样式")
        add(style, label("当前使用经典设置页。车辆、行程、记账和全部设置数据不会因切换界面而改变。",
            12f, muted), 8)
        add(style, button("切换到新版分组设置页") { switchSettingsLayout(true) }, 10)
        val migration = card(body, "数据迁移")
        add(migration, button("导出完整数据包 / 导入并合并") { openDataTransfer() }, 10)
        val vehicleDisplay = card(body, "我的车辆")
        add(vehicleDisplay, label(state.vehicleDisplayName, 18f, ink, true), 10)
        add(vehicleDisplay, label(state.selectedVehicleModel.title, 13f, muted), 5)
        add(vehicleDisplay, button("车辆设置") { vehicleSettingsPage() }, 8)
        add(vehicleDisplay, label("在车辆设置中修改首页名称、车型和自动加油识别阈值。", 12f, muted), 8)
        add(vehicleDisplay, button("自定义车牌") {
            startActivity(Intent(this, LicensePlateGeneratorActivity::class.java))
        }, 10)
        add(vehicleDisplay, label(
            "输入完整 7 位车牌号后，可将生成的蓝牌安装在首页 3D 车辆的前后牌照位；滑动车辆切换视角，在车辆设置 → 3D 车辆中更改车色。",
            12f,
            muted,
        ), 8)
        val mileage = currentMileageEstimate()
        val mileageCard = card(body, "里程估算")
        add(mileageCard, label("${fmt("%.1f", mileage.distanceM / 1000.0)} km" +
            if (mileage.calibrated) "  ·  已校准" else "  ·  按已同步行程估算", 18f, ink, true), 10)
        add(mileageCard, Switch(this).apply {
            text = "在仪表设备信息页和 App 首页显示里程"
            textSize = 14f
            isChecked = state.odometerDisplayEnabled
            isEnabled = state.address.isNotBlank()
            setOnCheckedChangeListener { _, checked ->
                val started = TripSyncService.setOdometerDisplay(this@MainActivity, checked)
                if (::odometerText.isInitialized) {
                    odometerText.visibility = if (checked) View.VISIBLE else View.GONE
                }
                toast(if (started) "里程显示设置已排队同步" else "设置已保存，连接仪表后自动同步")
            }
        }, 10)
        add(mileageCard, button("手动校准里程") { calibrateMileage() }.apply {
            isEnabled = state.address.isNotBlank()
        }, 10)
        add(mileageCard, label(
            "校准前，里程为已记录行程的累计估算；校准后，App 与仪表使用同一当前里程并分别累加后续行程。显示开关和校准命令只在正常数据同步空闲时发送。",
            12f, muted), 8)
        val homeTrips = card(body, "首页行程")
        add(homeTrips, Switch(this).apply {
            text = "使用新版首页界面"
            textSize = 14f
            isChecked = usesRefinedHome()
            setOnCheckedChangeListener { _, checked -> setRefinedHome(checked) }
        }, 10)
        add(homeTrips, Switch(this).apply {
            text = "显示上次加油以来"
            textSize = 14f
            isChecked = state.showSinceRefuelTrip
            setOnCheckedChangeListener { _, checked ->
                state.showSinceRefuelTrip = checked
                toast(if (checked) "首页将显示上次加油以来" else "首页已隐藏上次加油以来")
            }
        }, 10)
        add(homeTrips, Switch(this).apply {
            text = "显示自定义行程"
            textSize = 14f
            isChecked = state.showCustomTrip
            setOnCheckedChangeListener { _, checked ->
                state.showCustomTrip = checked
                if (checked) state.customTrip(state.vehicle())
                toast(if (checked) "首页将显示自定义行程" else "首页已隐藏自定义行程")
            }
        }, 6)
        val customControls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        customControls.addView(button("修改名称") { showCustomTripNameDialog(reset = false) },
            LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) })
        customControls.addView(button("重置并归档") {
            val vehicle = state.vehicle()
            if (vehicle == null) toast("尚未收到车辆数据")
            else showCustomTripNameDialog(reset = true, vehicle = vehicle)
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(6) })
        add(homeTrips, customControls, 8)
        add(homeTrips, button("查看自定义行程与历史") { showCustomTripDetails() }, 8)
        add(homeTrips, label("重置前会把当前自定义区间和名称保存到手机历史；新名称可使用预设或最多 8 个字符的自定义输入。名称不发送到仪表，两个开关仅控制首页显示。", 12f, muted), 8)
        val binding = card(body, "我的仪表")
        add(binding, label(state.address.ifEmpty { "尚未绑定" }, 18f, ink, true), 10)
        if (state.address.isNotEmpty() && Build.VERSION.SDK_INT >= 31) {
            add(binding, label(
                if (GaugePresenceObserver.hasAssociation(this, state.address))
                    "系统伴生关联有效 · 支持进程退出后由仪表唤醒"
                else "仅保存了蓝牙地址 · 尚未建立系统伴生关联",
                12f, muted), 8)
        }
        add(binding, button(if (state.address.isEmpty()) "搜索并绑定仪表" else "更换 / 重新绑定") { permissions(true) }, 10)
        appUpdateCard(body)
        firmwareUpdateCard(body)
        val gaugeSettings = card(body, "仪表设置")
        val settingsAt = state.gaugeSettingsAt
        add(gaugeSettings, label(
            state.firmwareVersion?.let { version ->
                "仪表固件  v$version" + (state.firmwareBuildTag?.let { "  ·  $it" } ?: "")
            } ?: "仪表固件  等待连接后读取",
            16f, if (state.firmwareVersion == null) muted else ink, true), 10)
        add(gaugeSettings, label(
            if (state.gaugeSettings() != null && settingsAt > 0L)
                "已收到仪表设置 · ${date(settingsAt)}"
            else "尚未收到仪表设置",
            14f, ink, true), 10)
        add(gaugeSettings, label("支持离线保存默认启动页、默认朝向、日间亮度和页面编排。车型与自动加油识别阈值已移至“我的车辆 → 车辆设置”。", 12f, muted), 8)
        add(gaugeSettings, button("查看仪表设置") { gaugeSettingsPage() }, 10)
        val auto = card(body, "开机自启与自动连接")
        add(auto, Switch(this).apply {
            text = "开机自启 / 自动连接"; textSize = 14f; isChecked = state.automatic
            setOnCheckedChangeListener { _, checked -> updateAutomaticConnection(checked) }
        }, 10)
        add(auto, label("开启后，手机重启并首次解锁时自动恢复后台服务；覆盖升级后也会恢复。不自动弹出首页，发现仪表后自动连接授时。首次安装须先打开一次并完成绑定、授权。", 12f, muted), 10)
        add(auto, button("重新注册开机与仪表唤醒") {
            state.automatic = true
            if (!GaugeBondManager.isBonded(this)) {
                BackgroundBleWake.cancel(this)
                stopPresence()
                ServiceWatchdogReceiver.cancel(this)
                stopService(Intent(this, TripSyncService::class.java))
            }
            val bond = GaugeBondManager.ensureBond(this)
            val (scanReady, presenceReady, serviceReady) = if (
                bond == GaugeBondManager.SetupResult.STARTED
            ) {
                Triple(false, false, false)
            } else {
                val scan = BackgroundBleWake.register(this, force = true)
                val presence = GaugePresenceObserver.start(this)
                ServiceWatchdogReceiver.schedule(this, 60_000L)
                Triple(
                    scan,
                    presence,
                    TripSyncService.start(this, reason = "用户重新注册后台唤醒"),
                )
            }
            toast("系统配对${when (bond) {
                GaugeBondManager.SetupResult.READY -> "已就绪"
                GaugeBondManager.SetupResult.STARTED -> "正在进行"
                GaugeBondManager.SetupResult.UNAVAILABLE -> "使用兼容模式"
            }}；BLE 唤醒${if (scanReady) "已注册" else "未注册"}；系统伴生唤醒${if (presenceReady) "已启用" else "使用兼容模式"}；后台服务${if (bond == GaugeBondManager.SetupResult.STARTED) "等待配对完成" else if (serviceReady) "已请求启动" else "被系统限制"}")
        }, 8)
        val broadcastAt = state.prefs.getLong("autostart_broadcast_at", 0)
        if (broadcastAt > 0) add(auto, label(
            "最近收到系统启动广播：${date(broadcastAt)}\n${state.prefs.getString("autostart_result", "等待处理")}",
            12f, muted), 8)
        val autoAt = state.prefs.getLong("autostart_at", 0)
        if (autoAt > 0) add(auto, label("上次自启触发：${date(autoAt)}（${state.prefs.getString("autostart_reason", "")}）\n" +
            if (state.prefs.getBoolean("autostart_requested", false)) "已请求启动；连接情况请查看首页" else "系统未允许启动，请检查后台权限", 12f, muted), 8)
        add(auto, label("仪表上电 → 系统收到广播并唤醒 App → 按绑定地址直接连接 → 优先授时 → 回读校验 → 同步行程。连接中每 10 分钟重新校时，断线后自动重连。", 13f, muted), 10)
        val watchdogAt = state.prefs.getLong("watchdog_at", 0)
        add(auto, label(if (watchdogAt > 0L) "后台自检最近运行：${date(watchdogAt)}" else "后台自检将在启用后每15分钟检查一次", 12f, muted), 8)
        val health = card(body, "后台运行检查")
        val power = getSystemService(POWER_SERVICE) as PowerManager
        val notifications = (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).areNotificationsEnabled()
        val wakeScanAt = state.prefs.getLong("wake_scan_at", 0)
        val wakeAt = state.prefs.getLong("wake_at", 0)
        val serviceStartedAt = state.prefs.getLong("service_started_at", 0)
        val serviceFailureAt = state.prefs.getLong("service_start_failed_at", 0)
        val exactRecovery = ServiceWatchdogReceiver.canScheduleExactRecovery(this)
        val recoveryAt = state.prefs.getLong("recovery_alarm_at", 0)
        val companionSupported = GaugePresenceObserver.isSupported(this)
        val companionAssociated = GaugePresenceObserver.hasAssociation(this, state.address)
        add(health, label("附近设备权限：" + (if (TripSyncService.hasPermissions(this)) "已授权" else "未授权") +
            "\n通知：" + (if (notifications) "已开启" else "未开启") +
            "\n系统电池优化：" + (if (power.isIgnoringBatteryOptimizations(packageName)) "已豁免" else "仍启用") +
            "\n息屏精确恢复：" + (if (exactRecovery) "已允许" else "未允许") +
            "\n系统伴生关联：" + (when {
                !companionSupported -> "手机系统不支持"
                companionAssociated -> "有效"
                else -> "缺失"
            }) +
            "\n仪表系统配对：" + GaugeBondManager.status(this, state.address) +
            "\n系统伴生唤醒：" + state.prefs.getString("presence", "尚未设置") +
            "\n系统 BLE 唤醒：" + state.prefs.getString("wake_scan_status", "尚未设置") +
            (if (wakeScanAt > 0) "（${date(wakeScanAt)}）" else "") +
            (if (wakeAt > 0) "\n上次被仪表唤醒：${date(wakeAt)}（${state.prefs.getString("wake_reason", "")}）" else "") +
            (if (recoveryAt > 0) "\n上次恢复闹钟执行：${date(recoveryAt)}" else "") +
            (if (serviceStartedAt > 0) "\n后台服务实际启动：${date(serviceStartedAt)}（${state.prefs.getString("service_start_reason", "")}）" else "") +
            (if (serviceFailureAt > serviceStartedAt) "\n最近启动被系统拒绝：${date(serviceFailureAt)}（${state.prefs.getString("service_start_error", "unknown")}）" else ""), 14f), 12)
        add(health, button("打开应用权限与后台设置") {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$packageName")))
        }, 10)
        if (Build.VERSION.SDK_INT >= 31 && companionSupported &&
            state.address.isNotEmpty() && !companionAssociated) {
            add(health, button("修复系统伴生关联（后台唤醒必需）") {
                bindGauge(state.address)
            }, 4)
            add(health, label("请在系统弹窗中确认当前仪表。仅保存蓝牙地址不足以获得 Android 12 以后的可靠后台启动资格。", 12f, muted), 8)
        }
        if (Build.VERSION.SDK_INT >= 31 && !exactRecovery) {
            add(health, button("允许息屏精确恢复") {
                try {
                    startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                        android.net.Uri.parse("package:$packageName")))
                } catch (_: ActivityNotFoundException) {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.parse("package:$packageName")))
                }
            }, 4)
            add(health, label("仅在仪表广播已经到达、但系统拒绝直接启动连接服务时使用一次；常规后台自检仍为低功耗非精确闹钟。", 12f, muted), 8)
        }
        if (Build.VERSION.SDK_INT in 29..30) {
            val granted = checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED
            add(health, label("后台蓝牙扫描定位权限：" + if (granted) "已允许" else "未允许，可能只在前台发现仪表", 12f, muted), 10)
            add(health, button("允许后台扫描（定位：始终允许）") {
                if (Build.VERSION.SDK_INT == 29) requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), 102)
                else startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$packageName")))
            }, 4)
        }
        add(health, button(if (power.isIgnoringBatteryOptimizations(packageName)) "已允许忽略电池优化" else "请求忽略电池优化") {
            try {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    android.net.Uri.parse("package:$packageName")))
            } catch (_: ActivityNotFoundException) {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }, 4)
        add(health, button("打开鸿蒙 / 华为应用启动管理") { openAutostartSettings() }, 4)
        add(health, label("鸿蒙 / 华为手机：在应用启动管理中允许自启动、关联启动及后台活动，必要时锁定后台任务。系统强制停止或禁止后台运行后，无法保证上车自动连接。手机端仅支持可运行 APK 的系统。", 12f, muted), 12)
        val estimate = card(body, "续航估算")
        add(estimate, label("油箱容量 ${fmt("%.1f", state.tankLitres)} L", 18f, ink, true), 10)
        add(estimate, button("校准油箱容量") {
            val entry = EditText(this).apply {
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                setText(state.tankLitres.toString())
            }.refineDialogField()
            AlertDialog.Builder(this).setTitle("油箱容量（升）").setView(entry)
                .setMessage("默认按 50 L 估算，可按车辆规格校准。不会修改车辆或仪表数据。")
                .setPositiveButton("保存") { _, _ ->
                    val litres = entry.text.toString().toDoubleOrNull()
                    if (litres != null && litres in 1.0..150.0) { state.tankLitres = litres; showTab(3) }
                    else toast("请输入 1～150 L")
                }.setNegativeButton("取消", null).show()
        }, 10)
        add(estimate, label("续航估算油耗来源", 14f, ink, true), 16)
        val sourceGroup = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        val sourceById = linkedMapOf<Int, RangeConsumptionSource>()
        RangeConsumptionSource.entries.forEach { source ->
            val option = RadioButton(this).apply {
                id = View.generateViewId()
                text = source.title
                textSize = 14f
                isChecked = source == state.rangeConsumptionSource
            }
            sourceById[option.id] = source
            sourceGroup.addView(option)
        }
        sourceGroup.setOnCheckedChangeListener { _, checkedId ->
            val selected = sourceById[checkedId] ?: return@setOnCheckedChangeListener
            if (selected != state.rangeConsumptionSource) {
                state.rangeConsumptionSource = selected
                showTab(3)
            }
        }
        add(estimate, sourceGroup, 5)
        if (state.rangeConsumptionSource != RangeConsumptionSource.FUEL_RECORDS) {
            add(estimate, button("续航修正系数  ${fmt("%.2f", state.rangeCorrectionFactor)}") {
                val entry = EditText(this).apply {
                    inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                    setText(fmt("%.2f", state.rangeCorrectionFactor))
                    selectAll()
                }.refineDialogField()
                AlertDialog.Builder(this).setTitle("续航油耗修正系数").setView(entry)
                    .setMessage("仅在续航计算时用所选油耗乘此系数；页面显示的油耗保持原值。默认 1.06。")
                    .setPositiveButton("保存") { _, _ ->
                        val factor = entry.text.toString().replace(',', '.').toDoubleOrNull()
                        if (factor != null && factor in 0.5..2.0) {
                            state.rangeCorrectionFactor = factor
                            showTab(3)
                        } else toast("请输入 0.50～2.00")
                    }.setNegativeButton("取消", null).show()
            }, 6)
        }
        add(estimate, label("最近五次按五次行程的总耗油量 ÷ 总里程计算；仪表历史使用仪表累计油耗；加油记录使用已完成加满区间的历史平均。修正系数只用于前两种续航计算。", 12f, muted), 9)
        add(estimate, button(if (state.manualFuelPercent == null) "设置当前剩余油量" else "重新校准当前剩余油量") {
            val entry = EditText(this).apply {
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                state.manualFuelPercent?.let { setText(fmt("%.1f", it)) }
            }.refineDialogField()
            AlertDialog.Builder(this).setTitle("当前剩余油量（%）").setView(entry)
                .setMessage("当车辆不支持 OBD PID 01 2F 时，App 会从此油量扣除仪表统计的燃油消耗。每次加油后重新校准即可。")
                .setPositiveButton("保存") { _, _ ->
                    val percent = entry.text.toString().replace(',', '.').toDoubleOrNull()
                    if (percent != null && percent in 0.0..100.0) {
                        state.setManualFuel(percent, state.vehicle()); showTab(0)
                    } else toast("请输入 0～100")
                }.setNegativeButton("取消", null).show()
        }, 8)
        if (state.manualFuelPercent != null) add(estimate, button("清除 App 油量估算") {
            state.clearManualFuel(); showTab(3)
        }, 6)
        add(estimate, label("优先读取车辆 PID 01 2F；若车型不输出油箱液位，可人工校准一次，之后按累计耗油量递减。", 12f, muted), 10)
        val feedback = card(body, "问题反馈")
        add(feedback, label("遇到异常或有功能建议时，可生成不含车辆记录和完整蓝牙地址的诊断摘要，并前往 GitHub Issues 提交。", 12f, muted), 8)
        add(feedback, button("打开问题反馈") { feedbackPage() }, 10)
        val legal = card(body, "使用须知与版权")
        add(legal, label("查看安全边界、本地数据与权限说明、版权归属、GPLv3 开源许可和非官方声明。", 12f, muted), 8)
        add(legal, button("查看使用须知与版权") { userNoticePage(firstRun = false) }, 10)
        add(body, label("BRZ Garage ${BuildConfig.VERSION_NAME} · 本地优先\n保留原有历史数据库。不将车辆数据上传云端，不控制车锁或发动机。", 12f, muted), 20)
        resumeAppUpdateDownloadPolling()
    }

    private fun openUserNoticeLink(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))
                .addCategory(Intent.CATEGORY_BROWSABLE))
        } catch (_: RuntimeException) {
            toast("无法打开链接，请稍后在浏览器中访问项目仓库")
        }
    }

    private fun userNoticePage(firstRun: Boolean) {
        rememberCurrentScroll()
        showingTripDetail = false
        showingRefuelDetail = false
        showingCustomTripDetail = false
        showingVehicleSettings = false
        showingGaugeSettings = false
        showingFeedback = false
        showingFirmwareUpdate = false
        showingFirstRunNotice = firstRun
        showingAppUpdate = false
        showingLegalNotice = !firstRun
        if (!firstRun) tab = 3
        content.removeAllViews()
        navigation.removeAllViews()
        navigation.visibility = View.GONE

        val body = page(if (firstRun) "知情同意与版权声明" else "使用须知与版权", if (firstRun)
            "首次使用前请完整阅读，确认后才会请求系统权限"
        else "安全边界、数据权限、开源许可与非官方声明")
        if (!firstRun) settingsBackPill(body) { showTab(3) }
        settingsSubpageHero(
            body,
            SettingsIconView.Icon.LEGAL,
            if (firstRun) "开始使用 BRZ Garage" else "BRZ Garage 使用说明",
            "测试版车辆辅助工具 · 本地优先",
            if (state.hasAcceptedCurrentUserNotice) "● 已确认第 ${UserNotice.VERSION} 版须知"
            else "○ 尚未确认",
            bookkeepingStats,
        )

        fun noticeCard(title: String, text: String) {
            val section = card(body, title)
            add(section, label(text, 13f, ink).apply {
                setLineSpacing(dp(4).toFloat(), 1.05f)
            }, 9)
        }
        noticeCard("安全与功能边界", UserNotice.SAFETY)
        noticeCard("本地数据与系统权限", UserNotice.DATA_AND_PERMISSIONS)
        noticeCard("版权与开源许可", UserNotice.COPYRIGHT_AND_LICENSE)
        noticeCard("非官方声明", UserNotice.UNOFFICIAL)
        noticeCard("确认说明", UserNotice.ACKNOWLEDGEMENT)

        val links = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        links.addView(homeDetailAction("项目源码", bookkeepingStats) {
            openUserNoticeLink(UserNotice.SOURCE_URL)
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(4) })
        links.addView(homeDetailAction("GPLv3 许可", bookkeepingStats) {
            openUserNoticeLink(UserNotice.LICENSE_URL)
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(4) })
        add(body, links, 14)
        add(body, homeDetailAction("查看完整 NOTICE", bookkeepingStats) {
            openUserNoticeLink(UserNotice.NOTICE_URL)
        }, 8)

        if (firstRun) {
            val safetyConsent = CheckBox(this).apply {
                text = "我已阅读并理解，并同意 App 按上述方式在本地处理数据"
                textSize = 13f
                setTextColor(ink)
                setPadding(dp(4), dp(8), dp(4), dp(8))
            }
            val copyrightConsent = CheckBox(this).apply {
                text = "我已阅读版权归属、GPLv3 开源许可和非官方声明"
                textSize = 13f
                setTextColor(ink)
                setPadding(dp(4), dp(8), dp(4), dp(8))
            }
            val confirmation = card(body, "请分别确认")
            add(confirmation, safetyConsent, 5)
            add(confirmation, copyrightConsent)
            add(confirmation, label(
                "勾选版权项仅表示已阅读相关声明；运行本软件本身不以接受 GPLv3 为前提。",
                11f,
                muted,
            ), 5)

            val accept = primaryBookkeepingAction("同意并继续", bookkeepingStats) {
                state.acceptCurrentUserNotice()
                showingFirstRunNotice = false
                initializeApp()
                startAcceptedRuntime()
            }.apply {
                isEnabled = false
                alpha = .45f
            }
            val updateAcceptState = {
                accept.isEnabled = safetyConsent.isChecked && copyrightConsent.isChecked
                accept.alpha = if (accept.isEnabled) 1f else .45f
            }
            safetyConsent.setOnCheckedChangeListener { _, _ -> updateAcceptState() }
            copyrightConsent.setOnCheckedChangeListener { _, _ -> updateAcceptState() }
            add(body, accept, 18)
            add(body, homeDetailAction("不同意并退出", bookkeepingMaintenance) {
                confirmDeclineUserNotice()
            }, 8)
        } else {
            val accepted = state.acceptedUserNoticeAt.takeIf { it > 0L }?.let(::date)
            add(body, homeDetailNote(
                accepted?.let { "已于 $it 确认第 ${state.acceptedUserNoticeVersion} 版使用须知。" }
                    ?: "当前版本的使用须知已确认。",
                bookkeepingStats,
            ), 14)
            add(body, homeDetailAction("撤回确认并停止使用", bookkeepingMaintenance) {
                confirmDeclineUserNotice()
            }, 8)
        }
    }

    private fun confirmDeclineUserNotice() {
        val withdrawing = state.hasAcceptedCurrentUserNotice
        AlertDialog.Builder(this)
            .setTitle(if (withdrawing) "撤回确认并停止使用？" else "不同意使用须知？")
            .setMessage(if (withdrawing)
                "撤回后将关闭自动连接、BLE 唤醒和后台同步并退出 App；手机中的现有行程与账目不会自动删除。下次启动仍可重新阅读并确认。"
            else "App 不会请求蓝牙等系统权限，也不会启动连接、后台同步或网络请求。你可以退出，之后重新打开再阅读。")
            .setNegativeButton("返回阅读", null)
            .setPositiveButton(if (withdrawing) "撤回并退出" else "退出 App") { _, _ ->
                if (withdrawing) {
                    state.withdrawUserNotice()
                    GaugePresenceObserver.stop(this)
                    BackgroundBleWake.cancel(this)
                    ServiceWatchdogReceiver.cancel(this)
                    stopService(Intent(this, TripSyncService::class.java))
                }
                finishAffinity()
            }
            .show()
    }

    private fun feedbackDiagnostics(): String {
        val phoneName = listOf(Build.MANUFACTURER, Build.MODEL)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .joinToString(" ")
            .ifBlank { "未知" }
        val firmware = state.firmwareInfo()
        val gaugeHardware = firmware?.let {
            listOf(it.board, it.variant).filter(String::isNotBlank).joinToString(" / ")
        }.orEmpty().ifBlank { "未读取" }
        return listOf(
            "App：BRZ Garage ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
            "Android：${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            "手机：$phoneName",
            "车型：${state.selectedVehicleModel.title}",
            "仪表绑定：${if (state.address.isBlank()) "未绑定" else "已绑定（蓝牙地址未包含）"}",
            "绑定地址格式：${if (BluetoothAdapter.checkBluetoothAddress(state.address)) "有效" else "无效或未绑定"}",
            "仪表系统配对：${GaugeBondManager.status(this, state.address)}",
            "系统伴生唤醒：${state.prefs.getString("presence", "尚未设置")}",
            "系统 BLE 唤醒：${state.prefs.getString("wake_scan_status", "尚未设置")}",
            "仪表连接：${if (state.connected) "已连接" else "未连接"}",
            "同步服务：${if (TripSyncService.running) "运行中" else "未运行"}",
            "自动连接：${if (state.automatic) "已开启" else "已关闭"}",
            "仪表固件：${state.firmwareVersion ?: "未读取"}",
            "仪表硬件：$gaugeHardware",
        ).joinToString("\n") + "\n\n" + AppCrashDiagnostics.summary(this)
    }

    private fun feedbackTemplate(): String = """
        ### 问题描述
        请简要说明遇到的问题或建议。

        ### 复现步骤
        1. 请填写第一步
        2. 请填写第二步
        3. 请填写出现问题的操作

        ### 期望结果
        请填写期望结果

        ### 实际结果
        请填写实际结果

        ### 附件
        如方便，请补充截图或录屏；提交前请遮挡车牌、蓝牙地址等个人信息。

        ### 诊断信息
        ```text
        ${feedbackDiagnostics()}
        ```
    """.trimIndent()

    private fun copyFeedbackTemplate() {
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("BRZ Garage 问题反馈", feedbackTemplate()))
        toast("反馈模板已复制，可粘贴到 GitHub 或其他沟通渠道")
    }

    private fun openFeedbackIssue() {
        val uri = android.net.Uri.parse(FEEDBACK_ISSUES_URL).buildUpon()
            .appendQueryParameter("title", "[问题反馈] 请简要描述问题")
            .appendQueryParameter("body", feedbackTemplate())
            .build()
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE))
        } catch (_: RuntimeException) {
            copyFeedbackTemplate()
            AlertDialog.Builder(this)
                .setTitle("无法打开浏览器")
                .setMessage("反馈模板已经复制。你可以稍后打开项目 GitHub Issues 并粘贴提交。")
                .setPositiveButton("知道了", null)
                .show()
        }
    }

    private fun feedbackPage() {
        rememberCurrentScroll()
        showingTripDetail = false
        showingRefuelDetail = false
        showingCustomTripDetail = false
        showingVehicleSettings = false
        showingGaugeSettings = false
        showingFirmwareUpdate = false
        showingFeedback = true
        showingAppUpdate = false
        tab = 3
        content.removeAllViews()
        navigation.removeAllViews()
        navigation.visibility = View.GONE

        val body = page("问题反馈", "报告异常、提出建议或补充兼容性信息")
        settingsBackPill(body) { showTab(3) }
        settingsSubpageHero(
            body,
            SettingsIconView.Icon.FEEDBACK,
            "帮助我们改进",
            "通过 GitHub Issues 跟踪处理进度",
            "提交前可检查和修改全部内容",
            bookkeepingStats,
        )

        val guide = card(body, "怎样反馈更容易定位")
        add(guide, label("请尽量写明发生场景、复现步骤、期望结果和实际结果；界面或显示问题可附截图，连接问题可说明仪表是否上电及手机系统版本。", 13f, ink, true), 8)
        add(guide, label("反馈入口会打开外部 GitHub 页面，需要网络和 GitHub 账号。点击按钮不会直接提交，仍可在网页中检查和删除预填内容。", 11f, muted), 8)

        val diagnostics = card(body, "脱敏诊断信息")
        add(diagnostics, label(feedbackDiagnostics(), 12f, ink).apply {
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = rounded(Color.rgb(247, 248, 251), 13)
        }, 8)
        add(diagnostics, label("诊断包包含最近一次异常类型、代码堆栈和绑定步骤；不记录异常消息、行程或完整蓝牙地址，不会自动上传。复现后重新打开本页，复制反馈模板即可。", 11f, muted), 8)

        add(body, primaryBookkeepingAction("在 GitHub 提交问题", bookkeepingStats) {
            openFeedbackIssue()
        }, 14)
        add(body, button("复制反馈模板") { copyFeedbackTemplate() }, 8)
        add(body, label("如果问题涉及安全、隐私或不适合公开的信息，请不要在公开 Issue 中填写敏感数据。", 11f, muted), 14)
    }

    private fun vehicleSettingsPage() {
        rememberCurrentScroll()
        showingTripDetail = false
        showingRefuelDetail = false
        showingCustomTripDetail = false
        showingGaugeSettings = false
        showingFeedback = false
        showingFirmwareUpdate = false
        showingVehicleSettings = true
        showingVehicle3D = false
        showingAppUpdate = false
        tab = 3
        content.removeAllViews()
        navigation.removeAllViews()
        navigation.visibility = View.GONE
        val body = page("车辆设置", "车辆资料、里程与续航")
        settingsBackPill(body) { showTab(3) }
        settingsSubpageHero(
            body,
            SettingsIconView.Icon.VEHICLE,
            state.vehicleDisplayName,
            "${state.selectedVehicleModel.title} · ${fmt("%.0f km", currentMileageEstimate().distanceM / 1000.0)}",
            if (state.connected) "● 仪表已连接" else "○ 仪表未连接",
            bookkeepingFuel,
        )

        settingsListGroup(body, listOf(
            settingsListRow(SettingsIconView.Icon.VEHICLE, "首页车辆名称",
                "最多 $MAX_VEHICLE_DISPLAY_NAME_LENGTH 个字符，仅保存在手机本地",
                bookkeepingFuel, value = state.vehicleDisplayName,
                action = { showVehicleDisplayNameDialog() }),
            settingsListRow(SettingsIconView.Icon.PLATE, "首页车牌", "生成并安装自定义车牌图案",
                bookkeepingFuel, action = {
                    startActivity(Intent(this, LicensePlateGeneratorActivity::class.java))
                }),
            vehicle3DSettingsRow(),
        ))

        val registration = state.vehicleRegistration()
        val registrationCard = card(body, "车辆注册登记与年检")
        settingsReadOnlyRow(registrationCard, "初次注册日期", registration?.registeredDay?.let { LocalDate.ofEpochDay(it).toString() } ?: "未填写")
        settingsReadOnlyRow(registrationCard, "检验有效期止", registration?.inspectionDueDay?.let { LocalDate.ofEpochDay(it).toString() } ?: "待计算 / 核对")
        if (registration != null) {
            val plan = deadlineTracks(emptyList(), LocalDate.now(), mapOf(expenseDeviceId() to registration)).single()
            add(registrationCard, label(plan.status, 20f, bookkeepingFuel, true), 8)
            add(registrationCard, label(plan.detail, 11f, muted), 6)
            add(registrationCard, button("本次已办结 · 计算下一有效期") { editVehicleRegistration(completed = true) }, 8)
        }
        add(registrationCard, button(if (registration == null) "填写车辆注册信息" else "编辑注册资料 / 校准有效期") { editVehicleRegistration() }, 8)
        add(registrationCard, label("初次填写按注册日期计算预计周期，保存后保持该期到期日；办结后再推进。实际有效期可按交管12123校准。", 11f, muted), 6)

        val settings = state.gaugeSettings()
        val model = card(body, "车型设置")
        editableVehicleModel(model, settings?.vehicleProfile)

        val refuel = card(body, "自动加油识别")
        editableRefuelThreshold(refuel, settings?.refuelThresholdMl)
        add(refuel, label(
            if (settings == null) "等待仪表设置数据；车型仍可先保存在手机，识别阈值需连接支持该功能的仪表后调整。"
            else "仪表设置读取时间：${date(state.gaugeSettingsAt)}",
            11f,
            muted,
        ), 5)

        val range = card(body, "油箱与续航")
        settingsReadOnlyRow(range, "油箱容量", fmt("%.1f L", state.tankLitres), bookkeepingFuel)
        settingsReadOnlyRow(range, "油耗来源", state.rangeConsumptionSource.title)
        if (state.rangeConsumptionSource != RangeConsumptionSource.FUEL_RECORDS) {
            settingsReadOnlyRow(range, "续航修正系数", fmt("%.2f", state.rangeCorrectionFactor))
        }
        add(range, button("调整油箱容量") {
            val entry = EditText(this).apply {
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                setText(state.tankLitres.toString())
                selectAll()
            }.refineDialogField()
            AlertDialog.Builder(this).setTitle("油箱容量（升）").setView(entry)
                .setMessage("默认按 50 L 估算，可按车辆规格校准。")
                .setPositiveButton("保存") { _, _ ->
                    val litres = entry.text.toString().replace(',', '.').toDoubleOrNull()
                    if (litres != null && litres in 1.0..150.0) {
                        state.tankLitres = litres
                        vehicleSettingsPage()
                    } else toast("请输入 1～150 L")
                }.setNegativeButton("取消", null).show()
        }, 10)
        add(range, label("续航估算油耗来源", 12f, muted, true), 14)
        val sourceGroup = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        val sourceById = linkedMapOf<Int, RangeConsumptionSource>()
        RangeConsumptionSource.entries.forEach { source ->
            val option = RadioButton(this).apply {
                id = View.generateViewId()
                text = source.title
                textSize = 14f
                minHeight = dp(46)
                buttonTintList = android.content.res.ColorStateList.valueOf(bookkeepingFuel)
                isChecked = source == state.rangeConsumptionSource
            }
            sourceById[option.id] = source
            sourceGroup.addView(option)
        }
        sourceGroup.setOnCheckedChangeListener { _, checkedId ->
            val selected = sourceById[checkedId] ?: return@setOnCheckedChangeListener
            if (selected != state.rangeConsumptionSource) {
                state.rangeConsumptionSource = selected
                vehicleSettingsPage()
            }
        }
        add(range, sourceGroup, 4)
        if (state.rangeConsumptionSource != RangeConsumptionSource.FUEL_RECORDS) {
            add(range, button("调整续航修正系数") {
                val entry = EditText(this).apply {
                    inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                    setText(fmt("%.2f", state.rangeCorrectionFactor))
                    selectAll()
                }.refineDialogField()
                AlertDialog.Builder(this).setTitle("续航油耗修正系数").setView(entry)
                    .setMessage("仅用于续航计算，默认 1.06。")
                    .setPositiveButton("保存") { _, _ ->
                        val factor = entry.text.toString().replace(',', '.').toDoubleOrNull()
                        if (factor != null && factor in 0.5..2.0) {
                            state.rangeCorrectionFactor = factor
                            vehicleSettingsPage()
                        } else toast("请输入 0.50～2.00")
                    }.setNegativeButton("取消", null).show()
            }, 6)
        }
        add(range, label("设置直接在本页完成，不再跳转到经典设置。",
            11f, muted), 10)
    }
    private fun editVehicleRegistration(completed: Boolean = false) {
        val device = expenseDeviceId()
        val previous = state.vehicleRegistration(device)
        var registered = previous?.registeredDay?.let(LocalDate::ofEpochDay)
        var regular = previous?.regularPrivateCar ?: true
        var estimated = previous?.estimated ?: true
        var due = previous?.inspectionDueDay?.let(LocalDate::ofEpochDay)
        if (completed) {
            due = if (regular && registered != null && due != null) nextInspectionDue(registered!!, due!!) else null
            estimated = true
        }
        val form = column().apply { setPadding(dp(20), dp(8), dp(20), dp(8)) }
        add(form, label("中国大陆车辆资料。初次注册日期取自行驶证，车龄从该日期起算。", 12f, muted))
        val registrationPick = button(registered?.toString() ?: "选择初次注册日期") {}
        add(form, label("初次注册日期", 12f, muted, true), 12); add(form, registrationPick, 4)
        val regularSwitch = CheckBox(this).apply {
            text = "适用常规私家车规则"; isChecked = regular
            textSize = 14f; buttonTintList = android.content.res.ColorStateList.valueOf(bookkeepingFuel)
        }
        add(form, regularSwitch, 10)
        add(form, label("9座及以下非营运小微型客车，面包车除外；有人员伤亡事故、非法改装处罚等特殊情形时取消勾选，按交管实际有效期填写。", 11f, muted), 4)
        val duePick = button(due?.toString() ?: "待计算 / 选择实际有效期") {}
        add(form, label(if (completed) "办结后的下一检验有效期止" else "检验有效期止", 12f, muted, true), 12)
        add(form, duePick, 4)
        val explanation = label("", 11f, muted)
        add(form, explanation, 7)
        fun renderDraft() {
            registrationPick.text = registered?.toString() ?: "选择初次注册日期"
            duePick.text = due?.toString() ?: "待计算 / 选择实际有效期"
            explanation.text = (if (estimated) "按规则预计，需核对12123。" else "已按实际有效期校准。") +
                (if (!completed) "初次估算假定往期均已办结；可手动改为实际有效期，之后不会按今天日期自动跳期。" else "仅在本次已办结后保存；请核对新有效期。") +
                due?.let { "\n${inspectionAction(registered, it, regular)}\n办理窗口 ${inspectionWindow(it)} 至 $it" }.orEmpty()
        }
        fun calculateInitial() {
            due = if (regular && registered != null) initialInspectionDue(registered!!, LocalDate.now()) else null
            estimated = true; renderDraft()
        }
        registrationPick.setOnClickListener {
            val value = registered ?: LocalDate.now()
            DatePickerDialog(this, { _, y, m, d ->
                registered = LocalDate.of(y,m+1,d)
                if (estimated && !completed) calculateInitial() else renderDraft()
            },value.year,value.monthValue-1,value.dayOfMonth).show()
        }
        regularSwitch.setOnCheckedChangeListener { _, checked ->
            regular = checked
            if (estimated) {
                if (!completed) calculateInitial() else { due = null; renderDraft() }
            } else renderDraft()
        }
        duePick.setOnClickListener {
            val value = due ?: LocalDate.now()
            DatePickerDialog(this, { _, y, m, _ ->
                due = YearMonth.of(y,m+1).atEndOfMonth(); estimated = false; renderDraft()
            },value.year,value.monthValue-1,value.dayOfMonth).show()
        }
        if (!completed) add(form, button("按注册日期自动计算预计有效期") {
            if (registered == null) toast("先填写初次注册日期")
            else if (!regular) toast("特殊车辆请直接选择交管12123实际有效期") else calculateInitial()
        }, 8)
        add(form, label("第2/4/8年免上线领标，第6/10年上线，10年后每年上线。年检费用可另在记账录入，不影响这里的办结状态。", 11f, muted), 8)
        renderDraft()
        val dialog = AlertDialog.Builder(this).setTitle(if (completed) "本次已办结 · 更新年检周期" else "车辆注册登记信息")
            .setView(ScrollView(this).apply { addView(form) }).setNegativeButton("取消",null).setPositiveButton("保存",null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val day = registered
                if (day == null || day.isAfter(LocalDate.now()) || day.toEpochDay() < 0) { toast("请填写有效的初次注册日期"); return@setOnClickListener }
                if (regular && due == null && !completed) due = initialInspectionDue(day, LocalDate.now())
                if (completed && due == null) { toast("请填写办结后的实际有效期"); return@setOnClickListener }
                if (due != null && (due!!.isBefore(day) || due!!.toEpochDay() > 47482)) { toast("请核对检验有效期"); return@setOnClickListener }
                if (completed && previous?.inspectionDueDay != null && due!!.toEpochDay() <= previous.inspectionDueDay) { toast("办结后的有效期应晚于原有效期；纠错请使用编辑资料"); return@setOnClickListener }
                state.saveVehicleRegistration(VehicleRegistration(day.toEpochDay(),regular,due?.toEpochDay(),estimated),device)
                LedgerReminderJob.refresh(this)
                dialog.dismiss()
                if (showingVehicleSettings) vehicleSettingsPage() else if (tab == 2) showTab(2)
            }
        }
        dialog.show()
    }
    private fun showVehicleDisplayNameDialog() {
        val entry = EditText(this).apply {
            setText(state.vehicleDisplayName)
            selectAll()
            isSingleLine = true
            maxLines = 1
            filters = arrayOf(InputFilter.LengthFilter(MAX_VEHICLE_DISPLAY_NAME_LENGTH))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }.refineDialogField()
        AlertDialog.Builder(this).setTitle("首页车辆名称").setView(entry)
            .setMessage("最多 $MAX_VEHICLE_DISPLAY_NAME_LENGTH 个字符，仅保存在手机本地；换行会自动移除。")
            .setPositiveButton("保存") { _, _ ->
                state.vehicleDisplayName = entry.text.toString()
                vehicleSettingsPage()
            }.setNegativeButton("取消", null).show()
    }
    private fun appUpdateCard(body: LinearLayout) {
        val update = card(body, "手机 App 更新")
        val download = AppUpdater.downloadState(this)
        val statusMessage = when {
            appUpdateChecking -> "正在通过 GitHub 官方检查最新版本…"
            appUpdateCheckError != null -> appUpdateCheckError!!
            download.status in setOf(AppDownloadStatus.DOWNLOADING,
                AppDownloadStatus.READY, AppDownloadStatus.FAILED) -> download.message
            appUpdateCheck != null -> appUpdateCheck!!.message
            download.status != AppDownloadStatus.NONE -> download.message
            else -> "尚未检查更新"
        }
        add(update, label(
            "当前版本：v${BuildConfig.VERSION_NAME}\n$statusMessage",
            15f,
            if (download.status == AppDownloadStatus.FAILED || appUpdateCheckError != null) accent else ink,
            true
        ), 8)
        if (download.status == AppDownloadStatus.DOWNLOADING) {
            add(update, label(
                if (download.progress > 0) "下载进度：${download.progress}%"
                else "下载进度：正在获取安装包大小…",
                13f,
                ink,
                true,
            ), 8)
            update.addView(ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progress = download.progress
                isIndeterminate = download.progress <= 0
                progressTintList = android.content.res.ColorStateList.valueOf(accent)
                progressBackgroundTintList = android.content.res.ColorStateList.valueOf(
                    Color.rgb(224, 227, 232))
                indeterminateTintList = android.content.res.ColorStateList.valueOf(accent)
            }, LinearLayout.LayoutParams(-1, dp(8)).apply { topMargin = dp(6) })
        }
        add(update, button(if (appUpdateChecking) "正在检查…" else "检查 App 最新版本") {
            checkAppUpdate()
        }.apply {
            isEnabled = !appUpdateChecking && download.status != AppDownloadStatus.DOWNLOADING
        }, 10)
        val downloadable = when {
            appUpdateCheck?.release?.apkUrl != null -> appUpdateCheck?.release
            download.status == AppDownloadStatus.FAILED -> download.release
            else -> null
        }
        if (downloadable?.apkUrl != null && download.status != AppDownloadStatus.READY) {
            add(update, button(if (download.status == AppDownloadStatus.FAILED)
                "重新下载 v${downloadable.version}" else "下载并安装 v${downloadable.version}") {
                confirmAppUpdateDownload(downloadable)
            }.apply { isEnabled = download.status != AppDownloadStatus.DOWNLOADING }, 5)
        }
        if (download.status == AppDownloadStatus.READY) {
            add(update, button("安装已下载的 v${download.release?.version ?: "新版本"}") {
                requestInstallDownloadedUpdate()
            }, 5)
        }
        val release = appUpdateCheck?.release ?: download.release
        if (release != null && release.htmlUrl.isNotBlank()) {
            add(update, button("查看 GitHub Release") {
                startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(release.htmlUrl)))
            }, 5)
        }
        add(update, label(
            "更新会优先连接本项目 GitHub 官方 Release；官方版本查询或 APK 下载失败时，自动切换国内镜像。下载完成后会校验文件 SHA-256、包名、版本和 BRZ Garage 固定签名，再交给 Android 系统安装；覆盖安装会保留行程和加油记录。",
            12f, muted), 9)
    }
    // Only refresh the update page or settings overview, never an unrelated subpage.
    private fun isSettingsOverviewVisible(): Boolean = tab == 3 && currentPageKey() == 3

    private fun refreshAppUpdateUi() {
        when {
            showingAppUpdate -> appUpdatePage()
            isSettingsOverviewVisible() -> showTab(3)
        }
    }

    private fun checkAppUpdate() {
        if (appUpdateChecking) return
        appUpdateChecking = true
        appUpdateCheckError = null
        refreshAppUpdateUi()
        AppUpdater.checkAsync(this) { result ->
            if (isFinishing || isDestroyed) return@checkAsync
            appUpdateChecking = false
            result.onSuccess {
                appUpdateCheck = it
                appUpdateCheckError = null
            }.onFailure {
                appUpdateCheck = null
                appUpdateCheckError = "检查失败：${it.message ?: "网络不可用"}"
            }
            refreshAppUpdateUi()
        }
    }
    private fun confirmAppUpdateDownload(release: AppRelease) {
        AlertDialog.Builder(this)
            .setTitle("下载 BRZ Garage v${release.version}")
            .setMessage("安装包会先从本项目 GitHub 官方 Release 下载；若官方连接失败，App 会自动切换国内镜像。下载完成后会校验 SHA-256、版本和固定签名，再打开 Android 系统安装界面。\n\n覆盖安装会保留现有行程、加油记录和设置。")
            .setPositiveButton("下载") { _, _ ->
                try {
                    AppUpdater.startDownload(this, release)
                    appUpdatePromptedDownloadId = -1L
                    toast("已交给系统下载")
                    refreshAppUpdateUi()
                    resumeAppUpdateDownloadPolling()
                } catch (error: RuntimeException) {
                    toast("无法开始下载：${error.message ?: "系统错误"}")
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }
    private fun resumeAppUpdateDownloadPolling() {
        if (appUpdatePollScheduled || isFinishing || isDestroyed) return
        if (AppUpdater.downloadState(this).status != AppDownloadStatus.DOWNLOADING) return
        appUpdatePollScheduled = true
        handler.postDelayed(appUpdatePoll, 800L)
    }
    private fun refreshAppUpdateDownload() {
        if (isFinishing || isDestroyed) return
        val snapshot = AppUpdater.downloadState(this)
        val changed = snapshot.status != appUpdateLastStatus || snapshot.progress != appUpdateLastProgress
        appUpdateLastStatus = snapshot.status
        appUpdateLastProgress = snapshot.progress
        if (changed) refreshAppUpdateUi()
        if (snapshot.status == AppDownloadStatus.DOWNLOADING) {
            if (!appUpdatePollScheduled) {
                appUpdatePollScheduled = true
                handler.postDelayed(appUpdatePoll, 1000L)
            }
        } else if (snapshot.status == AppDownloadStatus.READY &&
            snapshot.downloadId != appUpdatePromptedDownloadId &&
            (showingAppUpdate || isSettingsOverviewVisible())) {
            appUpdatePromptedDownloadId = snapshot.downloadId
            AlertDialog.Builder(this)
                .setTitle("App 更新已下载")
                .setMessage("v${snapshot.release?.version ?: "新版本"} 已完成版本和签名校验。是否现在打开 Android 系统安装界面？")
                .setPositiveButton("现在安装") { _, _ -> requestInstallDownloadedUpdate() }
                .setNegativeButton("稍后", null)
                .show()
        }
    }
    private fun requestInstallDownloadedUpdate() {
        try {
            when (AppUpdater.installDownloaded(this)) {
                AppInstallResult.STARTED -> Unit
                AppInstallResult.NEED_PERMISSION -> AlertDialog.Builder(this)
                    .setTitle("允许安装此来源的应用")
                    .setMessage("Android 需要你为 BRZ Garage 单独开启一次“安装未知应用”权限。该权限仅允许本 App 请求系统安装界面；下载的 APK 仍会先经过包名、版本和签名校验。")
                    .setPositiveButton("打开系统设置") { _, _ ->
                        appUpdateInstallAfterPermission = true
                        try {
                            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                android.net.Uri.parse("package:$packageName")))
                        } catch (_: ActivityNotFoundException) {
                            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                android.net.Uri.parse("package:$packageName")))
                        }
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
        } catch (error: RuntimeException) {
            AlertDialog.Builder(this)
                .setTitle("无法安装更新")
                .setMessage(error.message ?: "安装包不可用，请重新检查并下载。")
                .setPositiveButton("知道了", null)
                .show()
        }
    }
    private fun firmwareUpdateCard(body: LinearLayout) {
        val update = card(body, "仪表固件更新")
        val embedded = runCatching { EmbeddedFirmware.metadata(this) }.getOrNull()
        val assessment = embedded?.let { EmbeddedFirmware.assess(state.firmwareInfo(), it) }
        add(update, label(
            "仪表当前：${state.firmwareVersion?.let { "v$it" } ?: "等待连接后读取"}\n" +
                "App 内置：${embedded?.device?.version?.let { "v$it" } ?: "固件包不可用"}",
            15f, ink, true), 8)
        val active = state.firmwareUpdateActive || state.bootMediaActive
        val stageMessage = if (state.bootMediaActive) "正在设置开机画面，请稍候"
            else if (state.firmwareUpdateStage == "idle" && assessment != null)
            assessment.message else state.firmwareUpdateMessage
        add(update, label(stageMessage, 13f,
            if (state.firmwareUpdateStage in setOf("failed")) accent else muted, true), 8)
        add(update, label(
            "安全提示：检查更新和更新固件期间，仪表可能暂停 OBD 采集、行程记录与统计。请停车后操作，严禁在行驶中使用此功能。",
            12f, accent, true), 10)
        if (active || state.firmwareUpdateProgress > 0 && state.firmwareUpdateStage in setOf("complete", "failed")) {
            add(update, ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progress = state.firmwareUpdateProgress
                isIndeterminate = state.firmwareUpdateStage in setOf("preparing", "wifi")
            }, 6)
        }
        add(update, button("扫描是否需要更新") {
            if (!state.connected) {
                toast("请保持仪表上电，等待连接后再扫描")
            } else {
                AlertDialog.Builder(this)
                    .setTitle("确认已停车")
                    .setMessage("检查固件信息时，仪表可能暂时无法采集 OBD 数据或记录行程。请勿在行驶中操作。\n\n确认车辆已经停稳并处于安全位置后再继续。")
                    .setPositiveButton("已停车，开始检查") { _, _ ->
                        if (!TripSyncService.checkFirmware(this))
                            toast("无法启动固件扫描，请检查附近设备权限")
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
        }.apply { isEnabled = state.connected && !active }, 8)
        val canStart = state.connected && !active && state.firmwareUpdateStage == "available" &&
            assessment?.canUpdate == true
        add(update, button("手动进入 OTA 并更新") {
            AlertDialog.Builder(this)
                .setTitle("更新仪表固件")
                .setMessage("只有点击下方确认后，App 才会命令仪表进入一次性 OTA 模式；连接或扫描更新不会自动进入。\n\nOTA 期间仪表暂停 OBD 采集、行程记录和统计，请勿在行驶中操作。请确认车辆已经停稳、仪表供电稳定，并让 App 保持在前台。成功、失败、断开或等待超时后，仪表都会重启回正常模式。\n\n仅写入备用应用分区；NVS 设置、累计数据、未同步行程和开机媒体不会被擦除。校验失败不会切换启动分区。")
                .setPositiveButton("已停车，确认更新") { _, _ ->
                    requestFirmwareWifiPermissionAndStart(EmbeddedFirmware.LATEST_PACKAGE_ID)
                }
                .setNegativeButton("取消", null).show()
        }.apply { isEnabled = canStart }, 5)
        add(update, button("选择历史版本回滚") {
            showFirmwareRollbackPicker()
        }.apply { isEnabled = state.connected && !active }, 5)
        add(update, label(
            "回滚有风险：旧版本会缺少部分新功能；操作期间停止数据记录。请先完成行程同步，并确保车辆停稳、仪表持续供电。",
            12f, accent, true), 8)
        add(update, label(
            "安全机制：仅手动确认进入 OTA → 型号与屏幕强制匹配 → 64 KB 分块重试/续传 → 完整 SHA‑256 校验 → 写入并回读备用分区 → 必定重启退出 OTA；新固件启动异常时自动回滚。",
            11f, muted), 8)
    }
    private fun showFirmwareRollbackPicker() {
        val packages = runCatching { EmbeddedFirmware.historical(this) }.getOrElse {
            toast("历史固件清单不可用：${it.message ?: "格式错误"}")
            return
        }
        if (packages.isEmpty()) {
            toast("App 内暂无可用的历史固件")
            return
        }
        val labels = packages.map { "${it.displayName} · v${it.device.version}" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("选择历史固件")
            .setItems(labels) { _, index -> confirmFirmwareRollback(packages[index]) }
            .setNegativeButton("取消", null)
            .show()
    }
    private fun confirmFirmwareRollback(firmware: EmbeddedFirmwareMetadata) {
        val assessment = EmbeddedFirmware.assessRollback(state.firmwareInfo(), firmware)
        if (!assessment.canUpdate || !assessment.updateAvailable) {
            AlertDialog.Builder(this)
                .setTitle("暂时不能回滚")
                .setMessage(assessment.message)
                .setPositiveButton("知道了", null)
                .show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("固件回滚风险提示")
            .setMessage("即将回滚至 v${firmware.device.version}，请确认你已了解以下风险：\n\n• 回滚后部分新功能会暂时不可用，界面和运行逻辑会恢复为旧版本。\n• OTA 期间会暂停 OBD 采集、行程记录和统计，严禁在行驶中操作。\n• 供电中断、手机离开或无线连接异常可能导致更新失败；仪表通常会保留原固件或自动回滚，但任何固件操作都不能保证绝对无风险。\n• 固件回滚不是数据恢复，无法找回已经删除或修改的数据。建议先等待行程全部同步完成。\n\n请保持车辆停稳、仪表持续供电，并让 App 留在前台。本数据安全版仅写入备用应用分区，不主动擦除 NVS、累计数据、里程、行程详情、未同步行程或开机媒体。")
            .setPositiveButton("已停车并了解风险，确认回滚") { _, _ ->
                requestFirmwareWifiPermissionAndStart(firmware.packageId)
            }
            .setNegativeButton("取消", null)
            .show()
    }
    private fun requestFirmwareWifiPermissionAndStart(packageId: String) {
        firmwarePackagePendingPermission = packageId
        val wifiPermissions = if (Build.VERSION.SDK_INT >= 33)
            arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        val missing = wifiPermissions.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) {
            updateAfterWifiPermission = true
            requestPermissions(missing.toTypedArray(), 103)
            return
        }
        startFirmwareUpdate()
    }
    private fun startFirmwareUpdate() {
        updateAfterWifiPermission = false
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (!TripSyncService.updateFirmware(this, firmwarePackagePendingPermission)) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            toast("无法启动固件更新，请确认仪表已连接且权限完整")
        } else {
            toast("已进入安全更新流程，请保持仪表供电并让 App 留在前台")
            if (showingFirmwareUpdate) firmwareUpdatePage() else showTab(3)
        }
    }
    private fun gaugeSettingsPage() {
        rememberCurrentScroll()
        showingTripDetail = false
        showingRefuelDetail = false
        showingCustomTripDetail = false
        showingVehicleSettings = false
        showingFeedback = false
        showingFirmwareUpdate = false
        showingGaugeSettings = true
        showingAppUpdate = false
        content.removeAllViews()
        navigation.removeAllViews()
        navigation.visibility = View.GONE
        val body = page("仪表设置", "页面、亮度与设备参数")
        settingsBackPill(body) { showTab(3) }
        settingsSubpageHero(
            body,
            SettingsIconView.Icon.GAUGE,
            "SkyGauge",
            state.firmwareVersion?.let { "固件 v$it" } ?: "等待读取固件版本",
            if (state.connected) "● 当前已连接" else "○ 当前未连接",
            bookkeepingMaintenance,
        )
        val settings = state.gaugeSettings()
        val received = card(body, "基本信息")
        settingsReadOnlyRow(received, "仪表固件",
            state.firmwareVersion?.let { "v$it" }, bookkeepingMaintenance)
        add(received, label(if (settings == null) {
            if (state.address.isEmpty()) "尚未绑定仪表。当前先显示完整参数结构，绑定并连接后自动填入实际值。"
            else "等待仪表设置数据。当前先显示完整参数结构；请保持仪表上电并等待自动连接。"
        } else "已读取仪表设置 · ${date(state.gaugeSettingsAt)} · 协议 v${settings.version}",
            12f, if (settings == null) muted else ink, settings != null), 10)

        settingsListGroup(body, listOf(
            settingsListRow(SettingsIconView.Icon.DISPLAY, "仪表页面设置", "表盘编排、默认启动页和仪表朝向",
                bookkeepingMaintenance, action = { startActivity(Intent(this, GaugePagesActivity::class.java)) }),
            settingsListRow(SettingsIconView.Icon.AUTOSTART, "开机动画自定义", "视频、GIF、图片与默认画面",
                bookkeepingMaintenance, action = { startActivity(Intent(this, BootMediaActivity::class.java)) }),
        ))

        val basic = card(body, "基本设置")
        frozenChoice(basic, "OBD 协议", obdProtocolNames(), settings?.protocol)
        frozenValue(basic, "ELM327 名称", settings?.obdName?.ifEmpty { "未设置" })
        frozenValue(basic, "ELM327 MAC", settings?.obdMac?.let(::formatMac))
        frozenChoice(basic, "主题", listOf("DEFAULT", "AMBER", "OCEAN"), settings?.theme)
        editableBrightness(basic, state.pendingDisplay(1)?.toIntOrNull() ?: settings?.brightness)
        add(basic, label("车型与自动加油识别阈值已归入车辆设置。", 11f, muted), 7)

        val warning = card(body, "提醒设置")
        frozenValue(warning, "转速黄线", settings?.rpmWarning?.let { "$it rpm" })
        frozenSwitch(warning, "转速闪烁", settings?.rpmWarnAnimation)
        frozenSwitch(warning, "多表联动闪烁", settings?.rpmWarnLinked)
        frozenValue(warning, "刹车温度提醒", settings?.brakeTempWarningC?.let { "$it °C" })
        frozenValue(warning, "机油压力提醒", settings?.oilPressureWarningX10?.let { fmt("%.1f bar", it / 10.0) })

        val chart = card(body, "图表报警阈值")
        repeat(12) { index ->
            frozenValue(chart, displayItemName(index), settings?.chartAlarms?.getOrNull(index)?.let { formatChartAlarm(index, it) })
        }

        val other = card(body, "联动与启动")
        frozenChoice(other, "仪表角色", listOf("MASTER", "SLAVE", "STANDALONE"), settings?.deviceRole)
        frozenChoice(other, "仪表位置", listOf("第 1 表", "第 2 表", "第 3 表"), settings?.devicePosition?.takeIf { it in 1..3 }?.minus(1))
        frozenChoice(other, "联动开机动画", listOf("关闭", "RACE", "VIDEO"), settings?.introMode)
        frozenChoice(other, "启动画面", listOf("默认图片", "自定义图片", "自定义动画"), settings?.bootMode)
        frozenSwitch(other, "RaceChrono 服务", settings?.raceChronoEnabled)
        frozenValue(other, "主表 MAC", settings?.masterMac?.let(::formatMac))
        frozenValue(other, "行程合并间隔", settings?.let { "${it.tripMergeMinutes} 分钟" + if (it.tripMergeLocked) "（固件锁定）" else "" })
    }
    private fun editableVehicleModel(parent: LinearLayout, gaugeProfile: Int?) {
        add(parent, label("车型", 12f, muted), 12)
        val selectedAtOpen = state.selectedVehicleModel
        var selected = selectedAtOpen
        val group = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        SupportedVehicleModel.entries.forEach { model ->
            group.addView(RadioButton(this).apply {
                id = View.generateViewId()
                tag = model
                text = model.title
                textSize = 14f
                isChecked = model == selectedAtOpen
            })
        }
        group.setOnCheckedChangeListener { radioGroup, checkedId ->
            selected = radioGroup.findViewById<RadioButton>(checkedId)?.tag as? SupportedVehicleModel
                ?: selectedAtOpen
        }
        add(parent, group, 3)
        val pending = state.pendingVehicleProfile
        val gaugeModel = SupportedVehicleModel.fromProfileIndex(gaugeProfile)
        add(parent, label(when {
            pending != null -> "待同步到仪表：${state.selectedVehicleModel.title}"
            gaugeProfile == null -> "仪表当前车型：等待连接后读取"
            gaugeModel != null -> "仪表当前车型：${gaugeModel.title}"
            else -> "仪表当前为未开放配置（编号 $gaugeProfile）"
        }, 11f, if (pending != null) accent else muted), 5)
        add(parent, primaryBookkeepingAction("保存并同步车型", bookkeepingFuel) {
            val dispatched = TripSyncService.setVehicleModel(this, selected)
            toast(if (dispatched) {
                "${selected.title} 已保存，将在同步空闲后写入仪表"
            } else {
                "${selected.title} 已保存在手机，连接仪表后自动同步"
            })
            vehicleSettingsPage()
        }, 5)
        add(parent, label("自动挡需固件 4.1.0 或更新版本；关闭挡位显示，基础数据和油耗待实车验证。自动变速箱油按对应年款手册维护，不套用手动挡周期。切换后首页车辆图立即变化。ZC6 使用与 ZD8 相同的单路 OBD/PID 采集结构，并保留 FA20 专用机油温度请求；车型命令不会打断正在进行的授时、行程或车辆数据同步。", 11f, muted), 5)
    }
    private fun frozenChoice(parent: LinearLayout, name: String, choices: List<String>, selected: Int?) {
        val value = when {
            selected == null -> null
            selected in choices.indices -> choices[selected]
            else -> "未知值 ($selected)"
        }
        settingsReadOnlyRow(parent, name, value)
    }
    private fun editableBrightness(parent: LinearLayout, value: Int?) {
        add(parent, label("日间亮度", 12f, muted), 12)
        val initial = (value ?: 100).coerceIn(10, 100)
        var selected = initial
        val valueLabel = label("$initial%", 16f,
            if (value == null) muted else ink, true)
        add(parent, valueLabel, 5)
        add(parent, SeekBar(this).apply {
            min = 10
            max = 100
            progress = initial
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                    selected = progress.coerceIn(10, 100)
                    valueLabel.text = "$selected%"
                }
                override fun onStartTrackingTouch(bar: SeekBar?) = Unit
                override fun onStopTrackingTouch(bar: SeekBar?) = Unit
            })
        }, 3)
        add(parent, primaryBookkeepingAction("保存日间亮度", bookkeepingMaintenance) {
            TripSyncService.setBrightness(this, selected)
            toast("已保存到手机，连接仪表后应用")
            gaugeSettingsPage()
        }, 5)
        add(parent, label(if (state.pendingDisplay(1) != null) "已保存到手机 · 待仪表回读确认"
            else "范围 10%～100%，支持离线调整。", 11f, muted), 5)
    }
    private fun editableRefuelThreshold(parent: LinearLayout, valueMl: Int?) {
        add(parent, label("自动加油识别阈值", 12f, muted), 12)
        val initial = ((valueMl ?: 10_000) / 1000).coerceIn(5, 20)
        val canApply = valueMl != null && state.connected
        var selected = initial
        val valueLabel = label(if (valueMl == null) "等待支持此设置的仪表固件" else "$initial L", 16f,
            if (valueMl == null) muted else ink, true)
        add(parent, valueLabel, 5)
        add(parent, SeekBar(this).apply {
            min = 5
            max = 20
            progress = initial
            isEnabled = canApply
            alpha = if (canApply) 1f else 0.55f
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    selected = progress.coerceIn(5, 20)
                    valueLabel.text = "$selected L"
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
            })
        }, 3)
        val apply = primaryBookkeepingAction("应用加油识别阈值", bookkeepingFuel) {
            if (TripSyncService.setRefuelThreshold(this, selected)) {
                toast("阈值 $selected L 已提交，将在当前同步完成后应用")
            } else {
                toast("仪表当前未连接，阈值没有修改")
                vehicleSettingsPage()
            }
        }.apply { isEnabled = canApply }
        add(parent, apply, 5)
        add(parent, label(when {
            valueMl == null -> "需要配套新固件；升级后默认值为 10 L。"
            !state.connected -> "当前显示上次读取值；重新连接仪表后才能调整。"
            else -> "范围 5～20 L，每次 1 L。仪表连续多次确认油位升幅达到阈值后，自动建立加油节点。"
        }, 11f, muted), 5)
    }
    private fun frozenSwitch(parent: LinearLayout, name: String, value: Boolean?) {
        settingsReadOnlyRow(parent, name, when (value) {
            true -> "开启"
            false -> "关闭"
            null -> null
        }, bookkeepingMaintenance.takeIf { value == true })
    }
    private fun frozenValue(parent: LinearLayout, name: String, value: String?) {
        settingsReadOnlyRow(parent, name, value)
    }
    private fun valueName(index: Int, names: List<String>): String =
        names.getOrNull(index) ?: "未知 ($index)"
    private fun formatMac(bytes: ByteArray): String = if (bytes.all { it == 0.toByte() }) "未绑定"
        else bytes.joinToString(":") { String.format(Locale.US, "%02X", it.toInt() and 0xFF) }
    private fun displayItemNames() = listOf(
        "CLT 水温", "IAT 进气温度", "OIL 机油温度", "LOD 发动机负荷",
        "TPS 节气门", "RPM 转速", "SPD 车速", "BAT 电压",
        "OIP 机油压力", "BKT 刹车温度", "BST 增压压力", "AFR 空燃比", "IGN 点火提前角")
    private fun displayItemName(index: Int): String = valueName(index, displayItemNames())
    private fun formatChartAlarm(index: Int, raw: Int): String {
        if (raw == 32767) return "关闭"
        return when (index) {
            0, 1, 2 -> "$raw °C"
            3, 4 -> "$raw%"
            5 -> "$raw rpm"
            6 -> "$raw km/h"
            7 -> fmt("%.1f V", raw / 1000.0)
            8, 10 -> fmt("%.1f bar", raw / 10.0)
            9 -> fmt("%.1f °C", raw / 10.0)
            11 -> fmt("%.1f", raw / 100.0)
            else -> raw.toString()
        }
    }
    private fun obdProtocolNames() = listOf("自动", "SAE J1850 PWM", "SAE J1850 VPW", "ISO 9141-2", "ISO 14230-4 KWP（慢）", "ISO 14230-4 KWP（快）", "CAN 11bit / 500k", "CAN 29bit / 500k", "CAN 11bit / 250k", "CAN 29bit / 250k")
    private fun permissions(bind: Boolean) {
        bindAfterPermission = bind
        val required = if (Build.VERSION.SDK_INT >= 31)
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
            else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        val missing = required.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }.toMutableList()
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            missing += Manifest.permission.POST_NOTIFICATIONS
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 100)
        else if (bind) bindGauge() else TripSyncService.start(this)
    }
    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code == 104) { LedgerReminderJob.refresh(this); if (showingLedgerNotifications) ledgerNotificationSettings() else if (tab == 2) showTab(2); return }
        if (code == 103) {
            val wifiPermission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES
                else Manifest.permission.ACCESS_FINE_LOCATION
            if (checkSelfPermission(wifiPermission) == PackageManager.PERMISSION_GRANTED) {
                if (updateAfterWifiPermission) startFirmwareUpdate()
            } else {
                updateAfterWifiPermission = false
                toast("需要附近 Wi‑Fi 权限才能连接仪表更新热点")
            }
            return
        }
        if (code != 100) return
        if (TripSyncService.hasPermissions(this)) {
            if (bindAfterPermission) bindGauge()
            else if (state.automatic) updateAutomaticConnection(true)
        } else toast("需要附近设备权限才能发现仪表")
    }
    private fun bindGauge(addressHint: String? = null) {
        bindingCompletion.begin()
        AppCrashDiagnostics.step("binding.begin")
        val bluetooth = (getSystemService(BLUETOOTH_SERVICE) as BluetoothManager).adapter
        if (bluetooth?.isEnabled != true) { toast("请先开启手机蓝牙，并让仪表保持上电"); return }
        val manager = getSystemService(CompanionDeviceManager::class.java)
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_COMPANION_DEVICE_SETUP) || manager == null) {
            if (addressHint != null) toast("当前手机系统不提供伴生设备关联，无法获得系统级 BLE 唤醒")
            else fallbackPicker()
            return
        }
        val scanFilter = ScanFilter.Builder()
            .setServiceUuid(ParcelUuid(TripBleProtocol.INFO_SERVICE))
            .apply {
                addressHint?.let(GaugeBluetoothAddress::normalize)
                    ?.takeIf(BluetoothAdapter::checkBluetoothAddress)
                    ?.let(::setDeviceAddress)
            }
            .build()
        val request = AssociationRequest.Builder().addDeviceFilter(
            BluetoothLeDeviceFilter.Builder().setScanFilter(scanFilter).build()
        ).setSingleDevice(addressHint != null).build()
        val callback = object : CompanionDeviceManager.Callback() {
            override fun onDeviceFound(chooserLauncher: IntentSender) {
                AppCrashDiagnostics.step("binding.open-chooser")
                try { startIntentSenderForResult(chooserLauncher, 201, null, 0, 0, 0) }
                catch (_: IntentSender.SendIntentException) { toast("无法打开系统设备选择器") }
            }
            override fun onAssociationPending(intentSender: IntentSender) = onDeviceFound(intentSender)
            override fun onAssociationCreated(associationInfo: AssociationInfo) {
                AppCrashDiagnostics.step("binding.association-created")
                if (Build.VERSION.SDK_INT >= 33) {
                    associationInfo.deviceMacAddress?.toString()?.let { saveBinding(it) }
                }
            }
            override fun onFailure(error: CharSequence?) {
                toast(if (addressHint != null) "系统伴生关联修复未完成：$error" else "系统绑定未完成，可重试。$error")
            }
        }
        try {
            if (Build.VERSION.SDK_INT >= 33) manager.associate(request, mainExecutor, callback)
            else manager.associate(request, callback, handler)
        } catch (_: RuntimeException) {
            if (addressHint != null) toast("系统伴生关联启动失败，请检查系统后台权限")
            else fallbackPicker()
        }
    }
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 202) {
            if (resultCode == RESULT_OK) recreate()
            return
        }
        if (requestCode == 201) AppCrashDiagnostics.step("binding.activity-result=$resultCode")
        if (requestCode != 201 || resultCode != RESULT_OK) return
        if (Build.VERSION.SDK_INT >= 33) {
            data?.getParcelableExtra(
                CompanionDeviceManager.EXTRA_ASSOCIATION,
                AssociationInfo::class.java,
            )?.deviceMacAddress?.toString()?.let {
                saveBinding(it)
                return
            }
        }
        val selected: Parcelable? = data?.getParcelableExtra(CompanionDeviceManager.EXTRA_DEVICE)
        when (selected) {
            is ScanResult -> saveBinding(selected.device.address)
            is BluetoothDevice -> saveBinding(selected.address)
        }
    }
    private fun saveBinding(rawAddress: String) {
        // CDM MacAddress.toString() can use lowercase; Bluetooth APIs require
        // uppercase. Normalize before either storing OR checking this result.
        val address = GaugeBluetoothAddress.normalize(rawAddress)
        if (!bindingCompletion.claim()) {
            AppCrashDiagnostics.step("binding.duplicate-result")
            return
        }
        AppCrashDiagnostics.step("binding.save.begin")
        AppCrashDiagnostics.step("binding.previous")
        val previous = state.address
        if (previous != address) {
            AppCrashDiagnostics.step("binding.cancel-wake")
            BackgroundBleWake.cancel(this)
            AppCrashDiagnostics.step("binding.stop-presence")
            stopPresence()
        }
        AppCrashDiagnostics.step("binding.save-address")
        state.address = address
        AppCrashDiagnostics.step("binding.enable-auto")
        state.automatic = true
        AppCrashDiagnostics.step("binding.check-association")
        if (GaugePresenceObserver.hasAssociation(this, address)) {
            state.prefs.edit().putLong("companion_privilege_granted_at", System.currentTimeMillis()).apply()
        }
        AppCrashDiagnostics.step("binding.check-bond")
        if (!GaugeBondManager.isBonded(this, address)) {
            AppCrashDiagnostics.step("binding.cancel-wake")
            BackgroundBleWake.cancel(this)
            AppCrashDiagnostics.step("binding.stop-presence")
            stopPresence()
            AppCrashDiagnostics.step("binding.cancel-watchdog")
            ServiceWatchdogReceiver.cancel(this)
            AppCrashDiagnostics.step("binding.pause-connection")
            TripSyncService.pauseForBond(this)
        }
        AppCrashDiagnostics.step("binding.create-bond")
        val bond = GaugeBondManager.ensureBond(this, address)
        if (bond == GaugeBondManager.SetupResult.STARTED) {
            // Some vendor stacks accept createBond() but never deliver a final
            // broadcast. Reuse the existing watchdog as a bounded fallback so
            // normal synchronization cannot remain disabled indefinitely.
            AppCrashDiagnostics.step("binding.schedule-watchdog")
            ServiceWatchdogReceiver.schedule(this, 60_000L)
            toast("已绑定仪表，正在建立系统 LE 配对；完成后会自动启动 BRZ Garage 后台连接")
        } else {
            AppCrashDiagnostics.step("binding.start-presence")
            observePresence()
            AppCrashDiagnostics.step("binding.register-wake")
            BackgroundBleWake.register(this, force = true)
            AppCrashDiagnostics.step("binding.schedule-watchdog")
            ServiceWatchdogReceiver.schedule(this)
            AppCrashDiagnostics.step("binding.start-service")
            TripSyncService.start(this, true, reason = if (bond == GaugeBondManager.SetupResult.READY) {
                "仪表已完成系统配对"
            } else {
                "系统配对不可用，兼容模式"
            })
        }
        AppCrashDiagnostics.step("binding.render-home")
        showTab(0)
    }
    private fun observePresence() {
        GaugePresenceObserver.start(this)
    }
    private fun stopPresence() {
        GaugePresenceObserver.stop(this)
    }
    private fun fallbackPicker() {
        val scanner = (getSystemService(BLUETOOTH_SERVICE) as BluetoothManager).adapter?.bluetoothLeScanner ?: return
        val devices = linkedMapOf<String, String>()
        val items = ArrayAdapter<String>(this, android.R.layout.simple_list_item_1)
        val list = ListView(this).apply { adapter = items }
        val dialog = AlertDialog.Builder(this).setTitle("选择自己的 BRZ 仪表").setMessage("保持仪表上电，扫描最长 30 秒")
            .setView(list).setNegativeButton("取消", null).create()
        val scan = object : ScanCallback() {
            override fun onScanResult(type: Int, result: ScanResult) {
                val name = result.scanRecord?.deviceName ?: return
                if (!(name.startsWith("SkyGauge") || name.startsWith("SkyGarageRC"))) return
                devices[result.device.address] = "$name\n${result.device.address}"
                items.clear(); items.addAll(devices.values); items.notifyDataSetChanged()
            }
            override fun onScanFailed(errorCode: Int) { toast("扫描失败：$errorCode"); dialog.dismiss() }
        }
        val stop: () -> Unit = { try { scanner.stopScan(scan) } catch (_: RuntimeException) { } }
        fallbackStop = stop
        dialog.setOnDismissListener { stop(); fallbackStop = null }
        list.setOnItemClickListener { _, _, position, _ ->
            val address = devices.keys.elementAt(position); dialog.dismiss(); saveBinding(address)
        }
        dialog.show()
        try { scanner.startScan(scan) } catch (_: RuntimeException) { dialog.dismiss(); toast("无法扫描仪表") }
        handler.postDelayed({ stop(); if (dialog.isShowing && devices.isEmpty()) toast("未发现仪表，请检查供电和蓝牙") }, 30000)
    }
    private fun openAutostartSettings() {
        val candidates = listOf(
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            ComponentName("com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
        )
        candidates.forEach { component ->
            try {
                startActivity(Intent().setComponent(component))
                return
            } catch (_: ActivityNotFoundException) { }
        }
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$packageName")))
    }
    private fun toast(text: String) { Toast.makeText(this, text, Toast.LENGTH_LONG).show() }
    private fun fmt(format: String, vararg args: Any) = String.format(Locale.getDefault(), format, *args)
    private fun date(ms: Long) = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss").format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))
    private fun duration(s: Long) = if (s >= 3600) "${s / 3600} 小时 ${s / 60 % 60} 分钟" else "${s / 60} 分钟"
}
