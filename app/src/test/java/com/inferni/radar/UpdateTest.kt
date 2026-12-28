package com.inferni.radar

import org.junit.Assert.*
import org.junit.Test

class UpdateTest {
    @Test fun onlyNewerVersions() {
        assertTrue(AppUpdate.newer("v0.4.1", "0.4.0")); assertTrue(AppUpdate.newer("0.10.0", "0.9.9")); assertTrue(AppUpdate.newer("1.0", "0.9.9"))
        assertFalse(AppUpdate.newer("v0.4.0", "0.4.0")); assertFalse(AppUpdate.newer("0.3.9", "0.4.0"))
        assertFalse(AppUpdate.newer("latest", "0.4.0")); assertFalse(AppUpdate.newer("", "0.4.0"))
    }
    @Test fun tooFastUsesTheCamerasOwnUnits() {
        fun cam(metric: Boolean) = Camera(0.0, 0.0, Kind.FIXED, 50, emptyList(), "", emptyList(), metric)
        val f = Fix(0.0, 0.0, 60 / 3.6, 0.0) // 60 km/h is 37 mph
        assertTrue(tooFast(f, cam(true))); assertFalse(tooFast(f, cam(false)))
    }
}
