/*
 * This file is part of BitMellis, a fork of LibreTorrent.
 *
 * BitMellis is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.proninyaroslav.libretorrent.ui.settings.pages;

import com.mitroshenkov.bitmellis.R;

/**
 * Settings > Downloads: download folder (presets + custom), the .nomedia
 * switch (stock storage logic) and the add screen's defaults for sequential
 * download / first-and-last pieces (persistent switches on the add screen's
 * own keys, so the add screen picks them up unchanged).
 */
public class DownloadsSettingsFragment extends StorageSettingsFragment {
    @Override
    protected int preferencesResId() {
        return R.xml.pref_downloads;
    }

    @Override
    protected int titleResId() {
        return R.string.settings_section_downloads;
    }
}
