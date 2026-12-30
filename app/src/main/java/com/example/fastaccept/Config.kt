package com.example.fastaccept

import android.content.Context

enum class FareMode { TOTAL, BASE }
private val packagePattern = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")

data class RideRules(
    val packageName: String = "com.rapido.rider",
    val minFare: Double? = null,
    val maxPickupKm: Double? = null,
    val minTripKm: Double? = null,
    val maxTripKm: Double? = null,
    val fareMode: FareMode = FareMode.TOTAL
) {
    fun valid(): Boolean = packageName.matches(packagePattern) &&
        minFare != null && minFare.isFinite() && minFare > 0 &&
        maxPickupKm != null && maxPickupKm.isFinite() && maxPickupKm >= 0 &&
        (minTripKm == null || minTripKm.isFinite() && minTripKm >= 0) &&
        (maxTripKm == null || maxTripKm.isFinite() && maxTripKm >= 0) &&
        (minTripKm == null || maxTripKm == null || minTripKm <= maxTripKm)
}

object Config {
    const val COOLDOWN_MS = 600L
    @Volatile var rules = RideRules()
        private set
    @Volatile var enabled = false
        private set
    @Volatile var verbose = false
        private set
    @Volatile var preview = true
        private set
    @Volatile var revision = 0L
        private set
    private var loaded = false
    private fun prefs(c: Context) = c.getSharedPreferences("cfg", Context.MODE_PRIVATE)

    @Synchronized fun load(c: Context) {
        if (loaded) return
        val p = prefs(c)
        fun number(key: String) = p.getString(key, null)?.toDoubleOrNull()
        rules = RideRules(
            p.getString("pkg", null) ?: "com.rapido.rider",
            number("minFare"), number("maxPickup"), number("minTrip"), number("maxTrip"),
            if (p.getString("fareMode", null) == "BASE") FareMode.BASE else FareMode.TOTAL
        )
        // v1's enabled flag must never start v2 before rules are configured.
        enabled = false
        verbose = p.getBoolean("verbose", false)
        preview = p.getBoolean("preview", true)
        revision++
        loaded = true
    }

    @Synchronized fun saveRules(c: Context, value: RideRules): Boolean {
        if (!value.valid()) return false
        rules = value
        enabled = false
        revision++
        prefs(c).edit().putString("pkg", value.packageName)
            .putString("minFare", value.minFare.toString())
            .putString("maxPickup", value.maxPickupKm.toString())
            .putString("minTrip", value.minTripKm?.toString())
            .putString("maxTrip", value.maxTripKm?.toString())
            .putString("fareMode", value.fareMode.name).putBoolean("v2Enabled", false).apply()
        FastAcceptService.instance?.applyConfig()
        return true
    }

    @Synchronized fun setEnabled(c: Context, value: Boolean): Boolean {
        if (value && !rules.valid()) return false
        enabled = value
        revision++
        prefs(c).edit().putBoolean("v2Enabled", value).apply()
        FastAcceptService.instance?.applyConfig()
        return true
    }

    @Synchronized fun setVerbose(c: Context, value: Boolean) {
        verbose = value
        prefs(c).edit().putBoolean("verbose", value).apply()
    }

    @Synchronized fun setPreview(c: Context, value: Boolean) {
        preview = value
        enabled = false
        revision++
        prefs(c).edit().putBoolean("preview", value).apply()
        FastAcceptService.instance?.applyConfig()
    }
}
