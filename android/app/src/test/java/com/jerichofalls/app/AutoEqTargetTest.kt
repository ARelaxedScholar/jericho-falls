package com.jerichofalls.app

import com.jerichofalls.app.ui.readCurves
import com.jerichofalls.core.JerichoException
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
        val (targets, measurements) = curves.partition { it.isTarget }
        assertEquals(listOf("HiFiEndgame MKV", "PEQdB Diamond β", "PEQdB Ultra"), targets.map { it.name })
        assertEquals(102, measurements.distinctBy { it.model to it.name }.size)
        assertEquals(102, measurements.distinctBy { it.text() }.size)
        // Take the targets in turn: trying every combination is slow in a debug build.
        measurements.forEachIndexed { i, from ->
            val fit = fitAutoeqTarget(from.text(), targets[i % 3].text(), 5u)
            assertEquals(5, fit.profile.bands.size)
            assertTrue("${from.model} ${from.name}", fit.afterDb < fit.beforeDb)
        }
        assertEquals(10, fitAutoeqTarget(measurements[0].text(), targets[0].text(), 10u).profile.bands.size)
        assertThrows(JerichoException.Parse::class.java) { fitAutoeqTarget("", targets[0].text(), 5u) }
    }

    @Test
    fun picksTheConnectedModelOnly() {
        fun pick(device: String?) = curves.firstOrNull { it.isFor(device) }?.let { "${it.model}: ${it.name}" }
        assertEquals("MIRAGE: ANC on · Blank EQ", pick("MOONDROP MIRAGE"))
        assertEquals("Edge: ANC on · Blank EQ", pick("MOONDROP EDGE"))
        assertEquals("Edge 2: ANC on", pick("MOONDROP EDGE 2"))
        for (other in listOf(null, "", "MOONDROP EVO 2", "MOONDROP Space Travel")) assertEquals(null, pick(other))
    }
}
