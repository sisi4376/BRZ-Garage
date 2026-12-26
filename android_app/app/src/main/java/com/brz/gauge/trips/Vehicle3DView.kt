package com.brz.gauge.trips

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.view.Gravity
import android.view.MotionEvent
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/** Offline 3D hero. Only bundled assets are reachable; native code owns preferences and plates. */
class Vehicle3DView(context: Context, private val session: Session) : FrameLayout(context) {
    // Retained across Activity recreation only. A new launch starts at the saved angle.
    class Session {
        val angles = mutableMapOf<BrzBody, String>()
    }
    private val imageIo = Executors.newSingleThreadExecutor()
    private val startup = ImageView(context).apply { visibility = GONE }
    private var previewCache: VehiclePreview? = null
    private var cachedKey: String? = null
    var angleListener: (() -> Unit)? = null
    private val fallback = VehicleHeroView(context)
    private val surface = FrameLayout(context).apply {
        // The off-screen part of the tall GL buffer must never scroll into
        // view when a tap gives the WebView focus.
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
    }
    private var render3D = true
    private var compactHeight = 0
    private var headerSpace = 0
    private var stageActive = false
    private val status = TextView(context).apply {
        text = "正在加载 3D 车辆…"
        textSize = 10f
        setTextColor(Color.rgb(190, 207, 227))
        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
    }
    private val prefs = context.getSharedPreferences("vehicle_appearance", Context.MODE_PRIVATE)
    private var model = SupportedVehicleModel.ZD8
    private var web: WebView? = null
    private var ready = false
    private var loaded = false
    private var lastPayload = ""
    private var plateText = ""
    private var plateVisible = false
    private var plateRevision = 0
    private var installedPlate: GeneratedLicensePlate? = null
    @Volatile private var platePng: ByteArray? = null
    private val timeout = Runnable { showFallback() }

    init {
        addView(surface, LayoutParams(-1, -1))
        surface.addView(fallback, LayoutParams(-1, -1))
        surface.addView(startup, LayoutParams(-1, -1))
        addView(status, LayoutParams(-1, dp(24), Gravity.TOP))
        status.setOnClickListener { if (web == null) startWeb() }
    }

    val defaultAngle: String
        get() = prefs.getString(key("default_angle"), null)?.takeIf { it in ANGLES } ?: "front"
    val currentAngle: String get() = session.angles[model.body] ?: defaultAngle

    fun chooseAngle(angle: String) {
        if (angle !in ANGLES) return
        session.angles[model.body] = angle
        updateDescription()
        if (ready) web?.evaluateJavascript("window.BrzVehicle?.chooseAngle(${JSONObject.quote(angle)})", null)
        angleListener?.invoke()
    }

    fun saveDefaultAngle() {
        prefs.edit().putString(key("default_angle"), currentAngle).apply()
        sendState()
        angleListener?.invoke()
    }

    fun preload(vehicleModel: SupportedVehicleModel, plate: GeneratedLicensePlate?, visible: Boolean) {
        model = vehicleModel
        plateText = plate?.displayText.orEmpty()
        installedPlate = plate
        plateVisible = visible && plate != null
        preparePreview(appearance())
        preparePlate()
        startWeb()
    }

