package com.example.fastaccept

import org.junit.Assert.*
import org.junit.Test

class CardMatcherTest {
    private val pkg = "com.rapido.rider"
    private fun node(parent: Int, end: Int, text: String, top: Int, bottom: Int,
                     accept: Boolean = false, click: Boolean = false) =
        CardNode(parent, end, if (text.isEmpty()) emptyList() else listOf(text), accept,
            true, click, true, CardBounds(0, top, 100, bottom), pkg)

    private fun twoCards() = listOf(
        node(-1, 11, "", 0, 400),
        node(0, 6, "", 0, 190),
        node(1, 3, "₹50 + ₹25", 5, 25),
        node(1, 4, "0.1 km", 35, 55),
        node(1, 5, "1.2 km", 65, 85),
        node(1, 6, "Accept", 120, 160, true, true),
        node(0, 11, "", 200, 390),
        node(6, 8, "₹90", 205, 225),
        node(6, 9, "1 km", 235, 255),
        node(6, 10, "3 km", 265, 285),
        node(6, 11, "Accept", 320, 360, true, true)
    )

    @Test fun associatesEachButtonWithItsOwnCard() {
        val cards = CardMatcher.find(twoCards(), pkg)
        assertEquals(2, cards.size)
        assertEquals(5, cards[0].click)
        assertEquals(7500L, cards[0].values.totalPaise)
        assertEquals(10, cards[1].click)
        assertEquals(9000L, cards[1].values.totalPaise)
        val rules = RideRules(minFare = 80.0, maxPickupKm = 1.0)
        assertFalse(cards[0].values.matches(rules))
        assertTrue(cards[1].values.matches(rules))
    }

    @Test fun incompleteCardCannotBorrowFromItsNeighbor() {
        val tree = twoCards().toMutableList()
        tree[4] = node(1, 5, "Address", 65, 85)
        val cards = CardMatcher.find(tree, pkg)
        assertEquals(1, cards.size)
        assertEquals(10, cards.single().click)
    }

    @Test fun rejectsWrongPackageAndOverlappingDistances() {
        assertTrue(CardMatcher.find(twoCards(), "other.app").isEmpty())
        val tree = twoCards().toMutableList()
        tree[4] = node(1, 5, "1.2 km", 40, 60)
        assertEquals(1, CardMatcher.find(tree, pkg).size)
    }
}
