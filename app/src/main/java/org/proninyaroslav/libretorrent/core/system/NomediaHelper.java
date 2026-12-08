/*
 * This file is part of BitMellis, a fork of LibreTorrent.
 *
 * BitMellis is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.proninyaroslav.libretorrent.core.system;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.documentfile.provider.DocumentFile;

import org.proninyaroslav.libretorrent.core.settings.SettingsRepository;

import java.io.File;
import java.io.IOException;
import java.util.HashSet;
import java.util.Set;

/**
 * Keeps the "hide downloads from gallery and recent files" marker
 * (.nomedia) in the app's download folder.
 * <p>
 * MediaStore (gallery, "Recent files", file pickers) skips a directory and
 * its whole subtree when it contains a .nomedia file, so one marker in the
 * root of the "BitMellis Downloads" folder covers every torrent subfolder
 * created later. The marker is always placed inside our own folder, never
 * directly in Download/ or another top-level public directory, where
 * Android 11+ ignores it (and where it would hide the user's other files).
 * <p>
 * Folders where the app created the marker are remembered in the settings,
 * so turning the switch off removes exactly the markers the app made and
 * nothing else. Nothing here ever calls MediaScannerConnection.scanFile or
 * inserts into MediaStore; the app never asks the system to index its
 * downloads.
 */
public class NomediaHelper {
    private static final String TAG = NomediaHelper.class.getSimpleName();

    public static final String NOMEDIA_FILE_NAME = ".nomedia";

    /*
     * Applies the current setting to the current download folder. Call on a
     * background thread at app/engine start, after the download location
     * changed and when the switch is turned on. Creates the folder itself,
     * so the marker always exists before the first payload file is written.
     */

    public static void sync(@NonNull Context appContext, @NonNull SettingsRepository pref) {
        try {
            String path = pref.saveTorrentsIn();
            if (TextUtils.isEmpty(path))
                return;
            prepareDownloadDir(appContext, pref, Uri.parse(path));

        } catch (Exception e) {
            Log.w(TAG, "Unable to sync the .nomedia marker", e);
        }
    }

    /*
     * Prepares the configured download folder for a torrent add: makes sure
     * the folder exists (free-space checks and libtorrent need it) and, when
     * the hide switch is on, that it contains .nomedia. Per-torrent paths
     * different from the configured folder are left alone: the marker in the
     * folder root already covers its subfolders.
     */

    public static void prepareDownloadDir(@NonNull Context appContext,
                                          @NonNull SettingsRepository pref,
                                          @Nullable Uri downloadPath) {
        if (downloadPath == null)
            return;
        String configured = pref.saveTorrentsIn();
        boolean isConfiguredDir =
                DownloadLocations.samePath(DownloadLocations.pathOf(downloadPath),
                        DownloadLocations.pathOf(Uri.parse(configured)))
                        || downloadPath.toString().equals(configured);
        if (!isConfiguredDir)
            return;

        try {
            if (ContentResolver.SCHEME_CONTENT.equals(downloadPath.getScheme())) {
                ensureSaf(appContext, pref, downloadPath,
                        pref.hideDownloadsFromGallery());
            } else {
                String path = DownloadLocations.pathOf(downloadPath);
                if (path == null)
                    return;
                ensureFile(pref, path, pref.hideDownloadsFromGallery());
            }
        } catch (Exception e) {
            Log.w(TAG, "Unable to prepare the download dir " + downloadPath, e);
        }
    }

    /*
     * Toggle turned off: removes every marker the app created (tracked in
     * the settings) and forgets them. Markers the user made are untouched.
     */

