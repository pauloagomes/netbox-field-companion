package br.com.fieldcompanion.ui.theme

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/*
 * Field theme: dark-only on purpose. It reads well in dim comms rooms and keeps glare low.
 * Amber marks "look here" (selection, primary action, undocumented data); green means online
 * or checked; violet is reserved for access points on floor plans.
 */
@Immutable
data class FieldColors(
    val bg: Color = Color(0xFF0B0F14),
    val surface: Color = Color(0xFF151A21),
    val surface2: Color = Color(0xFF1C222B),
    val sunk: Color = Color(0xFF11161C),
    val line: Color = Color(0xFF2A323D),
    val line2: Color = Color(0xFF3A4452),
    val fg: Color = Color(0xFFEEF2F6),
    val soft: Color = Color(0xFFCDD5DF),
    val muted: Color = Color(0xFFA3ADBA),
    val faint: Color = Color(0xFF8E99A8),
    val accent: Color = Color(0xFFFFB020),
    val accentInk: Color = Color(0xFF1A1300),
    val accentBg: Color = Color(0xFF2A2110),
    val accentSoft: Color = Color(0xFFFFCF70),
    val ok: Color = Color(0xFF34D399),
    val okBg: Color = Color(0xFF0F2A1F),
    val okInk: Color = Color(0xFF06251A),
    val okLine: Color = Color(0xFF1E3A2E),
    val link: Color = Color(0xFF60A5FA),
    val ap: Color = Color(0xFFA78BFA),
    val drop: Color = Color(0xFF34D399),
    val floorLink: Color = Color(0xFF818CF8),
    val warm: Color = Color(0xFFFBBF24),
    val hot: Color = Color(0xFFF87171),
    val warnBg: Color = Color(0xFF17140D),
    val warnLine: Color = Color(0xFF8A6A1F),
    val offBg: Color = Color(0xFF3A2A08),
    val offFg: Color = Color(0xFFFFE2A3),
)

/**
 * Typefaces: the design uses Inter (UI) and JetBrains Mono (IPs, ports, rack units).
 * Until the font files are added under res/font, the system sans and monospace stand in.
 */
object FieldFonts {
    val ui: FontFamily = FontFamily.SansSerif
    val data: FontFamily = FontFamily.Monospace
}

@Immutable
data class FieldType(
    val title: TextStyle = TextStyle(fontFamily = FieldFonts.ui, fontWeight = FontWeight.ExtraBold, fontSize = 30.sp, lineHeight = 34.sp, letterSpacing = (-0.6).sp),
    val section: TextStyle = TextStyle(fontFamily = FieldFonts.ui, fontWeight = FontWeight.Bold, fontSize = 19.sp, lineHeight = 24.sp),
    val name: TextStyle = TextStyle(fontFamily = FieldFonts.ui, fontWeight = FontWeight.Bold, fontSize = 17.sp, lineHeight = 22.sp),
    val big: TextStyle = TextStyle(fontFamily = FieldFonts.ui, fontWeight = FontWeight.ExtraBold, fontSize = 24.sp, lineHeight = 28.sp),
    val emphasis: TextStyle = TextStyle(fontFamily = FieldFonts.ui, fontWeight = FontWeight.Bold, fontSize = 19.sp, lineHeight = 24.sp),
    val body: TextStyle = TextStyle(fontFamily = FieldFonts.ui, fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 22.sp),
    val bodyStrong: TextStyle = TextStyle(fontFamily = FieldFonts.ui, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp),
    val sub: TextStyle = TextStyle(fontFamily = FieldFonts.ui, fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 21.sp),
    val small: TextStyle = TextStyle(fontFamily = FieldFonts.ui, fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 19.sp),
    val caption: TextStyle = TextStyle(fontFamily = FieldFonts.ui, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 17.sp),
    val eyebrow: TextStyle = TextStyle(fontFamily = FieldFonts.ui, fontWeight = FontWeight.Bold, fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 1.sp),
    val mono: TextStyle = TextStyle(fontFamily = FieldFonts.data, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 18.sp),
    val monoStrong: TextStyle = TextStyle(fontFamily = FieldFonts.data, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 20.sp),
    val button: TextStyle = TextStyle(fontFamily = FieldFonts.ui, fontWeight = FontWeight.Bold, fontSize = 16.sp, lineHeight = 20.sp),
)

private val LocalFieldColors = staticCompositionLocalOf { FieldColors() }
private val LocalFieldType = staticCompositionLocalOf { FieldType() }

object Field {
    val colors: FieldColors @Composable get() = LocalFieldColors.current
    val type: FieldType @Composable get() = LocalFieldType.current
}

@Composable
fun FieldTheme(content: @Composable () -> Unit) {
    val c = FieldColors()
    val scheme = darkColorScheme(
        primary = c.accent, onPrimary = c.accentInk,
        secondary = c.ok, onSecondary = c.okInk,
        background = c.bg, onBackground = c.fg,
        surface = c.surface, onSurface = c.fg,
        surfaceVariant = c.surface2, onSurfaceVariant = c.muted,
        outline = c.line2, outlineVariant = c.line,
        error = c.hot,
    )
    androidx.compose.runtime.CompositionLocalProvider(
        LocalFieldColors provides c,
        LocalFieldType provides FieldType(),
    ) {
        MaterialTheme(colorScheme = scheme, typography = Typography()) {
            androidx.compose.runtime.CompositionLocalProvider(LocalContentColor provides c.fg, content = content)
        }
    }
}
