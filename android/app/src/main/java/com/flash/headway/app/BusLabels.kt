package com.flash.headway.app

import android.content.Context

/**
 * Names for bus trips, keyed by the 2-byte code MTC readers write for each tap. The code repeats for
 * the same service (route, AC or not, direction), so a name given once labels later trips too.
 */
object BusLabels {
    private const val STORE = "bus_labels"

    /** Codes seen on real taps, named by the rider who took them. */
    private val KNOWN = mapOf(
        0x0A0E to "202",
        0x13FF to "202A",
        0x0252 to "91 AC",
        0x0258 to "91",
        0x0DF8 to "578",
        0x169F to "MAA2",
    )

    fun label(context: Context, code: Int?): String? {
        if (code == null) return null
        val saved = context.getSharedPreferences(STORE, Context.MODE_PRIVATE).getString(key(code), null)
        return saved?.takeIf { it.isNotBlank() } ?: KNOWN[code]
    }

    fun setLabel(context: Context, code: Int, name: String) {
        context.getSharedPreferences(STORE, Context.MODE_PRIVATE).edit().putString(key(code), name.trim()).apply()
    }

    private fun key(code: Int) = "%04X".format(code)
}
