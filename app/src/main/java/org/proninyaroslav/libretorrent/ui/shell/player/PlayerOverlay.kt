/*
 * This file is part of SiteTorrent, a fork of LibreTorrent.
 *
 * SiteTorrent is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.proninyaroslav.libretorrent.ui.shell.player

import android.app.Activity
import android.content.pm.ActivityInfo
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.delay
import org.proninyaroslav.libretorrent.R
import org.videolan.libvlc.util.VLCVideoLayout

private const val CONTROLS_HIDE_DELAY_MS = 3500L

/**
 * Full-screen player overlay shown above everything in MainShellActivity
 * while [PlayerController.isExpanded]. Immersive; video output attaches to
 * a VLCVideoLayout and detaches (audio continues) when it leaves composition.
 */
@Composable
fun PlayerOverlay() {
    if (!PlayerController.hasMedia || !PlayerController.isExpanded) return

    val view = LocalView.current
    DisposableEffect(Unit) {
        val window = (view.context as? Activity)?.window
        val insetsController = window?.let { WindowCompat.getInsetsController(it, view) }
        insetsController?.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        insetsController?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            insetsController?.show(WindowInsetsCompat.Type.systemBars())
            // Leaving the expanded player (minimise/close) always unlocks orientation.
            (view.context as? Activity)?.requestedOrientation =
                ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    // Applies the rotate-button lock; re-applied on the new activity instance
    // after the rotation it triggers (requestedOrientation is per-instance).
    LaunchedEffect(PlayerController.isOrientationLocked) {
        (view.context as? Activity)?.requestedOrientation =
            if (PlayerController.isOrientationLocked) {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            } else {
                ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
    }

    var controlsVisible by remember { mutableStateOf(true) }
    var interactionKey by remember { mutableIntStateOf(0) }
    LaunchedEffect(controlsVisible, interactionKey, PlayerController.isPlaying) {
        if (controlsVisible && PlayerController.isPlaying) {
            delay(CONTROLS_HIDE_DELAY_MS)
            controlsVisible = false
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .testTag("player_overlay")
            .pointerInput(Unit) {
                detectTapGestures {
                    controlsVisible = !controlsVisible
                    interactionKey++
                }
            }
    ) {
        AndroidView(
            factory = { context ->
                VLCVideoLayout(context).also { PlayerController.attachVideo(it) }
            },
            modifier = Modifier.fillMaxSize(),
            onRelease = { PlayerController.detachVideo(it) }
        )

        if (PlayerController.isBuffering) {
            CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
        }

        if (controlsVisible) {
            PlayerControls(onInteraction = { interactionKey++ })
        }
    }
}

@Composable
private fun PlayerControls(onInteraction: () -> Unit) {
    Box(modifier = Modifier.fillMaxSize()) {
        // Top: minimise, title, close.
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .background(Color.Black.copy(alpha = 0.5f))
        ) {
            IconButton(
                onClick = { PlayerController.minimise() },
                modifier = Modifier.testTag("player_minimise")
            ) {
                Icon(
                    Icons.Filled.KeyboardArrowDown,
                    contentDescription = stringResource(R.string.shell_player_minimise),
                    tint = Color.White
                )
            }
            Text(
                text = PlayerController.title,
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            IconButton(
                onClick = { PlayerController.toggleOrientationLock(); onInteraction() },
                modifier = Modifier.testTag("player_rotate")
            ) {
                Icon(
                    Icons.Filled.ScreenRotation,
                    contentDescription = stringResource(R.string.shell_player_rotate),
                    tint = if (PlayerController.isOrientationLocked) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        Color.White
                    }
                )
            }
            IconButton(
                onClick = { PlayerController.stop() },
                modifier = Modifier.testTag("player_close")
            ) {
                Icon(
                    Icons.Filled.Close,
                    contentDescription = stringResource(R.string.shell_player_close),
                    tint = Color.White
                )
            }
        }

        // Center: -10s, play/pause, +10s.
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.align(Alignment.Center)
        ) {
            IconButton(
                onClick = { PlayerController.seekBack(); onInteraction() },
                modifier = Modifier.testTag("player_rewind")
            ) {
                Icon(
                    Icons.Filled.Replay10,
                    contentDescription = stringResource(R.string.shell_player_rewind),
                    tint = Color.White,
                    modifier = Modifier.size(40.dp)
                )
            }
            IconButton(
                onClick = { PlayerController.pauseResume(); onInteraction() },
                modifier = Modifier.size(80.dp).testTag("player_play_pause")
            ) {
                Icon(
                    if (PlayerController.isPlaying) Icons.Filled.Pause
                    else Icons.Filled.PlayArrow,
                    contentDescription = stringResource(
                        if (PlayerController.isPlaying) R.string.shell_player_pause
                        else R.string.shell_player_play
                    ),
                    tint = Color.White,
                    modifier = Modifier.size(64.dp)
                )
            }
            IconButton(
                onClick = { PlayerController.seekForward(); onInteraction() },
                modifier = Modifier.testTag("player_forward")
            ) {
                Icon(
                    Icons.Filled.Forward10,
                    contentDescription = stringResource(R.string.shell_player_forward),
                    tint = Color.White,
                    modifier = Modifier.size(40.dp)
                )
            }
        }

        // Bottom: position, seek bar, duration.
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .background(Color.Black.copy(alpha = 0.5f))
                .padding(horizontal = 16.dp)
        ) {
            Text(
                text = formatTime(PlayerController.positionMs),
                style = MaterialTheme.typography.labelMedium,
                color = Color.White
            )
            var dragPosition by remember { mutableStateOf<Float?>(null) }
            Slider(
                value = dragPosition ?: PlayerController.positionMs.toFloat(),
                onValueChange = { dragPosition = it },
                onValueChangeFinished = {
                    dragPosition?.let { PlayerController.seekTo(it.toLong()) }
                    dragPosition = null
                    onInteraction()
                },
                valueRange = 0f..maxOf(PlayerController.durationMs.toFloat(), 1f),
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp).testTag("player_seek_bar")
            )
            Text(
                text = formatTime(PlayerController.durationMs),
                style = MaterialTheme.typography.labelMedium,
                color = Color.White
            )
        }
    }
}

