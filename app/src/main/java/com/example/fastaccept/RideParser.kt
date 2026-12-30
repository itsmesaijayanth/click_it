package com.example.fastaccept

import kotlin.math.roundToLong

data class RideValues(val basePaise: Long, val bonusPaise: Long, val pickupKm: Double, val tripKm: Double) {
    val totalPaise get() = basePaise + bonusPaise
    fun fare(mode: FareMode) = (if (mode == FareMode.BASE) basePaise else totalPaise) / 100.0
    fun matches(rules: RideRules) = rules.valid() && fare(rules.fareMode) >= rules.minFare!! &&
        pickupKm <= rules.maxPickupKm!! && (rules.minTripKm == null || tripKm >= rules.minTripKm) &&
        (rules.maxTripKm == null || tripKm <= rules.maxTripKm)
    val key get() = "$basePaise:$bonusPaise:$pickupKm:$tripKm"
}

/** Parse only complete, separate accessibility labels within a single card. */
object RideParser {
    private const val CURRENCY = "(?:₹|Rs\\.?|INR)"
    private const val NUMBER = "((?:[0-9]{1,3}(?:,[0-9]{3}){1,2}|[0-9]{1,6})(?:\\.[0-9]{1,2})?)"
    private val fare = Regex("^\\s*$CURRENCY\\s*$NUMBER(?:\\s*\\+\\s*(?:$CURRENCY\\s*)?$NUMBER)?\\s*$", RegexOption.IGNORE_CASE)
    private val bonus = Regex("^\\s*\\+\\s*(?:$CURRENCY\\s*)?$NUMBER\\s*$", RegexOption.IGNORE_CASE)
    private val namedBonus = Regex("^\\s*(?:\\+\\s*)?(?:extra|bonus|added)\\s*[:+]?\\s*$CURRENCY\\s*$NUMBER\\s*$", RegexOption.IGNORE_CASE)
    private val trailingBonus = Regex("^\\s*(?:\\+\\s*)?$CURRENCY\\s*$NUMBER\\s*(?:extra|bonus|added)\\s*$", RegexOption.IGNORE_CASE)
    private val customerBonus = Regex("^\\s*customer\\s+added\\s*$CURRENCY\\s*$NUMBER\\s*(?:extra|bonus)?\\s*$", RegexOption.IGNORE_CASE)
    private val pairedFare = Regex("^\\s*$CURRENCY\\s*$NUMBER\\s*(?:[+|,/]\\s*)?$CURRENCY\\s*$NUMBER\\s*$", RegexOption.IGNORE_CASE)
    private val distance = Regex("^\\s*([0-9]{1,5}(?:\\.[0-9]{1,3})?)\\s*(km|m)\\s*$", RegexOption.IGNORE_CASE)
    private val currencyHint = Regex("₹|\\bRs\\.?\\s*[0-9]|\\bINR\\s*[0-9]", RegexOption.IGNORE_CASE)
    private val distanceHint = Regex("[0-9]\\s*(?:km|m)\\b", RegexOption.IGNORE_CASE)

    private fun paise(s: String) = (s.replace(",", "").toDouble() * 100).roundToLong()

    fun warmUp() {
        // Initialize the regexes and the common numeric paths before the first offer.
        parse(listOf("₹58 + ₹50", "0.1 km", "3.7 km", "Customer added ₹50.0 extra"))
    }

    fun isDistance(label: String) = label.endsWith("m", ignoreCase = true) && distance.matches(label)

    fun kind(label: String): String = when {
        label.equals("Accept", true) -> "ACCEPT"
        distance.matches(label) -> "DISTANCE"
        fare.matches(label) || pairedFare.matches(label) -> "FARE"
        bonus.matches(label) || namedBonus.matches(label) || trailingBonus.matches(label) || customerBonus.matches(label) -> "BONUS"
        currencyHint.containsMatchIn(label) || distanceHint.containsMatchIn(label) -> "UNPARSED_VALUE"
        else -> "OTHER"
    }

    /** Distances are read in accessibility order: pickup first, trip second. */
    fun parse(labels: List<String>): RideValues? {
        var base: Long? = null
        var extra: Long? = null
        var plusPending = false
        val distances = mutableListOf<Double>()
        for (label in labels) {
            if (label.equals("Accept", true)) {
                if (plusPending) return null
                continue
            }
            if (label.trimEnd().endsWith("m", ignoreCase = true)) {
                val d = distance.matchEntire(label)
                if (d != null) {
                    if (plusPending || distances.size == 2) return null
                    val divisor = if (d.groupValues[2].equals("m", true)) 1000 else 1
                    distances.add(d.groupValues[1].toDouble() / divisor)
                    continue
                }
            }
            if (label.trim() == "+") {
                if (base == null || extra != null || plusPending) return null
                plusPending = true
                continue
            }
            val first = label.firstOrNull { !it.isWhitespace() }?.lowercaseChar()
            val f = if (first == '₹' || first == 'r' || first == 'i')
                fare.matchEntire(label) ?: pairedFare.matchEntire(label) else null
            if (f != null) {
                if (plusPending) {
                    if (extra != null || f.groupValues[2].isNotEmpty()) return null
                    extra = paise(f.groupValues[1])
                    plusPending = false
                    continue
                }
                val amount = paise(f.groupValues[1])
                if (base != null && base != amount) return null
                base = amount
                if (f.groupValues[2].isNotEmpty()) {
                    val value = paise(f.groupValues[2])
                    if (extra != null && extra != value) return null
                    extra = value
                }
                continue
            }
            val b = when (first) {
                '+' -> bonus.matchEntire(label) ?: namedBonus.matchEntire(label) ?: trailingBonus.matchEntire(label)
                'c' -> customerBonus.matchEntire(label)
                'e', 'b', 'a' -> namedBonus.matchEntire(label)
                '₹', 'r', 'i' -> trailingBonus.matchEntire(label)
                else -> null
            }
            if (b != null) {
                val value = paise(b.groupValues[1])
                if (extra != null && extra != value) return null
                extra = value
                plusPending = false
                continue
            }
            if (plusPending) return null
            if (currencyHint.containsMatchIn(label) || distanceHint.containsMatchIn(label)) return null
        }
        if (base == null || base <= 0 || plusPending || distances.size != 2) return null
        return RideValues(base, extra ?: 0, distances[0], distances[1])
    }
}
