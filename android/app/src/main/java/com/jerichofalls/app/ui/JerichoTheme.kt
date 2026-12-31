package com.jerichofalls.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Declarative base surface family for the Jericho Falls Themify engine.
 */
enum class ThemeBaseSurface(val label: String, val isDark: Boolean) {
    OBSIDIAN("Obsidian", true),
    OLED_BLACK("OLED", true),
    CUPERTINO_DARK("Graphite", true),
    NORDIC_SLATE("Slate", true),
    ALABASTER_LIGHT("Alabaster", false),
    PAPER_BRUTAL("Paper", false),
    WARM_TAPE("Tape", false),
    MATERIAL_DARK("Material", true),
}

/**
 * Complete declarative theme specification.
 *
 * Designed both for manual user customization ("Themify") and future voice
 * theming ("make the accents red and look like Apple").
 */
data class JerichoThemeSpec(
    val id: String,
    val name: String,
    val tagline: String,
    val base: ThemeBaseSurface,
    val accentHex: String,
    val cornerRadiusDp: Int,
    val borderWidthDp: Float,
    val useMonospaceAll: Boolean = false,
    val useMonospaceReadouts: Boolean = true,
    val uppercaseHeaders: Boolean = true,
) {
    val accentColor: Color
        get() = parseHexColor(accentHex) ?: Color(0xFFE63946)

    val cardShape: RoundedCornerShape
        get() = RoundedCornerShape(cornerRadiusDp.dp)

    val buttonShape: RoundedCornerShape
        get() = RoundedCornerShape((cornerRadiusDp - 2).coerceAtLeast(0).dp)

    val readoutFontFamily: FontFamily
        get() = if (useMonospaceAll || useMonospaceReadouts) FontFamily.Monospace else FontFamily.Default

    fun encodeShareCode(): String {
        val cleanHex = accentHex.removePrefix("#").uppercase()
        val monoFlag = if (useMonospaceAll) 2 else if (useMonospaceReadouts) 1 else 0
        val upperFlag = if (uppercaseHeaders) 1 else 0
        return "JFT1:${base.name}:$cleanHex:$cornerRadiusDp:${"%.1f".format(borderWidthDp)}:$monoFlag:$upperFlag"
    }

    companion object {
        fun decodeShareCode(raw: String): JerichoThemeSpec? {
            val parts = raw.trim().split(":")
            if (parts.size < 7 || parts[0] != "JFT1") return null
            val base = runCatching { ThemeBaseSurface.valueOf(parts[1]) }.getOrNull() ?: return null
            val hex = "#${parts[2].removePrefix("#").uppercase()}"
            if (parseHexColor(hex) == null) return null
            val radius = parts[3].toIntOrNull()?.coerceIn(0, 28) ?: 14
            val border = parts[4].toFloatOrNull()?.coerceIn(0f, 3f) ?: 1f
            val monoFlag = parts[5].toIntOrNull() ?: 1
            val upperFlag = parts[6].toIntOrNull() ?: 1
            return JerichoThemeSpec(
                id = "custom_imported",
                name = "Imported Theme",
                tagline = "Shared JFT1 theme",
                base = base,
                accentHex = hex,
                cornerRadiusDp = radius,
                borderWidthDp = border,
                useMonospaceAll = monoFlag == 2,
                useMonospaceReadouts = monoFlag >= 1,
                uppercaseHeaders = upperFlag == 1,
            )
        }
    }
}

fun parseHexColor(hex: String): Color? {
    val clean = hex.trim().removePrefix("#")
    if (clean.length != 6) return null
    val rgb = clean.toLongOrNull(16) ?: return null
    return Color((0xFF000000L or rgb).toInt())
}

/**
 * 10 curated styles shipping out of the box with Jericho Falls.
 */
object CuratedThemes {
    val STUDIO_AMBER = JerichoThemeSpec(
        id = "studio_amber",
        name = "Studio Amber",
        tagline = "Obsidian hi-fi hardware + warm amber",
        base = ThemeBaseSurface.OBSIDIAN,
        accentHex = "#E5A93B",
        cornerRadiusDp = 8,
        borderWidthDp = 1f,
        useMonospaceReadouts = true,
        uppercaseHeaders = true,
    )

