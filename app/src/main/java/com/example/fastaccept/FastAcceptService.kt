package com.example.fastaccept

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class FastAcceptService : AccessibilityService() {
    companion object {
        @Volatile var instance: FastAcceptService? = null
        private const val MAX_NODES = 3000
        private const val MAX_DEPTH = 48
        private const val MAX_SCAN_MS = 1500L
        private const val PREFETCH = AccessibilityNodeInfo.FLAG_PREFETCH_DESCENDANTS_DEPTH_FIRST or
            AccessibilityNodeInfo.FLAG_PREFETCH_UNINTERRUPTIBLE
    }

    private val thread = HandlerThread("FastAccept-scan", android.os.Process.THREAD_PRIORITY_FOREGROUND)
    private lateinit var worker: Handler
    private val scheduleLock = Any()
    private var pending = false
    private var pendingDue = 0L
    private var pendingEventNs: Long? = null
    private var pendingEvent: AccessibilityEvent? = null
    private var pendingRetry = false
    // Only the scanner thread reads or writes these two fields.
    private var retrying = false
    private var previousPassUs = 0L
    private var pendingPassUs = 0L
    @Volatile private var indexed = false
    private data class Batch(val entered: Long?, val event: AccessibilityEvent?, val retry: Boolean, val previousUs: Long)
    private var pendingFull = false
    private val firstAttempts = mutableMapOf<String, Long>()
    private var lastClick = 0L
    private var previousPackage = ""
    private var previewRevision = -1L
    private val previewSeen = mutableSetOf<String>()
    private var lastTrace = ""
    private var lastTreeSummary = ""
    private val extraHint = Regex("extra|bonus|added", RegexOption.IGNORE_CASE)
    private val valueTokens = Regex("₹\\s*[0-9][0-9,.]*|(?:Rs\\.?|INR)\\s*[0-9][0-9,.]*|[0-9]+(?:\\.[0-9]+)?\\s*(?:km|m)\\b|\\+\\s*[0-9][0-9,.]*", RegexOption.IGNORE_CASE)
    // A dispatched card remains blocked until it has been absent for a full second.
    private val blocked = mutableMapOf<String, Long?>()
    @Volatile private var stopped = false
    private data class CachedCard(val node: AccessibilityNodeInfo, val values: RideValues,
                                  val key: String, val bounds: CardBounds, val cardBounds: Rect,
                                  val borrowed: FreshAction? = null)
    private val cardCache = ArrayList<CachedCard>()
    private data class FreshAction(val button: AccessibilityNodeInfo, val label: AccessibilityNodeInfo,
                                   val bounds: CardBounds, val key: String, val atNs: Long)
    private val freshActions = HashMap<Int, FreshAction>()
    private val bestFirst = compareByDescending<CachedCard> { it.values.totalPaise }
        .thenBy { it.values.pickupKm }.thenBy { it.values.tripKm }
        .thenBy { it.bounds.top }.thenBy { it.bounds.left }
    private val bestBaseFirst = compareByDescending<CachedCard> { it.values.basePaise }
        .thenBy { it.values.pickupKm }.thenBy { it.values.tripKm }
        .thenBy { it.bounds.top }.thenBy { it.bounds.left }
    private var cacheWindow = -1
    private var cacheRevision = -1L
    private class SnapshotFailure(val reason: String) : RuntimeException()

    override fun onCreate() {
        super.onCreate()
        thread.start()
        worker = Handler(thread.looper)
        worker.post { RideParser.warmUp() }
    }

    override fun onServiceConnected() {
        instance = this
        Config.load(this)
        Account.load(this)
        Updates.init(this)
        Account.refresh(this, true)
        applyConfig()
    }

    fun applyConfig() {
        val info = serviceInfo ?: return
        info.packageNames = arrayOf(Config.rules.packageName)
        serviceInfo = info
        if (Config.enabled) schedule(0)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (!Config.enabled || event.packageName?.toString() != Config.rules.packageName) return
        Account.refresh(this)
        val entered = SystemClock.elapsedRealtimeNanos()
        // Resolving event.source may block on a different process. Copy only when
        // a single content event can be served from an existing card index.
        schedule(0, entered, event)
    }

    @Suppress("DEPRECATION")
    private fun schedule(delay: Long, eventNs: Long? = null, event: AccessibilityEvent? = null,
                         retry: Boolean = false, previousUs: Long = 0L) {
        if (!::worker.isInitialized || stopped) return
        synchronized(scheduleLock) {
            val due = SystemClock.uptimeMillis() + delay
            if (pending && event == null && !retry && due >= pendingDue) return
            if (eventNs != null) pendingEventNs = minOf(pendingEventNs ?: eventNs, eventNs)
            pendingRetry = pendingRetry || retry
            if (retry) pendingPassUs = previousUs
            // Coalesce bursts into one complete read. Never lose a second changed card.
            if (pendingFull || pendingEvent != null || !indexed ||
                event?.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
                pendingEvent?.let { releaseEvent(it) }
                pendingEvent = null
                pendingFull = true
            } else {
                pendingEvent = if (Build.VERSION.SDK_INT >= 33) AccessibilityEvent(event)
                    else AccessibilityEvent.obtain(event)
            }
            if (pending && due >= pendingDue) return
            if (pending) worker.removeCallbacks(scanTask)
            pending = true
            pendingDue = due
            worker.postAtTime(scanTask, due)
        }
    }

    private val scanTask = Runnable {
        val batch = synchronized(scheduleLock) {
            pending = false
            Batch(pendingEventNs, pendingEvent, pendingRetry, pendingPassUs).also {
                pendingPassUs = 0L
                pendingEventNs = null
                pendingEvent = null
                pendingFull = false
                pendingRetry = false
            }
        }
        retrying = batch.retry
        previousPassUs = batch.previousUs
        val passStart = SystemClock.elapsedRealtimeNanos()
        try {
            if (!stopped && Config.enabled) scan(batch)
        } catch (e: SnapshotFailure) {
            clearCardCache()
            if (!batch.retry && e.reason == "STALE_CHILD" && Config.enabled) {
                schedule(0, batch.entered, retry = true, previousUs = (SystemClock.elapsedRealtimeNanos() - passStart) / 1000)
            }
            LogStore.record("SCAN_ABORTED reason=${e.reason}")
        } catch (e: Exception) {
            clearCardCache()
            LogStore.record("SCAN_ERROR type=${e.javaClass.simpleName}")
        } finally {
            batch.event?.let { releaseEvent(it) }
            freshActions.values.forEach { release(it.button); release(it.label) }
            freshActions.clear()
        }
    }

    @Suppress("DEPRECATION")
    private fun releaseEvent(event: AccessibilityEvent) {
        if (Build.VERSION.SDK_INT < 33) event.recycle()
    }

    private data class Node(
        val info: AccessibilityNodeInfo, val parent: Int, val labels: List<String>,
        val accept: Boolean, val visible: Boolean, val clickable: Boolean, val enabled: Boolean,
        val bounds: Rect, val pkg: String?, val window: Int, var end: Int = 0
    )

    private class Snapshot(private val ownsRoot: Boolean) : AutoCloseable {
        val nodes = ArrayList<Node>()
        private val start = SystemClock.uptimeMillis()

        fun read(root: AccessibilityNodeInfo, stopAfterCard: ((Snapshot) -> Boolean)? = null) {
            var done = false
            var accepts = 0
            fun visit(info: AccessibilityNodeInfo, parent: Int, depth: Int) {
                if (nodes.size >= MAX_NODES || depth > MAX_DEPTH ||
                    SystemClock.uptimeMillis() - start > MAX_SCAN_MS) {
                    if (parent >= 0) release(info)
                    throw SnapshotFailure("TREE_LIMIT")
                }
                val index = nodes.size
                // Register ownership before reading properties, which can fail on stale nodes.
                val n = try {
                    val text = info.text?.toString()?.trim().orEmpty()
                    val desc = info.contentDescription?.toString()?.trim().orEmpty()
                    val bounds = Rect().also { info.getBoundsInScreen(it) }
                    val label = text.ifEmpty { desc }
                    Node(info, parent, if (label.isEmpty()) emptyList() else listOf(label),
                        text.equals("Accept", true) || desc.equals("Accept", true),
                        info.isVisibleToUser && !bounds.isEmpty, info.isClickable, info.isEnabled,
                        bounds, info.packageName?.toString(), info.windowId)
                } catch (e: Exception) {
                    if (parent >= 0) release(info)
                    throw e
                }
                nodes.add(n)
                val before = accepts
                if (n.accept && n.visible) accepts++
                for (i in 0 until info.childCount) {
                    val child = if (Build.VERSION.SDK_INT >= 33) info.getChild(i, PREFETCH)
                        else info.getChild(i)
                    if (child == null) throw SnapshotFailure("STALE_CHILD")
                    visit(child, index, depth + 1)
                    if (done) break
                }
                n.end = nodes.size
                // Near the end of the first batch, avoid fetching unrelated branches.
                if (!done && stopAfterCard != null && accepts > before && index > 0 &&
                    nodes.size >= 40 && nodes.size - index >= 5 && info.childCount >= 2) {
                    done = stopAfterCard(this)
                }
            }
            visit(root, -1, 0)
        }

        override fun close() {
            nodes.forEachIndexed { i, node -> if (i != 0 || ownsRoot) release(node.info) }
        }
    }

    private fun candidates(tree: Snapshot, pkg: String, allowRoot: Boolean): List<CardMatch> =
        CardMatcher.find(tree.nodes.map { n ->
            CardNode(n.parent, n.end, n.labels, n.accept, n.visible, n.clickable, n.enabled,
                CardBounds(n.bounds.left, n.bounds.top, n.bounds.right, n.bounds.bottom), n.pkg)
        }, pkg, allowRoot)

    private fun traceValues(tree: Snapshot, pkg: String, cards: List<CardMatch>) {
        if (!Config.verbose) return
        if (tree.nodes.none { it.visible && it.pkg == pkg && it.accept }) {
            lastTrace = ""
            return
        }
        val trace = tree.nodes.mapIndexedNotNull { index, n ->
            if (!n.visible || n.pkg != pkg) return@mapIndexedNotNull null
            val label = n.labels.joinToString(" ")
            val tokens = valueTokens.findAll(label).joinToString("|") { it.value }
            if (!n.accept && tokens.isEmpty()) return@mapIndexedNotNull null
            val extra = extraHint.containsMatchIn(label)
            "node=$index parent=${n.parent} end=${n.end} accept=${n.accept} values=$tokens extra=$extra y=${n.bounds.top}"
        }.take(45)
        val boundaries = cards.joinToString("|") { "${it.card}..${tree.nodes[it.card].end - 1}:accept=${it.label}" }
        val signature = trace.joinToString(";") + boundaries
        if (signature != lastTrace) {
            lastTrace = signature
            LogStore.record("VALUE_TREE count=${trace.size} cards=$boundaries")
            trace.forEach { LogStore.record("VALUE_NODE $it") }
            if (cards.isEmpty()) {
                tree.nodes.forEachIndexed { index, node ->
                    if (node.visible && node.pkg == pkg && node.accept) {
                        var ancestor = index
                        repeat(10) {
                            if (ancestor >= 0) {
                                val a = tree.nodes[ancestor]
                                LogStore.record("ACCEPT_ANCESTOR node=$ancestor parent=${a.parent} clickable=${a.clickable} enabled=${a.enabled} bounds=${a.bounds}")
                                ancestor = a.parent
                            }
                        }
                    }
                    if (node.visible && node.pkg == pkg && node.labels.any { RideParser.kind(it) == "UNPARSED_VALUE" }) {
                        LogStore.record("UNPARSED node=$index")
                    }
                }
            }
        }
    }

    private fun clearCardCache() {
        indexed = false
        cardCache.forEach { release(it.node) }
        cardCache.clear()
        cacheWindow = -1
        cacheRevision = -1
    }

    private fun cachedAncestor(source: AccessibilityNodeInfo): Int {
        var current = source
        var owned = false
        try {
            repeat(20) {
                val index = cardCache.indexOfFirst { it.node == current }
                if (index >= 0) return index
                val parent = if (Build.VERSION.SDK_INT >= 33)
                    current.getParent(AccessibilityNodeInfo.FLAG_PREFETCH_ANCESTORS or
                        AccessibilityNodeInfo.FLAG_PREFETCH_UNINTERRUPTIBLE) else current.parent
                if (parent == null) return -1
                if (owned) release(current)
                current = parent
                owned = true
            }
            return -1
        } finally { if (owned) release(current) }
    }

    /** Only reuse a complete card index when every event belongs to a known card. */
    private fun refreshCached(event: AccessibilityEvent, rules: RideRules, revision: Long): Boolean {
        if (cardCache.isEmpty() || cacheRevision != revision || event.windowId != cacheWindow) return false
        val source = try {
            if (Build.VERSION.SDK_INT >= 33)
                event.getSource(AccessibilityNodeInfo.FLAG_PREFETCH_ANCESTORS or
                    AccessibilityNodeInfo.FLAG_PREFETCH_UNINTERRUPTIBLE)
            else event.source
        } catch (_: Exception) { null } ?: return false
        val changed = try {
            if (source.windowId != cacheWindow || source.packageName?.toString() != rules.packageName) return false
            cachedAncestor(source)
        } finally { release(source) }
        if (changed < 0) return false
        val active = (if (Build.VERSION.SDK_INT >= 33) getRootInActiveWindow(0) else rootInActiveWindow) ?: return false
        val sameWindow = try {
            active.windowId == cacheWindow && active.packageName?.toString() == rules.packageName
        } finally { release(active) }
        if (!sameWindow) return false
        for (i in cardCache.indices) {
            val card = cardCache[i]
            if (!card.node.refresh() || card.node.packageName?.toString() != rules.packageName) return false
            val bounds = Rect().also { card.node.getBoundsInScreen(it) }
            if (bounds != card.cardBounds) return false
            if (i == changed) {
                Snapshot(false).use { fresh ->
                    fresh.read(card.node)
                    val match = candidates(fresh, rules.packageName, true).singleOrNull() ?: return false
                    if (match.card != 0) return false
                    cardCache[i] = card.copy(values = match.values, key = match.key, bounds = match.bounds)
                    freshActions[i] = FreshAction(AccessibilityNodeInfo.obtain(fresh.nodes[match.click].info),
                        AccessibilityNodeInfo.obtain(fresh.nodes[match.label].info), match.bounds, match.key,
                        SystemClock.elapsedRealtimeNanos())
                }
            }
        }
        return true
    }

    private fun isAccept(node: AccessibilityNodeInfo) =
        node.text?.toString()?.trim().equals("Accept", true) ||
            node.contentDescription?.toString()?.trim().equals("Accept", true)

    private fun indexCards(cards: List<CachedCard>, window: Int, revision: Long) {
        cacheWindow = window
        cacheRevision = revision
        cards.forEach { cardCache.add(it.copy(node = AccessibilityNodeInfo.obtain(it.node), borrowed = null)) }
        indexed = true
    }

    private fun scan(batch: Batch) {
        val eventNs = batch.entered
        val rules = Config.rules
        val revision = Config.revision
        if (!rules.valid() || !Config.enabled || !Account.active() || Updates.required()) return
        LogStore.started()
        val started = SystemClock.elapsedRealtimeNanos()
        if (previousPackage != rules.packageName) {
            blocked.clear()
            firstAttempts.clear()
            previewSeen.clear()
            previousPackage = rules.packageName
        }
        if (previewRevision != revision) {
            previewSeen.clear()
            previewRevision = revision
        }
        if (batch.event != null && refreshCached(batch.event, rules, revision)) {
            evaluate(cardCache, rules, revision, started, eventNs, "cache")
            return
        }
        clearCardCache()
        val root = if (Build.VERSION.SDK_INT >= 33) getRootInActiveWindow(PREFETCH) else rootInActiveWindow
        if (root == null) {
            if (!batch.retry && eventNs != null) schedule(0, eventNs, retry = true, previousUs = (SystemClock.elapsedRealtimeNanos() - started) / 1000)
            LogStore.record("NULL_ROOT")
            return
        }
        val rootNs = SystemClock.elapsedRealtimeNanos()
        Snapshot(true).use { tree ->
            if (root.packageName?.toString() != rules.packageName) {
                release(root)
                LogStore.record("OTHER_WINDOW")
                return
            }
            var checked = false
            tree.read(root) { partial ->
                if (checked || Build.VERSION.SDK_INT < 33) return@read false
                val hits = partial.nodes.filter { it.visible && it.accept && it.pkg == rules.packageName }
                if (hits.isEmpty()) return@read false
                // Only completed branches may count as cards. Open ancestors have end=0.
                val closed = partial.nodes.filter { it.end == 0 }
                closed.forEach { it.end = partial.nodes.size }
                val valid = try {
                    val found = candidates(partial, rules.packageName, true)
                    found.size == hits.size && found.none { partial.nodes[it.card] in closed }
                } finally { closed.forEach { it.end = 0 } }
                if (!valid) return@read false
                checked = true
                val all = try { root.findAccessibilityNodeInfosByText("Accept")
                    .filter { it.isVisibleToUser && isAccept(it) } }
                    catch (_: IllegalStateException) { return@read false }
                all.size == hits.size && hits.all { it.info in all }
            }
            val treeNs = SystemClock.elapsedRealtimeNanos()
            val matches = candidates(tree, rules.packageName, false)
            val acceptCount = tree.nodes.count { it.visible && it.pkg == rules.packageName && it.accept }
            val complete = matches.isNotEmpty() && matches.size == acceptCount
            // Android 13+ returns the requested batch with the root. Start the
            // reuse clock on receipt, but count the entire request in scan latency.
            val received = if (Build.VERSION.SDK_INT >= 33) rootNs else started
            val reusable = complete && !Config.preview && rootNs - started <= 50_000_000L
            val cards = matches.map { match ->
                val node = tree.nodes[match.card]
                val action = if (reusable) FreshAction(tree.nodes[match.click].info,
                    tree.nodes[match.label].info, match.bounds, match.key, received) else null
                CachedCard(node.info, match.values, match.key, match.bounds, Rect(node.bounds), action)
            }
            // Borrowed controls live only inside this snapshot. Never retain them in the index.
            if (complete) indexCards(cards, root.windowId, revision)
            val scanUs = (SystemClock.elapsedRealtimeNanos() - started) / 1000
            evaluate(cards, rules, revision, started, eventNs, "walk", scanUs)
            if (Config.verbose && scanUs >= 50_000) {
                LogStore.record("SLOW_SCAN nodes=${tree.nodes.size} root_us=${(rootNs-started)/1000} " +
                    "tree_us=${(treeNs-rootNs)/1000} match_us=${scanUs-(treeNs-started)/1000}")
            }
            if (Config.verbose && matches.isEmpty()) {
                traceValues(tree, rules.packageName, matches)
                if (acceptCount > 0) {
                    val kinds = tree.nodes.filter { it.visible && it.pkg == rules.packageName }
                        .flatMap { it.labels }.groupingBy { RideParser.kind(it) }.eachCount()
                    val summary = "TREE_SUMMARY nodes=${tree.nodes.size} labels=$kinds"
                    if (summary != lastTreeSummary) { lastTreeSummary = summary; LogStore.record(summary) }
                }
            } else lastTreeSummary = ""
        }
    }

    private var lastDecision = ""
    private var lastCardDecision = ""
    private fun decision(message: String) {
        if (message != lastDecision) {
            lastDecision = message
            LogStore.record(message)
        }
    }

    private fun evaluate(cards: List<CachedCard>, rules: RideRules, revision: Long, started: Long,
                         eventNs: Long?, source: String, measuredScanUs: Long? = null) {
        fun elapsed() = (SystemClock.elapsedRealtimeNanos() - started) / 1000
        val scanUs = measuredScanUs ?: elapsed()
        val present = cards.map { it.key }.toSet()
        val now = SystemClock.uptimeMillis()
        val iterator = blocked.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key in present) entry.setValue(null)
            else if (entry.value == null) entry.setValue(now)
            else if (now - entry.value!! >= 1000) iterator.remove()
        }
        if (blocked.values.any { it != null }) schedule(1100)
        previewSeen.retainAll(present)
        val matching = cards.filter { it.values.matches(rules) }
        val eventUs = eventNs?.let { (SystemClock.elapsedRealtimeNanos() - it) / 1000 }
        try {
            if (matching.isEmpty()) {
                decision("${if (cards.isEmpty()) "NO_VERIFIABLE_CARD" else "RULE_REJECTED"} cards=${cards.size}")
            } else if (Config.preview) {
                matching.filter { previewSeen.add(it.key) }.forEach {
                    LogStore.preview(cards.size, scanUs, it.values)
                }
            } else {
                val order = if (rules.fareMode == FareMode.BASE) bestBaseFirst else bestFirst
                val chosen = matching.asSequence().filter { it.key !in blocked }.minWithOrNull(order)
                if (chosen != null) {
                    attempt(chosen, cards.size, rules, revision, started, eventNs, source, scanUs, now)
                }
            }
        } finally {
            LogStore.measured(source, scanUs, eventUs)
        }
        if (Config.verbose) {
            val signature = cards.joinToString(";") { it.key } + "|" + rules.toString()
            if (signature != lastCardDecision) {
                lastCardDecision = signature
                cards.forEach {
                    LogStore.scan(if (it.values.matches(rules)) "RULE_MATCH" else "CARD_REJECTED",
                        cards.size, scanUs, it.values)
                }
            }
        }
    }

    private fun reject(reason: String, count: Int, scanUs: Long, started: Long, eventNs: Long?) {
        val now = SystemClock.elapsedRealtimeNanos()
        val passUs = (now - started) / 1000
        clearCardCache()
        val retry = !retrying && Config.enabled && !stopped
        if (retry) schedule(0, eventNs, retry = true, previousUs = passUs)
        LogStore.record("VERIFY_REJECTED reason=$reason cards=$count scan_us=$scanUs " +
            "verify_us=${passUs-scanUs} event_us=${eventNs?.let { (now-it)/1000 } ?: "NA"} retry=$retry")
    }

    private fun attempt(chosen: CachedCard, count: Int, rules: RideRules, revision: Long,
                        started: Long, eventNs: Long?, source: String, scanUs: Long, now: Long) {
        val time = SystemClock.elapsedRealtimeNanos()
        firstAttempts.entries.removeAll { time - it.value > 5_000_000_000L }
        val first = eventNs ?: started
        firstAttempts[chosen.key] = minOf(firstAttempts[chosen.key] ?: first, first)
        val fullEventNs = firstAttempts[chosen.key]
        val cooldown = Config.COOLDOWN_MS - (now - lastClick)
        if (lastClick != 0L && cooldown > 0) { schedule(cooldown + 50); return }
        val recent = chosen.borrowed ?: freshActions[cardCache.indexOfFirst { it === chosen }]
        if (recent != null && recent.key == chosen.key &&
            SystemClock.elapsedRealtimeNanos() - recent.atNs <= 30_000_000L &&
            SystemClock.elapsedRealtimeNanos() - started <= 50_000_000L &&
            synchronized(scheduleLock) { pendingEventNs == null }) {
            dispatch(recent.button, recent.label, recent.bounds, chosen.values, chosen.key,
                rules, revision, count, scanUs, started, fullEventNs, source, chosen.node)
            return
        }
        val card = chosen.node
        if (!card.refresh() || card.packageName?.toString() != rules.packageName) {
            reject("STALE_CARD", count, scanUs, started, eventNs)
            return
        }
        Snapshot(false).use { fresh ->
            fresh.read(card)
            val verified = candidates(fresh, rules.packageName, true).singleOrNull()
            val reason = when {
                verified == null || verified.card != 0 -> "CARD_INCOMPLETE_OR_AMBIGUOUS"
                !verified.values.matches(rules) -> "RULE_CHANGED"
                verified.key != chosen.key -> "RIDE_CHANGED"
                else -> null
            }
            if (reason != null || verified == null) {
                reject(reason ?: "CARD_MISSING", count, scanUs, started, eventNs)
                return
            }
            dispatch(fresh.nodes[verified.click].info, fresh.nodes[verified.label].info,
                verified.bounds, verified.values, verified.key, rules, revision, count,
                scanUs, started, fullEventNs, source, card)
        }
    }

    private fun activeWindowLabels(pkg: String, window: Int): List<AccessibilityNodeInfo>? {
        if (Build.VERSION.SDK_INT < 33) return null
        val root = getRootInActiveWindow(0) ?: return null
        if (root.windowId != window || root.packageName?.toString() != pkg) return null
        return root.findAccessibilityNodeInfosByText("Accept").filter { it.isVisibleToUser && isAccept(it) }
    }

    private fun dispatch(button: AccessibilityNodeInfo, label: AccessibilityNodeInfo, bounds: CardBounds,
                         values: RideValues, key: String, rules: RideRules, revision: Long,
                         cardCount: Int, scanUs: Long, started: Long, eventNs: Long?, source: String, card: AccessibilityNodeInfo) {
        val active = if (Build.VERSION.SDK_INT >= 33) getRootInActiveWindow(0) else rootInActiveWindow
        val sameWindow = try {
            active != null && active.packageName?.toString() == rules.packageName &&
                active.windowId == button.windowId
        } finally { active?.let { release(it) } }
        fun fail(reason: String) = reject(reason, cardCount, scanUs, started, eventNs)
        if (!sameWindow || label.windowId != button.windowId) return fail("WINDOW_CHANGED")
        if (!label.refresh()) return fail("LABEL_STALE")
        if (!label.isVisibleToUser || label.packageName?.toString() != rules.packageName ||
            !isAccept(label)) return fail("LABEL_CHANGED")
        val labelBounds = Rect().also { label.getBoundsInScreen(it) }
        val target = if (label == button) label else button
        if (target !== label && !target.refresh()) return fail("BUTTON_STALE")
        if (!target.isVisibleToUser || !target.isEnabled || !target.isClickable ||
            target.packageName?.toString() != rules.packageName) return fail("BUTTON_UNAVAILABLE")
        val buttonBounds = Rect().also { target.getBoundsInScreen(it) }
        if (labelBounds.isEmpty || !buttonBounds.contains(labelBounds)) return fail("LABEL_OUTSIDE_BUTTON")
        // A translated card can still be the same ride. Verify the current branch
        // and both node identities before using its accessibility action.
        if (labelBounds != Rect(bounds.left, bounds.top, bounds.right, bounds.bottom)) {
            if (cardCount != 1 || !card.refresh() || card.windowId != target.windowId)
                return fail("LABEL_MOVED")
            Snapshot(false).use { current ->
                current.read(card)
                val match = candidates(current, rules.packageName, true).singleOrNull()
                    ?: return fail("MOVED_CARD_AMBIGUOUS")
                if (match.card != 0 || match.key != key || !match.values.matches(rules) ||
                    current.nodes[match.click].info != target || current.nodes[match.label].info != label)
                    return fail("MOVED_CARD_CHANGED")
            }
            val hits = activeWindowLabels(rules.packageName, target.windowId)
            if (hits?.singleOrNull() != label) return fail("MOVED_WINDOW_CHANGED")
        }
        val clickStart = SystemClock.elapsedRealtimeNanos()
        val ok = synchronized(Config) {
            if (stopped || !Config.enabled || Config.preview || !Account.active() || Updates.required() || Config.revision != revision) {
                LogStore.record("CONFIG_CHANGED")
                return
            }
            target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
        val nowNs = SystemClock.elapsedRealtimeNanos()
        Account.record(this, ok, values, eventNs?.let { (nowNs - it) / 1000 })
        LogStore.click(if (ok) "CLICK_SUCCESS" else "CLICK_FAILED", cardCount, scanUs,
            (nowNs - clickStart) / 1000, (nowNs - started) / 1000, eventNs?.let { (nowNs - it) / 1000 }, values, source, previousPassUs)
        if (ok) {
            firstAttempts.remove(key)
            lastClick = SystemClock.uptimeMillis()
            blocked[key] = null
        }
        clearCardCache()
        if (ok) schedule(1300)
    }

    override fun onInterrupt() {
        if (Config.enabled) Config.setEnabled(this, false)
        if (::worker.isInitialized) worker.removeCallbacksAndMessages(null)
        synchronized(scheduleLock) {
            pending = false; pendingEventNs = null; pendingFull = false
            pendingEvent?.let { releaseEvent(it) }; pendingEvent = null; pendingRetry = false; pendingPassUs = 0L
        }
        if (::worker.isInitialized) worker.post { clearCardCache() }
    }

    override fun onDestroy() {
        stopped = true
        instance = null
        if (Config.enabled) Config.setEnabled(this, false)
        if (::worker.isInitialized) worker.removeCallbacksAndMessages(null)
        synchronized(scheduleLock) {
            pendingEvent?.let { releaseEvent(it) }; pendingEvent = null; pendingRetry = false; pendingPassUs = 0L
            pending = false; pendingEventNs = null; pendingFull = false
        }
        if (::worker.isInitialized) worker.post { clearCardCache() }
        thread.quitSafely()
        super.onDestroy()
    }
}

@Suppress("DEPRECATION")
private fun release(info: AccessibilityNodeInfo) {
    if (Build.VERSION.SDK_INT < 33) info.recycle()
}
