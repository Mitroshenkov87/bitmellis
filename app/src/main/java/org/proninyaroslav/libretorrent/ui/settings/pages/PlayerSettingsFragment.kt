/*
 * This file is part of BitMellis, a fork of LibreTorrent.
 *
 * BitMellis is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.proninyaroslav.libretorrent.ui.settings.pages

import android.os.Bundle
import android.view.View
import com.mitroshenkov.bitmellis.R
import org.proninyaroslav.libretorrent.ui.settings.CustomPreferenceFragment

/**
 * Settings > Player: auto-hide delay, seek step, default audio language.
 * Persistent ListPreferences (default SharedPreferences) read by
 * PlayerController through BitMellisPrefs on every play / overlay show.
 */
class PlayerSettingsFragment : CustomPreferenceFragment() {
    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.pref_bm_player, rootKey)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.appBar.setTitle(R.string.settings_section_player)
    }
}