    val WARM_OCHRE = JerichoThemeSpec(
        id = "warm_ochre",
        name = "Warm Ochre",
        tagline = "Cream paper + brass ochre + crisp borders",
        base = ThemeBaseSurface.WARM_TAPE,
        accentHex = "#8A5A00",
        cornerRadiusDp = 6,
        borderWidthDp = 1f,
        useMonospaceReadouts = true,
        uppercaseHeaders = true,
    )

    val SOFT_SLATE = JerichoThemeSpec(
        id = "soft_slate",
        name = "Soft Slate",
        tagline = "Cool alabaster + muted indigo + soft corners",
        base = ThemeBaseSurface.ALABASTER_LIGHT,
        accentHex = "#435682",
        cornerRadiusDp = 18,
        borderWidthDp = 0f,
        useMonospaceReadouts = false,
        uppercaseHeaders = false,
    )

    val FOREST_INK = JerichoThemeSpec(
        id = "forest_ink",
        name = "Forest Ink",
        tagline = "Crisp mint paper + deep pine teal + bold ink",
        base = ThemeBaseSurface.ALABASTER_LIGHT,
        accentHex = "#2A7269",
        cornerRadiusDp = 12,
        borderWidthDp = 1.6f,
        useMonospaceReadouts = false,
        uppercaseHeaders = false,
    )

    val NOTHING_LIGHT = JerichoThemeSpec(
        id = "nothing_light",
        name = "Nothing Light",
        tagline = "Matte chalk industrial + signal red",
        base = ThemeBaseSurface.ALABASTER_LIGHT,
        accentHex = "#D71921",
        cornerRadiusDp = 14,
        borderWidthDp = 1f,
        useMonospaceReadouts = true,
        uppercaseHeaders = true,
    )

    val OBSIDIAN_SIGNAL = JerichoThemeSpec(
        id = "obsidian_signal",
        name = "Obsidian Dark",
        tagline = "Inverted matte black + signal red",
        base = ThemeBaseSurface.OBSIDIAN,
        accentHex = "#E63946",
        cornerRadiusDp = 14,
        borderWidthDp = 1f,
        useMonospaceReadouts = true,
        uppercaseHeaders = true,
    )

    val MATERIAL_CLEAN = JerichoThemeSpec(
        id = "material_clean",
        name = "Material Clean",
        tagline = "Sane modern tonal default",
        base = ThemeBaseSurface.MATERIAL_DARK,
        accentHex = "#818CF8",
        cornerRadiusDp = 20,
        borderWidthDp = 0f,
        useMonospaceReadouts = false,
        uppercaseHeaders = false,
    )

    val CUPERTINO_GLASS = JerichoThemeSpec(
        id = "cupertino_glass",
        name = "Cupertino",
        tagline = "Apple-inspired graphite + system blue",
        base = ThemeBaseSurface.CUPERTINO_DARK,
        accentHex = "#0A84FF",
        cornerRadiusDp = 22,
        borderWidthDp = 0.5f,
        useMonospaceReadouts = false,
        uppercaseHeaders = false,
    )

    val BRUTALIST_RAW = JerichoThemeSpec(
        id = "brutalist_raw",
        name = "Brutalist",
        tagline = "0 dp corners, heavy ink borders, vermilion",
        base = ThemeBaseSurface.PAPER_BRUTAL,
        accentHex = "#FF2E00",
        cornerRadiusDp = 0,
        borderWidthDp = 2f,
        useMonospaceReadouts = true,
        uppercaseHeaders = true,
    )

    val TERMINAL_SHELL = JerichoThemeSpec(
        id = "terminal_shell",
        name = "Terminal Shell",
        tagline = "Pure OLED black + phosphor CRT green",
        base = ThemeBaseSurface.OLED_BLACK,
        accentHex = "#00FF66",
        cornerRadiusDp = 2,
        borderWidthDp = 1f,
        useMonospaceAll = true,
        useMonospaceReadouts = true,
        uppercaseHeaders = true,
    )

