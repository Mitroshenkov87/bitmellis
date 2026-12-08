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
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.fragment.app.Fragment
import com.mitroshenkov.bitmellis.R
import org.proninyaroslav.libretorrent.ui.shell.BitMellisTheme
import org.proninyaroslav.libretorrent.ui.shell.sites.SiteProfiles
import org.proninyaroslav.libretorrent.ui.shell.sites.SitesScreen

/**
 * Settings > Sites (fix14): the same Compose Sites screen as the Site tab's
 * "Sites" button (profile list, presets, add/edit/delete, packs, shortcuts).
 * Switching a profile here re-skins the app and loads its home page in the
 * Site tab; Settings stays open.
 */
class SitesSettingsFragment : Fragment() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SiteProfiles.ensureLoaded(requireContext().applicationContext)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = ComposeView(requireContext()).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        setContent {
            BitMellisTheme {
                SitesScreen(
                    inShell = false,
                    onClose = { activity?.onBackPressedDispatcher?.onBackPressed() },
                    onActivated = { profile ->
                        val ctx = context ?: return@SitesScreen
                        Toast.makeText(
                            ctx,
                            ctx.getString(
                                R.string.sites_switched,
                                profile?.name ?: ctx.getString(R.string.sites_default_name)
                            ),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                )
            }
        }
    }
}
