package com.brz.gauge.trips

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.AtomicFile
import android.util.Base64
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.MessageDigest

/** One replaceable default-angle frame per body, private to this install's cache. */
internal class VehiclePreview(cacheDir: File, body: BrzBody, appearance: String) {
    private val file = AtomicFile(File(cacheDir, "vehicle-${body.name}.preview"))
    val key: String = Base64.encodeToString(
        MessageDigest.getInstance("SHA-256").digest(appearance.toByteArray()), Base64.NO_WRAP)

    fun read(): Bitmap? = runCatching {
        DataInputStream(file.openRead()).use { input ->
            if (input.readUTF() == key) BitmapFactory.decodeStream(input) else null
        }
    }.getOrNull()

    fun write(encoded: String) {
        if (encoded.length !in 1..4_000_000) return
        runCatching {
            val png = Base64.decode(encoded, Base64.DEFAULT)
            val output = file.startWrite()
            try {
                DataOutputStream(output).writeUTF(key)
                output.write(png)
                file.finishWrite(output)
            } catch (error: Exception) {
                file.failWrite(output)
                throw error
            }
        }
    }
}
