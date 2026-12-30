package com.jerichofalls.app

import com.jerichofalls.app.data.AutoEqCurve
import com.jerichofalls.app.data.MAX_IMPORTS
import com.jerichofalls.app.data.forModel
import com.jerichofalls.app.data.readAutoEqImport
import com.jerichofalls.app.data.withImport
import com.jerichofalls.core.JerichoException
import com.jerichofalls.core.TargetLimits
import java.nio.charset.CharacterCodingException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AutoEqImportTest {
    private val raw = "0 -inf\n20 0\n10000 5\n24000 -350"

    @Test
    fun readCompleteUtf8AndUseTheFittersValidation() {
        fun read(text: String, limits: TargetLimits = TargetLimits()) =
            readAutoEqImport(text.byteInputStream(), "folder/ANC on.txt", "MIRAGE", limits)
        assertEquals(AutoEqCurve("ANC on.txt", raw, "MIRAGE"), read("\uFEFF$raw"))
        val narrow = "80 1\n6000 3"
        assertThrows(JerichoException.Parse::class.java) { read(narrow) }
        assertEquals(narrow, read(narrow, TargetLimits(minHz = 80u, maxHz = 6000u)).text)
        assertThrows(JerichoException.Parse::class.java) { read("Not a curve") }
        assertThrows(IllegalArgumentException::class.java) { read("$raw\n\u0000") }
        assertThrows(CharacterCodingException::class.java) {
            readAutoEqImport(byteArrayOf(-1).inputStream(), null, null, TargetLimits())
        }
        val exact = "$raw\n".padEnd(256 * 1024)
        assertEquals(exact, read(exact).text)
        assertThrows(IllegalArgumentException::class.java) { read(exact + "!") }
    }

    @Test
    fun useNewestMeasurementLinkedToTheSameAcousticModelOnly() {
        val first = AutoEqCurve("ANC on", raw, "MIRAGE")
        val latest = first.copy(name = "ANC off", text = "20 5\n10000 0")
        val generic = first.copy(model = null)
        val files = listOf(first).withImport(latest).withImport(generic)
        assertEquals(latest, files.forModel("MIRAGE"))
        assertEquals(null, files.forModel("Pudding"))
        assertEquals(generic, files.forModel(null))
    }

    @Test
    fun importsStayDistinctAndNeverEvictAnotherFile() {
        val first = AutoEqCurve("ANC.txt", raw, "MIRAGE")
        val other = first.copy(text = "20 0\n10000 4")
        val both = listOf(first).withImport(other)
        assertEquals(listOf("MIRAGE · ANC.txt (2)", "MIRAGE · ANC.txt"), both.map { it.label })
        assertEquals(both, both.withImport(other))
        assertEquals(3, both.withImport(first.copy(model = "Pudding")).size)
        val full = List(MAX_IMPORTS) { first.copy(name = "$it.txt", text = "20 0\n10000 $it") }
        assertThrows(IllegalArgumentException::class.java) { full.withImport(first) }
        assertEquals(full.last(), full.withImport(full.last()).first())
    }
}
