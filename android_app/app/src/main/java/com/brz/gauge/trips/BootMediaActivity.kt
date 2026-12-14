package com.brz.gauge.trips

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.*
import java.util.concurrent.Executors
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

@Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
class BootMediaActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val state by lazy { AppState(this) }
    private val store by lazy { BootMediaStore(applicationContext) }
    private val ink = Color.rgb(31, 40, 56)
    private val muted = Color.rgb(92, 104, 124)
    private val accent = Color.rgb(78, 86, 168)
    private val tint = Color.rgb(236, 238, 254)
    private lateinit var cover: ImageView
    private lateinit var title: TextView
    private lateinit var details: TextView
    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private lateinit var play: Button
    private lateinit var applyClip: Button
    private lateinit var restore: Button
    private lateinit var remove: Button
    private lateinit var adjust: Button
    private var editor: AlertDialog? = null
    private lateinit var pick: Button
    private lateinit var gallery: LinearLayout
    private lateinit var galleryScroll: HorizontalScrollView
    private var selected: BootMediaStore.Item? = null
    private var items = emptyList<BootMediaStore.Item>()
    private var working = false
    private var playing = false
    private var firstFrame: android.graphics.Bitmap? = null
    private var generation = 0
    private var pendingDevice: String? = null
    private var pendingId: String? = null
    private val change = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key?.startsWith("boot_media_") == true || key == "connected" || key == "address") updateStatus()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val page = column(18)
        val scroll = ScrollView(this).apply {
            addView(page)
            setOnApplyWindowInsetsListener { view, insets ->
                view.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
                insets
            }
        }
        setContentView(scroll)
        add(page, action("‹  仪表设置", Color.TRANSPARENT, accent) { finish() }.apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, 0)
        }, width = -2, height = 44)
        add(page, label("开机动画自定义", 25f, ink, true))
        add(page, label("视频或 GIF 最长 10 秒，图片显示 2 秒。导入后可缩放、拖动取景，静音播放。", 13f), 6)
        add(page, label("播放时仪表在后台连接并采集数据。轻触仪表可跳过，否则播完才显示读数和告警。", 13f), 6)

        val card = column(16).apply { background = shape(Color.WHITE, 22) }
        add(page, card, 16)
        val stage = FrameLayout(this).apply { background = shape(ink, 120); setPadding(dp(4), dp(4), dp(4), dp(4)) }
        cover = circle()
        stage.addView(cover, FrameLayout.LayoutParams(-1, -1))
        stage.addView(label("圆屏预览", 16f, Color.WHITE).apply { gravity = Gravity.CENTER },
            FrameLayout.LayoutParams(-1, -1))
        stage.bringChildToFront(cover)
        add(card, stage, 2, 210, 210)
        title = label("选择素材后预览", 17f, ink, true).apply {
            gravity = Gravity.CENTER; maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        }
        add(card, title, 12)
        details = label("", 13f).apply { gravity = Gravity.CENTER }
        add(card, details, 4)
        play = action("播放预览", tint, accent) { togglePreview() }
        add(card, play, 10, height = 46)
        adjust = action("调整取景 · 另存为", tint, accent) {
            selected?.let { prepareFraming(BootMediaStore.Input.Saved(it.id, it.title)) }
        }
        add(card, adjust, 8, height = 46)
        applyClip = action("应用到仪表", accent, Color.WHITE) {
            selected?.let { confirm(it) }
        }
        add(card, applyClip, 8, height = 50)
        pick = action("＋  导入视频、GIF 或图片", accent, Color.WHITE) { pickMedia() }
        add(page, pick, 12, height = 50)
        status = label("", 13f)
        add(page, status, 10)
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        add(page, progress, 4)

        val library = column(16).apply { background = shape(Color.WHITE, 22) }
        add(page, library, 12)
        add(library, label("本机素材", 17f, ink, true))
        add(library, label("可保存多段，仪表每次使用一段。删除本机素材不会更改仪表。", 13f), 5)
        gallery = LinearLayout(this)
        galleryScroll = HorizontalScrollView(this).apply { addView(gallery) }
        add(library, galleryScroll, 12)
        remove = action("删除选中素材", Color.TRANSPARENT, Color.rgb(188, 50, 77)) { deleteSelection() }
        add(library, remove, 4, height = 44)
        restore = action("恢复仪表默认图片", Color.WHITE, accent) { confirm(null) }
        add(page, restore, 12, height = 50)
        add(page, label("仅在停车后应用或恢复。写入时，仪表会暂时停止采集和记录行程，完成后自动重启。", 13f), 10)
        pendingDevice = savedInstanceState?.getString("device")
        pendingId = savedInstanceState?.getString("pending")
        refresh(savedInstanceState?.getString("selected"))
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putString("selected", selected?.id)
        out.putString("device", pendingDevice)
        out.putString("pending", pendingId)
    }

    private fun dp(n: Int) = if (n < 0) n else (n * resources.displayMetrics.density + .5f).toInt()
    private fun shape(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }
    private fun column(padding: Int) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val p = dp(padding)
        setPadding(p, p, p, p)
    }
    private fun add(parent: LinearLayout, view: View, top: Int = 0, width: Int = -1, height: Int = -2) {
        parent.addView(view, LinearLayout.LayoutParams(dp(width), dp(height)).apply {
            topMargin = dp(top)
            if (width > 0) gravity = Gravity.CENTER_HORIZONTAL
        })
    }
    private fun label(value: String, size: Float, color: Int = muted, bold: Boolean = false) =
        TextView(this).apply {
            text = value; textSize = size; setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }
    private fun action(value: String, fill: Int, color: Int, click: () -> Unit) =
        Button(this).apply {
            text = value; textSize = 15f; setTextColor(color); isAllCaps = false
            background = shape(fill, 15); stateListAnimator = null
            setOnClickListener { click() }
        }
    private fun circle() = ImageView(this).apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.BLACK) }
        clipToOutline = true
        scaleType = ImageView.ScaleType.CENTER_CROP
    }

    private fun pickMedia() {
        stopPreview()
        try {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("video/*", "image/*"))
            }, 1)
        } catch (_: RuntimeException) { toast("无法打开系统文件选择器") }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 1 || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        prepareFraming(BootMediaStore.Input.Original(uri))
    }

    private fun prepareFraming(input: BootMediaStore.Input) {
        stopPreview()
        working = true
        updateStatus()
        status.text = "正在读取画面…"
        progress.isIndeterminate = true
        worker.execute {
            try {
                val frame = store.poster(input)
                main.post {
                    if (isDestroyed || isFinishing) { frame.bitmap.recycle(); return@post }
                    working = false
                    updateStatus()
                    showFraming(input, frame)
                }
            } catch (_: OutOfMemoryError) {
                showError("素材分辨率过高，请缩小后重试")
            } catch (e: Exception) {
                showError(if (e is IllegalArgumentException || e is IllegalStateException)
                    e.message ?: "无法读取画面" else "无法读取素材，请检查格式或重新选择文件")
            }
        }
    }

    private fun showFraming(input: BootMediaStore.Input, frame: BootFrame) {
        var crop = BootFraming()
        val body = column(16)
        val percent = label("", 15f, ink, true).apply { gravity = Gravity.CENTER }
        val slider = SeekBar(this).apply { max = 1000; contentDescription = "画面缩放" }
        val low = frame.fit / 4
        val span = ln(8f / low)
        val dial = object : View(this) {
            private var lastX = 0f
            private var lastY = 0f
            private val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val z = (crop.zoom * detector.scaleFactor).coerceIn(low, 8f)
                    val shift = 1f - z / crop.zoom
                    update(crop.adjusted(frame, z, (detector.focusX / width - .5f) * shift,
                        (detector.focusY / height - .5f) * shift))
                    return true
                }
            })
            init {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.BLACK) }
                clipToOutline = true
                contentDescription = "圆屏取景，单指拖动，双指缩放"
            }
            override fun onDraw(canvas: Canvas) = frame.draw(canvas, width.toFloat(), crop)
            fun update(value: BootFraming) {
                crop = value
                percent.text = "缩放  " + (value.zoom * 100).roundToInt() + "%"
                slider.progress = (1000 * ln(value.zoom / low) / span).roundToInt()
                invalidate()
            }
            override fun onTouchEvent(event: MotionEvent): Boolean {
                pinch.onTouchEvent(event)
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> parent.requestDisallowInterceptTouchEvent(true)
                    MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> parent.requestDisallowInterceptTouchEvent(false)
                    MotionEvent.ACTION_MOVE -> if (event.pointerCount == 1) {
                        update(crop.adjusted(frame, crop.zoom, (event.x - lastX) / width, (event.y - lastY) / height))
                    }
                }
                val index = if (event.actionMasked == MotionEvent.ACTION_POINTER_UP && event.actionIndex == 0) 1 else 0
                lastX = event.getX(index)
                lastY = event.getY(index)
                return true
            }
        }
        val side = minOf(248, (resources.displayMetrics.widthPixels / resources.displayMetrics.density).toInt() - 96)
        add(body, dial, 4, side, side)
        add(body, percent, 12)
        add(body, slider, 0, height = 42)
        slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, value: Int, user: Boolean) {
                if (user) dial.update(crop.adjusted(frame, low * (8f / low).pow(value / 1000f)))
            }
            override fun onStartTrackingTouch(bar: SeekBar) {}
            override fun onStopTrackingTouch(bar: SeekBar) {}
        })
        dial.update(crop)
        val presets = LinearLayout(this)
        presets.addView(action("完整显示", tint, accent) { dial.update(BootFraming(frame.fit)) },
            LinearLayout.LayoutParams(0, dp(44), 1f))
        presets.addView(action("居中铺满", tint, accent) { dial.update(BootFraming()) },
            LinearLayout.LayoutParams(0, dp(44), 1f).apply { leftMargin = dp(8) })
        add(body, presets, 4)
        add(body, label("拖动画面移动位置，双指或滑杆缩放。留空区域显示黑色，整段使用同一取景。", 13f), 10)
        if (input is BootMediaStore.Input.Saved)
            add(body, label("要找回已裁掉的部分，请重新导入原文件。", 13f), 4)
        editor = AlertDialog.Builder(this).setTitle("调整圆屏取景")
            .setView(ScrollView(this).apply { addView(body) })
            .setNegativeButton("取消", null)
            .setPositiveButton(if (input is BootMediaStore.Input.Saved) "另存为" else "保存素材") { _, _ ->
                val confirmed = crop
                refresh(null, importing = true) {
                    store.import(input, confirmed) { percent -> main.post { progress.progress = percent } }
                }
            }.setOnDismissListener { editor = null }.show()
    }

    private fun refresh(preferred: String?, importing: Boolean = false, before: (() -> String?)? = null) {
        stopPreview()
        working = true
        updateStatus()
        status.text = if (importing) "正在手机上转换画面…" else "正在读取本机素材…"
        progress.isIndeterminate = !importing
        progress.progress = 0
        worker.execute {
            try {
                val id = before?.invoke() ?: preferred
                val result = store.items()
                main.post {
                    if (isDestroyed) return@post
                    working = false
                    items = result
                    select(items.find { it.id == id } ?: items.firstOrNull())
                    if (importing) toast("已保存到本机，确认预览后可应用到仪表")
                }
            } catch (_: OutOfMemoryError) {
                showError("素材分辨率过高，请缩小后重试")
            } catch (e: Exception) {
                showError(if (e is IllegalArgumentException || e is IllegalStateException)
                    e.message ?: "无法转换该素材" else "无法读取或保存素材，请检查格式和剩余空间")
            }
        }
    }

    private fun showError(message: String) = main.post {
        if (!isDestroyed && !isFinishing) {
            working = false
            updateStatus()
            AlertDialog.Builder(this).setTitle("素材处理失败").setMessage(message)
                .setPositiveButton("知道了", null).show()
        }
    }

    private fun select(item: BootMediaStore.Item?) {
        firstFrame = null
        selected = item
        stopPreview()
        cover.visibility = if (item == null) View.INVISIBLE else View.VISIBLE
        title.text = item?.title ?: "选择素材后预览"
        details.text = when {
            item == null -> "支持手机可解码的视频、GIF 和图片"
            item.still -> "图片  ·  2 秒  ·  320 × 320"
            else -> "动画  ·  ${item.duration / 1000.0} 秒  ·  10 帧/秒"
        }
        play.visibility = if (item?.still == false) View.VISIBLE else View.GONE
        applyClip.visibility = if (item == null) View.GONE else View.VISIBLE
        adjust.visibility = applyClip.visibility
        remove.visibility = applyClip.visibility
        galleryScroll.visibility = applyClip.visibility
        gallery.removeAllViews()
        items.forEach { choice ->
            val tile = column(7)
            val chosen = choice == item
            tile.isSelected = chosen
            tile.isFocusable = true
            tile.background = shape(if (chosen) tint else Color.WHITE, 14)
            tile.setOnClickListener { if (!working && !state.bootMediaActive) select(choice) }
            add(tile, circle().apply { setImageBitmap(choice.cover) }, 0, 58, 58)
            add(tile, label(choice.title, 12f, if (chosen) accent else ink, chosen).apply {
                gravity = Gravity.CENTER; maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            }, 5, 76)
            gallery.addView(tile)
            if (chosen) galleryScroll.post { galleryScroll.scrollTo(tile.left - dp(10), 0) }
        }
        updateStatus()
        if (item != null) preview(item, false)
    }

    private fun togglePreview() {
        if (playing) stopPreview()
        else selected?.let { preview(it, true) }
    }

    private fun preview(item: BootMediaStore.Item, animate: Boolean) {
        stopPreview()
        val token = generation
        playing = animate
        if (animate) play.text = "停止预览"
        worker.execute {
            try {
                val clip = store.load(item.id)
                val start = SystemClock.uptimeMillis()
                fun draw() {
                    val elapsed = (SystemClock.uptimeMillis() - start).toInt()
                    if (animate && elapsed >= clip.duration) {
                        main.post { if (token == generation) stopPreview() }
                        return
                    }
                    val frame = clip.frameAt(if (animate) elapsed else 0)
                    val bitmap = BitmapFactory.decodeByteArray(clip.bytes, frame.offset, frame.size)
                    main.post {
                        if (token != generation || isDestroyed) return@post
                        if (frame == clip.frames.first()) firstFrame = bitmap
                        cover.setImageBitmap(bitmap)
                        if (animate) {
                            val next = (elapsed / BootOverlay.FRAME_MS + 1) * BootOverlay.FRAME_MS
                            main.postAtTime({
                                if (token == generation && !isDestroyed) worker.execute { draw() }
                            }, start + minOf(next, clip.duration))
                        }
                    }
                }
                draw()
            } catch (_: Exception) {
                main.post { if (token == generation) { stopPreview(); toast("无法预览，请重新导入") } }
            }
        }
    }

    private fun stopPreview() {
        generation++
        playing = false
        play.text = "播放预览"
        cover.setImageBitmap(firstFrame ?: selected?.cover)
    }

    private fun deleteSelection() {
        val item = selected ?: return
        AlertDialog.Builder(this).setTitle("删除本机素材？")
            .setMessage("将从手机移除「${item.title}」，已写入仪表的画面不会改变。")
            .setNegativeButton("取消", null).setPositiveButton("删除") { _, _ ->
                refresh(null) { store.remove(item.id); null }
            }.show()
    }

    private fun confirm(item: BootMediaStore.Item?) {
        stopPreview()
        val device = state.address
        if (!state.connected || device.isBlank()) { toast("请先连接已绑定的仪表"); return }
        AlertDialog.Builder(this).setTitle(if (item == null) "恢复仪表默认图片？" else "应用「${item.title}」？")
            .setMessage("请停车并保持仪表供电，按系统提示加入仪表 Wi-Fi。写入期间会暂停 OBD 采集和行程记录，完成后仪表自动重启。手机素材将保留。")
            .setNegativeButton("取消", null)
            .setPositiveButton("已停车，继续") { _, _ ->
                pendingDevice = device
                pendingId = item?.id
                val required = if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
                    else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                if (required.any { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED })
                    requestPermissions(required, 2)
                else send()
            }.show()
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code != 2) return
        if (results.isNotEmpty() && results.all { it == PackageManager.PERMISSION_GRANTED }) send()
        else { pendingDevice = null; toast("需要附近设备或定位权限才能连接仪表热点") }
    }

    private fun send() {
        val device = pendingDevice ?: return
        pendingDevice = null
        if (!TripSyncService.setBootMedia(this, device, pendingId)) toast("请连接目标仪表并等待其他操作完成")
    }

    private fun updateStatus() {
        val busy = state.bootMediaActive
        listOf(pick, play, adjust, remove, restore, applyClip).forEach {
            it.isEnabled = !busy && !working
            it.alpha = if (it.isEnabled) 1f else 0.55f
        }
        if (busy || working) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        progress.visibility = if (busy || working) View.VISIBLE else View.GONE
        if (working) return
        progress.isIndeterminate = state.bootMediaProgress == 0
        progress.progress = state.bootMediaProgress
        val last = state.bootMediaMessage
        val connection = if (state.connected) "仪表已连接" else "未连接 · 可离线导入和预览"
        status.text = when {
            busy -> last.ifEmpty { "正在设置开机画面…" }
            last.isEmpty() -> connection
            else -> "$connection\n上次操作  $last"
        }
    }
    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    override fun onStart() {
        super.onStart()
        if (state.bootMediaActive && !TripSyncService.running)
            state.bootMediaUpdate(state.address, "传输已中断，请在重连后检查开机画面", false)
        state.prefs.registerOnSharedPreferenceChangeListener(change)
        updateStatus()
    }

    override fun onStop() {
        state.prefs.unregisterOnSharedPreferenceChangeListener(change)
        stopPreview()
        super.onStop()
    }

    override fun onDestroy() {
        generation++
        main.removeCallbacksAndMessages(null)
        editor?.dismiss()
        worker.shutdownNow()
        super.onDestroy()
    }
}
