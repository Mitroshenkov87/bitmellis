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

package org.proninyaroslav.libretorrent.ui.settings;

import android.content.Context;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.navigation.NavController;
import androidx.navigation.NavOptions;
import androidx.navigation.fragment.AbstractListDetailFragment;
import androidx.navigation.fragment.NavHostFragment;
import androidx.slidingpanelayout.widget.SlidingPaneLayout;

import com.mitroshenkov.bitmellis.R;
import com.mitroshenkov.bitmellis.databinding.FragmentSettingsHeaderBinding;
import org.proninyaroslav.libretorrent.MainActivity;

public class SettingsFragment extends AbstractListDetailFragment {
    private MainActivity activity;
    private NavHostFragment detailNavHostFragment;
    private NavController detailNavController;
    private final NavController.OnDestinationChangedListener detailDestinationListener =
            (controller, destination, arguments) -> notifyShellSettingsDestination();

    /*
     * BitMellis (fix17): a section to open once Settings is shown (the Site
     * tab's Tor menu opens Settings > Site browser). Main thread only.
     */
    @Nullable
    private static String pendingOpenKey;
    private static boolean pendingRoot;
    @Nullable
    private static java.lang.ref.WeakReference<SettingsFragment> resumed;

    public static void requestOpen(@NonNull String key) {
        pendingRoot = false;
        var live = resumed != null ? resumed.get() : null;
        if (live != null && live.isAdded()) {
            live.openPreference(key);
        } else {
            pendingOpenKey = key;
        }
    }

    public static void requestRoot() {
        var live = resumed != null ? resumed.get() : null;
        if (live != null && live.isAdded()) {
            live.showRoot();
        } else {
            pendingRoot = true;
            pendingOpenKey = null;
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        resumed = new java.lang.ref.WeakReference<>(this);
        var view = getView();
        if (view != null) {
            view.post(() -> {
                if (!isAdded()) {
                    return;
                }
                var controller = getDetailPaneNavHostFragment().getNavController();
                if (detailNavController != controller) {
                    if (detailNavController != null) {
                        detailNavController.removeOnDestinationChangedListener(detailDestinationListener);
                    }
                    detailNavController = controller;
                    detailNavController.addOnDestinationChangedListener(detailDestinationListener);
                }
                notifyShellSettingsDestination();
                if (pendingRoot) {
                    pendingRoot = false;
                    showRoot();
                }
                var key = pendingOpenKey;
                if (key != null) {
                    pendingOpenKey = null;
                    openPreference(key);
                }
            });
        }
    }

    @Override
    public void onPause() {
        if (resumed != null && resumed.get() == this) {
            resumed = null;
        }
        super.onPause();
    }

    @Override
    public void onAttach(@NonNull Context context) {
        super.onAttach(context);

        if (context instanceof MainActivity a) {
            activity = a;
        }
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        setSettingsHeaderListener();
    }

    private void setSettingsHeaderListener() {
        getChildFragmentManager().setFragmentResultListener(
                SettingsHeaderFragment.KEY_OPEN_REFERENCE_REQUEST,
                this,
                (requestKey, result) -> {
                    var key = result.getString(SettingsHeaderFragment.KEY_RESULT_PREFERENCE_KEY);
                    if (key != null) {
                        openPreference(key);
                    }
                }
        );
    }

    @NonNull
    @Override
    public View onCreateListPaneView(@NonNull LayoutInflater layoutInflater, @Nullable ViewGroup viewGroup, @Nullable Bundle bundle) {
        var binding = FragmentSettingsHeaderBinding.inflate(layoutInflater, viewGroup, false);
        return binding.getRoot();
    }

    @Override
    public void onListPaneViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onListPaneViewCreated(view, savedInstanceState);

        if (activity == null) {
            activity = (MainActivity) requireActivity();
        }

        getSlidingPaneLayout().setLockMode(SlidingPaneLayout.LOCK_MODE_LOCKED);
        getSlidingPaneLayout().addPanelSlideListener(new SlidingPaneLayout.PanelSlideListener() {
            @Override
            public void onPanelSlide(@NonNull View panel, float slideOffset) {
            }

            @Override
            public void onPanelOpened(@NonNull View panel) {
                notifyShellSettingsDestination();
            }

            @Override
            public void onPanelClosed(@NonNull View panel) {
                notifyShellSettingsDestination();
            }
        });
        view.post(this::notifyShellSettingsDestination);

        activity.getOnBackPressedDispatcher().addCallback(getViewLifecycleOwner(), onBackPressedCallback);
    }

