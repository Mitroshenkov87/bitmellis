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
import androidx.navigation.NavOptions
import androidx.navigation.fragment.NavHostFragment
import androidx.preference.Preference
import com.mitroshenkov.bitmellis.R
import org.proninyaroslav.libretorrent.ui.settings.CustomPreferenceFragment

/**
 * Settings > Advanced: the stock LibreTorrent screens, unchanged (same
 * fragments, XML, keys and SettingsRepository wiring), as sub-screens of the
 * settings detail navigation graph (global actions).
 */
class AdvancedSettingsFragment : CustomPreferenceFragment() {
    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.pref_bm_advanced, rootKey)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        bind(R.string.pref_key_adv_storage, R.id.action_storage_settings)
        bind(R.string.pref_key_adv_connection, R.id.action_network_settings)
        bind(R.string.pref_key_adv_limits, R.id.action_limitation_settings)
        bind(R.string.pref_key_adv_streaming, R.id.action_streaming_settings)
        bind(R.string.pref_key_adv_behavior, R.id.action_behavior_settings)
        bind(R.string.pref_key_adv_notifications, R.id.action_appearance_settings)
        bind(R.string.pref_key_adv_scheduling, R.id.action_scheduling_settings)
        bind(R.string.pref_key_adv_feed, R.id.action_feed_settings)
    }

    private fun bind(keyRes: Int, actionId: Int) {
        findPreference<Preference>(getString(keyRes))?.setOnPreferenceClickListener {
            val options = NavOptions.Builder()
                .setEnterAnim(R.anim.nav_slide_enter_anim)
                .setExitAnim(R.anim.nav_fade_exit_anim)
                .setPopEnterAnim(R.anim.nav_fade_enter_anim)
                .setPopExitAnim(R.anim.nav_slide_exit_anim)
                .build()
            NavHostFragment.findNavController(this).navigate(actionId, null, options)
            true
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.appBar.setTitle(R.string.settings_section_advanced)
    }
}
