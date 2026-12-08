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

/** Settings > Appearance: theme and language (stock appearance logic). */
public class ThemeSettingsFragment extends AppearanceSettingsFragment {
    @Override
    protected int preferencesResId() {
        return R.xml.pref_bm_appearance;
    }

    @Override
    protected int titleResId() {
        return R.string.settings_section_appearance;
    }
}
