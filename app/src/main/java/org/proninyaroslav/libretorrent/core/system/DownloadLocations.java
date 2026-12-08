/*
 * This file is part of BitMellis, a fork of LibreTorrent.
 *
 * BitMellis is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.proninyaroslav.libretorrent.core.system;

import android.content.Context;
import android.net.Uri;
import android.os.Environment;
import android.os.StatFs;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.provider.DocumentsContract;
import android.text.TextUtils;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Download location presets ("BitMellis Downloads" folders) and the mapping
 * between SAF tree Uris and plain file-system paths.
 * <p>
 * The bundled libtorrent4j has no SAF disk I/O, so torrent payloads can only
 * be written to plain POSIX paths. Presets therefore resolve to absolute
 * paths, and a custom folder picked through SAF
 * (ACTION_OPEN_DOCUMENT_TREE) is accepted only when its tree Uri translates
 * back to a real path on a mounted volume. Writing outside the app-specific
 * directories still requires all-files access on Android 11+, independent of
 * any SAF grant.
 */
public class DownloadLocations {
    private static final String TAG = DownloadLocations.class.getSimpleName();

    /* The single app-owned download folder; .nomedia lives in its root */
    public static final String FOLDER_NAME = "BitMellis Downloads";

    public enum Preset {
        INTERNAL_ROOT,
        INTERNAL_DOWNLOAD,
        SD_ROOT,
        SD_DOWNLOAD,
        CUSTOM
    }

    /* A mounted removable volume (SD card, USB drive) */
    public record Volume(String label, String rootPath) {
    }

    /*
     * Path of the preset folder (without creating it), or null if the
     * volume is not present/mounted (SD presets) or the preset is CUSTOM.
     */

    @Nullable
    public static String presetPath(@NonNull Context appContext, @NonNull Preset preset) {
        switch (preset) {
            case INTERNAL_ROOT:
                return new File(Environment.getExternalStorageDirectory(), FOLDER_NAME)
                        .getAbsolutePath();
            case INTERNAL_DOWNLOAD:
                return new File(Environment.getExternalStoragePublicDirectory(
                        Environment.DIRECTORY_DOWNLOADS), FOLDER_NAME)
                        .getAbsolutePath();
            case SD_ROOT: {
                Volume v = firstRemovableVolume(appContext);
                return (v == null ? null : new File(v.rootPath(), FOLDER_NAME).getAbsolutePath());
            }
            case SD_DOWNLOAD: {
                Volume v = firstRemovableVolume(appContext);
                return (v == null ? null : new File(new File(v.rootPath(), "Download"), FOLDER_NAME)
                        .getAbsolutePath());
            }
            default:
                return null;
        }
    }

    /*
     * Which preset the given absolute path is, CUSTOM for any other folder.
     * Comparison ignores trailing slashes.
     */

    @NonNull
    public static Preset match(@NonNull Context appContext, @Nullable String path) {
        String p = normalize(path);
        if (p != null) {
            for (Preset preset : new Preset[]{
                    Preset.INTERNAL_ROOT, Preset.INTERNAL_DOWNLOAD,
                    Preset.SD_ROOT, Preset.SD_DOWNLOAD}) {
                if (p.equals(normalize(presetPath(appContext, preset))))
                    return preset;
            }
        }

        return Preset.CUSTOM;
    }

    @Nullable
    private static String normalize(@Nullable String path) {
        if (TextUtils.isEmpty(path))
            return null;
        String p = path;
        while (p.length() > 1 && p.endsWith(File.separator))
            p = p.substring(0, p.length() - 1);

        return p;
    }

    /*
     * All mounted removable volumes (SD cards, USB drives). Empty when there
     * are none, so SD presets can be hidden.
     */

    @NonNull
    public static List<Volume> removableVolumes(@NonNull Context appContext) {
        List<Volume> out = new ArrayList<>();
        try {
            StorageManager sm = appContext.getSystemService(StorageManager.class);
            if (sm == null)
                return out;
            for (StorageVolume v : sm.getStorageVolumes()) {
                if (!v.isRemovable()
                        || !Environment.MEDIA_MOUNTED.equals(v.getState())
                        || v.getDirectory() == null)
                    continue;
                String label = v.getDescription(appContext);
                out.add(new Volume(
                        TextUtils.isEmpty(label) ? "SD card" : label,
                        v.getDirectory().getAbsolutePath()));
            }
        } catch (Exception e) {
            Log.w(TAG, "Unable to list storage volumes", e);
        }

        return out;
    }

    @Nullable
    private static Volume firstRemovableVolume(@NonNull Context appContext) {
        List<Volume> volumes = removableVolumes(appContext);

        return volumes.isEmpty() ? null : volumes.get(0);
    }

    /*
     * The default download folder: <internal storage>/Download/BitMellis
     * Downloads. Created on demand (like the old default Download dir), so
     * free-space checks and the first download have a real directory.
     * Returns null if the directory cannot be created.
     */

    @Nullable
    public static String defaultFolderPath(@NonNull Context appContext) {
        String path = presetPath(appContext, Preset.INTERNAL_DOWNLOAD);
        if (path == null)
            return null;
        File dir = new File(path);
        if (dir.isDirectory())
            return path;

        return dir.mkdirs() ? path : null;
    }

    /*
     * Free bytes on the volume backing the given path, or -1 when unknown
     * (e.g. the folder does not exist yet: its parent's numbers are used).
     */

