/*
 * Copyright (C) 2016-2025 Yaroslav Pronin <proninyaroslav@mail.ru>
 * Copyright (C) 2026 Andrey Makoldin <avlaaak@gmail.com>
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

package org.proninyaroslav.libretorrent;

import android.content.Intent;
import com.mitroshenkov.bitmellis.R;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.IdRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.NavController;
import androidx.navigation.fragment.NavHostFragment;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.proninyaroslav.libretorrent.core.RepositoryHelper;
import org.proninyaroslav.libretorrent.core.settings.SettingsRepository;
import org.proninyaroslav.libretorrent.core.utils.Utils;
import com.mitroshenkov.bitmellis.databinding.DialogLinkifyTextBinding;
import org.proninyaroslav.libretorrent.receiver.NotificationReceiver;
import org.proninyaroslav.libretorrent.ui.NavBarFragment;
import org.proninyaroslav.libretorrent.ui.NavBarFragmentDirections;
import org.proninyaroslav.libretorrent.ui.PermissionDeniedDialog;
import org.proninyaroslav.libretorrent.ui.PermissionManager;
import org.proninyaroslav.libretorrent.ui.TvFocusHighlight;
import org.proninyaroslav.libretorrent.ui.TvNavigation;
import org.proninyaroslav.libretorrent.ui.base.ThemeActivity;
import org.proninyaroslav.libretorrent.ui.home.HomeViewModel;

public class MainActivity extends ThemeActivity {
    private static final String TAG = MainActivity.class.getSimpleName();
    /** Logcat tag for the torrent-intent route (shell -> MainActivity -> NavBarFragment). */
    public static final String INTENT_TAG = "BitMellisIntent";

    private static final String KEY_PERMISSION_DENIED_DIALOG_REQUEST = TAG + "_permission_denied";

    public static final String ACTION_ADD_TORRENT_SHORTCUT = "org.proninyaroslav.libretorrent.ADD_TORRENT_SHORTCUT";
    public static final String ACTION_OPEN_TORRENT_DETAILS = "org.proninyaroslav.libretorrent.ACTION_OPEN_TORRENT_DETAILS";
    public static final String KEY_TORRENT_ID = "torrent_id";

    private NavController navController;
    private HomeViewModel viewModel;
    private PermissionManager permissionManager;
    private SettingsRepository pref;
    private TvFocusHighlight tvFocusHighlight;

    @NonNull
    public NavController getRootNavController() {
        return navController;
    }

    /**
     * Content view used by {@link #onCreate}. Subclasses (e.g. the BitMellis shell)
     * may override to provide a layout that still contains {@code R.id.nav_host_fragment}.
     */
    protected int getContentViewLayout() {
        return R.layout.activity_main;
    }

    /**
     * Called first in the back-pressed chain (see NavBarFragment). Return true to
     * consume the back press, e.g. the shell's browser tab navigated back a page.
     */
    public boolean onBackPressedIntercept() {
        return false;
    }

    /**
     * Called when NavBarFragment's inner navigation destination changes.
     * No-op upstream; the BitMellis shell uses it to toggle its Downloads-section
     * actions (Feeds / Settings), which only make sense on the torrent list.
     */
    public void onInnerNavDestinationChanged(@IdRes int destinationId) {
    }

    /**
     * Called with the visible Settings detail destination, or 0 when only the
     * section list is visible. No-op outside the BitMellis shell.
     */
    public void onSettingsDestinationChanged(@IdRes int destinationId) {
    }

    /**
     * True if an outer shell provides the app's primary navigation (BitMellis
     * shell). LibreTorrent's own Torrents/RSS/Settings bar and rail are then
     * hidden in every size class; the torrent list offers Settings (top bar)
     * and RSS feeds (overflow menu) instead, and Settings/RSS show an up arrow.
     */
    public boolean hidesInnerNavigation() {
        return false;
    }

    @Nullable
    public NavBarFragment findNavBarFragment(@NonNull Fragment fragment) {
        var currentFragment = fragment;
        while (currentFragment != null) {
            if (currentFragment instanceof NavBarFragment navBar) {
                return navBar;
            } else {
                currentFragment = currentFragment.getParentFragment();
            }
        }
        return null;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        Utils.enableEdgeToEdge(this);

        var intentAction = getIntent().getAction();
        if (intentAction != null && intentAction.equals(NotificationReceiver.NOTIFY_ACTION_SHUTDOWN_APP)) {
            finish();
            return;
        }

        getSupportFragmentManager().setFragmentResultListener(
                KEY_PERMISSION_DENIED_DIALOG_REQUEST,
                this,
                (requestKey, result) -> {
                    var resultValue = (PermissionDeniedDialog.Result)
                            result.getSerializable(PermissionDeniedDialog.KEY_RESULT_VALUE);
                    if (resultValue != null) {
                        switch (resultValue) {
                            case RETRY -> permissionManager.requestPermissions();
                            case DENIED -> permissionManager.setDoNotAskStorage(true);
                        }
                    }
                }
        );

        ViewModelProvider provider = new ViewModelProvider(this);
        viewModel = provider.get(HomeViewModel.class);
        permissionManager = new PermissionManager(this, new PermissionManager.Callback() {
            @Override
            public void onStorageResult(boolean isGranted, boolean shouldRequestStoragePermission) {
                if (!isGranted && shouldRequestStoragePermission) {
                    var action = NavBarFragmentDirections
                            .actionPermissionDeniedDialog(KEY_PERMISSION_DENIED_DIALOG_REQUEST);
                    navController.navigate(action);
                }
            }

            @Override
            public void onNotificationResult(boolean isGranted, boolean shouldRequestNotificationPermission) {
                permissionManager.setDoNotAskNotifications(!isGranted);
                if (isGranted) {
                    viewModel.restartForegroundNotification();
                }
            }
        });
        pref = RepositoryHelper.getSettingsRepository(getApplicationContext());

        if (TvNavigation.isTelevision(this)) {
            getSupportFragmentManager().registerFragmentLifecycleCallbacks(
                    new FragmentManager.FragmentLifecycleCallbacks() {
                        @Override
                        public void onFragmentViewCreated(@NonNull FragmentManager fm,
                                                          @NonNull Fragment fragment,
                                                          @NonNull View view,
                                                          @Nullable Bundle state) {
                            TvNavigation.configureFocusContainers(view);
                        }
                    }, true);
        }
        setContentView(getContentViewLayout());
        if (TvNavigation.isTelevision(this)) {
            tvFocusHighlight = new TvFocusHighlight(getWindow().getDecorView());
        }

        showManageAllFilesWarningDialog();

        var fm = getSupportFragmentManager();
        var navHostFragment = (NavHostFragment) fm.findFragmentById(R.id.nav_host_fragment);
        if (navHostFragment != null) {
            navController = navHostFragment.getNavController();
        }

        var dest = navController.getCurrentDestination();
        var dialogExists = dest != null && dest.getId() == R.id.permissionDeniedDialog;
        if (!permissionManager.checkPermissions() && !dialogExists) {
            permissionManager.requestPermissions();
        }

        getOnBackPressedDispatcher().addCallback(new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (navController == null) {
                    return;
                }
                if (!navController.navigateUp()) {
                    finish();
                }
            }
        });
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);

        if (intent.getAction() != null
                && intent.getAction().equals(NotificationReceiver.NOTIFY_ACTION_SHUTDOWN_APP)) {
            finish();
            return;
        }

        setIntent(intent);
        Log.i(INTENT_TAG, "MainActivity.onNewIntent: action=" + intent.getAction()
                + " data=" + intent.getData() + " type=" + intent.getType());
        routeImplicitIntent();
    }

    /**
     * Routes the current {@link #getIntent()} (magnet / .torrent / feed VIEW or
     * SEND) to {@link NavBarFragment#handleImplicitIntent()}, which opens the
     * add-torrent / add-feed screen and then consumes the intent.
     * <p>
     * The root action to the add-torrent screen belongs to the navBarFragment
     * destination, so when another root destination is on top (an open
     * add-torrent screen, torrent details, a dialog) the root back stack is
     * popped to navBarFragment first; its view is then re-created and
     * NavBarFragment.onViewCreated() handles the pending intent. Likewise, if
     * the NavBarFragment view does not exist yet (cold start), onViewCreated()
     * picks the intent up later.
     */
    public void routeImplicitIntent() {
        if (!NavBarFragment.hasImplicitUri(getIntent())) {
            return;
        }
        if (navController == null) {
            Log.w(INTENT_TAG, "routeImplicitIntent: root NavController not ready; "
                    + "NavBarFragment.onViewCreated will handle the intent");
            return;
        }
        var dest = navController.getCurrentDestination();
        if (dest == null || dest.getId() != R.id.navBarFragment) {
            Log.i(INTENT_TAG, "routeImplicitIntent: root destination is "
                    + (dest == null ? "null" : getResources().getResourceEntryName(dest.getId()))
                    + ", popping back to navBarFragment");
            if (!navController.popBackStack(R.id.navBarFragment, false)) {
                Log.w(INTENT_TAG, "routeImplicitIntent: navBarFragment not in back stack");
                return;
            }
            // Fragment destination on top: NavBarFragment's view is re-created
            // by the pop -> onViewCreated -> handleImplicitIntent(), and it is
            // not among the added fragments yet (null below). Dialog on top:
            // NavBarFragment kept its view, so it is handled right below.
        }
        var navBarFragment = findRootNavBarFragment();
        if (navBarFragment == null || navBarFragment.getView() == null) {
            Log.i(INTENT_TAG, "routeImplicitIntent: NavBarFragment view not created yet; "
                    + "onViewCreated will handle the intent");
            return;
        }
        Log.i(INTENT_TAG, "routeImplicitIntent: -> NavBarFragment.handleImplicitIntent");
        navBarFragment.handleImplicitIntent();
    }

    @Nullable
    private NavBarFragment findRootNavBarFragment() {
        var navHostFragment = (NavHostFragment) getSupportFragmentManager()
                .findFragmentById(R.id.nav_host_fragment);
        if (navHostFragment == null) {
            Log.w(INTENT_TAG, "findRootNavBarFragment: no NavHostFragment");
            return null;
        }
        for (var fragment : navHostFragment.getChildFragmentManager().getFragments()) {
            if (fragment instanceof NavBarFragment navBarFragment) {
                return navBarFragment;
            }
        }
        return null;
    }

    @Override
    protected void onDestroy() {
        if (tvFocusHighlight != null) {
            tvFocusHighlight.dispose();
        }
        if (viewModel != null) {
            viewModel.requestStopEngine();
        }

        super.onDestroy();
    }

    public void showManageAllFilesWarningDialog() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R
                || Utils.hasManageExternalStoragePermission(getApplicationContext())
                || !pref.showManageAllFilesWarningDialog()) {
            return;
        }

        pref.showManageAllFilesWarningDialog(false);

        var binding = DialogLinkifyTextBinding.inflate(
                LayoutInflater.from(this),
                null,
                false
        );
        binding.message.append(getString(R.string.manage_all_files_warning_dialog_description));
        binding.message.append(Utils.getLineSeparator());
        binding.message.append(getString(R.string.project_page));
        new MaterialAlertDialogBuilder(this)
                .setIcon(R.drawable.ic_warning_24px)
                .setTitle(R.string.manage_all_files_warning_dialog_title)
                .setView(binding.getRoot())
                .setPositiveButton(R.string.ok, (dialog, which) -> dialog.dismiss())
                .show();
    }
}
