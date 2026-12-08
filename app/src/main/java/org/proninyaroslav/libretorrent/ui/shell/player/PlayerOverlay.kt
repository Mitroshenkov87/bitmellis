/*
 * This file is part of BitMellis, a fork of LibreTorrent.
 *
 * BitMellis is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.proninyaroslav.libretorrent.ui.shell.player

import android.app.Activity
import android.content.pm.ActivityInfo
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Forward30
import androidx.compose.material.icons.filled.Forward5
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Replay30
import androidx.compose.material.icons.filled.Replay5
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.delay
import com.mitroshenkov.bitmellis.R
import org.videolan.libvlc.util.VLCVideoLayout

private const val SEEK_HINT_MS = 800L

/**
 * Overlay interaction state. [lastInteractionAt] is wall-clock based so the
 * auto-hide timer is immune to recomposition timing; [dragPosition] and the
 * menu flags suppress auto-hide while the user is busy.
 */
@Stable
private class PlayerControlsState {
    var controlsVisible by mutableStateOf(true)
    var dragPosition by mutableStateOf<Float?>(null)
    var audioMenuOpen by mutableStateOf(false)
    var subtitleMenuOpen by mutableStateOf(false)
    var seekHint by mutableStateOf<String?>(null)
    var seekHintKey by mutableIntStateOf(0)
    var lastInteractionAt by mutableLongStateOf(0L)

    val dragging get() = dragPosition != null
    val menuOpen get() = audioMenuOpen || subtitleMenuOpen

    fun poke() {
        lastInteractionAt = System.currentTimeMillis()
    }

    fun showSeekHint(label: String) {
        seekHint = label
        seekHintKey++
    }
}

/**
 * Full-screen player overlay shown above everything in MainShellActivity
 * while [PlayerController.isExpanded]. Immersive; video output attaches to
 * a VLCVideoLayout and detaches (audio continues) when it leaves composition.
 *
 * Layout (owner override 2026-12-08): nothing covers the middle of the
 * picture — a slim top row (close + title), one compact bottom bar over a
 * subtle gradient (seek bar with elapsed/total time and buffered range;
 * rew -10 s, play/pause, fwd +10 s, audio/subtitle tracks, fullscreen) and a
 * small buffering spinner in the top-end corner. Double-tap left/right half
 * seeks -10 s/+10 s with only a small time label near the bar.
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

    // Applies the fullscreen-button lock; re-applied on the new activity
    // instance after the rotation it triggers (requestedOrientation is
    // per-instance).
    LaunchedEffect(PlayerController.isOrientationLocked) {
        (view.context as? Activity)?.requestedOrientation =
            if (PlayerController.isOrientationLocked) {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            } else {
                ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
    }

    val state = remember { PlayerControlsState() }
    // Settings > Player may have changed while the overlay was away.
    val prefsContext = LocalView.current.context
    LaunchedEffect(Unit) { PlayerController.reloadPrefs(prefsContext) }

    // Auto-hide after ~3 s while playing; never while paused, while the seek
    // bar is dragged or while a track menu is open. Wall-clock based: any
    // interaction (poke) pushes the deadline out.
    LaunchedEffect(
        state.controlsVisible, PlayerController.isPlaying, state.dragging, state.menuOpen
    ) {
        while (state.controlsVisible && PlayerController.isPlaying &&
            !state.dragging && !state.menuOpen
        ) {
            delay(500)
            if (System.currentTimeMillis() - state.lastInteractionAt >=
                PlayerController.controlsHideDelayMs
            ) {
                state.controlsVisible = false
            }
        }
    }
    // While paused the controls stay up permanently (a pause from the
    // mini-player or a stall also brings them back).
    LaunchedEffect(PlayerController.isPlaying) {
        if (!PlayerController.isPlaying) state.controlsVisible = true
        state.poke()
    }
    // Seek feedback label ("-10 s"/"+10 s") clears itself.
    LaunchedEffect(state.seekHintKey) {
        if (state.seekHint != null) {
            delay(SEEK_HINT_MS)
            state.seekHint = null
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .testTag("player_overlay")
            // Every finger-down anywhere (also on a control, before its click
            // fires) restarts the auto-hide timer, so a bar that is visible
            // when the finger lands cannot vanish under it. Initial pass,
            // nothing consumed: the controls still get the event.
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.changes.any { it.changedToDownIgnoreConsumed() }) {
                            state.poke()
                        }
                    }
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = {
                        // Tap on the picture toggles the controls; while paused
                        // they stay up (a tap can only reveal them).
                        state.controlsVisible =
                            !state.controlsVisible || !PlayerController.isPlaying
                        state.poke()
                    },
                    onDoubleTap = { offset ->
                        // Video stays visible; only the small label near the bar.
                        if (offset.x < size.width / 2) {
                            PlayerController.seekBack()
                            state.showSeekHint(PlayerController.seekLabel(false))
                        } else {
                            PlayerController.seekForward()
                            state.showSeekHint(PlayerController.seekLabel(true))
                        }
                        state.poke()
                    }
                )
            }
    ) {
        AndroidView(
            factory = { context ->
                VLCVideoLayout(context).also { PlayerController.attachVideo(it) }
            },
            modifier = Modifier.fillMaxSize(),
            onRelease = { PlayerController.detachVideo(it) }
        )

        // Small unobtrusive buffering spinner: top-end corner, below the top
        // row (and below the status bar / cutout area), clear of the title.
        if (PlayerController.isBuffering) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .windowInsetsPadding(topInsets())
                    .padding(top = 56.dp, end = 16.dp)
            ) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .size(24.dp)
                        .testTag("player_buffering"),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }

        if (state.controlsVisible) {
            PlayerTopBar(modifier = Modifier.align(Alignment.TopCenter))
        }

        // Bottom stack: the seek feedback label sits just above the real
        // bottom bar (or just above the inset area while the bar is hidden).
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
        ) {
            val hint = state.dragPosition?.let { formatTime(it.toLong()) } ?: state.seekHint
            if (hint != null) {
                Surface(
                    color = Color.Black.copy(alpha = 0.6f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.padding(bottom = 8.dp)
                ) {
                    Text(
                        text = hint,
                        style = MaterialTheme.typography.labelLarge,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                    )
                }
            }
            if (state.controlsVisible) {
                PlayerBottomBar(state)
            } else if (hint != null) {
                Spacer(modifier = Modifier.windowInsetsPadding(bottomInsets()).height(16.dp))
            }
        }
    }
}

/**
 * The overlay is immersive (system bars hidden), so the "current" bar insets
 * are zero; the IgnoringVisibility variants keep the controls clear of the
 * status bar / gesture-navigation area anyway (a swipe there reveals the
 * transient bars), and the cutout is honoured in every orientation.
 */
