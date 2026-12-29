package com.inferni.radar

import org.junit.Assert.*
import org.junit.Test

class TrackerTest {
    private val min = 60_000L

    @Test fun aTagThatMovesWithYouWarnsOnce() {
        val f = Follower()
        assertNull(f.heard("a", Tag.APPLE, 0, 51.500, 0.0))
        assertNull(f.heard("a", Tag.APPLE, 6 * min, 51.505, 0.0))
        assertNotNull(f.heard("a", Tag.APPLE, 12 * min, 51.510, 0.0))
        assertNull(f.heard("a", Tag.APPLE, 14 * min, 51.515, 0.0))
    }

    @Test fun aNeighboursTagDoesNot() {
        val f = Follower()
        for (i in 0..100) assertNull(f.heard("a", Tag.TILE, i * min, 51.5, 0.0))
    }

    @Test fun tooQuickIsNotEnough() {
        val f = Follower()
        for (i in 0..5) assertNull(f.heard("a", Tag.SAMSUNG, i * min, 51.5 + i * .01, 0.0))
    }

    @Test fun forgottenAfterAnHourUnheard() {
        val f = Follower()
        f.heard("a", Tag.APPLE, 0, 51.500, 0.0)
        f.heard("a", Tag.APPLE, 6 * min, 51.505, 0.0)
        assertNull(f.heard("a", Tag.APPLE, 90 * min, 51.510, 0.0))
    }

    @Test fun onlyTagsNotIphones() {
        assertTrue(appleTag(byteArrayOf(0x12, 0x19, 0x10)))
        assertFalse(appleTag(byteArrayOf(0x12, 0x19, 0x00)))
        assertFalse(appleTag(byteArrayOf(0x12, 0x02, 0x10)))
    }

    @Test fun openWifi() {
        assertTrue(wifiOpen("[ESS]"))
        assertFalse(wifiOpen("[WPA2-PSK-CCMP][ESS]")); assertFalse(wifiOpen("[RSN-SAE-CCMP]")); assertFalse(wifiOpen("[WEP][ESS]"))
    }

    @Test fun shopsNearestFirstOnceEach() {
        val s = parseShops("51.502\t0.0\tFar\n51.5001\t0.0\tNear\n51.503\t0.0\tNear\n\t\t\nrubbish", 51.5, 0.0)
        assertEquals(listOf("Near", "Far"), s.map { it.name })
    }
}
