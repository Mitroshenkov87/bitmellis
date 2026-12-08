/*
 * Copyright (C) 2016-2025 Yaroslav Pronin <proninyaroslav@mail.ru>
 *
 * This file is part of LibreTorrent.
 *
 * LibreTorrent is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * LibreTorrent is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with LibreTorrent.  If not, see <http://www.gnu.org/licenses/>.
 */

package org.proninyaroslav.libretorrent.ui.settings.pages;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;
import android.view.View;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.Preference;
import androidx.preference.SwitchPreferenceCompat;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.snackbar.Snackbar;

import org.proninyaroslav.libretorrent.MainActivity;
import com.mitroshenkov.bitmellis.R;
import org.proninyaroslav.libretorrent.core.RepositoryHelper;
import org.proninyaroslav.libretorrent.core.exception.UnknownUriException;
import org.proninyaroslav.libretorrent.core.settings.SettingsRepository;
import org.proninyaroslav.libretorrent.core.system.DownloadLocations;
import org.proninyaroslav.libretorrent.core.system.FileSystemFacade;
import org.proninyaroslav.libretorrent.core.system.NomediaHelper;
import org.proninyaroslav.libretorrent.core.system.SystemFacadeHelper;
import org.proninyaroslav.libretorrent.core.utils.Utils;
import org.proninyaroslav.libretorrent.ui.NavBarFragment;
import org.proninyaroslav.libretorrent.ui.NavBarFragmentDirections;
import org.proninyaroslav.libretorrent.ui.filemanager.FileManagerConfig;
import org.proninyaroslav.libretorrent.ui.filemanager.FileManagerFragment;
import org.proninyaroslav.libretorrent.ui.settings.CustomPreferenceFragment;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;

