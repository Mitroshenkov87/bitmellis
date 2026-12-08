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
import android.widget.Toast
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.mitroshenkov.bitmellis.R
import org.proninyaroslav.libretorrent.ui.settings.CustomPreferenceFragment
import org.proninyaroslav.libretorrent.ui.shell.BrowserStore
import org.proninyaroslav.libretorrent.ui.shell.ShellPreferences

/**
 * Settings > Site browser: home page (the shell's own pref, same as the
 * browser menu's "Home page" dialog), uBlock Origin info (bundled built-in
 * extension, always active; no on/off switch exists) and "Clear browsing
 * data" (GeckoView StorageController, behind a confirmation dialog).
 */
class SiteBrowserSettingsFragment : CustomPreferenceFragment() {
    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.pref_bm_site_browser, rootKey)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val context = requireContext().applicationContext

        findPreference<EditTextPreference>(getString(R.string.pref_key_site_home_page))?.let { p ->
            val current = ShellPreferences.homePage(context)
            p.text = current
            p.summary = current.ifBlank { getString(R.string.pref_site_home_page_builtin) }
            p.setOnPreferenceChangeListener { preference, newValue ->
                val input = newValue as? String ?: ""
                ShellPreferences.setHomePage(context, input)
                val stored = ShellPreferences.homePage(context)
                (preference as EditTextPreference).text = stored
                preference.summary =
                    stored.ifBlank { getString(R.string.pref_site_home_page_builtin) }
                false // text already set to the normalised value
            }
        }

        findPreference<Preference>(getString(R.string.pref_key_site_clear_data))
            ?.setOnPreferenceClickListener {
                confirmClearData()
                true
            }
    }

    private fun confirmClearData() {
        MaterialAlertDialogBuilder(requireActivity())
            .setTitle(R.string.pref_site_clear_data_dialog_title)
            .setMessage(R.string.pref_site_clear_data_dialog_msg)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.pref_site_clear_data_confirm) { _, _ ->
                val app = requireContext().applicationContext
                BrowserStore.clearBrowsingData(app) { ok ->
                    Toast.makeText(
                        app,
                        if (ok) R.string.pref_site_clear_data_done
                        else R.string.pref_site_clear_data_failed,
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            .show()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.appBar.setTitle(R.string.settings_section_site_browser)
    }
}
