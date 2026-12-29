package com.jerichofalls.app

import com.jerichofalls.app.ui.CuratedThemes
import com.jerichofalls.app.ui.JerichoThemeSpec
import com.jerichofalls.app.ui.resolveTheme
import org.junit.Assert.assertEquals
import org.junit.Test

class ThemeTest {
    @Test
    fun unsetThemeFollowsAndroidInBothDirections() {
        assertEquals(CuratedThemes.NOTHING_LIGHT, resolveTheme(null, systemDark = false))
        assertEquals(CuratedThemes.OBSIDIAN_SIGNAL, resolveTheme(null, systemDark = true))
        assertEquals(CuratedThemes.NOTHING_LIGHT, resolveTheme(null, systemDark = false))
    }

    @Test
    fun explicitChoicesStayFixedEvenIfTheyMatchTheDefault() {
        val custom = CuratedThemes.NOTHING_LIGHT.copy(id = "custom", accentHex = "#123456")
        val imported = requireNotNull(JerichoThemeSpec.decodeShareCode("JFT1:OBSIDIAN:123456:12:1.0:1:0"))
        for (saved in CuratedThemes.ALL + listOf(custom, imported)) {
            assertEquals(saved, resolveTheme(saved, systemDark = true))
            assertEquals(saved, resolveTheme(saved, systemDark = false))
        }
    }
}
