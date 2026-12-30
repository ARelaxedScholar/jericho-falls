package com.jerichofalls.app

import com.jerichofalls.app.bluetooth.DeviceMatcher
import com.jerichofalls.app.ui.readCurves
import com.jerichofalls.core.JerichoException
import com.jerichofalls.core.TargetLimits
import com.jerichofalls.core.computePeqResponseDb
import com.jerichofalls.core.fitAutoeqTarget
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoEqTargetTest {
    private val curves = File("src/main/res/raw/autoeq_curves.tsv").inputStream().use(::readCurves)

    @Test
    fun everyBundledMeasurementCanBeFitted() {
        val (targets, measurements) = curves.partition { it.model == null }
        assertEquals(listOf("HiFiEndgame MKV", "PEQdB Diamond β", "PEQdB Ultra"), targets.map { it.name })
        assertEquals(102, measurements.distinctBy { it.model to it.name }.size)
        assertEquals(102, measurements.distinctBy { it.text }.size)
        // Take the targets in turn: trying every combination is slow in a debug build.
        measurements.forEachIndexed { i, from ->
            val fit = fitAutoeqTarget(from.text, targets[i % 3].text, 5u)
            assertEquals(5, fit.profile.bands.size)
            assertTrue(fit.profile.bands.all { it.freqHz.toInt() in 20..10000 && it.q in 0.4f..2f && it.gainDb in -10f..0f })
            assertTrue("${from.model} ${from.name}", fit.afterDb < fit.beforeDb)
        }
        assertEquals(10, fitAutoeqTarget(measurements[0].text, targets[0].text, 10u).profile.bands.size)
        assertThrows(JerichoException.Parse::class.java) { fitAutoeqTarget("", targets[0].text, 5u) }
    }

    @Test
    fun softerTrebleByDefaultAndCustomLimitsOverJni() {
        val from = curves.first { it.model == "MIRAGE" }.text
        val to = curves.first { it.name == "PEQdB Diamond β" }.text
        val defaults = TargetLimits()
        assertEquals(TargetLimits(20u, 10000u, 0.4f, 2f, 10u, 6u), defaults)
        fun lift(limits: TargetLimits): Double {
            val eq = fitAutoeqTarget(from, to, 10u, limits).profile
            val (mid, treble) = computePeqResponseDb(eq, listOf(1000.0, 8000.0))
            return treble - mid
        }
        val defaultLift = lift(defaults)
        assertTrue(defaultLift < lift(defaults.copy(trebleLiftDb = null)) - 1.0)
        assertTrue(lift(defaults.copy(trebleLiftDb = 3u)) < defaultLift - 2.0)
        val custom = TargetLimits(minHz = 80u, maxHz = 6500u, minQ = 1.2f, maxQ = 1.8f, maxCutDb = 3u)
        val eq = fitAutoeqTarget(from, to, 10u, custom).profile
        assertTrue(eq.bands.all { it.freqHz.toInt() in 80..6500 && it.q in 1.2f..1.8f && it.gainDb in -3f..0f })
        assertThrows(JerichoException.Parse::class.java) {
            fitAutoeqTarget(from, to, 5u, custom.copy(maxQ = Float.NaN))
        }
    }

    @Test
    fun picksTheConnectedModelOnly() {
        fun pick(device: String?) = curves.firstOrNull { it.model != null && it.model == DeviceMatcher.autoEqModel(device) }
            ?.let { "${it.model}: ${it.name}" }
        assertEquals("MIRAGE: ANC on · Blank EQ", pick("MOONDROP MIRAGE"))
        assertEquals("Edge: ANC on · Blank EQ", pick("MOONDROP EDGE"))
        assertEquals("Edge 2: ANC on", pick("MOONDROP EDGE 2"))
        assertEquals(pick("MOONDROP MIRAGE"), pick("MD-TWS-063 LE"))
        assertEquals(pick("MOONDROP Golden Ages 2"), pick("梦回2"))
        assertEquals(null, pick("Garmin Edge"))
        for (other in listOf(null, "", "MOONDROP EVO 2", "MOONDROP Space Travel")) assertEquals(null, pick(other))
    }
}
