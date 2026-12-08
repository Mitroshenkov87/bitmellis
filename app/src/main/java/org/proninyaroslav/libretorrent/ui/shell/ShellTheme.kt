/*
 * This file is part of SiteTorrent, a fork of LibreTorrent.
 *
 * SiteTorrent is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.proninyaroslav.libretorrent.ui.shell

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

/** SiteTorrent shell UI: Material 3, dark color scheme by default. */
@Composable
fun SiteTorrentTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = darkColorScheme(), content = content)
}