public class StorageSettingsFragment extends CustomPreferenceFragment
        implements Preference.OnPreferenceChangeListener {
    private static final String TAG = StorageSettingsFragment.class.getSimpleName();

    private static final String KEY_CHOOSE_FOLDER_DIALOG_REQUEST = TAG + "_choose_folder_dialog";
    private static final String TAG_DIR_CHOOSER_BIND_PREF = "dir_chooser_bind_pref";

    private MainActivity activity;
    private SettingsRepository pref;
    private FileSystemFacade fs;
    /* Preference that is associated with the current dir selection dialog */
    private String dirChooserBindPref;
    private final CompositeDisposable disposables = new CompositeDisposable();

    /* Custom download folder through SAF (ACTION_OPEN_DOCUMENT_TREE) */
    private final ActivityResultLauncher<Uri> safTreeLauncher =
            registerForActivityResult(new ActivityResultContracts.OpenDocumentTree(),
                    this::onSafTreePicked);

    @Override
    public void onAttach(@NonNull Context context) {
        super.onAttach(context);

        if (context instanceof MainActivity a) {
            activity = a;
        }
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        binding.appBar.setTitle(titleResId());
    }

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        if (activity == null) {
            activity = (MainActivity) requireActivity();
        }

        if (savedInstanceState != null) {
            dirChooserBindPref = savedInstanceState.getString(TAG_DIR_CHOOSER_BIND_PREF);
        }

        var context = activity.getApplicationContext();
        fs = SystemFacadeHelper.getFileSystemFacade(context);
        pref = RepositoryHelper.getSettingsRepository(context);

        String keyDownloadLocation = getString(R.string.pref_key_download_location);
        Preference downloadLocation = findPreference(keyDownloadLocation);
        if (downloadLocation != null) {
            updateDownloadLocationSummary(downloadLocation);
            downloadLocation.setOnPreferenceClickListener((preference) -> {
                showDownloadLocationChooser(downloadLocation);

                return true;
            });
        }

        String keyHideDownloads = getString(R.string.pref_key_hide_downloads_from_gallery);
        SwitchPreferenceCompat hideDownloads = findPreference(keyHideDownloads);
        if (hideDownloads != null) {
            hideDownloads.setChecked(pref.hideDownloadsFromGallery());
            bindOnPreferenceChangeListener(hideDownloads);
        }

        String keyMoveAfterDownload = getString(R.string.pref_key_move_after_download);
        SwitchPreferenceCompat moveAfterDownload = findPreference(keyMoveAfterDownload);
        if (moveAfterDownload != null) {
            moveAfterDownload.setChecked(pref.moveAfterDownload());
            bindOnPreferenceChangeListener(moveAfterDownload);
        }

        String keyMoveAfterDownloadIn = getString(R.string.pref_key_move_after_download_in);
        Preference moveAfterDownloadIn = findPreference(keyMoveAfterDownloadIn);
        if (moveAfterDownloadIn != null) {
            String path = pref.moveAfterDownloadIn();
            if (path != null) {
                Uri uri = Uri.parse(path);
                try {
                    moveAfterDownloadIn.setSummary(fs.getDirPath(uri));
                } catch (UnknownUriException e) {
                    Log.e(TAG, Log.getStackTraceString(e));
                }
                moveAfterDownloadIn.setOnPreferenceClickListener((preference) -> {
                    dirChooserBindPref = getString(R.string.pref_key_move_after_download_in);
                    dirChooseDialog(uri);

                    return true;
                });
            }
        }

        String keySaveTorrentFiles = getString(R.string.pref_key_save_torrent_files);
        SwitchPreferenceCompat saveTorrentFiles = findPreference(keySaveTorrentFiles);
        if (saveTorrentFiles != null) {
            saveTorrentFiles.setChecked(pref.saveTorrentFiles());
            bindOnPreferenceChangeListener(saveTorrentFiles);
        }

        String keySaveTorrentFilesIn = getString(R.string.pref_key_save_torrent_files_in);
        Preference saveTorrentFilesIn = findPreference(keySaveTorrentFilesIn);
        if (saveTorrentFilesIn != null) {
            String path = pref.saveTorrentFilesIn();
            if (path != null) {
                Uri uri = Uri.parse(path);
                try {
                    saveTorrentFilesIn.setSummary(fs.getDirPath(uri));
                } catch (UnknownUriException e) {
                    Log.e(TAG, Log.getStackTraceString(e));
                }
                saveTorrentFilesIn.setOnPreferenceClickListener((preference) -> {
                    dirChooserBindPref = getString(R.string.pref_key_save_torrent_files_in);
                    dirChooseDialog(uri);

                    return true;
                });
            }
        }

        String keyWatchDir = getString(R.string.pref_key_watch_dir);
        SwitchPreferenceCompat watchDir = findPreference(keyWatchDir);
        if (watchDir != null) {
            watchDir.setChecked(pref.watchDir());
            bindOnPreferenceChangeListener(watchDir);
        }

        String keyDirToWatch = getString(R.string.pref_key_dir_to_watch);
        Preference dirToWatch = findPreference(keyDirToWatch);
        if (dirToWatch != null) {
            String path = pref.dirToWatch();
            if (path != null) {
                Uri uri = Uri.parse(path);
                try {
                    dirToWatch.setSummary(fs.getDirPath(uri));
                } catch (UnknownUriException e) {
                    Log.e(TAG, Log.getStackTraceString(e));
                }
                dirToWatch.setOnPreferenceClickListener((preference) -> {
                    dirChooserBindPref = getString(R.string.pref_key_dir_to_watch);
                    dirChooseDialog(uri);

                    return true;
                });
            }
        }

        String keyWatchDirDeleteFile = getString(R.string.pref_key_watch_dir_delete_file);
        SwitchPreferenceCompat watchDirDeleteFile = findPreference(keyWatchDirDeleteFile);
        if (watchDirDeleteFile != null) {
            watchDirDeleteFile.setChecked(pref.watchDirDeleteFile());
            bindOnPreferenceChangeListener(watchDirDeleteFile);
        }

        String keyPosixDiskIo = getString(R.string.pref_key_posix_disk_io);
        SwitchPreferenceCompat posixDiskIo = findPreference(keyPosixDiskIo);
        if (posixDiskIo != null) {
            posixDiskIo.setChecked(pref.posixDiskIo());
            bindOnPreferenceChangeListener(posixDiskIo);
        }

        var navBarFragment = activity.findNavBarFragment(this);
        if (navBarFragment != null) {
            setChooseFolderDialogListener(navBarFragment);
        }
    }

    @Override
    public void onResume() {
        super.onResume();

        /* All-files access may have been granted while away */
        Preference downloadLocation =
                findPreference(getString(R.string.pref_key_download_location));
        if (downloadLocation != null) {
            updateDownloadLocationSummary(downloadLocation);
        }
    }

    @Override
    public void onDestroy() {
        disposables.clear();
        super.onDestroy();
    }

    /*
     * Download location chooser
     */

    private String currentDownloadPath() {
        String path = pref.saveTorrentsIn();
        if (TextUtils.isEmpty(path))
            return null;
        Uri uri = Uri.parse(path);

        return DownloadLocations.pathOf(uri);
    }

    private void updateDownloadLocationSummary(@NonNull Preference preference) {
        if (!hasAllFilesAccess()) {
            preference.setSummary(R.string.pref_download_location_needs_access_summary);
            return;
        }
        String path = currentDownloadPath();
        if (path == null) {
            preference.setSummary(null);
            return;
        }
        preference.setSummary(downloadLocationLabel(path));
    }

    private CharSequence downloadLocationLabel(@NonNull String path) {
        long free = DownloadLocations.usableBytes(path);
        if (free < 0)
            return path;

        return path + " · " + getString(R.string.pref_download_location_free,
                android.text.format.Formatter.formatShortFileSize(activity, free));
    }

    private boolean hasAllFilesAccess() {
        return Environment.isExternalStorageManager();
    }

    private void showDownloadLocationChooser(@NonNull Preference preference) {
        /*
         * Every preset writes outside the app-specific directories, which
         * Android 11+ allows only with all-files access. The bundled
         * libtorrent has no SAF disk I/O, so a bare SAF grant cannot replace
         * it; without the access the chooser is disabled with an explanation
         * and a shortcut to the system grant screen (base flavor).
         */
        if (!hasAllFilesAccess()) {
            var builder = new MaterialAlertDialogBuilder(activity)
                    .setTitle(R.string.pref_download_location_title)
                    .setMessage(R.string.pref_download_location_needs_access)
                    .setNegativeButton(android.R.string.cancel, null);
            if (Utils.hasManageExternalStoragePermission(activity.getApplicationContext())) {
                builder.setPositiveButton(R.string.pref_download_location_grant, (d, w) -> {
                    try {
                        var uri = Uri.fromParts("package",
                                activity.getPackageName(), null);
                        startActivity(new Intent(
                                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
                                .setData(uri));
                    } catch (Exception e) {
                        Log.w(TAG, "Unable to open the all-files access screen", e);
                    }
                });
            }
            builder.show();
            return;
        }

        record Item(String label, String path, boolean isCustom) {
        }

        var context = activity.getApplicationContext();
        List<Item> items = new ArrayList<>();
        String internalRoot = DownloadLocations.presetPath(context,
                DownloadLocations.Preset.INTERNAL_ROOT);
        String internalDownload = DownloadLocations.presetPath(context,
                DownloadLocations.Preset.INTERNAL_DOWNLOAD);
        items.add(new Item(
                getString(R.string.pref_download_location_internal)
                        + " · " + DownloadLocations.FOLDER_NAME,
                internalRoot, false));
        items.add(new Item(
                getString(R.string.pref_download_location_internal)
                        + " · Download · " + DownloadLocations.FOLDER_NAME
                        + " (" + getString(R.string.pref_download_location_default_mark) + ")",
                internalDownload, false));
        List<DownloadLocations.Volume> volumes = DownloadLocations.removableVolumes(context);
        if (!volumes.isEmpty()) {
            String sdRoot = DownloadLocations.presetPath(context,
                    DownloadLocations.Preset.SD_ROOT);
            String sdDownload = DownloadLocations.presetPath(context,
                    DownloadLocations.Preset.SD_DOWNLOAD);
            String sdLabel = getString(R.string.pref_download_location_sd,
                    volumes.get(0).label());
            if (sdRoot != null)
                items.add(new Item(sdLabel + " · " + DownloadLocations.FOLDER_NAME,
                        sdRoot, false));
            if (sdDownload != null)
                items.add(new Item(sdLabel + " · Download · " + DownloadLocations.FOLDER_NAME,
                        sdDownload, false));
        }
        items.add(new Item(getString(R.string.pref_download_location_custom), null, true));

        String current = currentDownloadPath();
        CharSequence[] labels = new CharSequence[items.size()];
        int checked = items.size() - 1;
        for (int i = 0; i < items.size(); i++) {
            Item item = items.get(i);
            if (item.path() != null) {
                labels[i] = item.label() + "\n" + downloadLocationLabel(item.path());
                if (DownloadLocations.samePath(item.path(), current))
                    checked = i;
            } else {
                labels[i] = item.label();
                if (current != null
                        && DownloadLocations.match(context, current) == DownloadLocations.Preset.CUSTOM)
                    checked = i;
            }
        }

        var content = activity.getLayoutInflater().inflate(R.layout.dialog_download_location, null);
        android.widget.RadioGroup group = content.findViewById(R.id.download_location_list);
        final androidx.appcompat.app.AlertDialog[] dialogRef = new androidx.appcompat.app.AlertDialog[1];
        for (int i = 0; i < items.size(); i++) {
            var button = new android.widget.RadioButton(activity);
            button.setId(View.generateViewId());
            button.setText(labels[i]);
            button.setTextAppearance(R.style.TextAppearance_Material3_BodyLarge);
            button.setGravity(android.view.Gravity.CENTER_VERTICAL);
            button.setMinHeight(Utils.dpToPx(activity, 64));
            button.setPadding(0, Utils.dpToPx(activity, 8), 0, Utils.dpToPx(activity, 8));
            int index = i;
            button.setOnClickListener((v) -> {
                if (dialogRef[0] != null)
                    dialogRef[0].dismiss();
                Item item = items.get(index);
                if (item.isCustom())
                    pickCustomFolder();
                else if (item.path() != null)
                    applyDownloadFolder(preference, item.path());
            });
            group.addView(button, new android.widget.RadioGroup.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        group.check(group.getChildAt(checked).getId());
        dialogRef[0] = new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.pref_download_location_dialog_title)
                .setView(content)
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        dialogRef[0].setOnShowListener((d) -> content.post(() ->
                ((androidx.core.widget.NestedScrollView) content).scrollTo(0, 0)));
        dialogRef[0].show();
    }

    private void pickCustomFolder() {
        Uri initial = DownloadLocations.initialTreeUri(activity.getApplicationContext(),
                currentDownloadPath());
        try {
            safTreeLauncher.launch(initial);
        } catch (Exception e) {
            Log.w(TAG, "Unable to open the document tree picker", e);
        }
    }

    private void onSafTreePicked(@Nullable Uri treeUri) {
        if (treeUri == null)
            return;
        try {
            activity.getContentResolver().takePersistableUriPermission(treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                            | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (SecurityException e) {
            Log.w(TAG, "Unable to persist the tree permission", e);
        }
        String path = DownloadLocations.treeUriToPath(activity.getApplicationContext(), treeUri);
        if (path == null) {
            Snackbar.make(binding.coordinatorLayout,
                    R.string.pref_download_location_saf_unusable,
                    Snackbar.LENGTH_LONG).show();
            return;
        }
        Preference downloadLocation =
                findPreference(getString(R.string.pref_key_download_location));
        applyDownloadFolder(downloadLocation, path);
    }

    /*
     * Stores the new download folder and prepares it in the background:
     * creates the folder and, with the hide switch on, its .nomedia marker,
     * so both exist before the first payload file is written. Existing
     * torrents keep their paths; nothing is moved.
     */

    private void applyDownloadFolder(@Nullable Preference preference, @NonNull String path) {
        pref.saveTorrentsIn(Uri.fromFile(new File(path)).toString());
        if (preference != null)
            updateDownloadLocationSummary(preference);
        var appContext = activity.getApplicationContext();
        disposables.add(Completable.fromRunnable(() ->
                        NomediaHelper.prepareDownloadDir(appContext, pref, Uri.parse(pref.saveTorrentsIn())))
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(() -> {
                    if (preference != null)
                        updateDownloadLocationSummary(preference);
                }, (e) -> Log.w(TAG, "Unable to prepare the download folder", e)));
    }

    /*
     * .nomedia switch
     */

    private void applyHideDownloads(boolean hide) {
        var appContext = activity.getApplicationContext();
        disposables.add(Completable.fromRunnable(() -> {
                    if (hide) {
                        NomediaHelper.sync(appContext, pref);
                        String path = currentDownloadPath();
                        if (path != null)
                            NomediaHelper.purgeMediaStoreEntries(appContext, path);
                    } else {
                        NomediaHelper.removeCreated(appContext, pref);
                    }
                })
                .subscribeOn(Schedulers.io())
                .subscribe(() -> {
                }, (e) -> Log.w(TAG, "Unable to apply the .nomedia setting", e)));
    }

    private void setChooseFolderDialogListener(@NonNull NavBarFragment navBarFragment) {
        navBarFragment.getParentFragmentManager().setFragmentResultListener(
                KEY_CHOOSE_FOLDER_DIALOG_REQUEST,
                this,
                (requestKey, result) -> {
                    FileManagerFragment.Result resultValue = result.getParcelable(FileManagerFragment.KEY_RESULT);
                    if (resultValue == null || resultValue.config().showMode != FileManagerConfig.Mode.DIR_CHOOSER) {
                        return;
                    }
                    var uri = resultValue.uri();
                    if (uri == null) {
                        Snackbar.make(
                                activity,
                                binding.coordinatorLayout,
                                getString(R.string.error_select_folder),
                                Snackbar.LENGTH_SHORT
                        ).show();
                    } else {
                        Preference p = findPreference(dirChooserBindPref);
                        if (p == null) {
                            return;
                        }
                        if (dirChooserBindPref.equals(getString(R.string.pref_key_dir_to_watch))) {
                            pref.dirToWatch(uri.toString());
                        } else if (dirChooserBindPref.equals(getString(R.string.pref_key_move_after_download_in))) {
                            pref.moveAfterDownloadIn(uri.toString());
                        } else if (dirChooserBindPref.equals(getString(R.string.pref_key_save_torrent_files_in))) {
                            pref.saveTorrentFilesIn(uri.toString());
                        }
                        try {
                            p.setSummary(fs.getDirPath(uri));
                        } catch (UnknownUriException e) {
                            Log.e(TAG, Log.getStackTraceString(e));
                        }
                    }
                }
        );
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);

        outState.putString(TAG_DIR_CHOOSER_BIND_PREF, dirChooserBindPref);
    }

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
        setPreferencesFromResource(preferencesResId(), rootKey);
    }

    /*
     * BitMellis: the same stock logic serves two screens — Settings >
     * Downloads (folder, .nomedia, add-screen defaults; DownloadsSettingsFragment)
     * and Settings > Advanced > Storage and disk I/O (this class, pref_storage.xml).
     */
    protected int preferencesResId() {
        return R.xml.pref_storage;
    }

    protected int titleResId() {
        return R.string.pref_header_storage;
    }

    private void bindOnPreferenceChangeListener(Preference preference) {
        preference.setOnPreferenceChangeListener(this);
    }

    private void dirChooseDialog(Uri path) {
        String dirPath = null;
        if (path != null && Utils.isFileSystemPath(path)) {
            dirPath = path.getPath();
        }
        var config = new FileManagerConfig(
                dirPath,
                null,
                FileManagerConfig.Mode.DIR_CHOOSER
        );
        var action = NavBarFragmentDirections.actionOpenDirectoryDialog(
                config,
                KEY_CHOOSE_FOLDER_DIALOG_REQUEST
        );
        activity.getRootNavController().navigate(action);
    }

    @Override
    public boolean onPreferenceChange(Preference preference, Object newValue) {
        if (preference.getKey().equals(getString(R.string.pref_key_watch_dir))) {
            pref.watchDir((boolean) newValue);
        } else if (preference.getKey().equals(getString(R.string.pref_key_move_after_download))) {
            pref.moveAfterDownload((boolean) newValue);
        } else if (preference.getKey().equals(getString(R.string.pref_key_save_torrent_files))) {
            pref.saveTorrentFiles((boolean) newValue);
        } else if (preference.getKey().equals(getString(R.string.pref_key_hide_downloads_from_gallery))) {
            pref.hideDownloadsFromGallery((boolean) newValue);
            applyHideDownloads((boolean) newValue);
        } else if (preference.getKey().equals(getString(R.string.pref_key_watch_dir_delete_file))) {
            pref.watchDirDeleteFile((boolean) newValue);
        } else if (preference.getKey().equals(getString(R.string.pref_key_posix_disk_io))) {
            pref.posixDiskIo((boolean) newValue);
            Snackbar.make(
                    binding.coordinatorLayout,
                    R.string.apply_settings_after_reboot,
                    Snackbar.LENGTH_LONG
            ).show();
        }

        return true;
    }
}
