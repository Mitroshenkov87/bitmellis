/*
 * This file is part of SiteTorrent, a fork of LibreTorrent.
 *
 * SiteTorrent is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.proninyaroslav.libretorrent.ui.shell.player

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout
import java.io.File

/**
 * App-wide libVLC player singleton (SPEC stage 3). Lives outside the
 * activity so playback survives minimise, section switches and activity
 * recreation; the video layout is (re)attached whenever the full-screen
 * overlay is composed. Released from MainShellActivity when it finishes.
 *
 * All public members are main-thread only.
 */
object PlayerController {
    private const val TAG = "PlayerController"
    private const val PROGRESS_INTERVAL_MS = 500L
    private const val SEEK_STEP_MS = 10_000L
    private const val LOG_POSITION_STEP_MS = 5_000L

    private var libVLC: LibVLC? = null
    private var player: MediaPlayer? = null
    // Kept open for the lifetime of FD-based media (content:// playback).
    private var currentPfd: ParcelFileDescriptor? = null
    private var attachedLayout: VLCVideoLayout? = null

    var hasMedia by mutableStateOf(false); private set
    var isExpanded by mutableStateOf(false)
    var isPlaying by mutableStateOf(false); private set
    var isBuffering by mutableStateOf(false); private set
    var title by mutableStateOf(""); private set
    var positionMs by mutableLongStateOf(0L); private set
    var durationMs by mutableLongStateOf(0L); private set

    /**
     * True while the expanded player asks the activity to stay in
     * sensorLandscape (rotate button). Applied by the player overlay; reset
     * when the player is minimised or closed.
     */
    var isOrientationLocked by mutableStateOf(false); private set

    private val mainHandler = Handler(Looper.getMainLooper())

    // Last position (in LOG_POSITION_STEP_MS units) written to logcat.
    private var loggedPositionStep = -1L

    private val progressUpdater = object : Runnable {
        override fun run() {
            val p = player
            if (p == null || !hasMedia) return
            val time = p.time
            if (time >= 0) positionMs = time
            // Test hook (emulator smoke test): proves the stream actually
            // advances, not just that the overlay is shown.
            if (time > 0 && time / LOG_POSITION_STEP_MS != loggedPositionStep) {
                loggedPositionStep = time / LOG_POSITION_STEP_MS
                Log.i(TAG, "position=${time}ms length=${p.length}ms playing=${p.isPlaying}")
            }
            val length = p.length
            if (length > 0) durationMs = length
            mainHandler.postDelayed(this, PROGRESS_INTERVAL_MS)
        }
    }

    private val eventListener = MediaPlayer.EventListener { event ->
        mainHandler.post {
            when (event.type) {
                MediaPlayer.Event.Playing -> {
                    Log.i(TAG, "state=Playing title=$title")
                    isPlaying = true
                    isBuffering = false
                }
                MediaPlayer.Event.Paused, MediaPlayer.Event.Stopped -> isPlaying = false
                MediaPlayer.Event.Buffering -> isBuffering = event.buffering < 100f
                MediaPlayer.Event.EndReached -> isPlaying = false
                MediaPlayer.Event.EncounteredError -> {
                    isPlaying = false
                    Log.e(TAG, "state=Error title=$title")
                }
                // Video output created: frames are being rendered to the layout.
                MediaPlayer.Event.Vout -> Log.i(TAG, "vout=${event.voutCount}")
                MediaPlayer.Event.LengthChanged ->
                    if (event.lengthChanged > 0) durationMs = event.lengthChanged
            }
        }
    }

    /** Starts playing [uri] full-screen. Replaces any current media. */
    fun play(context: Context, uri: Uri, mediaTitle: String) {
        val appContext = context.applicationContext
        val mp = ensurePlayer(appContext) ?: return
        val created = createMedia(appContext, uri)
        if (created == null) {
            Log.e(TAG, "Cannot create media for $uri")
            return
        }
        stopPlayback()
        Log.i(TAG, "play scheme=${uri.scheme} host=${uri.host ?: ""} title=$mediaTitle")
        val (media, pfd) = created
        currentPfd = pfd
        mp.setMedia(media)
        media.release()
        mp.play()
        title = mediaTitle
        hasMedia = true
        isExpanded = true
        positionMs = 0L
        durationMs = 0L
        loggedPositionStep = -1L
        startProgressUpdates()
    }