    // The transparent top strip sits behind native labels. The strip is
    // outside the gesture area, and a loading image stays in the normal slot.
    fun setHeaderSpace(heightDp: Int) {
        if (headerSpace == heightDp) return
        headerSpace = heightDp
        (fallback.layoutParams as LayoutParams).topMargin = dp(headerSpace)
        (startup.layoutParams as LayoutParams).topMargin = dp(headerSpace)
        (status.layoutParams as LayoutParams).topMargin = dp(headerSpace)
        web?.layoutParams?.height = dp(520 + headerSpace)
        requestLayout()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN && event.y < dp(headerSpace)) return false
        return super.dispatchTouchEvent(event)
    }

    fun setVehicleArtwork(bitmap: Bitmap?, vehicleModel: SupportedVehicleModel) {
        model = vehicleModel
        fallback.setVehicleArtwork(bitmap, vehicleModel)
        updateDescription()
        sendState()
    }

    fun set3DEnabled(enabled: Boolean) {
        val wasEnabled = render3D
        render3D = enabled
        if (enabled && !wasEnabled && platePng == null) preparePlate()
        updateStatusColor()
        updateDescription()
        web?.visibility = if (enabled) VISIBLE else GONE
        if (!enabled) {
            startup.visibility = GONE
            fallback.showInstalledPlate(installedPlate, plateVisible)
        }
        fallback.visibility = if (!enabled || (!loaded && startup.visibility != VISIBLE)) VISIBLE else GONE
        status.visibility = if (enabled && !loaded && startup.visibility != VISIBLE) VISIBLE else GONE
        removeCallbacks(timeout)
        if (enabled && isAttachedToWindow && web == null) startWeb()
        else if (enabled && web != null && !loaded) postDelayed(timeout, 45_000)
        if (enabled) sendState()
        setActive(enabled)
    }

    private fun updateDescription() {
        contentDescription = model.heroDescription + if (render3D) "，${ANGLES[currentAngle]}，滑动切换视角，双指张开看细节，双击回到默认角度" else "，2D 车辆图片"
    }

    fun showInstalledPlate(value: GeneratedLicensePlate?, visible: Boolean) {
        val text = value?.displayText.orEmpty()
        val show = visible && value != null
        if (text == plateText && show == plateVisible) return
        installedPlate = value
        if (!render3D || web == null) fallback.showInstalledPlate(value, visible)
        plateText = text; plateVisible = show
        preparePlate()
        sendState()
    }

    private fun preparePlate() {
        val revision = ++plateRevision
        platePng = null
        val value = installedPlate ?: return
        if (!plateVisible || !render3D) return
        imageIo.execute {
            val bitmap = Bitmap.createBitmap(2640, 840, Bitmap.Config.ARGB_8888)
            val png = try {
                LicensePlateArtwork.draw(context, Canvas(bitmap), value, RectF(0f, 0f, 2640f, 840f))
                ByteArrayOutputStream().use { bytes ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes)
                    bytes.toByteArray()
                }
            } finally { bitmap.recycle() }
            post {
                if (revision != plateRevision) return@post
                platePng = png
                sendState()
            }
        }
    }

    private fun key(suffix: String) = "${model.bodyName}_$suffix"
    private fun updateStatusColor() {
        status.setTextColor(if (prefs.getBoolean(LIGHT_STAGE, true)) Color.rgb(69, 83, 101)
            else Color.rgb(190, 207, 227))
    }
    private fun appearance() = JSONObject().apply {
        put("defaultAngle", defaultAngle)
        put("lightStage", prefs.getBoolean(LIGHT_STAGE, true))
        put("model", model.bodyName.lowercase(Locale.ROOT))
        put("color", prefs.getString(key("color"), "#155dcc"))
        put("finish", prefs.getString(key("finish"), "gloss"))
        put("trim", runCatching { JSONObject(prefs.getString(key("trim"), "{}") ?: "{}") }.getOrDefault(JSONObject()))
        put("plate", plateText); put("visible", plateVisible)
    }

    private fun preparePreview(appearance: JSONObject) {
        val cache = VehiclePreview(context.cacheDir, model.body, appearance.toString())
        if (cache.key == previewCache?.key) return
        previewCache = cache
        if (loaded) return
        startup.visibility = GONE
        fallback.visibility = VISIBLE
        if (currentAngle != defaultAngle) return
        imageIo.execute {
            val bitmap = cache.read() ?: return@execute
            post {
                if (cache !== previewCache || loaded || web == null || !render3D || currentAngle != defaultAngle) return@post
                cachedKey = cache.key
                startup.setImageBitmap(bitmap)
                startup.visibility = VISIBLE
                fallback.visibility = GONE
                status.visibility = GONE
                // Reserve the extra headroom of an upright roof view before WebGL is ready.
                startup.post {
                    if (!loaded && startup.visibility == VISIBLE && width > 0) {
                        val height = width * bitmap.height.toFloat() / bitmap.width
                        resizeStage(((height - compactHeight) / resources.displayMetrics.density).roundToInt())
                    }
                }
            }
        }
    }

    private fun sendState() {
        val target = web ?: return
        if (!ready || !render3D) return
        val payload = appearance().apply {
            preparePreview(this)
            put("initialAngle", currentAngle)
            val artKey = TpmsArtwork.key(context, model.bodyName)
            put("artKey", artKey.takeIf { TpmsArtwork.cached(context, model.bodyName, it) == null })
            put("previewKey", previewCache?.key?.takeUnless { it == cachedKey })
            put("stageHeight", (compactHeight / resources.displayMetrics.density).roundToInt())
            put("headerSpace", headerSpace)
            put("plateUrl", if (platePng == null) "" else "$ORIGIN/plate.png?v=$plateRevision")
        }.toString()
        if (payload == lastPayload) return
        lastPayload = payload
        target.evaluateJavascript("window.BrzVehicle?.apply($payload)", null)
    }

    fun refreshAppearance() { updateStatusColor(); sendState() }

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    private fun startWeb() {
        if (!render3D || web != null) return
        ready = false; loaded = false; lastPayload = ""
        status.text = "正在加载 3D 车辆…"; status.visibility = VISIBLE
        fallback.visibility = VISIBLE
        try {
            val target = WebView(context)
            web = target
            target.alpha = 0f
            target.isFocusableInTouchMode = false
            target.isFocusable = false
            target.setBackgroundColor(Color.TRANSPARENT)
            target.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = false
                // Assets are local; avoid retaining scripts from a previously installed APK.
                cacheMode = WebSettings.LOAD_NO_CACHE
                allowFileAccess = false
                allowContentAccess = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                blockNetworkLoads = true
                setSupportZoom(false)
            }
            target.isVerticalScrollBarEnabled = false
            target.isHorizontalScrollBarEnabled = false
            target.setOnTouchListener { _, event ->
                // A gesture beginning on the car rotates it; the rest of the page still scrolls.
                parent?.requestDisallowInterceptTouchEvent(event.actionMasked != MotionEvent.ACTION_UP && event.actionMasked != MotionEvent.ACTION_CANCEL)
                false
            }
            target.addJavascriptInterface(object {
                @JavascriptInterface fun ready() { post {
                    if (web !== target) return@post
                    ready = true; sendState(); setActive(windowVisibility == VISIBLE)
                } }
                @JavascriptInterface fun loaded() { post {
                    if (web !== target) return@post
                    target.postVisualStateCallback(0L, object : WebView.VisualStateCallback() {
                        override fun onComplete(requestId: Long) {
                            if (web !== target) return
                            loaded = true
                            removeCallbacks(timeout)
                            target.alpha = 1f
                            startup.visibility = GONE
                            startup.setImageDrawable(null)
                            fallback.visibility = if (render3D) GONE else VISIBLE
                            status.visibility = GONE
                        }
                    })
                } }
                @JavascriptInterface fun angleChanged(body: String, angle: String) { post {
                    if (web !== target || !body.equals(model.bodyName, true) || angle !in ANGLES) return@post
                    session.angles[model.body] = angle
                    updateDescription()
                    angleListener?.invoke()
                } }
                @JavascriptInterface fun art(key: String, pixels: String) { post {
                    if (web === target) TpmsArtwork.save(context, model.bodyName, key, pixels)
                } }
                @JavascriptInterface fun preview(key: String, encoded: String) { post {
                    val cache = previewCache ?: return@post
                    if (web === target && key == cache.key && !imageIo.isShutdown) {
                        imageIo.execute { cache.write(encoded) }
                    }
                } }
                @JavascriptInterface fun failed() { post { if (web === target) showFallback() } }
                @JavascriptInterface fun expand(extra: Int) { post {
                    // The full-width layout is measured before the first model frame.
                    if (web === target && ready && stageActive && isAttachedToWindow) resizeStage(extra)
                } }
            }, "BrzHost")
            target.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                    val url = request.url
                    if (url.scheme != "https" || url.host != "appassets.androidplatform.net" || request.method != "GET") return blocked()
                    if (url.path == "/plate.png") {
                        val bytes = platePng ?: return blocked()
                        return WebResourceResponse("image/png", null, 200, "OK", mapOf("Cache-Control" to "no-store"), ByteArrayInputStream(bytes))
                    }
                    val path = url.path?.removePrefix("/") ?: return blocked()
                    if (!path.startsWith("vehicle-3d/") || path.split('/').any { it == ".." || it == "." } || path.contains('\\')) return blocked()
                    val mime = when (path.substringAfterLast('.')) {
                        "html" -> "text/html"; "js", "mjs" -> "text/javascript"; "glb" -> "model/gltf-binary"
                        "json" -> "application/json"; "txt" -> "text/plain"; else -> return blocked()
                    }
                    return try { WebResourceResponse(mime, if (mime == "model/gltf-binary") null else "UTF-8", context.assets.open(path)) }
                    catch (_: Exception) { blocked() }
                }
                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    if (web === view) showFallback()
                    return true
                }
            }
            // The 3D surface stays allocated. Only its clipping parent and the
            // rows below it move during a roof rotation.
            surface.addView(target, LayoutParams(-1, dp(520 + headerSpace), Gravity.TOP))
            target.loadUrl("$ORIGIN/vehicle-3d/app.html?model=${model.bodyName.lowercase(Locale.ROOT)}")
            postDelayed(timeout, 45_000)
        } catch (_: RuntimeException) { showFallback() }
    }

    private fun blocked() = WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0)))
    private fun showFallback() {
        releaseWeb()
        startup.visibility = GONE
        fallback.showInstalledPlate(installedPlate, plateVisible)
        fallback.visibility = VISIBLE
        status.text = "3D 暂不可用 · 点击重试"; status.visibility = if (render3D) VISIBLE else GONE
    }
    private var presentationActive = true
    private fun resizeStage(extra: Int) {
        val params = layoutParams ?: return
        val height = dp(headerSpace) + (compactHeight + dp(extra.coerceIn(0, 340))).coerceAtMost(dp(520))
        if (compactHeight <= 0 || params.height == height) return
        params.height = height
        requestLayout()
    }
    private fun setActive(requested: Boolean) {
        val active = requested && isAttachedToWindow && presentationActive && render3D
        stageActive = active
        if (!active) resizeStage(0)
        web?.let {
            if (active) it.onResume()
            if (ready) it.evaluateJavascript("window.BrzVehicle?.setActive($active)", null)
            if (!active) it.onPause()
        }
    }
    private fun releaseWeb() {
        removeCallbacks(timeout)
        resizeStage(0)
        val previous = web; web = null; ready = false; loaded = false; lastPayload = ""
        previewCache = null
        cachedKey = null
        previous?.let { surface.removeView(it); it.removeJavascriptInterface("BrzHost"); it.stopLoading(); it.destroy() }
    }
    fun pausePresentation() { presentationActive = false; setActive(false) }
    fun resumePresentation() { presentationActive = true; if (isAttachedToWindow) setActive(true) }
    fun dispose() { angleListener = null; imageIo.shutdown(); releaseWeb() }
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // The same view moves between the home card and the settings preview.
        compactHeight = layoutParams.height - dp(headerSpace)
        if (render3D && web == null) startWeb() else {
            sendState()
            setActive(render3D)
        }
    }
    override fun onDetachedFromWindow() {
        // MainActivity retains this view across tabs: keep the decoded model and GPU resources.
        angleListener = null
        setActive(false); super.onDetachedFromWindow()
    }
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility); setActive(visibility == VISIBLE)
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    companion object {
        const val LIGHT_STAGE = "light_stage"
        val OVERVIEWS = linkedMapOf(
            "front" to "右前", "side" to "右侧", "rear" to "右后", "tail" to "正后",
            "rearLeft" to "左后", "left" to "左侧", "frontLeft" to "左前", "nose" to "正前",
            "top:tail" to "顶视 ↑", "top:side" to "顶视 →", "top:nose" to "顶视 ↓", "top:left" to "顶视 ←",
        )
        val ANGLES = OVERVIEWS + mapOf(
            "rightFront" to "右前轮", "rightRear" to "右后轮", "leftFront" to "左前轮", "leftRear" to "左后轮",
            "grille" to "前格栅", "trunk" to "车尾", "plate" to "前牌", "plateAngle" to "前牌斜视",
            "rearPlate" to "后牌", "rearPlateAngle" to "后牌斜视",
            "glass:tail" to "车顶 ↑", "glass:side" to "车顶 →", "glass:nose" to "车顶 ↓", "glass:left" to "车顶 ←",
        )
        private const val ORIGIN = "https://appassets.androidplatform.net"
    }
}
