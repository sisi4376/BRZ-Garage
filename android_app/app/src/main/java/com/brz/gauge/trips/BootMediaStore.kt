package com.brz.gauge.trips

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Movie
import android.graphics.Paint
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream

/** Only the converted frames are kept. Neither content permissions nor the source file are retained. */
@Suppress("DEPRECATION")
internal class BootMediaStore(private val context: Context) {
    private val root = File(context.noBackupFilesDir, "boot-media")
    private val resolver = context.contentResolver
    private val names = context.getSharedPreferences("boot-media-labels", Context.MODE_PRIVATE)

    data class Item(val id: String, val title: String, val still: Boolean, val duration: Int, val cover: Bitmap)

    private fun file(id: String): File {
        require(id.matches(Regex("[a-f0-9]{64}")))
        return File(root, "$id.brzj")
    }

    fun load(id: String): BootOverlay {
        val path = file(id)
        require(path.length() in BootOverlay.HEADER.toLong()..BootOverlay.MAX_BYTES.toLong()) { "素材不可用，请重新导入" }
        return BootOverlay.parse(path.readBytes()).also { require(it.id == id) { "素材校验失败，请重新导入" } }
    }

    fun items(): List<Item> = root.listFiles { f -> f.extension == "brzj" }.orEmpty()
        .sortedByDescending { it.lastModified() }.mapNotNull { f ->
            try {
                val id = f.nameWithoutExtension
                val clip = load(id)
                val first = clip.frames.first()
                val cover = BitmapFactory.decodeByteArray(clip.bytes, first.offset, first.size,
                    BitmapFactory.Options().apply { inSampleSize = 4 }) ?: return@mapNotNull null
                Item(id, names.getString(id, null) ?: if (clip.still) "图片" else "动画",
                    clip.still, clip.duration, cover)
            } catch (_: Exception) { null }
        }

    fun remove(id: String) {
        check(file(id).delete()) { "删除失败，请重试" }
        names.edit().remove(id).apply()
    }

