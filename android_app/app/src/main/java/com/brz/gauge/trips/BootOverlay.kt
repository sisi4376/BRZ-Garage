package com.brz.gauge.trips

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** BRZJ is also the local preview format. A late frame can be skipped independently. */
internal class BootOverlay private constructor(val bytes: ByteArray, val still: Boolean,
    val duration: Int, val frames: List<Frame>) {
    data class Frame(val offset: Int, val size: Int)
    val id by lazy {
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
    fun frameAt(ms: Int) = frames[(ms / FRAME_MS).coerceIn(frames.indices)]

    companion object {
        const val HEADER = 20
        const val SIDE = 320
        const val FRAME_MS = 100
        const val STILL_MS = 2000
        const val MAX_BYTES = 2_621_440
        private const val MAX_FRAME = 131_072
        private const val MAGIC = 0x4a5a5242 // BRZJ little endian

        private fun count(still: Boolean, duration: Int): Int {
            require(duration in 1..10_000 && (!still || duration == STILL_MS)) { "请选择 10 秒以内的视频或 GIF" }
            return if (still) 1 else (duration + FRAME_MS - 1) / FRAME_MS
        }

        /** Spend spare bytes from simple frames on later frames, never omit the tail. */
        fun encode(still: Boolean, duration: Int, jpeg: (ms: Int, budget: Int) -> ByteArray): BootOverlay {
            val n = count(still, duration)
            val out = ByteBuffer.allocate(minOf(HEADER + n * (4 + MAX_FRAME), MAX_BYTES)).order(ByteOrder.LITTLE_ENDIAN)
            out.putInt(MAGIC).putInt(if (still) 1 else 2).putInt(duration).putInt(n).putInt(SIDE)
            repeat(n) { index ->
                val budget = minOf(MAX_FRAME, out.remaining() / (n - index) - 4)
                val data = jpeg(index * FRAME_MS, budget)
                require(data.size in 4..budget) { "画面过于复杂，请换用较短的片段" }
                out.putInt(data.size).put(data)
            }
            return parse(out.array().copyOf(out.position()))
        }

        fun parse(bytes: ByteArray): BootOverlay {
            require(bytes.size in HEADER..MAX_BYTES)
            val input = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            require(input.int == MAGIC)
            val kind = input.int
            require(kind in 1..2)
            val duration = input.int
            val n = count(kind == 1, duration)
            require(input.int == n && input.int == SIDE)
            val frames = List(n) {
                require(input.remaining() >= 4)
                val size = input.int
                require(size in 4..minOf(MAX_FRAME, input.remaining()))
                val offset = input.position()
                require(input.getShort(offset).toInt() and 0xffff == 0xd8ff &&
                    input.getShort(offset + size - 2).toInt() and 0xffff == 0xd9ff)
                input.position(offset + size)
                Frame(offset, size)
            }
            require(!input.hasRemaining())
            return BootOverlay(bytes, kind == 1, duration, frames)
        }
    }
}