    public static void removeCreated(@NonNull Context appContext, @NonNull SettingsRepository pref) {
        Set<String> folders = new HashSet<>(pref.nomediaMarkedFolders());
        for (String folder : folders) {
            try {
                Uri uri = Uri.parse(folder);
                if (ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())) {
                    DocumentFile tree = DocumentFile.fromTreeUri(appContext, uri);
                    DocumentFile marker = (tree == null ? null : tree.findFile(NOMEDIA_FILE_NAME));
                    if (marker != null && marker.isFile())
                        marker.delete();
                } else {
                    String path = DownloadLocations.pathOf(uri);
                    if (path == null)
                        continue;
                    File marker = new File(path, NOMEDIA_FILE_NAME);
                    if (marker.isFile() && !marker.delete())
                        Log.w(TAG, "Unable to delete " + marker);
                }
            } catch (Exception e) {
                Log.w(TAG, "Unable to remove the .nomedia marker from " + folder, e);
            }
        }
        pref.nomediaMarkedFolders(new HashSet<>());
    }

    /*
     * Best effort: removes MediaStore rows (gallery, recent files) pointing
     * inside the given folder, for files indexed before the marker existed.
     * Rows owned by the app (its own downloads on Android 11+) are removed
     * silently; anything else throws and is skipped. Returns the number of
     * rows removed.
     */

    public static int purgeMediaStoreEntries(@NonNull Context appContext, @NonNull String folderPath) {
        Set<String> variants = new HashSet<>();
        variants.add(folderPath);
        if (folderPath.equals("/sdcard") || folderPath.startsWith("/sdcard/"))
            variants.add("/storage/emulated/0" + folderPath.substring("/sdcard".length()));
        try {
            variants.add(new File(folderPath).getCanonicalPath());
        } catch (IOException e) {
            Log.w(TAG, "Unable to canonicalize " + folderPath, e);
        }

        ContentResolver cr = appContext.getContentResolver();
        Uri collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL);
        int removed = 0;
        for (String base : variants) {
            if (TextUtils.isEmpty(base))
                continue;
            String selection = MediaStore.Files.FileColumns.DATA + " = ? OR "
                    + MediaStore.Files.FileColumns.DATA + " LIKE ? ESCAPE '\\'";
            String[] args = {base, escapeLike(base) + "/%"};
            Set<Long> ids = new HashSet<>();
            try (Cursor c = cr.query(collection,
                    new String[]{MediaStore.Files.FileColumns._ID},
                    selection, args, null)) {
                if (c == null)
                    continue;
                while (c.moveToNext())
                    ids.add(c.getLong(0));
            } catch (Exception e) {
                Log.w(TAG, "MediaStore query failed for " + base, e);
                continue;
            }
            for (long id : ids) {
                try {
                    removed += cr.delete(ContentUris.withAppendedId(collection, id), null, null);
                } catch (Exception e) {
                    /* Not ours / needs user confirmation: skip */
                    Log.w(TAG, "Unable to remove MediaStore row " + id, e);
                }
            }
        }
        if (removed > 0)
            Log.i(TAG, "Removed " + removed + " MediaStore row(s) under " + folderPath);

        return removed;
    }

    @NonNull
    private static String escapeLike(@NonNull String s) {
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private static void ensureFile(@NonNull SettingsRepository pref,
                                   @NonNull String path,
                                   boolean hide) {
        File dir = new File(path);
        if (!dir.isDirectory() && !dir.mkdirs()) {
            Log.w(TAG, "Unable to create the download folder " + dir);
            return;
        }
        if (!hide)
            return;
        if (DownloadLocations.isPublicStorageRoot(path)) {
            Log.w(TAG, "Not placing .nomedia into the public folder " + dir);
            return;
        }
        File marker = new File(dir, NOMEDIA_FILE_NAME);
        if (marker.isFile())
            return;
        if (marker.exists()) {
            /* A directory named .nomedia: not ours, leave it alone */
            Log.w(TAG, marker + " exists and is not a file");
            return;
        }
        try {
            if (marker.createNewFile())
                markFolder(pref, Uri.fromFile(dir).toString());
            else
                Log.w(TAG, "Unable to create " + marker);
        } catch (IOException e) {
            Log.w(TAG, "Unable to create " + marker, e);
        }
    }

    private static void ensureSaf(@NonNull Context appContext,
                                  @NonNull SettingsRepository pref,
                                  @NonNull Uri treeUri,
                                  boolean hide) {
        DocumentFile tree = DocumentFile.fromTreeUri(appContext, treeUri);
        if (tree == null || !tree.isDirectory()) {
            Log.w(TAG, "SAF tree not accessible: " + treeUri);
            return;
        }
        if (!hide)
            return;
        String path = DownloadLocations.treeUriToPath(appContext, treeUri);
        if (path != null && DownloadLocations.isPublicStorageRoot(path)) {
            Log.w(TAG, "Not placing .nomedia into the public folder " + path);
            return;
        }
        DocumentFile existing = tree.findFile(NOMEDIA_FILE_NAME);
        if (existing != null) {
            if (existing.isFile())
                return;
            Log.w(TAG, ".nomedia in " + treeUri + " exists and is not a file");
            return;
        }
        DocumentFile marker = tree.createFile("application/octet-stream", NOMEDIA_FILE_NAME);
        if (marker == null) {
            Log.w(TAG, "Unable to create .nomedia in " + treeUri);
            return;
        }
        /*
         * Some providers append an extension derived from the MIME type
         * (".nomedia.bin"); rename the document back to the exact name and
         * verify, otherwise the marker would not hide anything.
         */
        if (!NOMEDIA_FILE_NAME.equals(marker.getName())) {
            try {
                Uri renamed = DocumentsContract.renameDocument(
                        appContext.getContentResolver(), marker.getUri(), NOMEDIA_FILE_NAME);
                if (renamed != null)
                    marker = DocumentFile.fromSingleUri(appContext, renamed);
            } catch (Exception e) {
                Log.w(TAG, "Unable to rename the marker to .nomedia", e);
            }
        }
        if (marker == null || !NOMEDIA_FILE_NAME.equals(marker.getName())) {
            Log.w(TAG, "The provider refused the .nomedia name; removing the broken marker");
            if (marker != null)
                marker.delete();
            return;
        }
        markFolder(pref, treeUri.toString());
    }

    private static void markFolder(@NonNull SettingsRepository pref, @NonNull String folder) {
        Set<String> folders = new HashSet<>(pref.nomediaMarkedFolders());
        if (folders.add(folder))
            pref.nomediaMarkedFolders(folders);
    }
}