    fun pauseResume() {
        val p = player ?: return
        if (p.isPlaying) p.pause() else p.play()
    }

    fun seekTo(position: Long) {
        val p = player ?: return
        val target = if (durationMs > 0) position.coerceIn(0L, durationMs)
        else position.coerceAtLeast(0L)
        p.time = target
        positionMs = target
    }

    fun seekBack() = seekTo(positionMs - SEEK_STEP_MS)

    fun seekForward() = seekTo(positionMs + SEEK_STEP_MS)

    /** Stops playback and clears the current media (mini-player close). */
    fun stop() {
        stopPlayback()
        hasMedia = false
        isExpanded = false
        isOrientationLocked = false
        title = ""
    }

    fun minimise() {
        isExpanded = false
        isOrientationLocked = false
    }

    /** Rotate button: toggles between sensorLandscape and unspecified. */
    fun toggleOrientationLock() {
        isOrientationLocked = !isOrientationLocked
    }

    /** Re-attaches video output; called when the full-screen layout appears. */
    fun attachVideo(layout: VLCVideoLayout) {
        val p = player ?: return
        if (attachedLayout === layout) return
        if (attachedLayout != null) p.detachViews()
        p.attachViews(layout, null, false, true)
        layout.keepScreenOn = true
        attachedLayout = layout
    }

    /** Detaches video output (audio keeps playing) when the layout goes away. */
    fun detachVideo(layout: VLCVideoLayout) {
        if (attachedLayout === layout) {
            player?.detachViews()
            attachedLayout = null
        }
    }

    /** Releases libVLC; called when the hosting activity finishes for good. */
    fun release() {
        stop()
        player?.release()
        player = null
        libVLC?.release()
        libVLC = null
    }

    private fun ensurePlayer(context: Context): MediaPlayer? {
        player?.let { return it }
        return try {
            val vlc = LibVLC(context)
            libVLC = vlc
            MediaPlayer(vlc).also {
                it.setEventListener(eventListener)
                player = it
            }
        } catch (t: Throwable) {
            Log.e(TAG, "LibVLC initialisation failed", t)
            null
        }
    }

    private fun createMedia(context: Context, uri: Uri): Pair<Media, ParcelFileDescriptor?>? {
        val vlc = libVLC ?: return null
        return try {
            when (uri.scheme?.lowercase()) {
                ContentResolver.SCHEME_CONTENT -> {
                    // SAF / FileProvider: hand libVLC a file descriptor.
                    val pfd = context.contentResolver.openFileDescriptor(uri, "r")
                    if (pfd != null) Media(vlc, pfd.fileDescriptor) to pfd
                    else Media(vlc, uri) to null
                }
                ContentResolver.SCHEME_FILE ->
                    Media(vlc, File(uri.path ?: return null).absolutePath) to null
                // http(s), e.g. the local torrent stream server.
                else -> Media(vlc, uri) to null
            }
        } catch (e: Exception) {
            Log.e(TAG, "Cannot open $uri", e)
            null
        }
    }

    private fun stopPlayback() {
        mainHandler.removeCallbacks(progressUpdater)
        try {
            player?.stop()
        } catch (t: Throwable) {
            Log.w(TAG, "stop failed", t)
        }
        currentPfd?.let {
            try {
                it.close()
            } catch (ignored: Exception) {
            }
        }
        currentPfd = null
        isPlaying = false
        isBuffering = false
        positionMs = 0L
        durationMs = 0L
    }

    private fun startProgressUpdates() {
        mainHandler.removeCallbacks(progressUpdater)
        mainHandler.postDelayed(progressUpdater, PROGRESS_INTERVAL_MS)
    }
}