    public static long usableBytes(@Nullable String path) {
        if (TextUtils.isEmpty(path))
            return -1;
        File f = new File(path);
        while (f != null && !f.exists())
            f = f.getParentFile();
        if (f == null)
            return -1;
        try {
            StatFs stat = new StatFs(f.getAbsolutePath());

            return stat.getAvailableBlocksLong() * stat.getBlockSizeLong();
        } catch (Exception e) {
            Log.w(TAG, "Unable to stat " + f, e);
            return -1;
        }
    }

    /*
     * Translates a SAF tree Uri (ACTION_OPEN_DOCUMENT_TREE result from the
     * external storage provider) into an absolute file-system path, or null
     * when the Uri belongs to another provider (cloud, documents home, ...).
     */

    @Nullable
    public static String treeUriToPath(@NonNull Context appContext, @NonNull Uri treeUri) {
        String docId;
        try {
            docId = DocumentsContract.getTreeDocumentId(treeUri);
        } catch (Exception e) {
            Log.w(TAG, "Not a tree Uri: " + treeUri, e);
            return null;
        }
        int colon = (docId == null ? -1 : docId.indexOf(':'));
        if (colon < 0)
            return null;

        String volumeId = docId.substring(0, colon);
        String relative = docId.substring(colon + 1);
        String root = null;
        if ("primary".equalsIgnoreCase(volumeId)) {
            root = Environment.getExternalStorageDirectory().getAbsolutePath();
        } else if (!"home".equalsIgnoreCase(volumeId)) {
            try {
                StorageManager sm = appContext.getSystemService(StorageManager.class);
                if (sm != null) {
                    for (StorageVolume v : sm.getStorageVolumes()) {
                        String uuid = v.getUuid();
                        if (uuid != null && uuid.equalsIgnoreCase(volumeId)
                                && v.getDirectory() != null) {
                            root = v.getDirectory().getAbsolutePath();
                            break;
                        }
                    }
                }
            } catch (Exception e) {
                Log.w(TAG, "Unable to list storage volumes", e);
            }
        }
        if (root == null)
            return null;

        return (TextUtils.isEmpty(relative) ?
                root :
                root + File.separator + relative);
    }

    /*
     * Builds a tree Uri usable as DocumentsContract.EXTRA_INITIAL_URI hint
     * for the given absolute path on the primary volume (best effort).
     */

    @Nullable
    public static Uri initialTreeUri(@NonNull Context appContext, @Nullable String path) {
        if (TextUtils.isEmpty(path))
            return null;
        String primaryRoot = Environment.getExternalStorageDirectory().getAbsolutePath();
        String volumeId = null;
        String relative = null;
        if (path.equals(primaryRoot)) {
            volumeId = "primary";
            relative = "";
        } else if (path.startsWith(primaryRoot + File.separator)) {
            volumeId = "primary";
            relative = path.substring(primaryRoot.length() + 1);
        } else {
            try {
                StorageManager sm = appContext.getSystemService(StorageManager.class);
                if (sm != null) {
                    for (StorageVolume v : sm.getStorageVolumes()) {
                        File dir = v.getDirectory();
                        if (dir == null || v.getUuid() == null)
                            continue;
                        String root = dir.getAbsolutePath();
                        if (path.startsWith(root + File.separator)) {
                            volumeId = v.getUuid();
                            relative = path.substring(root.length() + 1);
                            break;
                        }
                    }
                }
            } catch (Exception e) {
                Log.w(TAG, "Unable to list storage volumes", e);
            }
        }
        if (volumeId == null)
            return null;
        try {
            return DocumentsContract.buildTreeDocumentUri(
                    "com.android.externalstorage.documents",
                    volumeId + ":" + relative);
        } catch (Exception e) {
            Log.w(TAG, "Unable to build the initial tree Uri", e);
            return null;
        }
    }

    /*
     * True for the shared-storage root and top-level standard public dirs
     * (Download, DCIM, ...): MediaStore ignores .nomedia placed directly in
     * them on Android 11+, and hiding the user's whole Download folder is
     * never what the setting means. The marker therefore always goes into
     * our own subfolder, never into Download/ itself.
     */

    public static boolean isPublicStorageRoot(@NonNull String path) {
        String p = normalize(path);
        if (p == null)
            return true;
        /* Volume roots: /storage/emulated/0, /storage/XXXX-YYYY */
        if (p.matches("^/storage/[^/]+$"))
            return true;
        String primary = normalize(Environment.getExternalStorageDirectory().getAbsolutePath());
        if (p.equals(primary))
            return true;
        File parent = new File(p).getParentFile();

        return parent != null && normalize(parent.getAbsolutePath()).equals(primary);
    }

    public static String fileUriString(@NonNull String path) {
        return Uri.fromFile(new File(path)).toString();
    }

    /*
     * Absolute path of a file:// Uri, or null for other schemes.
     */

    @Nullable
    public static String pathOf(@Nullable Uri uri) {
        if (uri == null || uri.getPath() == null)
            return null;
        String scheme = uri.getScheme();

        return ("file".equals(scheme) ? uri.getPath() : null);
    }

    public static boolean samePath(@Nullable String a, @Nullable String b) {
        String na = normalize(a);
        String nb = normalize(b);

        return na != null && na.equals(nb);
    }
}