    val BRAUN_STUDIO = JerichoThemeSpec(
        id = "braun_studio",
        name = "Braun Studio",
        tagline = "Dieter Rams charcoal + hardware orange",
        base = ThemeBaseSurface.OBSIDIAN,
        accentHex = "#FF5500",
        cornerRadiusDp = 10,
        borderWidthDp = 1f,
        useMonospaceReadouts = true,
        uppercaseHeaders = true,
    )

    val ALABASTER_LIGHT = JerichoThemeSpec(
        id = "alabaster_light",
        name = "Alabaster Light",
        tagline = "Crisp daylight minimalist paper",
        base = ThemeBaseSurface.ALABASTER_LIGHT,
        accentHex = "#D92D20",
        cornerRadiusDp = 14,
        borderWidthDp = 1f,
        useMonospaceReadouts = true,
        uppercaseHeaders = true,
    )

    val STUDIO_TAPE = JerichoThemeSpec(
        id = "studio_tape",
        name = "Studio Tape",
        tagline = "Analog OP-1 parchment + studio cobalt",
        base = ThemeBaseSurface.WARM_TAPE,
        accentHex = "#1D4ED8",
        cornerRadiusDp = 8,
        borderWidthDp = 1f,
        useMonospaceReadouts = true,
        uppercaseHeaders = true,
    )

    val NORDIC_SLATE = JerichoThemeSpec(
        id = "nordic_slate",
        name = "Nordic Slate",
        tagline = "Calm arctic slate + glacier cyan",
        base = ThemeBaseSurface.NORDIC_SLATE,
        accentHex = "#38BDF8",
        cornerRadiusDp = 16,
        borderWidthDp = 1f,
        useMonospaceReadouts = true,
        uppercaseHeaders = false,
    )

    val MONOCHROME_RAW = JerichoThemeSpec(
        id = "monochrome_raw",
        name = "Monochrome",
        tagline = "Pure OLED black + stark bone white",
        base = ThemeBaseSurface.OLED_BLACK,
        accentHex = "#F5F5F7",
        cornerRadiusDp = 12,
        borderWidthDp = 1f,
        useMonospaceReadouts = true,
        uppercaseHeaders = true,
    )

    val ALL: List<JerichoThemeSpec> = listOf(
        NOTHING_LIGHT,
        OBSIDIAN_SIGNAL,
        STUDIO_AMBER,
        WARM_OCHRE,
        SOFT_SLATE,
        FOREST_INK,
        MATERIAL_CLEAN,
        CUPERTINO_GLASS,
        BRUTALIST_RAW,
        TERMINAL_SHELL,
        BRAUN_STUDIO,
        STUDIO_TAPE,
        NORDIC_SLATE,
        MONOCHROME_RAW,
    )

    val ACCENT_SWATCHES: List<Pair<String, String>> = listOf(
        "Signal Red" to "#E63946",
        "Braun Orange" to "#FF5500",
        "Apple Blue" to "#0A84FF",
        "Phosphor" to "#00FF66",
        "Acid Lime" to "#C8FF00",
        "Glacier" to "#38BDF8",
        "Indigo" to "#818CF8",
        "Bone White" to "#F5F5F7",
    )
}

internal fun resolveTheme(savedTheme: JerichoThemeSpec?, systemDark: Boolean): JerichoThemeSpec =
    savedTheme ?: if (systemDark) CuratedThemes.OBSIDIAN_SIGNAL else CuratedThemes.NOTHING_LIGHT

val LocalJerichoStyle = staticCompositionLocalOf { CuratedThemes.NOTHING_LIGHT }

