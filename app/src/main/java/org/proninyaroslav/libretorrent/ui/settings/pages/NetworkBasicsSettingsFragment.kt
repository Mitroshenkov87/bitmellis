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
import android.text.InputFilter
import android.view.View
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import androidx.preference.SwitchPreferenceCompat
import com.mitroshenkov.bitmellis.R
import org.proninyaroslav.libretorrent.core.InputFilterRange
import org.proninyaroslav.libretorrent.core.RepositoryHelper
import org.proninyaroslav.libretorrent.core.settings.SettingsRepository
import org.proninyaroslav.libretorrent.ui.settings.CustomPreferenceFragment

/**
 * Settings > Network: Wi-Fi only, speed limits, max active torrents (stock
 * keys, written through SettingsRepository exactly like the stock
 * Behavior/Limitations/Auto-manage screens) and the BitMellis seeding limits
 * (persistent ListPreferences, applied by TorrentEngine).
 */
class NetworkBasicsSettingsFragment : CustomPreferenceFragment(),
    Preference.OnPreferenceChangeListener {

    private lateinit var pref: SettingsRepository

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.pref_bm_network, rootKey)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pref = RepositoryHelper.getSettingsRepository(requireContext().applicationContext)

        findPreference<SwitchPreferenceCompat>(getString(R.string.pref_key_unmetered_connections_only))?.let {
            it.isChecked = pref.unmeteredConnectionsOnly()
            it.onPreferenceChangeListener = this
        }

        val speedFilter = arrayOf<InputFilter>(InputFilterRange.UNSIGNED_INT)
        findPreference<EditTextPreference>(getString(R.string.pref_key_max_download_speed))?.let {
            bindNumber(it, (pref.maxDownloadSpeedLimit() / 1024).toString(), speedFilter)
            it.dialogMessage = getString(R.string.speed_limit_dialog)
        }
        findPreference<EditTextPreference>(getString(R.string.pref_key_max_upload_speed))?.let {
            bindNumber(it, (pref.maxUploadSpeedLimit() / 1024).toString(), speedFilter)
            it.dialogMessage = getString(R.string.speed_limit_dialog)
        }

        val queueingFilter = arrayOf<InputFilter>(
            InputFilterRange.Builder().setMin(-1).setMax(Int.MAX_VALUE).build()
        )
        findPreference<EditTextPreference>(getString(R.string.pref_key_max_active_torrents))?.let {
            bindNumber(it, pref.maxActiveTorrents().toString(), queueingFilter)
            it.dialogMessage = getString(R.string.pref_max_active_torrents_queue_summary)
        }
    }

    private fun bindNumber(p: EditTextPreference, value: String, filters: Array<InputFilter>) {
        p.setOnBindEditTextListener { editText -> editText.filters = filters }
        p.summary = value
        p.text = value
        p.onPreferenceChangeListener = this
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.appBar.setTitle(R.string.settings_section_network)
    }

    override fun onPreferenceChange(preference: Preference, newValue: Any?): Boolean {
        when (preference.key) {
            getString(R.string.pref_key_unmetered_connections_only) ->
                pref.unmeteredConnectionsOnly(newValue as Boolean)

            getString(R.string.pref_key_max_download_speed) -> {
                val kib = (newValue as? String)?.toIntOrNull() ?: 0
                pref.maxDownloadSpeedLimit(kib * 1024)
                preference.summary = kib.toString()
            }

            getString(R.string.pref_key_max_upload_speed) -> {
                val kib = (newValue as? String)?.toIntOrNull() ?: 0
                pref.maxUploadSpeedLimit(kib * 1024)
                preference.summary = kib.toString()
            }

            getString(R.string.pref_key_max_active_torrents) -> {
                // Same parsing as the stock Auto-manage screen (empty -> 1).
                val value = (newValue as? String)?.toIntOrNull() ?: 1
                pref.maxActiveTorrents(value)
                preference.summary = value.toString()
            }
        }
        return true
    }
}
