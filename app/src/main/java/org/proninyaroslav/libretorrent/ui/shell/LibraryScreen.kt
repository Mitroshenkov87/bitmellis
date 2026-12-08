/*
 * This file is part of BitMellis, a fork of LibreTorrent.
 *
 * BitMellis is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.proninyaroslav.libretorrent.ui.shell

import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.mitroshenkov.bitmellis.R

/**
 * Library section: media files of finished/seeding downloads (or all files,
 * via the toggle). Tapping a row (or its play button) plays the file;
 * the seed action pauses/resumes the whole torrent.
 */
@Composable
fun LibraryScreen(onPlay: (LibraryFile) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showAllFiles by remember { mutableStateOf(false) }
    var refreshKey by remember { mutableIntStateOf(0) }
    // Optimistic seed-state overrides while the engine catches up.
    val seedOverrides = remember { mutableStateMapOf<String, Boolean>() }

    val torrents by produceState<List<LibraryTorrent>?>(
        initialValue = null,
        showAllFiles,
        refreshKey
    ) {
        val loaded = withContext(Dispatchers.IO) { LibraryStore.load(context, showAllFiles) }
        seedOverrides.clear()
        value = loaded
    }

    Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
        ) {
            Text(
                text = stringResource(R.string.shell_tab_library),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = stringResource(R.string.shell_library_show_all),
                style = MaterialTheme.typography.labelLarge
            )
            Switch(
                checked = showAllFiles,
                onCheckedChange = { showAllFiles = it },
                modifier = Modifier.padding(start = 8.dp)
            )
            IconButton(
                onClick = { context.findShellActivity()?.openSettings() },
                modifier = Modifier.testTag("library_settings_button")
            ) {
                Icon(
                    painterResource(R.drawable.ic_settings_24px),
                    contentDescription = stringResource(R.string.settings),
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }

        val list = torrents
        when {
            list == null -> Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            list.isEmpty() -> Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = stringResource(R.string.shell_library_empty),
                    style = MaterialTheme.typography.titleMedium
                )
            }
            // Expanded width (tablets, landscape): files flow in a grid of
            // ~400dp cells; torrent headers span the full width.
            LocalConfiguration.current.screenWidthDp >= 840 -> {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 400.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    list.forEach { torrent ->
                        item(
                            key = "torrent-${torrent.torrentId}",
                            span = { GridItemSpan(maxLineSpan) }
                        ) {
                            TorrentHeader(
                                torrent = torrent,
                                seeding = seedOverrides[torrent.torrentId] ?: torrent.seeding,
                                onToggleSeed = {
                                    val newValue = !(seedOverrides[torrent.torrentId] ?: torrent.seeding)
                                    seedOverrides[torrent.torrentId] = newValue
                                    LibraryStore.setSeeding(context, torrent.torrentId)
                                    scope.launch {
                                        delay(1500)
                                        refreshKey++
                                    }
                                }
                            )
                        }
                        items(
                            items = torrent.files,
                            key = { "file-${it.torrentId}-${it.fileIndex}" }
                        ) { file ->
                            FileRow(file = file, onPlay = { onPlay(file) })
                        }
                    }
                }
            }
            else -> LazyColumn(modifier = Modifier.fillMaxSize()) {
                list.forEach { torrent ->
                    item(key = "torrent-${torrent.torrentId}") {
                        TorrentHeader(
                            torrent = torrent,
                            seeding = seedOverrides[torrent.torrentId] ?: torrent.seeding,
                            onToggleSeed = {
                                val newValue = !(seedOverrides[torrent.torrentId] ?: torrent.seeding)
                                seedOverrides[torrent.torrentId] = newValue
                                LibraryStore.setSeeding(context, torrent.torrentId)
                                scope.launch {
                                    delay(1500)
                                    refreshKey++
                                }
                            }
                        )
                    }
                    items(
                        items = torrent.files,
                        key = { "file-${it.torrentId}-${it.fileIndex}" }
                    ) { file ->
                        FileRow(file = file, onPlay = { onPlay(file) })
                    }
                }
            }
        }
    }
}

@Composable
private fun TorrentHeader(
    torrent: LibraryTorrent,
    seeding: Boolean,
    onToggleSeed: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 12.dp)
    ) {
        Text(
            text = torrent.torrentName,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        TextButton(onClick = onToggleSeed) {
            Icon(
                imageVector = if (seeding) Icons.Filled.CloudUpload else Icons.Filled.CloudOff,
                contentDescription = null,
                modifier = Modifier.padding(end = 4.dp)
            )
            Text(
                stringResource(
                    if (seeding) R.string.shell_library_seed_on
                    else R.string.shell_library_seed_off
                )
            )
        }
    }
}

@Composable
private fun FileRow(file: LibraryFile, onPlay: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("library_file")
            .clickable(onClick = onPlay)
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        IconButton(onClick = onPlay, modifier = Modifier.testTag("library_play")) {
            Icon(
                Icons.Filled.PlayCircle,
                contentDescription = stringResource(R.string.shell_library_play),
                tint = MaterialTheme.colorScheme.primary
            )
        }
        Column(modifier = Modifier.weight(1f).padding(start = 4.dp)) {
            Text(
                text = file.fileName,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = Formatter.formatFileSize(LocalContext.current, file.size),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}