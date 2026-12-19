package com.openlumen.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PaperCurveTest {
    @Test fun neutralDefaultsChangeNothing() {
        val a = PaperCurve.paperNits(200f, 0f, 2f)
        val b = PaperCurve.paperNits(200f, 0f, 2f, postStops = 0f)
        assertEquals(a, b, 1e-6f)
        assertEquals(0f, PaperCurve.bandStops(10f, floatArrayOf(0f, 0f, 0f, 0f)), 1e-6f)
        assertEquals(0f, PaperCurve.lowLightMired(0f, 0f), 0f)
        assertEquals(0f, PaperCurve.solarMired(-20f, 0f), 0f)
        assertEquals(0, PaperCurve.warmestKelvin(0f, 0f))
    }

    @Test fun postStopsDoubleTheDarkFloorToo() {
        assertEquals(4f, PaperCurve.paperNits(0f, 0f, 2f, postStops = 1f), 1e-4f)
    }

    @Test fun bandsBlendWithoutSteps() {
        val bands = floatArrayOf(-1f, 0f, 1f, 2f)
        assertEquals(-1f, PaperCurve.bandStops(0f, bands), 1e-4f)
        assertEquals(0f, PaperCurve.bandStops(30f, bands), 1e-4f)
        assertEquals(2f, PaperCurve.bandStops(50_000f, bands), 1e-4f)
        var prev = PaperCurve.bandStops(0.5f, bands)
        var lux = 0.5f
        while (lux < 10_000f) {
            lux *= 1.02f
            val v = PaperCurve.bandStops(lux, bands)
            assertTrue(v >= prev - 1e-4f && v - prev < 0.05f)
            prev = v
        }
    }

    @Test fun miredRoundTrip() {
        assertEquals(250f, PaperCurve.mired(4000), 0.01f)
        assertEquals(4000, PaperCurve.kelvinOf(250f))
    }

    @Test fun lowLightWarmsAsLightFalls() {
        assertEquals(0f, PaperCurve.lowLightMired(200f, 1f) - PaperCurve.REF_MIRED, 0.01f)
        assertEquals(PaperCurve.LOW_LIGHT_MAX_MIRED, PaperCurve.lowLightMired(0f, 1f), 0.01f)
        assertTrue(PaperCurve.lowLightMired(10f, 1f) > PaperCurve.lowLightMired(50f, 1f))
    }

    @Test fun sunElevationSaoPauloNoonAndMidnight() {
        // 2026-12-21 ~15:00 UTC (noon local, UTC-3), São Paulo: sun near 88 deg.
        val noon = java.time.Instant.parse("2026-12-21T15:00:00Z").toEpochMilli()
        val midnight = java.time.Instant.parse("2026-12-21T03:00:00Z").toEpochMilli()
        assertTrue(PaperCurve.sunElevationDeg(-23.55, -46.63, noon) > 80f)
        assertTrue(PaperCurve.sunElevationDeg(-23.55, -46.63, midnight) < -30f)
    }
}
