package com.animefire.km.ui

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection

/** Palette ported 1:1 from the original CSS variables (dark / light, default / classic skin). */
data class AfColors(
    val dark: Boolean, val fg: Color, val bg: Color, val bg2: Color, val nav: Color, val ac: Color,
    val ac2: Color, val pk: Color, val mu: Color, val s2: Color, val sk: Color, val tx2: Color, val line: Color,
)

private fun c(hex: Long) = Color(0xFF000000 or hex)

fun afColors(theme: String, skin: String, accent: String): AfColors {
    val light = theme == "light"
    val classic = skin == "classic"
    val custom = if (!classic && Regex("^#[0-9a-fA-F]{6}$").matches(accent))
        Color(android.graphics.Color.parseColor(accent)) else null
    return when {
        classic && !light -> AfColors(true, Color.White, c(0x0D0D0E), c(0x202022), c(0x18181A), c(0xCFD2D7), c(0x9A9FA8), c(0xE4E4E7), c(0x9A9A9F), c(0x232325), c(0x2B2B2E), c(0xD4D4D8), Color(0x14FFFFFF))
        classic -> AfColors(false, c(0x111111), c(0xF5F5F6), c(0xE4E4E7), Color.White, c(0x74777E), c(0x9A9FA8), c(0x74777E), c(0x6B6B70), c(0xECECEE), c(0xE1E1E4), c(0x3D3D42), Color(0x1A000000))
        light -> AfColors(false, c(0x232137), c(0xF3F1FA), c(0xE6E2F5), Color.White, custom ?: c(0x6D60D6), c(0x4E86D6), c(0xD6709A), c(0x6E6C85), c(0xECE9F8), c(0xDFDBF1), c(0x3A3752), Color(0x1A000000))
        else -> AfColors(true, Color.White, c(0x0C0910), c(0x1E1730), c(0x120E1A), custom ?: c(0xA66BFF), c(0xC9A27A), c(0xD9A0C4), c(0xA49BB5), c(0x221A33), c(0x2C2340), c(0xDAD3E8), Color(0x14FFFFFF))
    }
}

val LocalAf = staticCompositionLocalOf { afColors("dark", "", "") }

@Composable
fun AnimeFireTheme(theme: String, skin: String, accent: String, content: @Composable () -> Unit) {
    val af = afColors(theme, skin, accent)
    val scheme = if (af.dark) darkColorScheme(
        primary = af.ac, onPrimary = af.bg, background = af.bg, onBackground = af.fg, surface = af.nav, onSurface = af.fg,
        surfaceVariant = af.s2, onSurfaceVariant = af.mu, secondary = af.ac2, tertiary = af.pk, outline = af.line,
        surfaceContainer = af.nav, surfaceContainerHigh = af.s2, surfaceContainerHighest = af.sk,
    ) else lightColorScheme(
        primary = af.ac, onPrimary = Color.White, background = af.bg, onBackground = af.fg, surface = af.nav, onSurface = af.fg,
        surfaceVariant = af.s2, onSurfaceVariant = af.mu, secondary = af.ac2, tertiary = af.pk, outline = af.line,
        surfaceContainer = af.nav, surfaceContainerHigh = af.s2, surfaceContainerHighest = af.sk,
    )
    // The original app is Arabic / RTL.
    CompositionLocalProvider(LocalAf provides af, LocalLayoutDirection provides LayoutDirection.Rtl) {
        val ctx = LocalContext.current
        val typo = remember { appTypography(ctx) }
        MaterialTheme(colorScheme = scheme, typography = typo, content = content)
    }
}

/** The app's font (DejaVu Sans) in its Regular cut, from assets/fonts; system font if it is missing. */
private fun appFamily(ctx: Context): FontFamily? = try {
    if ("AppFont-Regular.ttf" in ctx.assets.list("fonts").orEmpty())
        FontFamily(Font("fonts/AppFont-Regular.ttf", ctx.assets, weight = FontWeight.Normal, style = FontStyle.Normal))
    else null
} catch (_: Exception) { null }

/** Roboto for Latin with Noto Sans Arabic as the fallback for Arabic (Android 10+). */
private fun arabicFamily(ctx: Context): FontFamily? = if (android.os.Build.VERSION.SDK_INT < 29) null else runCatching {
    fun family(f: android.graphics.fonts.Font) = android.graphics.fonts.FontFamily.Builder(f).build()
    FontFamily(android.graphics.Typeface.CustomFallbackBuilder(family(android.graphics.fonts.Font.Builder(ctx.resources, com.animefire.km.R.font.roboto).build()))
        .addCustomFallback(family(android.graphics.fonts.Font.Builder(ctx.assets, "fonts/arabic.ttf").build())).build())
}.getOrNull()

private fun appTypography(ctx: Context): Typography {
    val f = arabicFamily(ctx) ?: AfFont
    fun TextStyle.cairo() = copy(fontFamily = f, fontWeight = FontWeight.Normal, fontStyle = FontStyle.Normal)
    val t = Typography()
    return t.copy(
        displayLarge = t.displayLarge.cairo(), displayMedium = t.displayMedium.cairo(), displaySmall = t.displaySmall.cairo(),
        headlineLarge = t.headlineLarge.cairo(), headlineMedium = t.headlineMedium.cairo(), headlineSmall = t.headlineSmall.cairo(),
        titleLarge = t.titleLarge.cairo(), titleMedium = t.titleMedium.cairo(), titleSmall = t.titleSmall.cairo(),
        bodyLarge = t.bodyLarge.cairo(), bodyMedium = t.bodyMedium.cairo(), bodySmall = t.bodySmall.cairo(),
        labelLarge = t.labelLarge.cairo(), labelMedium = t.labelMedium.cairo(), labelSmall = t.labelSmall.cairo(),
    )
}