@Composable
private fun topInsets(): WindowInsets =
    WindowInsets.statusBarsIgnoringVisibility
        .union(WindowInsets.displayCutout)
        .union(WindowInsets.safeDrawing)
        .only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)

@Composable
private fun bottomInsets(): WindowInsets =
    WindowInsets.navigationBarsIgnoringVisibility
        .union(WindowInsets.displayCutout)
        .union(WindowInsets.safeDrawing)
        .only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)

/** Slim top row over a subtle top gradient: close button + file title. */
@Composable
private fun PlayerTopBar(modifier: Modifier = Modifier) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    listOf(Color.Black.copy(alpha = 0.6f), Color.Transparent)
                )
            )
            .windowInsetsPadding(topInsets())
            .height(48.dp)
    ) {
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
        Text(
            text = PlayerController.title,
            style = MaterialTheme.typography.titleSmall,
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .padding(end = 16.dp)
                .testTag("player_title")
        )
    }
}

/**
 * One compact bottom bar over a subtle bottom gradient: the seek bar with
 * elapsed/total time and the buffered range on top, the transport row
 * (rew -10 s, play/pause, fwd +10 s, audio/subtitle tracks, fullscreen)
 * below. Nothing is placed over the centre of the picture.
 */
@Composable
private fun PlayerBottomBar(state: PlayerControlsState, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    listOf(Color.Transparent, Color.Black.copy(alpha = 0.7f))
                )
            )
            .windowInsetsPadding(bottomInsets())
            .padding(horizontal = 8.dp)
    ) {
        SeekRow(state)
        TransportRow(state)
    }
}

@Composable
private fun SeekRow(state: PlayerControlsState) {
    val duration = maxOf(PlayerController.durationMs, 0L)
    val seekDesc = stringResource(R.string.shell_player_seek_bar)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = formatTime(state.dragPosition?.toLong() ?: PlayerController.positionMs),
            style = MaterialTheme.typography.labelMedium,
            color = Color.White,
            modifier = Modifier.padding(start = 8.dp)
        )
        val seekValue = (state.dragPosition ?: PlayerController.positionMs.toFloat())
            .coerceIn(0f, maxOf(duration.toFloat(), 1f))
        val seekRange = 0f..maxOf(duration.toFloat(), 1f)
        val sliderState = remember(seekValue, seekRange) {
            SliderState(value = seekValue, steps = 0, trackRange = seekRange)
        }
        Slider(
            state = sliderState,
            onValueChange = {
                state.dragPosition = it
                state.poke()
            },
            onValueChangeFinished = {
                state.dragPosition?.let { PlayerController.seekTo(it.toLong()) }
                state.dragPosition = null
                state.poke()
            },
            enabled = duration > 0,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 4.dp)
                .height(48.dp)
                .testTag("player_seek")
                .semantics { contentDescription = seekDesc },
            track = { sliderState: SliderState ->
                val activeColor = MaterialTheme.colorScheme.primary
                val buffered = PlayerController.bufferedFraction
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(RoundedCornerShape(2.dp))
                    ) {
                        val range = seekRange
                        val span = (range.endInclusive - range.start).takeIf { it > 0f } ?: 1f
                        // Inactive track.
                        drawRect(Color.White.copy(alpha = 0.24f))
                        // Downloaded/buffered range of the torrent file.
                        if (buffered != null) {
                            drawRect(
                                Color.White.copy(alpha = 0.45f),
                                size = Size(size.width * buffered.coerceIn(0f, 1f), size.height)
                            )
                        }
                        // Played range.
                        val active = ((seekValue - range.start) / span).coerceIn(0f, 1f)
                        drawRect(activeColor, size = Size(size.width * active, size.height))
                    }
                }
            }
        )
        Text(
            text = formatTime(duration),
            style = MaterialTheme.typography.labelMedium,
            color = Color.White,
            modifier = Modifier.padding(end = 8.dp)
        )
    }
}