/**
 * Mini-player strip shown above the shell bottom bar while playback is
 * minimised; visible across Site / Downloads / Library.
 */
@Composable
fun MiniPlayerBar() {
    if (!PlayerController.hasMedia || PlayerController.isExpanded) return

    Surface(
        tonalElevation = 3.dp,
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.testTag("mini_player_bar")
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp)
        ) {
            IconButton(
                onClick = { PlayerController.pauseResume() },
                modifier = Modifier.testTag("mini_player_play_pause")
            ) {
                Icon(
                    if (PlayerController.isPlaying) Icons.Filled.Pause
                    else Icons.Filled.PlayArrow,
                    contentDescription = stringResource(
                        if (PlayerController.isPlaying) R.string.shell_player_pause
                        else R.string.shell_player_play
                    )
                )
            }
            Text(
                text = PlayerController.title,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .clickable { PlayerController.isExpanded = true }
            )
            IconButton(
                onClick = { PlayerController.isExpanded = true },
                modifier = Modifier.testTag("mini_player_expand")
            ) {
                Icon(
                    Icons.Filled.Fullscreen,
                    contentDescription = stringResource(R.string.shell_player_expand)
                )
            }
            IconButton(
                onClick = { PlayerController.stop() },
                modifier = Modifier.testTag("mini_player_close")
            ) {
                Icon(
                    Icons.Filled.Close,
                    contentDescription = stringResource(R.string.shell_player_close)
                )
            }
        }
    }
}

private fun formatTime(ms: Long): String {
    if (ms <= 0) return "0:00"
    val totalSeconds = ms / 1000
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        "%d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%d:%02d".format(minutes, seconds)
    }
}
