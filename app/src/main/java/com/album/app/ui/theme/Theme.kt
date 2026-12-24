package com.album.app.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight

private val Light = lightColorScheme(primary = Color(0xFFF57C00), secondaryContainer = Color(0xFFFFE0B2))
private val Dark = darkColorScheme(primary = Color(0xFFFFB74D), secondaryContainer = Color(0xFF5D3A00))

/** The dark colours used by the full-screen editors: still Material You (the wallpaper colours), just always dark. */
@Composable
fun albumDarkScheme(): ColorScheme {
    val ctx = LocalContext.current
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) dynamicDarkColorScheme(ctx) else Dark
}

@Composable
fun AlbumTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> Dark
        else -> Light
    }
    val typography = remember(ctx) { albumTypography(ctx) }
    MaterialTheme(colorScheme = scheme, typography = typography) {
        // Root surface: makes the default text/icon colour readable on the background
        // (without it Text/Icon fall back to black, invisible on a dark background).
        Surface(modifier = Modifier.fillMaxSize(), color = scheme.background, contentColor = scheme.onBackground, content = content)
    }
}

/**
 * Google Sans (the Pixel system font). The CI workflow downloads it to res/font/google_sans.ttf before building
 * (scripts/fetch_font.sh). If it is missing we silently fall back to the system font.
 */
@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
private fun albumTypography(ctx: android.content.Context): Typography {
    val id = ctx.resources.getIdentifier("google_sans", "font", ctx.packageName)
    val base = Typography()
    if (id == 0) return base
    val family = try {
        FontFamily(
            Font(id, FontWeight.Normal, variationSettings = FontVariation.Settings(FontVariation.weight(400))),
            Font(id, FontWeight.Medium, variationSettings = FontVariation.Settings(FontVariation.weight(500))),
            Font(id, FontWeight.SemiBold, variationSettings = FontVariation.Settings(FontVariation.weight(600))),
            Font(id, FontWeight.Bold, variationSettings = FontVariation.Settings(FontVariation.weight(700))),
        )
    } catch (_: Exception) {
        return base
    }
    return base.copy(
        displayLarge = base.displayLarge.copy(fontFamily = family), displayMedium = base.displayMedium.copy(fontFamily = family),
        displaySmall = base.displaySmall.copy(fontFamily = family), headlineLarge = base.headlineLarge.copy(fontFamily = family),
        headlineMedium = base.headlineMedium.copy(fontFamily = family), headlineSmall = base.headlineSmall.copy(fontFamily = family),
        titleLarge = base.titleLarge.copy(fontFamily = family), titleMedium = base.titleMedium.copy(fontFamily = family),
        titleSmall = base.titleSmall.copy(fontFamily = family), bodyLarge = base.bodyLarge.copy(fontFamily = family),
        bodyMedium = base.bodyMedium.copy(fontFamily = family), bodySmall = base.bodySmall.copy(fontFamily = family),
        labelLarge = base.labelLarge.copy(fontFamily = family), labelMedium = base.labelMedium.copy(fontFamily = family),
        labelSmall = base.labelSmall.copy(fontFamily = family),
    )
}
