/*
 * This file is part of SiteTorrent, a fork of LibreTorrent.
 *
 * SiteTorrent is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.proninyaroslav.libretorrent.ui.shell

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import org.proninyaroslav.libretorrent.core.RepositoryHelper
import org.proninyaroslav.libretorrent.core.model.TorrentEngine
import org.proninyaroslav.libretorrent.core.model.data.TorrentStateCode
import org.proninyaroslav.libretorrent.core.system.SystemFacadeHelper
import org.proninyaroslav.libretorrent.core.utils.Utils
import java.io.File

/** One playable (or visible) file of a finished download. */
data class LibraryFile(
    val torrentId: String,
    val torrentName: String,
    val fileName: String,
    val relativePath: String,
    val size: Long,
    val fileIndex: Int,
    /** content:// (FileProvider or SAF document) Uri of the file on disk. */
    val uri: Uri,
)

/** A finished/seeding torrent with its listed files. */
data class LibraryTorrent(
    val torrentId: String,
    val torrentName: String,
    val dateAdded: Long,
    /** True while the torrent is not paused (seeding allowed). */
    val seeding: Boolean,
    val files: List<LibraryFile>,
)

/**
 * Reads LibreTorrent's engine/repository and builds the Library model:
 * media files of torrents that are finished/seeding, or individual files
 * that reached 100% inside unfinished torrents.
 *
 * All functions are blocking; call them off the main thread.
 */
object LibraryStore {
    private const val TAG = "LibraryStore"

    private val VIDEO_EXTENSIONS = setOf(
        "mkv", "mp4", "avi", "m4v", "mov", "wmv", "ts", "webm", "flv", "mpg", "mpeg"
    )

    fun isVideoFile(fileName: String): Boolean =
        fileName.substringAfterLast('.', "").lowercase() in VIDEO_EXTENSIONS

    fun load(context: Context, showAllFiles: Boolean): List<LibraryTorrent> {
        val appContext = context.applicationContext
        val engine = TorrentEngine.getInstance(appContext)
        val fs = SystemFacadeHelper.getFileSystemFacade(appContext)
        val repo = RepositoryHelper.getTorrentRepository(appContext)

        val result = mutableListOf<LibraryTorrent>()
        for (info in engine.makeInfoListSync()) {
            val finished = info.stateCode == TorrentStateCode.SEEDING ||
                    info.stateCode == TorrentStateCode.FINISHED ||
                    info.progress >= 100
            // Per-file 100% check for unfinished torrents.
            val receivedBytes = if (finished) null
            else engine.makeAdvancedInfoSync(info.torrentId)?.filesReceivedBytes

            val metaInfo = engine.getTorrentMetaInfo(info.torrentId) ?: continue
            val torrent = repo.getTorrentById(info.torrentId) ?: continue

            val files = mutableListOf<LibraryFile>()
            for (item in metaInfo.fileList) {
                val fileName = item.path.substringAfterLast('/')
                if (!showAllFiles && !isVideoFile(fileName)) continue
                val complete = finished ||
                        (receivedBytes != null &&
                                item.index < receivedBytes.size &&
                                item.size > 0 &&
                                receivedBytes[item.index] >= item.size)
                if (!complete) continue

                val uri = resolveFileUri(appContext, item.path, torrent.downloadPath) ?: continue
                files.add(
                    LibraryFile(
                        torrentId = info.torrentId,
                        torrentName = info.name ?: torrent.name,
                        fileName = fileName,
                        relativePath = item.path,
                        size = item.size,
                        fileIndex = item.index,
                        uri = uri,
                    )
                )
            }
            if (files.isNotEmpty()) {
                result.add(
                    LibraryTorrent(
                        torrentId = info.torrentId,
                        torrentName = info.name ?: torrent.name,
                        dateAdded = info.dateAdded,
                        seeding = info.stateCode != TorrentStateCode.PAUSED &&
                                info.stateCode != TorrentStateCode.STOPPED,
                        files = files.sortedBy { it.fileName.lowercase() },
                    )
                )
            }
        }
        return result.sortedByDescending { it.dateAdded }
    }

    /** Pause/resume the torrent, i.e. turn seeding off/on. */
    fun setSeeding(context: Context, torrentId: String) {
        TorrentEngine.getInstance(context.applicationContext).pauseResumeTorrent(torrentId)
    }

    /**
     * Resolves a file inside a torrent's download directory the same way
     * TorrentDetailsViewModel does: SAF document Uri, or a FileProvider
     * content:// Uri for plain file-system paths. Null if the file is gone.
     */
    private fun resolveFileUri(context: Context, relativePath: String, downloadPath: Uri): Uri? {
        val fs = SystemFacadeHelper.getFileSystemFacade(context)
        return try {
            var path = fs.getFileUri(relativePath, downloadPath) ?: return null
            if (Utils.isFileSystemPath(path)) {
                path = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.provider",
                    File(path.path ?: return null)
                )
            }
            path
        } catch (e: Exception) {
            Log.w(TAG, "Cannot resolve $relativePath in $downloadPath", e)
            null
        }
    }
}