    private void notifyShellSettingsDestination() {
        if (activity == null || detailNavController == null) {
            return;
        }
        var destinationId = 0;
        var pane = getSlidingPaneLayout();
        if (!pane.isSlideable() || pane.isOpen()) {
            var destination = detailNavController.getCurrentDestination();
            if (destination != null) {
                destinationId = destination.getId();
            }
        }
        activity.onSettingsDestinationChanged(destinationId);
    }

    private final OnBackPressedCallback onBackPressedCallback = new OnBackPressedCallback(true) {
        @Override
        public void handleOnBackPressed() {
            var detailsNavController = getDetailPaneNavHostFragment().getNavController();
            var prevEntry = detailsNavController.getPreviousBackStackEntry();
            var startDestId = detailsNavController.getGraph().getStartDestinationId();

            if (prevEntry == null || prevEntry.getDestination().getId() == startDestId) {
                if (getSlidingPaneLayout().isOpen() && getSlidingPaneLayout().isSlideable()) {
                    getSlidingPaneLayout().closePane();
                } else {
                    setEnabled(false);
                    activity.getOnBackPressedDispatcher().onBackPressed();
                }
            } else {
                detailsNavController.navigateUp();
            }
        }
    };

    @NonNull
    @Override
    public NavHostFragment onCreateDetailPaneNavHostFragment() {
        detailNavHostFragment = NavHostFragment.create(R.navigation.settings_two_pane_graph);
        return detailNavHostFragment;
    }

    private void showRoot() {
        var navController = getDetailPaneNavHostFragment().getNavController();
        navController.popBackStack(navController.getGraph().getStartDestinationId(), false);
        getSlidingPaneLayout().closePane();
        notifyShellSettingsDestination();
    }

    private void openPreference(String key) {
        var navController = getDetailPaneNavHostFragment().getNavController();
        var slidingPaneLayout = getSlidingPaneLayout();

        // BitMellis (fix13/fix14): seven top-level sections (Sites added in fix14); the stock screens are
        // sub-screens of Advanced (AdvancedSettingsFragment).
        int action;
        if (key.equals(getString(R.string.pref_key_downloads_settings))) {
            action = R.id.action_downloads_settings;
        } else if (key.equals(getString(R.string.pref_key_bm_network_settings))) {
            action = R.id.action_bm_network_settings;
        } else if (key.equals(getString(R.string.pref_key_player_settings))) {
            action = R.id.action_player_settings;
        } else if (key.equals(getString(R.string.pref_key_site_browser_settings))) {
            action = R.id.action_site_browser_settings;
        } else if (key.equals(getString(R.string.pref_key_sites_settings))) {
            action = R.id.action_sites_settings;
        } else if (key.equals(getString(R.string.pref_key_appearance_settings))) {
            action = R.id.action_theme_settings;
        } else if (key.equals(getString(R.string.pref_key_advanced_settings))) {
            action = R.id.action_advanced_settings;
        } else {
            throw new IllegalArgumentException("Unknown preference key: " + key);
        }

        // Clear back stack (down to the start destination, also nested
        // Advanced sub-screens)
        if (getDetailPaneNavHostFragment().getChildFragmentManager().getBackStackEntryCount() > 0) {
            navController.popBackStack(navController.getGraph().getStartDestinationId(), false);
        }

        var options = new NavOptions.Builder();
        setDetailsNavAnimation(options);
        navController.navigate(action, null, options.build());
        slidingPaneLayout.open();
    }

    private void setDetailsNavAnimation(NavOptions.Builder options) {
        var slidingPaneLayout = getSlidingPaneLayout();
        if (slidingPaneLayout.isOpen()) {
            options.setEnterAnim(R.anim.nav_slide_enter_anim)
                    .setExitAnim(R.anim.nav_fade_exit_anim);
        }
    }
}