    fun import(uri: Uri, report: (Int) -> Unit): String {
        require(uri.scheme == "content") { "无法读取该文件" }
        val title = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull()?.substringBeforeLast('.')?.trim()?.take(48)
        val dest = Bitmap.createBitmap(BootOverlay.SIDE, BootOverlay.SIDE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(dest)
        val clip = try {
            if (resolver.getType(uri)?.startsWith("video/") == true) {
                video(uri, dest, canvas, report)
            } else {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                open(uri).use { BitmapFactory.decodeStream(it, null, bounds) }
                when {
                    bounds.outMimeType == "image/gif" -> gif(uri, bounds, dest, canvas, report)
                    bounds.outWidth > 0 && bounds.outHeight > 0 -> photo(uri, bounds, dest, canvas)
                    else -> video(uri, dest, canvas, report)
                }
            }
        } finally { dest.recycle() }
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        check(root.isDirectory || root.mkdirs()) { "无法创建素材目录，请检查剩余空间" }
        val target = file(clip.id)
        val temp = File.createTempFile("clip", ".tmp", root)
        try {
            temp.writeBytes(clip.bytes)
            check(temp.renameTo(target)) { "无法保存素材，请检查剩余空间" }
        } finally { temp.delete() }
        if (!title.isNullOrBlank()) names.edit().putString(clip.id, title).apply()
        return clip.id
    }

    private fun open(uri: Uri): InputStream = resolver.openInputStream(uri) ?: error("无法打开文件")

    private fun video(uri: Uri, dest: Bitmap, canvas: Canvas, report: (Int) -> Unit): BootOverlay {
        val video = MediaMetadataRetriever()
        try {
            video.setDataSource(context, uri)
            fun field(key: Int) = video.extractMetadata(key)?.toIntOrNull() ?: 0
            val duration = field(MediaMetadataRetriever.METADATA_KEY_DURATION)
            val w = field(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
            val h = field(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
            require(w > 0 && h > 0 && duration > 0) { "无法读取视频，请使用手机支持的格式" }
            val longSide = (maxOf(w, h).toLong() * BootOverlay.SIDE / minOf(w, h)).coerceAtMost(1920).toInt()
            return BootOverlay.encode(false, duration) { ms, budget ->
                checkProgress(ms, duration, report)
                val time = ms * 1000L
                val frame = if (android.os.Build.VERSION.SDK_INT >= 27)
                    video.getScaledFrameAtTime(time, MediaMetadataRetriever.OPTION_CLOSEST, longSide, longSide)
                else video.getFrameAtTime(time, MediaMetadataRetriever.OPTION_CLOSEST)
                requireNotNull(frame) { "视频抽帧失败，请尝试其他格式" }
                renderBitmap(canvas, frame, ExifInterface.ORIENTATION_NORMAL)
                compress(dest, budget)
            }
        } finally { video.release() }
    }

    private fun gif(uri: Uri, bounds: BitmapFactory.Options, dest: Bitmap, canvas: Canvas,
                    report: (Int) -> Unit): BootOverlay {
        require(bounds.outWidth.toLong() * bounds.outHeight in 1L..8_388_608L) { "GIF 分辨率过大，请先缩小" }
        val movie = open(uri).buffered().use { Movie.decodeStream(it) } ?: error("无法读取 GIF")
        val duration = movie.duration()
        if (duration == 0) {
            movie.setTime(0)
            center(canvas, movie.width(), movie.height()) { movie.draw(canvas, 0f, 0f) }
            return BootOverlay.encode(true, BootOverlay.STILL_MS) { _, budget -> compress(dest, budget) }
        }
        return BootOverlay.encode(false, duration) { ms, budget ->
            checkProgress(ms, duration, report)
            movie.setTime(ms)
            center(canvas, movie.width(), movie.height()) { movie.draw(canvas, 0f, 0f) }
            compress(dest, budget)
        }
    }

    private fun checkProgress(ms: Int, duration: Int, report: (Int) -> Unit) {
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        report(ms * 100 / duration)
    }

    private fun photo(uri: Uri, bounds: BitmapFactory.Options, dest: Bitmap, canvas: Canvas): BootOverlay {
        val orientation = runCatching {
            open(uri).use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) }
        }.getOrDefault(1)
        val sample = BitmapFactory.Options().apply { inSampleSize = 1 }
        while (minOf(bounds.outWidth, bounds.outHeight) / sample.inSampleSize >= BootOverlay.SIDE * 2 ||
            bounds.outWidth.toLong() * bounds.outHeight / sample.inSampleSize /
                sample.inSampleSize > 4_194_304L) {
            sample.inSampleSize = sample.inSampleSize * 2
        }
        val bitmap = open(uri).use { BitmapFactory.decodeStream(it, null, sample) } ?: error("图片解码失败")
        renderBitmap(canvas, bitmap, orientation)
        return BootOverlay.encode(true, BootOverlay.STILL_MS) { _, budget -> compress(dest, budget) }
    }

    private fun renderBitmap(canvas: Canvas, frame: Bitmap, orientation: Int) {
        try {
            center(canvas, frame.width, frame.height) {
                val x = frame.width / 2f
                val y = frame.height / 2f
                when (orientation) {
                    2 -> canvas.scale(-1f, 1f, x, y)
                    3 -> canvas.rotate(180f, x, y)
                    4 -> canvas.scale(1f, -1f, x, y)
                    5, 7 -> {
                        canvas.rotate(if (orientation == 5) -90f else 90f, x, y)
                        canvas.scale(-1f, 1f, x, y)
                    }
                    6 -> canvas.rotate(90f, x, y)
                    8 -> canvas.rotate(-90f, x, y)
                }
                canvas.drawBitmap(frame, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
            }
        } finally { frame.recycle() }
    }

    private inline fun center(canvas: Canvas, w: Int, h: Int, draw: () -> Unit) {
        require(minOf(w, h) > 0) { "画面尺寸无效" }
        val scale = BootOverlay.SIDE.toFloat() / minOf(w, h)
        canvas.drawColor(Color.BLACK)
        canvas.save()
        canvas.translate(BootOverlay.SIDE / 2f, BootOverlay.SIDE / 2f)
        canvas.scale(scale, scale)
        canvas.translate(-w / 2f, -h / 2f)
        draw()
        canvas.restore()
    }

    private fun compress(bitmap: Bitmap, budget: Int): ByteArray {
        val out = ByteArrayOutputStream(budget)
        for (quality in intArrayOf(88, 77, 65, 50, 36, 24, 12, 5)) {
            out.reset()
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)) { "画面编码失败" }
            if (out.size() <= budget) return out.toByteArray()
        }
        error("画面过于复杂，请尝试更短的片段")
    }
}
