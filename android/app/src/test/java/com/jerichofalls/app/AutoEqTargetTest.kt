package com.jerichofalls.app

import com.jerichofalls.app.data.readCurve
import com.jerichofalls.core.FfiFilterType
import com.jerichofalls.core.JerichoException
import com.jerichofalls.core.fitAutoeqTarget
import com.jerichofalls.core.parseAutoeqTxt
import com.jerichofalls.core.serializeAutoeqTxt
import java.io.File
import java.nio.charset.CharacterCodingException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoEqTargetTest {
    @Test
    fun packagedCurvesAreDistinctAndFitBothEditorModes() {
        val measured = "20 80\n250 74\n1000 75\n3000 82\n10000 79".byteInputStream().readCurve()
        val targets = listOf("hifiendgame_mkv", "peqdb_diamond", "peqdb_ultra").map { id ->
            File("src/main/res/raw/target_$id.txt").inputStream().use { it.readCurve() }
        }
        assertEquals(3, targets.distinct().size)
        for (target in targets) {
            for (count in listOf(5, 10)) {
                val fit = fitAutoeqTarget(measured, target, count.toUByte())
                assertTrue(fit.afterDb < fit.beforeDb)
                assertEquals(count, fit.profile.bands.size)
                assertTrue(fit.profile.bands.all { it.filterType == FfiFilterType.PEAKING && it.gainDb in -12f..0f })
                assertEquals(fit.profile, parseAutoeqTxt(serializeAutoeqTxt(fit.profile)))
            }
        }
    }

    @Test
    fun customTargetComparesShapeNotAbsoluteLevel() {
        val measured = "20\t91.0\n1000 86.0\n20000 83.0".byteInputStream().readCurve()
        val target = "frequency,raw\r\n20,5\r\n1000,0\r\n20000,-3".byteInputStream().readCurve()
        val fit = fitAutoeqTarget(measured, target, 10u)
        assertEquals(0.0, fit.beforeDb, 1e-8)
        assertTrue(fit.profile.bands.all { it.gainDb == 0f })
    }

    @Test
    fun invalidDocumentsAreRejectedBeforeTheyCanBecomeTargets() {
        assertThrows(IllegalArgumentException::class.java) { ByteArray(256 * 1024 + 1).inputStream().readCurve() }
        assertThrows(CharacterCodingException::class.java) { byteArrayOf(-1).inputStream().readCurve() }
        assertThrows(JerichoException.Parse::class.java) { "20 90\n10000 NaN".byteInputStream().readCurve() }
        assertThrows(JerichoException.Parse::class.java) { "Preamp: 0.0 dB".byteInputStream().readCurve() }
    }
}
