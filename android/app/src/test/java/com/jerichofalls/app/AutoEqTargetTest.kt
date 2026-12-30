package com.jerichofalls.app

import com.jerichofalls.app.ui.readCurves
import com.jerichofalls.core.FfiFilterType
import com.jerichofalls.core.JerichoException
import com.jerichofalls.core.TargetLimits
import com.jerichofalls.core.computePeqResponseDb
import com.jerichofalls.core.fitAutoeqTarget
import java.io.File
import kotlin.math.log2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoEqTargetTest {
    private val targets = File("src/main/res/raw/autoeq_curves.tsv").inputStream().use(::readCurves)
    // Synthetic response with a midrange peak and a high-frequency roll-off.
    private val from = "0 -inf\n20 0\n250 0\n1000 3\n2000 0\n3000 0\n6500 -10\n10000 -12\n24000 -350"

    @Test
    fun referencesAreSimpleLogSlopesAndFitBothBandCounts() {
        assertEquals(3, targets.size)
        for ((target, slope) in targets.zip(listOf(0.0, -0.5, -1.0))) {
            for (row in target.text.lines()) {
                val (hz, db) = row.split(' ').map(String::toDouble)
                assertEquals(slope * log2(hz / 1000.0), db, 0.0005)
            }
            for (bands in listOf(5, 10)) {
                val fit = fitAutoeqTarget(from, target.text, bands.toUByte())
                assertEquals(bands, fit.profile.bands.size)
                assertEquals(0f, fit.profile.preampDb)
                assertTrue(fit.profile.bands.all {
                    it.filterType == FfiFilterType.PEAKING && it.freqHz.toInt() in 20..10000 &&
                        it.q in 0.4f..2f && it.gainDb in -10f..0f
                })
                assertTrue(target.name, fit.afterDb < fit.beforeDb)
            }
        }
        assertThrows(JerichoException.Parse::class.java) { fitAutoeqTarget("", targets.first().text, 5u) }
    }

    @Test
    fun softerTrebleByDefaultAndCustomLimitsOverJni() {
        val to = targets.first { it.name == "Flat" }.text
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
}
