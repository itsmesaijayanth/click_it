package com.example.fastaccept

data class CardBounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    fun contains(other: CardBounds) = left <= other.left && top <= other.top &&
        right >= other.right && bottom >= other.bottom && other.right > other.left && other.bottom > other.top
}

data class CardNode(
    val parent: Int, val end: Int, val labels: List<String>, val accept: Boolean,
    val visible: Boolean, val clickable: Boolean, val enabled: Boolean,
    val bounds: CardBounds, val pkg: String?
)

data class CardMatch(val card: Int, val label: Int, val click: Int, val values: RideValues,
                     val bounds: CardBounds, val key: String)

/** Associates each Accept with the smallest enclosing subtree containing its own values. */
object CardMatcher {
    private val whitespace = Regex("\\s+")
    private val byPosition = compareBy<CardNode> { it.bounds.top }.thenBy { it.bounds.left }

    fun find(nodes: List<CardNode>, pkg: String, allowRoot: Boolean = false): List<CardMatch> {
        val result = ArrayList<CardMatch>()
        if (nodes.none { it.visible && it.accept && it.pkg == pkg }) return result
        for (label in nodes.indices) {
            val n = nodes[label]
            if (!n.accept || !n.visible || n.pkg != pkg) continue
            var click = label
            var hops = 0
            while (click >= 0 && !(nodes[click].clickable && nodes[click].enabled && nodes[click].visible)) {
                click = nodes[click].parent
                if (++hops > 8) { click = -1; break }
            }
            if (click < 0 || nodes[click].pkg != pkg) continue
            var card = n.parent
            var level = 0
            while (card >= 0 && level++ < 12) {
                val c = nodes[card]
                // Some screens expose a single offer directly under the window root.
                // The root is eligible only when it contains exactly one visible Accept.
                if (card == 0 && !allowRoot && nodes.count { it.accept && it.visible && it.pkg == pkg } != 1) break
                val subtree = nodes.subList(card, c.end)
                if (subtree.count { it.accept && it.visible && it.pkg == pkg } != 1) break
                if (click >= card && click < c.end && c.visible && c.pkg == pkg && c.bounds.contains(n.bounds)) {
                    val content = subtree.filter { it.visible && it.pkg == pkg && it.labels.isNotEmpty() }
                    // Layout and address nodes can extend beyond the card. Validate the
                    // values used for a decision and the Accept control themselves.
                    if (content.all { node -> c.bounds.contains(node.bounds) || node.labels.all { RideParser.kind(it) == "OTHER" } }) {
                        val ordered = content.sortedWith(byPosition)
                        val distances = ordered.filter { node -> node.labels.any { RideParser.isDistance(it) } }
                        val separated = distances.size == 2 && distances[0].bounds.bottom <= distances[1].bounds.top
                        val labels = if (separated) ordered.flatMap { it.labels } else emptyList()
                        val values = if (separated) RideParser.parse(labels) else null
                        if (values != null) {
                            // Address labels distinguish identical offers when available. Keys stay in memory.
                            val addresses = labels.filter {
                                (it.contains(",") || it.contains(" - ")) && RideParser.kind(it) == "OTHER"
                            }.map { it.lowercase(java.util.Locale.ROOT).replace(whitespace, " ") }.sorted()
                            val key = values.key + "|" + addresses.joinToString("|")
                            result.add(CardMatch(card, label, click, values, n.bounds, key))
                            break
                        }
                    }
                }
                card = c.parent
            }
        }
        return result
    }
}
