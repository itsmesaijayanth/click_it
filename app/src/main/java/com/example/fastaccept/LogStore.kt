package com.example.fastaccept

import android.os.SystemClock
import android.util.Log
import kotlin.math.ceil

object LogStore {
    private const val CAPACITY = 500
    private const val SAMPLE_CAPACITY = 200
    private val lines = ArrayDeque<String>()
    private val scanTimes = ArrayDeque<Long>()
    private val eventTimes = ArrayDeque<Long>()
    private val previewTimes = ArrayDeque<Long>()
    private data class Timing(val source: String, val scanUs: Long, val eventUs: Long?)
    private val timings = ArrayDeque<Timing>()
    private var walkScans = 0
    private var cacheScans = 0
    private var scans = 0
    private var success = 0
    private var failed = 0
    private var preview = 0
    private var rejected = 0

    @Synchronized private fun append(message: String) {
        val line = "t=${SystemClock.uptimeMillis()} $message"
        if (lines.size == CAPACITY) lines.removeFirst()
        lines.addLast(line)
        Log.i("FastAcceptV2", line)
    }

    private fun sample(values: ArrayDeque<Long>, value: Long) {
        if (values.size == SAMPLE_CAPACITY) values.removeFirst()
        values.addLast(value)
    }

    private fun describe(v: RideValues?) = v?.let {
        " base=${it.basePaise / 100.0} bonus=${it.bonusPaise / 100.0} pickupKm=${it.pickupKm} tripKm=${it.tripKm}"
    }.orEmpty()

    @Synchronized fun started() { scans++ }
    @Synchronized fun measured(source: String, scanUs: Long, eventUs: Long?) {
        if (source == "cache") cacheScans++ else walkScans++
        if (timings.size == SAMPLE_CAPACITY) timings.removeFirst()
        timings.addLast(Timing(source, scanUs, eventUs))
        if ((cacheScans + walkScans) % 25 == 0) {
            val cache = ArrayDeque(timings.filter { it.source == "cache" }.map { it.scanUs })
            val walk = ArrayDeque(timings.filter { it.source != "cache" }.map { it.scanUs })
            val event = ArrayDeque(timings.mapNotNull { it.eventUs })
            Log.i("FastAcceptV2", "TIMING_SUMMARY cache=$cacheScans walk=$walkScans " +
                "cache_p50_ms=${percentile(cache, .50)} walk_p50_ms=${percentile(walk, .50)} " +
                "event_p50_ms=${percentile(event, .50)} event_p95_ms=${percentile(event, .95)}")
        }
    }
    @Synchronized fun record(reason: String) { append("res=$reason") }
    @Synchronized fun scan(reason: String, cards: Int, scanUs: Long, v: RideValues? = null) {
        if (reason == "RULE_REJECTED") rejected++
        append("res=$reason cards=$cards scan_us=$scanUs${describe(v)}")
    }
    @Synchronized fun preview(cards: Int, scanUs: Long, v: RideValues) {
        preview++
        sample(previewTimes, scanUs)
        append("res=WOULD_CLICK cards=$cards scan_us=$scanUs${describe(v)}")
    }
    @Synchronized fun click(reason: String, cards: Int, scanUs: Long, clickUs: Long,
                            totalUs: Long, eventUs: Long?, v: RideValues, source: String, previousUs: Long) {
        if (reason == "CLICK_SUCCESS") {
            success++
            sample(scanTimes, totalUs)
            if (eventUs != null) sample(eventTimes, eventUs)
        } else failed++
        append("res=$reason cards=$cards scan_us=$scanUs click_us=$clickUs total_us=$totalUs event_us=${eventUs ?: "NA"}" +
            " src=$source queue_us=${eventUs?.minus(totalUs)?.minus(previousUs) ?: "NA"} prior_pass_us=$previousUs verify_us=${totalUs-scanUs-clickUs}" +
            " under_10ms=${eventUs?.let { it < 10_000L } ?: "NA"} within_50ms=${eventUs?.let { it <= 50_000L } ?: "NA"}${describe(v)}")
    }
    private fun percentile(values: ArrayDeque<Long>, p: Double): String {
        if (values.isEmpty()) return "—"
        val sorted = values.sorted()
        val index = (ceil(p * sorted.size).toInt() - 1).coerceIn(sorted.indices)
        return "%.1f".format(java.util.Locale.US, sorted[index] / 1000.0)
    }
    @Synchronized fun summary() =
        "Scans $scans  |  Clicks $success  |  Failed $failed\n" +
        "Cache $cacheScans  |  Window search $walkScans\n" +
        "Cache scan p50 / p95: ${percentile(ArrayDeque(timings.filter { it.source == "cache" }.map { it.scanUs }), .50)} / ${percentile(ArrayDeque(timings.filter { it.source == "cache" }.map { it.scanUs }), .95)} ms\n" +
        "Window search p50 / p95: ${percentile(ArrayDeque(timings.filter { it.source != "cache" }.map { it.scanUs }), .50)} / ${percentile(ArrayDeque(timings.filter { it.source != "cache" }.map { it.scanUs }), .95)} ms\n" +
        "Event to decision p50 / p95: ${percentile(ArrayDeque(timings.mapNotNull { it.eventUs }), .50)} / ${percentile(ArrayDeque(timings.mapNotNull { it.eventUs }), .95)} ms\n" +
        "Previews $preview  |  Rule rejections $rejected\n" +
        "Processing p50 / p95: ${percentile(scanTimes, .50)} / ${percentile(scanTimes, .95)} ms\n" +
        "Event to click p50 / p95: ${percentile(eventTimes, .50)} / ${percentile(eventTimes, .95)} ms\n" +
        "Preview scan p50 / p95: ${percentile(previewTimes, .50)} / ${percentile(previewTimes, .95)} ms\n" +
        "Clicks under 10 ms: ${eventTimes.count { it < 10_000L }} / ${eventTimes.size} timed\n" +
        "Samples: ${scanTimes.size} clicks, ${eventTimes.size} events, ${previewTimes.size} previews"

    @Synchronized fun dump() = summary() + "\n" + lines.joinToString("\n") + "\nRecent timing samples\n" +
        timings.joinToString("\n") { "src=${it.source} scan_us=${it.scanUs} event_us=${it.eventUs ?: "NA"}" }
    @Synchronized fun recent() = lines.takeLast(30).asReversed().joinToString("\n\n")
    @Synchronized fun clear() {
        lines.clear(); scanTimes.clear(); eventTimes.clear(); previewTimes.clear()
        timings.clear(); walkScans = 0; cacheScans = 0
        scans = 0; success = 0; failed = 0; preview = 0; rejected = 0
    }
}
