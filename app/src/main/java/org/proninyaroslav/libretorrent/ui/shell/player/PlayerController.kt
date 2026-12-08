/*
 * This file is part of BitMellis, a fork of LibreTorrent.
 *
 * BitMellis is free software: you can redistribute it and/or modify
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.proninyaroslav.libretorrent.core.model.TorrentEngine
import org.proninyaroslav.libretorrent.core.settings.BitMellisPrefs
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** One selectable audio/subtitle track (libVLC TrackDescription). */
data class PlayerTrack(val id: Int, val name: String)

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
    // Buffered-fraction poll: every 4th progress tick = 2 s.
    private const val BUFFERED_POLL_TICKS = 4

    private var libVLC: LibVLC? = null
    private var player: MediaPlayer? = null
    // Kept open for the lifetime of FD-based media (content:// playback).
    private var currentPfd: ParcelFileDescriptor? = null
    private var attachedLayout: VLCVideoLayout? = null
    private var appContext: Context? = null

    /** Settings > Player: rewind/forward step (default 10 s). */
    var seekStepMs by mutableLongStateOf(SEEK_STEP_MS); private set
    /** Settings > Player: controls auto-hide delay while playing (default 3 s). */
    var controlsHideDelayMs by mutableLongStateOf(BitMellisPrefs.DEFAULT_PLAYER_HIDE_DELAY_MS); private set

    /** Re-reads Settings > Player (called on play and when the overlay shows). */
    fun reloadPrefs(context: Context) {
        seekStepMs = BitMellisPrefs.playerSeekStepSeconds(context) * 1000L
        controlsHideDelayMs = BitMellisPrefs.playerHideDelayMs(context)
    }

    var hasMedia by mutableStateOf(false); private set
    var isExpanded by mutableStateOf(false)
    var isPlaying by mutableStateOf(false); private set
    var isBuffering by mutableStateOf(false); private set
    var title by mutableStateOf(""); private set
    var positionMs by mutableLongStateOf(0L); private set
    var durationMs by mutableLongStateOf(0L); private set

    /** Selectable audio tracks (empty / size 1 -> the overlay hides the menu). */
    var audioTracks by mutableStateOf<List<PlayerTrack>>(emptyList()); private set
    /** Selectable subtitle tracks, including libVLC's "Disable" entry (id -1). */
    var subtitleTracks by mutableStateOf<List<PlayerTrack>>(emptyList()); private set
    var currentAudioTrackId by mutableIntStateOf(-1); private set
    var currentSubtitleTrackId by mutableIntStateOf(-1); private set

    /**
     * Downloaded fraction (0..1) of the torrent file being streamed from the
     * local stream server (piece availability of the file); null when the
     * media is not a torrent stream (Library file, plain URL) or unknown.
     */
    var bufferedFraction by mutableStateOf<Float?>(null); private set

    // Torrent stream identity parsed from the stream-server URL
    // (http://host:port/stream?file=N&torrent=HASH), null when not streaming.
    private var streamTorrentId: String? = null
    private var streamFileIndex: Int = -1
    private var bufferedTick = 0
    private val bufferedPollInFlight = AtomicBoolean(false)
    private val bufferedExecutor = Executors.newSingleThreadExecutor()

    /**
     * True while the expanded player asks the activity to stay in
     * sensorLandscape (fullscreen button). Applied by the player overlay; reset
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
            if (streamTorrentId != null && bufferedTick++ % BUFFERED_POLL_TICKS == 0) {
                pollBufferedFraction()
            }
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
                    refreshTracks()
                }
                MediaPlayer.Event.Paused -> {
                    Log.i(TAG, "state=Paused title=$title")
                    isPlaying = false
                }
                MediaPlayer.Event.Stopped -> isPlaying = false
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
                MediaPlayer.Event.ESAdded, MediaPlayer.Event.ESDeleted,
                MediaPlayer.Event.ESSelected -> refreshTracks()
            }
        }
    }

    /** Starts playing [uri] full-screen. Replaces any current media. */
    fun play(context: Context, uri: Uri, mediaTitle: String) {
        val app = context.applicationContext
        appContext = app
        val mp = ensurePlayer(app) ?: return
        val created = createMedia(app, uri)
        if (created == null) {
            Log.e(TAG, "Cannot create media for $uri")
            return
        }
        stopPlayback()
        Log.i(TAG, "play scheme=${uri.scheme} host=${uri.host ?: ""} title=$mediaTitle")
        val (media, pfd) = created
        currentPfd = pfd
        reloadPrefs(app)
        // Settings > Player > default audio language (libVLC picks the first
        // matching track, falls back to its default when there is none).
        BitMellisPrefs.playerAudioLanguage(app)?.let { lang ->
            media.addOption(":audio-language=$lang")
            Log.i(TAG, "audio-language=$lang")
        }
        mp.setMedia(media)
        media.release()
        mp.play()
        title = mediaTitle
        hasMedia = true
        isExpanded = true
        positionMs = 0L
        durationMs = 0L
        loggedPositionStep = -1L
        // Torrent stream-server URL -> remember which file of which torrent is
        // playing so the buffered range can be polled from the engine.
        if ((uri.scheme.equals("http", ignoreCase = true) ||
                    uri.scheme.equals("https", ignoreCase = true)) &&
            uri.path == "/stream"
        ) {
            val tid = uri.getQueryParameter("torrent")
            val idx = uri.getQueryParameter("file")?.toIntOrNull() ?: -1
            if (tid != null && idx >= 0) {
                streamTorrentId = tid
                streamFileIndex = idx
            }
        }
        startProgressUpdates()
    }

    fun pauseResume() {
        val p = player ?: return
        // Test hook (emulator smoke test): proves the play/pause handler fired;
        // the resulting libVLC state follows as "state=Paused"/"state=Playing".
        if (p.isPlaying) {
            Log.i(TAG, "toggle: playing->paused at=${p.time}ms seekable=${p.isSeekable}")
            p.pause()
        } else {
            Log.i(TAG, "toggle: paused->playing at=${p.time}ms")
            p.play()
        }
    }

    fun seekTo(position: Long) {
        val p = player ?: return
        val target = if (durationMs > 0) position.coerceIn(0L, durationMs)
        else position.coerceAtLeast(0L)
        // Test hook (emulator smoke test): proves a seek request reached libVLC.
        Log.i(TAG, "seek: ${positionMs}ms -> ${target}ms")
        p.time = target
        positionMs = target
    }

    fun seekBack() = seekTo(positionMs - seekStepMs)

    fun seekForward() = seekTo(positionMs + seekStepMs)

    /** Seek feedback label, e.g. "-10 s" / "+10 s". */
    fun seekLabel(forward: Boolean): String =
        (if (forward) "+" else "-") + (seekStepMs / 1000L) + " s"

    /** Stops playback and clears the current media (close button). */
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

    /** Fullscreen button: toggles between sensorLandscape and unspecified. */
    fun toggleOrientationLock() {
        isOrientationLocked = !isOrientationLocked
        // Test hook (emulator smoke test).
        Log.i(TAG, "fullscreen: locked=$isOrientationLocked")
    }

    fun selectAudioTrack(id: Int) {
        player?.setAudioTrack(id)
        refreshTracks()
    }

    fun selectSubtitleTrack(id: Int) {
        player?.setSpuTrack(id)
        refreshTracks()
    }

    /** Re-reads the libVLC track lists (called on ES events and menu open). */
    fun refreshTracks() {
        val p = player ?: return
        audioTracks = p.audioTracks?.map { PlayerTrack(it.id, it.name ?: "") }
            ?: emptyList()
        subtitleTracks = p.spuTracks?.map { PlayerTrack(it.id, it.name ?: "") }
            ?: emptyList()
        currentAudioTrackId = p.audioTrack
        currentSubtitleTrackId = p.spuTrack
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

    /**
     * Polls the piece availability of the streamed file on a background
     * thread (makeAdvancedInfoSync must not run on the UI thread) and
     * publishes it as [bufferedFraction].
     */
    private fun pollBufferedFraction() {
        val tid = streamTorrentId ?: return
        val idx = streamFileIndex
        val app = appContext ?: return
        if (!bufferedPollInFlight.compareAndSet(false, true)) return
        bufferedExecutor.execute {
            val fraction = try {
                TorrentEngine.getInstance(app).makeAdvancedInfoSync(tid)
                    ?.filesAvailability
                    ?.getOrNull(idx)
                    ?.takeIf { it >= 0 }
                    ?.toFloat()
                    ?.coerceIn(0f, 1f)
            } catch (t: Throwable) {
                Log.w(TAG, "buffered fraction poll failed", t)
                null
            }
            mainHandler.post {
                bufferedPollInFlight.set(false)
                // Ignore a stale result if another media started meanwhile.
                if (streamTorrentId == tid) bufferedFraction = fraction
            }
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
        audioTracks = emptyList()
        subtitleTracks = emptyList()
        currentAudioTrackId = -1
        currentSubtitleTrackId = -1
        bufferedFraction = null
        streamTorrentId = null
        streamFileIndex = -1
        bufferedTick = 0
    }

    private fun startProgressUpdates() {
        mainHandler.removeCallbacks(progressUpdater)
        mainHandler.postDelayed(progressUpdater, PROGRESS_INTERVAL_MS)
    }
}