@Composable
private fun TransportRow(state: PlayerControlsState) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
    ) {
        IconButton(
            onClick = {
                PlayerController.seekBack()
                state.showSeekHint(PlayerController.seekLabel(false))
                state.poke()
            },
            modifier = Modifier.testTag("player_rew")
        ) {
            Icon(
                when (PlayerController.seekStepMs / 1000L) {
                    5L -> Icons.Filled.Replay5
                    10L -> Icons.Filled.Replay10
                    30L -> Icons.Filled.Replay30
                    else -> Icons.Filled.Replay
                },
                contentDescription = stringResource(R.string.shell_player_rewind),
                tint = Color.White
            )
        }
        IconButton(
            onClick = { PlayerController.pauseResume(); state.poke() },
            modifier = Modifier.testTag("player_playpause")
        ) {
            Icon(
                if (PlayerController.isPlaying) Icons.Filled.Pause
                else Icons.Filled.PlayArrow,
                contentDescription = stringResource(
                    if (PlayerController.isPlaying) R.string.shell_player_pause
                    else R.string.shell_player_play
                ),
                tint = Color.White
            )
        }
        IconButton(
            onClick = {
                PlayerController.seekForward()
                state.showSeekHint(PlayerController.seekLabel(true))
                state.poke()
            },
            modifier = Modifier.testTag("player_fwd")
        ) {
            Icon(
                when (PlayerController.seekStepMs / 1000L) {
                    5L -> Icons.Filled.Forward5
                    10L -> Icons.Filled.Forward10
                    30L -> Icons.Filled.Forward30
                    else -> Icons.Filled.FastForward
                },
                contentDescription = stringResource(R.string.shell_player_forward),
                tint = Color.White
            )
        }
        Spacer(modifier = Modifier.weight(1f))
        if (PlayerController.audioTracks.size > 1) {
            TrackMenu(
                expanded = state.audioMenuOpen,
                onExpandedChange = { state.audioMenuOpen = it },
                tracks = PlayerController.audioTracks,
                currentId = PlayerController.currentAudioTrackId,
                onSelect = { PlayerController.selectAudioTrack(it) },
                icon = { tint ->
                    Icon(Icons.Filled.Audiotrack, contentDescription = null, tint = tint)
                },
                labelRes = R.string.shell_player_audio_tracks,
                tag = "player_audio",
                state = state
            )
        }
        if (PlayerController.subtitleTracks.size > 1) {
            TrackMenu(
                expanded = state.subtitleMenuOpen,
                onExpandedChange = { state.subtitleMenuOpen = it },
                tracks = PlayerController.subtitleTracks,
                currentId = PlayerController.currentSubtitleTrackId,
                onSelect = { PlayerController.selectSubtitleTrack(it) },
                icon = { tint ->
                    Icon(Icons.Filled.Subtitles, contentDescription = null, tint = tint)
                },
                labelRes = R.string.shell_player_subtitle_tracks,
                tag = "player_subtitles",
                state = state
            )
        }
        IconButton(
            onClick = { PlayerController.toggleOrientationLock(); state.poke() },
            modifier = Modifier.testTag("player_fullscreen")
        ) {
            Icon(
                if (PlayerController.isOrientationLocked) Icons.Filled.FullscreenExit
                else Icons.Filled.Fullscreen,
                contentDescription = stringResource(
                    if (PlayerController.isOrientationLocked) R.string.shell_player_exit_fullscreen
                    else R.string.shell_player_enter_fullscreen
                ),
                tint = if (PlayerController.isOrientationLocked) {
                    MaterialTheme.colorScheme.primary
                } else {
                    Color.White
                }
            )
        }
    }
}

/** Track selection button + dropdown (audio or subtitles). */
@Composable
private fun TrackMenu(
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    tracks: List<PlayerTrack>,
    currentId: Int,
    onSelect: (Int) -> Unit,
    icon: @Composable (Color) -> Unit,
    labelRes: Int,
    tag: String,
    state: PlayerControlsState
) {
    Box {
        IconButton(
            onClick = {
                PlayerController.refreshTracks()
                onExpandedChange(true)
                state.poke()
            },
            modifier = Modifier.testTag(tag)
        ) {
            icon(Color.White)
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { onExpandedChange(false) }
        ) {
            tracks.forEach { track ->
                DropdownMenuItem(
                    text = { Text(track.name) },
                    leadingIcon = if (track.id == currentId) {
                        { Icon(Icons.Filled.Check, contentDescription = null) }
                    } else {
                        null
                    },
                    onClick = {
                        onSelect(track.id)
                        onExpandedChange(false)
                        state.poke()
                    }
                )
            }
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
