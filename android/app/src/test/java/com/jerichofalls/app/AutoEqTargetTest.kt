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
    fun everyBundledMeasurementFitsEveryTarget() {
        val (targets, measurements) = curves.partition { it.isTarget }
        assertEquals(listOf("HiFiEndgame MKV", "PEQdB Diamond β", "PEQdB Ultra"), targets.map { it.name })
        assertEquals(12, measurements.distinctBy { it.text }.size)
        for (from in measurements) for (to in targets) for (bands in listOf(5, 10)) {
            val fit = fitAutoeqTarget(from.text, to.text, bands.toUByte())
            assertEquals(bands, fit.profile.bands.size)
            assertTrue("${from.name} to ${to.name}", fit.afterDb < 0.7 * fit.beforeDb)
        }
        assertThrows(JerichoException.Parse::class.java) { fitAutoeqTarget("", targets[0].text, 5u) }
    }

    @Test
    fun picksTheConnectedModelOnly() {
        fun pick(device: String?) = curves.firstOrNull { it.isFor(device) }?.name
        assertEquals("MIRAGE · ANC on", pick("MOONDROP MIRAGE"))
        assertEquals("Edge · ANC on", pick("MOONDROP EDGE"))
        for (other in listOf(null, "", "MOONDROP EDGE 2", "MOONDROP EVO 2")) assertEquals(null, pick(other))
    }
}
