package com.example.fastaccept

import org.junit.Assert.*
import org.junit.Test

class RideParserTest {
    @Test fun supportedFormatsHaveTheSameTotal() {
        val routes = listOf("0 km", "3.7 km")
        for (bonus in listOf("+₹50", "extra ₹50", "₹50 added", "Customer added ₹50.0 extra")) {
            assertEquals(10800L, RideParser.parse(listOf("₹58", bonus) + routes)!!.totalPaise)
        }
        for (fare in listOf("₹58 + ₹50", "Rs. 58 + 50", "INR 58 | INR 50")) {
            assertEquals(10800L, RideParser.parse(listOf(fare) + routes)!!.totalPaise)
        }
        assertNull(RideParser.parse(listOf("₹58", "Additional ₹50") + routes))
    }
    @Test fun rapidoCustomerAddedBonus() {
        val ride = RideParser.parse(listOf("₹58 + ₹120", "0 km", "3.7 km", "Customer added ₹120.0 extra"))!!
        assertEquals(17800L, ride.totalPaise)
        assertTrue(ride.matches(RideRules(minFare = 100.0, maxPickupKm = 1.0, maxTripKm = 5.0)))
        assertNull(RideParser.parse(listOf("₹58 + ₹120", "0 km", "3.7 km", "Customer added ₹80.0 extra")))
    }
    @Test fun screenshotValues() {
        val ride = RideParser.parse(listOf("₹50 + ₹25", "0.1 km", "Darsimala", "1.2 km"))!!
        assertEquals(7500L, ride.totalPaise)
        assertEquals(0.1, ride.pickupKm, 0.00001)
        assertEquals(1.2, ride.tripKm, 0.00001)
        assertTrue(ride.matches(RideRules(minFare = 75.0, maxPickupKm = 0.1, maxTripKm = 1.2)))
        assertFalse(ride.matches(RideRules(minFare = 75.0, maxPickupKm = 0.1, fareMode = FareMode.BASE)))
    }

    @Test fun separateBonusAndMeters() {
        val ride = RideParser.parse(listOf("Rs. 50", "+₹25", "100 m", "1200 m"))!!
        assertEquals(7500L, ride.totalPaise)
        assertEquals(0.1, ride.pickupKm, 0.00001)
        assertEquals(1.2, ride.tripKm, 0.00001)
    }

    @Test fun separatePlusAndFormattedFare() {
        val ride = RideParser.parse(listOf("₹1,200", "+", "₹25", "1 km", "2 km"))!!
        assertEquals(122500L, ride.totalPaise)
        assertNull(RideParser.parse(listOf("₹50", "+", "1 km", "2 km")))
    }

    @Test fun ambiguousCardsAreRejected() {
        assertNull(RideParser.parse(listOf("₹50", "₹80", "1 km", "2 km")))
        assertNull(RideParser.parse(listOf("₹50", "1 km", "2 km", "3 km")))
        assertNull(RideParser.parse(listOf("₹50 + ₹25", "+₹10", "1 km", "2 km")))
        assertNull(RideParser.parse(listOf("₹50", "1 km")))
        assertNull(RideParser.parse(listOf("Fare ₹50", "1 km", "2 km")))
    }

    @Test fun limitsAreInclusiveAndValidated() {
        val ride = RideValues(5000, 2500, 1.0, 2.0)
        assertTrue(ride.matches(RideRules(minFare = 75.0, maxPickupKm = 1.0, minTripKm = 2.0, maxTripKm = 2.0)))
        assertFalse(ride.matches(RideRules(minFare = 76.0, maxPickupKm = 1.0)))
        assertFalse(ride.matches(RideRules(minFare = 75.0, maxPickupKm = 0.9)))
        assertFalse(RideRules(minFare = 75.0, maxPickupKm = 1.0, minTripKm = 3.0, maxTripKm = 2.0).valid())
        assertFalse(RideRules(minFare = Double.NaN, maxPickupKm = 1.0).valid())
    }
}
