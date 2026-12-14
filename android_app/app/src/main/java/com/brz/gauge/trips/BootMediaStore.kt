package com.brz.gauge.trips

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Movie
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

    sealed class Input {
        class Original(val uri: Uri) : Input()
        class Saved(val id: String, val title: String) : Input()
    }

    private fun title(input: Input): String? {
        if (input is Input.Saved) return input.title + " · 取景"
        val uri = (input as Input.Original).uri
        require(uri.scheme == "content") { "无法读取该文件" }
        return runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull()?.substringBeforeLast('.')?.trim()?.take(48)
    }

    private class Source(val still: Boolean, val duration: Int, val frame: (Int) -> BootFrame) {
        init { require(duration in 1..10000) { "请选择 10 秒以内的视频或 GIF" } }
    }

    // The poster is uncropped. Reopen the original only after confirmation so
    // a large zoom can request higher resolution without retaining a video decoder.
    fun poster(input: Input): BootFrame = withSource(input, 2f) {
        it.frame(if (it.still) 0 else it.duration / 200 * 100)
    }

    fun import(input: Input, framing: BootFraming, report: (Int) -> Unit): String {
        val title = title(input)
        val dest = Bitmap.createBitmap(BootOverlay.SIDE, BootOverlay.SIDE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(dest)
        val clip = try {
            withSource(input, framing.zoom) { source ->
                BootOverlay.encode(source.still, source.duration) { ms, budget ->
                    checkProgress(ms, source.duration, report)
                    val frame = source.frame(ms)
                    try { frame.draw(canvas, BootOverlay.SIDE.toFloat(), framing) }
                    finally { frame.bitmap.recycle() }
                    compress(dest, budget)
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

    private fun <T> withSource(input: Input, zoom: Float, use: (Source) -> T): T {
        if (input is Input.Saved) {
            val clip = load(input.id)
            return use(Source(clip.still, clip.duration) { ms ->
                val f = clip.frameAt(ms)
                BootFrame(BitmapFactory.decodeByteArray(clip.bytes, f.offset, f.size) ?: error("素材解码失败"))
            })
        }
        val uri = (input as Input.Original).uri
        require(uri.scheme == "content") { "无法读取该文件" }
        val desired = (BootOverlay.SIDE * maxOf(1f, zoom)).toInt()
        if (resolver.getType(uri)?.startsWith("video/") != true) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            open(uri).use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outMimeType == "image/gif") {
                require(bounds.outWidth.toLong() * bounds.outHeight in 1L..8_388_608L) { "GIF 分辨率过大，请先缩小" }
                val movie = open(uri).buffered().use { Movie.decodeStream(it) } ?: error("无法读取 GIF")
                val still = movie.duration() == 0
                val scale = minOf(1f, desired.toFloat() / minOf(movie.width(), movie.height()),
                    2048f / maxOf(movie.width(), movie.height()))
                return use(Source(still, if (still) BootOverlay.STILL_MS else movie.duration()) { ms ->
                    movie.setTime(ms)
                    val bitmap = Bitmap.createBitmap(maxOf(1, (movie.width() * scale).toInt()),
                        maxOf(1, (movie.height() * scale).toInt()), Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(bitmap)
                    canvas.scale(scale, scale)
                    movie.draw(canvas, 0f, 0f)
                    BootFrame(bitmap)
                })
            }
            if (bounds.outWidth > 0 && bounds.outHeight > 0)
                return use(Source(true, BootOverlay.STILL_MS) { photo(uri, bounds, desired) })
        }
        val video = MediaMetadataRetriever()
        try {
            video.setDataSource(context, uri)
            fun field(key: Int) = video.extractMetadata(key)?.toIntOrNull() ?: 0
            val duration = field(MediaMetadataRetriever.METADATA_KEY_DURATION)
            val w = field(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
            val h = field(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
            require(w > 0 && h > 0 && duration > 0) { "无法读取视频，请使用手机支持的格式" }
            val longSide = minOf(maxOf(w, h).toLong(), maxOf(w, h).toLong() * desired / minOf(w, h), 2560L).toInt()
            return use(Source(false, duration) { ms ->
                val time = ms * 1000L
                val frame = if (android.os.Build.VERSION.SDK_INT >= 27)
                    video.getScaledFrameAtTime(time, MediaMetadataRetriever.OPTION_CLOSEST, longSide, longSide)
                else video.getFrameAtTime(time, MediaMetadataRetriever.OPTION_CLOSEST)
                BootFrame(requireNotNull(frame) { "视频抽帧失败，请尝试其他格式" })
            })
        } finally { video.release() }
    }

    private fun checkProgress(ms: Int, duration: Int, report: (Int) -> Unit) {
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        report(ms * 100 / duration)
    }

    private fun photo(uri: Uri, bounds: BitmapFactory.Options, desired: Int): BootFrame {
        val orientation = runCatching {
            open(uri).use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) }
        }.getOrDefault(1)
        val sample = BitmapFactory.Options().apply { inSampleSize = 1 }
        while (minOf(bounds.outWidth, bounds.outHeight) / sample.inSampleSize >= desired * 2 ||
            bounds.outWidth.toLong() * bounds.outHeight / sample.inSampleSize /
                sample.inSampleSize > 4_194_304L) {
            sample.inSampleSize = sample.inSampleSize * 2
        }
        val bitmap = open(uri).use { BitmapFactory.decodeStream(it, null, sample) } ?: error("图片解码失败")
        return BootFrame(bitmap, orientation)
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
