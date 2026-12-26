package com.brz.gauge.trips

import android.content.Context
import android.util.Base64

/** Keep generated pixels out of the appearance preferences. */
internal object TpmsArtwork {
    private fun cache(context: Context) = context.getSharedPreferences("tpms_art", Context.MODE_PRIVATE)

    fun key(context: Context, body: String): String {
        val prefs = context.getSharedPreferences("vehicle_appearance", Context.MODE_PRIVATE)
        return listOf("top1", body, prefs.getString(body + "_color", "#155dcc"),
            prefs.getString(body + "_finish", "gloss"), prefs.getString(body + "_trim", "{}")).joinToString("|")
    }

    fun cached(context: Context, body: String, key: String = key(context, body)): String? {
        val prefs = cache(context)
        if (prefs.getString(body + "_key", null) != key) return null
        return prefs.getString(body, null)?.takeIf { it.length == 49944 }
    }

    fun save(context: Context, body: String, key: String, pixels: String) {
        if (key != key(context, body) || decode(pixels) == null) return
        cache(context).edit().putString(body + "_key", key).putString(body, pixels).apply()
    }

    fun decode(s: String): ByteArray? = if (s.length != 49944) null else
        runCatching { Base64.decode(s, Base64.NO_WRAP) }.getOrNull()?.takeIf { it.size == 37456 }
}
