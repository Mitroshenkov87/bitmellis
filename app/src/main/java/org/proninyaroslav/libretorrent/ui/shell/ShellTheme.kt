/*
 * This file is part of BitMellis, a fork of LibreTorrent.
 *
 * BitMellis is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.proninyaroslav.libretorrent.ui.shell

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.lerp
import org.proninyaroslav.libretorrent.ui.shell.sites.SiteProfiles
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * BitMellis honey palette: very dark warm surfaces with honey accents.
 * Same values as res/values-night/colors.xml (md_theme_*), which themes the
 * LibreTorrent fragments, so the Compose shell and the XML screens match.
 * No dynamic color here: the brand palette always shows.
 */
val BitMellisDarkColors = darkColorScheme(
    primary = Color(0xFFF2A91E),
    onPrimary = Color(0xFF1A1205),
    primaryContainer = Color(0xFF5A3C08),
    onPrimaryContainer = Color(0xFFFFDDA0),
    inversePrimary = Color(0xFF845400),
    secondary = Color(0xFFC9821A),
    onSecondary = Color(0xFF1A1205),
    secondaryContainer = Color(0xFF4A3210),
    onSecondaryContainer = Color(0xFFF5D9AE),
    tertiary = Color(0xFFFFD27A),
    onTertiary = Color(0xFF1A1205),
    tertiaryContainer = Color(0xFF5C4515),
    onTertiaryContainer = Color(0xFFFFE7B8),
    background = Color(0xFF0D0B08),
    onBackground = Color(0xFFEDE6DA),
    surface = Color(0xFF16130E),
    onSurface = Color(0xFFEDE6DA),
    surfaceVariant = Color(0xFF1F1A13),
    onSurfaceVariant = Color(0xFFB8AC9A),
    inverseSurface = Color(0xFFEDE6DA),
    inverseOnSurface = Color(0xFF2A241B),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    outline = Color(0xFF8A7F6E),
    outlineVariant = Color(0xFF3A3226),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFF3A3226),
    surfaceContainer = Color(0xFF1F1A13),
    surfaceContainerHigh = Color(0xFF29231A),
    surfaceContainerHighest = Color(0xFF332B21),
    surfaceContainerLow = Color(0xFF16130E),
    surfaceContainerLowest = Color(0xFF0A0806),
    surfaceDim = Color(0xFF0D0B08),
)

/**
 * BitMellis shell UI: Material 3, always the dark honey scheme. An active
 * site profile with an accent (fix14) only swaps the accent roles (primary
 * and its container); backgrounds and surfaces stay the dark honey base.
 * No profile / no accent = exactly [BitMellisDarkColors].
 */
@Composable
fun BitMellisTheme(content: @Composable () -> Unit) {
    val accent = SiteProfiles.appliedAccent
    val scheme = remember(accent) {
        if (accent == null) BitMellisDarkColors else accentScheme(accent)
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

/** [BitMellisDarkColors] with [accent] (already readable on dark) as primary. */
fun accentScheme(accent: Color): ColorScheme {
    val bg = BitMellisDarkColors.background
    return BitMellisDarkColors.copy(
        primary = accent,
        onPrimary = Color(0xFF1A1205),
        primaryContainer = lerp(bg, accent, 0.35f),
        onPrimaryContainer = lerp(accent, Color.White, 0.6f),
        inversePrimary = lerp(accent, Color.Black, 0.4f),
    )
}