@Composable
fun jerichoCardBorder(spec: JerichoThemeSpec = LocalJerichoStyle.current): BorderStroke? {
    if (spec.borderWidthDp <= 0f) return null
    val color = when {
        spec.id == CuratedThemes.TERMINAL_SHELL.id -> spec.accentColor.copy(alpha = 0.45f)
        spec.base == ThemeBaseSurface.PAPER_BRUTAL -> Color(0xFF111111)
        else -> MaterialTheme.colorScheme.outlineVariant
    }
    return BorderStroke(spec.borderWidthDp.dp, color)
}

fun formatSectionLabel(text: String, spec: JerichoThemeSpec): String =
    if (spec.uppercaseHeaders) text.uppercase() else text

private fun contrastingInk(accent: Color): Color {
    val luminance = 0.2126f * accent.red + 0.7152f * accent.green + 0.0722f * accent.blue
    return if (luminance > 0.55f) Color(0xFF0A0A0B) else Color(0xFFFFFFFF)
}

@Composable
fun JerichoTheme(
    spec: JerichoThemeSpec,
    content: @Composable () -> Unit,
) {
    val accent = spec.accentColor
    val onAccent = contrastingInk(accent)
    val isTerminal = spec.id == CuratedThemes.TERMINAL_SHELL.id

    val colorScheme = when (spec.base) {
        ThemeBaseSurface.OBSIDIAN -> darkColorScheme(
            primary = accent,
            onPrimary = onAccent,
            primaryContainer = accent.copy(alpha = 0.16f),
            onPrimaryContainer = Color(0xFFF5F5F7),
            secondary = accent,
            onSecondary = onAccent,
            secondaryContainer = Color(0xFF1A1A1F),
            onSecondaryContainer = Color(0xFFF5F5F7),
            background = Color(0xFF0A0A0B),
            onBackground = Color(0xFFF5F5F7),
            surface = Color(0xFF0A0A0B),
            onSurface = Color(0xFFF5F5F7),
            surfaceContainerLowest = Color(0xFF070708),
            surfaceContainerLow = Color(0xFF121215),
            surfaceContainer = Color(0xFF17171B),
            surfaceContainerHigh = Color(0xFF1E1E24),
            surfaceVariant = Color(0xFF1B1B20),
            onSurfaceVariant = Color(0xFF91919A),
            outline = Color(0xFF34343D),
            outlineVariant = Color(0xFF24242B),
        )
        ThemeBaseSurface.OLED_BLACK -> darkColorScheme(
            primary = accent,
            onPrimary = onAccent,
            primaryContainer = accent.copy(alpha = 0.14f),
            onPrimaryContainer = if (isTerminal) accent else Color(0xFFFFFFFF),
            secondary = accent,
            onSecondary = onAccent,
            secondaryContainer = Color(0xFF0B0B0D),
            onSecondaryContainer = if (isTerminal) accent else Color(0xFFFFFFFF),
            background = Color(0xFF000000),
            onBackground = if (isTerminal) accent else Color(0xFFF5F5F7),
            surface = Color(0xFF000000),
            onSurface = if (isTerminal) accent else Color(0xFFF5F5F7),
            surfaceContainerLowest = Color(0xFF000000),
            surfaceContainerLow = Color(0xFF08080A),
            surfaceContainer = Color(0xFF0E0E12),
            surfaceContainerHigh = Color(0xFF16161B),
            surfaceVariant = Color(0xFF111115),
            onSurfaceVariant = if (isTerminal) accent.copy(alpha = 0.72f) else Color(0xFF8A8A94),
            outline = if (isTerminal) accent.copy(alpha = 0.6f) else Color(0xFF33333A),
            outlineVariant = if (isTerminal) accent.copy(alpha = 0.35f) else Color(0xFF222228),
        )
        ThemeBaseSurface.CUPERTINO_DARK -> darkColorScheme(
            primary = accent,
            onPrimary = onAccent,
            primaryContainer = accent.copy(alpha = 0.18f),
            onPrimaryContainer = Color(0xFFFFFFFF),
            secondary = accent,
            onSecondary = onAccent,
            secondaryContainer = Color(0xFF2C2C2E),
            onSecondaryContainer = Color(0xFFFFFFFF),
            background = Color(0xFF000000),
            onBackground = Color(0xFFFFFFFF),
            surface = Color(0xFF000000),
            onSurface = Color(0xFFFFFFFF),
            surfaceContainerLowest = Color(0xFF000000),
            surfaceContainerLow = Color(0xFF1C1C1E),
            surfaceContainer = Color(0xFF242426),
            surfaceContainerHigh = Color(0xFF2C2C2E),
            surfaceVariant = Color(0xFF2C2C2E),
            onSurfaceVariant = Color(0xFF98989F),
            outline = Color(0xFF48484A),
            outlineVariant = Color(0xFF333336),
        )
        ThemeBaseSurface.NORDIC_SLATE -> darkColorScheme(
            primary = accent,
            onPrimary = onAccent,
            primaryContainer = accent.copy(alpha = 0.16f),
            onPrimaryContainer = Color(0xFFF1F5F9),
            secondary = accent,
            onSecondary = onAccent,
            secondaryContainer = Color(0xFF1E293B),
            onSecondaryContainer = Color(0xFFF1F5F9),
            background = Color(0xFF0B1120),
            onBackground = Color(0xFFF1F5F9),
            surface = Color(0xFF0B1120),
            onSurface = Color(0xFFF1F5F9),
            surfaceContainerLowest = Color(0xFF080D1A),
            surfaceContainerLow = Color(0xFF131C31),
            surfaceContainer = Color(0xFF1A2640),
            surfaceContainerHigh = Color(0xFF22304F),
            surfaceVariant = Color(0xFF1E293B),
            onSurfaceVariant = Color(0xFF94A3B8),
            outline = Color(0xFF334155),
            outlineVariant = Color(0xFF233044),
        )
        ThemeBaseSurface.MATERIAL_DARK -> darkColorScheme(
            primary = accent,
            onPrimary = onAccent,
            primaryContainer = accent.copy(alpha = 0.22f),
            onPrimaryContainer = Color(0xFFECECFF),
            secondary = accent,
            onSecondary = onAccent,
            secondaryContainer = Color(0xFF232533),
            onSecondaryContainer = Color(0xFFE4E6F5),
            background = Color(0xFF111318),
            onBackground = Color(0xFFE4E6EE),
            surface = Color(0xFF111318),
            onSurface = Color(0xFFE4E6EE),
            surfaceContainerLowest = Color(0xFF0C0E13),
            surfaceContainerLow = Color(0xFF191C24),
            surfaceContainer = Color(0xFF1F232D),
            surfaceContainerHigh = Color(0xFF282C38),
            surfaceVariant = Color(0xFF252936),
            onSurfaceVariant = Color(0xFFA0A5B8),
            outline = Color(0xFF3F4556),
            outlineVariant = Color(0xFF2D3240),
        )
        ThemeBaseSurface.ALABASTER_LIGHT -> lightColorScheme(
            primary = accent,
            onPrimary = onAccent,
            primaryContainer = accent.copy(alpha = 0.12f),
            onPrimaryContainer = Color(0xFF111114),
            secondary = accent,
            onSecondary = onAccent,
            secondaryContainer = Color(0xFFEAE8E1),
            onSecondaryContainer = Color(0xFF111114),
            background = Color(0xFFF5F4F0),
            onBackground = Color(0xFF111114),
            surface = Color(0xFFF5F4F0),
            onSurface = Color(0xFF111114),
            surfaceContainerLowest = Color(0xFFFFFFFF),
            surfaceContainerLow = Color(0xFFFFFFFF),
            surfaceContainer = Color(0xFFEFEDE7),
            surfaceContainerHigh = Color(0xFFE6E4DC),
            surfaceVariant = Color(0xFFE8E6DF),
            onSurfaceVariant = Color(0xFF5D5D66),
            outline = Color(0xFFB8B6AE),
            outlineVariant = Color(0xFFDCDAD2),
        )
        ThemeBaseSurface.PAPER_BRUTAL -> lightColorScheme(
            primary = accent,
            onPrimary = onAccent,
            primaryContainer = accent.copy(alpha = 0.15f),
            onPrimaryContainer = Color(0xFF000000),
            secondary = Color(0xFF000000),
            onSecondary = Color(0xFFFFFFFF),
            secondaryContainer = Color(0xFFEAEAE2),
            onSecondaryContainer = Color(0xFF000000),
            background = Color(0xFFF4F4EE),
            onBackground = Color(0xFF000000),
            surface = Color(0xFFF4F4EE),
            onSurface = Color(0xFF000000),
            surfaceContainerLowest = Color(0xFFFFFFFF),
            surfaceContainerLow = Color(0xFFFFFFFF),
            surfaceContainer = Color(0xFFF0F0E8),
            surfaceContainerHigh = Color(0xFFE5E5DC),
            surfaceVariant = Color(0xFFE8E8DF),
            onSurfaceVariant = Color(0xFF333333),
            outline = Color(0xFF000000),
            outlineVariant = Color(0xFF111111),
        )
        ThemeBaseSurface.WARM_TAPE -> lightColorScheme(
            primary = accent,
            onPrimary = onAccent,
            primaryContainer = accent.copy(alpha = 0.13f),
            onPrimaryContainer = Color(0xFF1B1917),
            secondary = accent,
            onSecondary = onAccent,
            secondaryContainer = Color(0xFFE0DACD),
            onSecondaryContainer = Color(0xFF1B1917),
            background = Color(0xFFECE7DC),
            onBackground = Color(0xFF1B1917),
            surface = Color(0xFFECE7DC),
            onSurface = Color(0xFF1B1917),
            surfaceContainerLowest = Color(0xFFF7F4EC),
            surfaceContainerLow = Color(0xFFF5F1E8),
            surfaceContainer = Color(0xFFE6E0D3),
            surfaceContainerHigh = Color(0xFFDDD6C6),
            surfaceVariant = Color(0xFFE2DBCD),
            onSurfaceVariant = Color(0xFF5C564E),
            outline = Color(0xFFA69E90),
            outlineVariant = Color(0xFFCFC8B9),
        )
    }

    val baseTypography = Typography()
    val fontFamily = if (spec.useMonospaceAll) FontFamily.Monospace else FontFamily.Default
    val typography = Typography(
        headlineSmall = baseTypography.headlineSmall.copy(
            fontFamily = fontFamily,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = if (spec.uppercaseHeaders) 0.4.sp else (-0.2).sp,
        ),
        titleLarge = baseTypography.titleLarge.copy(
            fontFamily = fontFamily,
            fontWeight = FontWeight.SemiBold,
        ),
        titleMedium = baseTypography.titleMedium.copy(
            fontFamily = fontFamily,
            fontWeight = FontWeight.Medium,
            letterSpacing = if (spec.uppercaseHeaders) 0.6.sp else 0.sp,
        ),
        titleSmall = baseTypography.titleSmall.copy(
            fontFamily = fontFamily,
            fontWeight = FontWeight.Medium,
        ),
        bodyLarge = baseTypography.bodyLarge.copy(fontFamily = fontFamily),
        bodyMedium = baseTypography.bodyMedium.copy(fontFamily = fontFamily),
        bodySmall = baseTypography.bodySmall.copy(fontFamily = fontFamily),
        labelLarge = baseTypography.labelLarge.copy(
            fontFamily = fontFamily,
            letterSpacing = if (spec.uppercaseHeaders) 0.5.sp else 0.1.sp,
        ),
        labelMedium = baseTypography.labelMedium.copy(
            fontFamily = spec.readoutFontFamily,
            letterSpacing = 0.4.sp,
        ),
        labelSmall = baseTypography.labelSmall.copy(
            fontFamily = spec.readoutFontFamily,
            letterSpacing = 0.3.sp,
        ),
    )

    CompositionLocalProvider(LocalJerichoStyle provides spec) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = typography,
            content = content,
        )
    }
}
