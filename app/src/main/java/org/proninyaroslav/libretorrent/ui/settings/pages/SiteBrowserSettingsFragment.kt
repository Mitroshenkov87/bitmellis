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
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import androidx.preference.SwitchPreferenceCompat
import kotlinx.coroutines.launch
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.mitroshenkov.bitmellis.R
import org.proninyaroslav.libretorrent.ui.settings.CustomPreferenceFragment
import org.proninyaroslav.libretorrent.ui.shell.BrowserStore
import org.proninyaroslav.libretorrent.ui.shell.ShellPreferences
import org.proninyaroslav.libretorrent.ui.shell.UBlockState
import org.proninyaroslav.libretorrent.ui.shell.tor.BridgeMode
import org.proninyaroslav.libretorrent.ui.shell.tor.TorBridges
import org.proninyaroslav.libretorrent.ui.shell.tor.TorManager
import org.proninyaroslav.libretorrent.ui.shell.tor.TorState
import org.proninyaroslav.libretorrent.ui.shell.tor.TorUi

/**
 * Settings > Site browser: home page (the shell's own pref, same as the
 * browser menu's "Home page" dialog), live uBlock Origin install state with
 * dashboard/retry (no on/off switch exists) and "Clear browsing
 * data" (GeckoView StorageController, behind a confirmation dialog).
 * fix17: Tor for the site browser only — switch, live status, New identity,
 * Bridges (None / obfs4 / Snowflake / custom lines); see TorManager.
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

        findPreference<Preference>(getString(R.string.pref_key_site_ublock))
            ?.setOnPreferenceClickListener {
                val state = BrowserStore.uBlockState.value
                val canOpen = state is UBlockState.Ready && state.optionsUrl != null
                BrowserStore.openUBlockDashboard(requireContext())
                if (canOpen) {
                    (activity as? org.proninyaroslav.libretorrent.ui.shell.MainShellActivity)?.showSite()
                }
                true
            }

        initTor()
    }

    private fun renderUBlock(state: UBlockState) {
        val summary = when (state) {
            UBlockState.Installing -> getString(R.string.pref_site_ublock_starting)
            is UBlockState.Ready -> getString(R.string.pref_site_ublock_active, state.version)
            is UBlockState.Failed -> getString(R.string.pref_site_ublock_failed)
        }
        findPreference<Preference>(getString(R.string.pref_key_site_ublock))?.summary = summary
    }

    private fun initTor() {
        val context = requireContext().applicationContext
        // Restored fragments are created before MainShellActivity.onCreate's
        // TorManager.init: load the persisted switch into the state holder here
        // too (idempotent), so switch, status and onion agree from the start.
        TorManager.init(context)
        findPreference<SwitchPreferenceCompat>(getString(R.string.pref_key_site_tor_enabled))?.let { p ->
            p.isChecked = TorManager.ui.value.enabled
            p.setOnPreferenceChangeListener { _, newValue ->
                TorManager.setEnabled(context, newValue == true)
                true
            }
        }
        findPreference<Preference>(getString(R.string.pref_key_site_tor_new_identity))
            ?.setOnPreferenceClickListener {
                TorManager.newIdentity(context)
                true
            }
        findPreference<Preference>(getString(R.string.pref_key_site_tor_bridges))?.let { p ->
            p.summary = bridgeLabel(TorManager.bridgeMode(context))
            p.setOnPreferenceClickListener {
                chooseBridges()
                true
            }
        }
    }

    private fun bridgeLabel(mode: BridgeMode): String = getString(
        when (mode) {
            BridgeMode.NONE -> R.string.tor_bridges_none
            BridgeMode.OBFS4 -> R.string.tor_bridges_obfs4
            BridgeMode.SNOWFLAKE -> R.string.tor_bridges_snowflake
            BridgeMode.CUSTOM -> R.string.tor_bridges_custom
        }
    )

    /**
     * The switch, the status row and New identity are all (re)bound from
     * [TorManager.ui] on every emission and every time the page is started
     * (repeatOnLifecycle re-collects), never from a cached preference value.
     */
    private fun renderTor(ui: TorUi) {
        findPreference<SwitchPreferenceCompat>(getString(R.string.pref_key_site_tor_enabled))
            ?.let { if (it.isChecked != ui.enabled) it.isChecked = ui.enabled }
        renderTorState(ui.phase)
        TorManager.logUi("settings", ui)
    }

    private fun renderTorState(state: TorState) {
        val status = when (state) {
            TorState.Off -> getString(R.string.tor_status_off)
            is TorState.Starting -> getString(R.string.tor_status_starting, state.progress)
            is TorState.Connected -> getString(R.string.tor_status_connected)
            is TorState.Error -> getString(R.string.tor_status_error, state.reason)
        }
        findPreference<Preference>(getString(R.string.pref_key_site_tor_status))?.summary = status
        findPreference<Preference>(getString(R.string.pref_key_site_tor_new_identity))?.isEnabled =
            state is TorState.Connected
    }

    private fun chooseBridges() {
        val context = requireContext().applicationContext
        val modes = BridgeMode.entries
        val current = modes.indexOf(TorManager.bridgeMode(context))
        MaterialAlertDialogBuilder(requireActivity())
            .setTitle(R.string.tor_bridges_title)
            .setSingleChoiceItems(modes.map { bridgeLabel(it) }.toTypedArray(), current) { dialog, which ->
                dialog.dismiss()
                val mode = modes[which]
                if (mode == BridgeMode.CUSTOM) {
                    editCustomBridges()
                } else if (which != current) {
                    applyBridges(mode, null)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun editCustomBridges() {
        val activity = requireActivity()
        val context = activity.applicationContext
        val pad = (20 * resources.displayMetrics.density).toInt()
        val input = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                    InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            isSingleLine = false
            minLines = 3
            maxLines = 8
            gravity = Gravity.TOP or Gravity.START
            setText(TorManager.customBridges(context))
        }
        val frame = FrameLayout(activity).apply {
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.tor_bridges_custom)
            .setMessage(R.string.tor_custom_bridges_msg)
            .setView(frame)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.ok, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val text = input.text?.toString().orEmpty()
                if (TorBridges.parseCustom(text) == null) {
                    input.error = getString(R.string.tor_custom_bridges_error)
                } else {
                    dialog.dismiss()
                    applyBridges(BridgeMode.CUSTOM, text.trim())
                }
            }
        }
        dialog.show()
    }

    private fun applyBridges(mode: BridgeMode, customText: String?) {
        val context = requireContext().applicationContext
        TorManager.setBridges(context, mode, customText)
        findPreference<Preference>(getString(R.string.pref_key_site_tor_bridges))?.summary =
            bridgeLabel(mode)
        if (TorManager.isEnabled(context)) {
            Toast.makeText(context, R.string.tor_bridges_restart_note, Toast.LENGTH_SHORT).show()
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
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { TorManager.ui.collect { renderTor(it) } }
                launch { BrowserStore.uBlockState.collect { renderUBlock(it) } }
            }
        }
    }
}
