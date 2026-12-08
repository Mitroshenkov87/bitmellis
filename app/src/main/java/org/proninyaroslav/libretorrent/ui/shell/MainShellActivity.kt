/*
 * This file is part of BitMellis, a fork of LibreTorrent.
 *
 * BitMellis is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.proninyaroslav.libretorrent.ui.shell

import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteDefaults
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.NavHostFragment
import org.proninyaroslav.libretorrent.MainActivity
import com.mitroshenkov.bitmellis.R
import org.proninyaroslav.libretorrent.ui.NavBarFragment
import org.proninyaroslav.libretorrent.ui.settings.SettingsFragment
import org.proninyaroslav.libretorrent.ui.shell.tor.TorManager
import org.proninyaroslav.libretorrent.ui.shell.player.MiniPlayerBar
import org.proninyaroslav.libretorrent.ui.shell.player.PlayerController
import org.proninyaroslav.libretorrent.ui.shell.player.PlayerOverlay
import org.proninyaroslav.libretorrent.ui.shell.sites.ACTION_OPEN_SITE
import org.proninyaroslav.libretorrent.ui.shell.sites.EXTRA_PROFILE_ID
import org.proninyaroslav.libretorrent.ui.shell.sites.SiteProfiles
import org.proninyaroslav.libretorrent.ui.shell.sites.SitesScreen
import androidx.activity.compose.BackHandler
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class ShellTab { SITE, DOWNLOADS, LIBRARY, SETTINGS }

/**
 * BitMellis launcher activity: an adaptive Compose shell (Material 3
 * NavigationSuiteScaffold — bottom bar on compact width, navigation rail on
 * medium/expanded width) around LibreTorrent's original UI.
 *
 * Extends [MainActivity] and reuses its whole navigation host (root nav graph)
 * for the Downloads section, so the torrent list, add-torrent flow, settings
 * and all other existing screens work unchanged. The View-based content
 * (the nav host) is inflated by [getContentViewLayout]
 * and moved into a detached holder in `onCreate` (before the window attaches,
 * so no view is ever removed during a traversal); the scaffold's AndroidView
 * simply hosts that holder.
 *
 * Rotation recreates the activity (no configChanges): tabs, player and engine
 * live in app-wide singletons, the selected section is rememberSaveable, and
 * resource-qualified layouts (layout-sw600dp-land etc.) re-inflate correctly.
 */
class MainShellActivity : MainActivity(), BrowserActionHandler {

    // Hoisted from the shell composition (rememberSaveable); survives rotation.
    private var tabState: MutableState<ShellTab>? = null
    private val innerDestination = mutableIntStateOf(R.id.homeFragment)
    private val settingsDestination = mutableIntStateOf(0)
    private lateinit var contentHolder: FrameLayout
    private lateinit var navHostContainer: View
    // True while a torrent-flow intent is being handled: the first-run
    // home-page dialog must not cover the add-torrent screen.
    private val torrentIntentActive = mutableStateOf(false)
    // Sites screen over the Site tab (fix14), opened by the "Sites" button.
    private val sitesOpen = mutableStateOf(false)

    override fun getContentViewLayout(): Int = R.layout.activity_main_shell

    /**
     * The View-based content (nav host) lives in [contentHolder], which is
     * detached from the window until the Compose AndroidView attaches it (after
     * onResume). FragmentManager resolves fragment containers through
     * Activity.findViewById: a NavHostFragment restored after rotation /
     * process death creates its view in onStart, finds no container in the
     * window, and (being "restored") silently keeps its view unattached — the
     * Downloads section stays empty and the add-torrent screen never shows.
     * Fall back to the holder so the container is always found.
     */
    override fun <T : View?> findViewById(id: Int): T {
        val inWindow = super.findViewById<T>(id)
        if (inWindow != null || !::contentHolder.isInitialized) return inWindow
        return contentHolder.findViewById<T>(id)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val launchIntent = intent
        // Pinned site shortcut (fix14): handled once (not again on rotation /
        // relaunch from recents, which re-deliver the launch intent).
        var shortcutProfile: String? = null
        if (launchIntent?.action == ACTION_OPEN_SITE) {
            if (savedInstanceState == null &&
                (launchIntent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0
            ) {
                shortcutProfile = launchIntent.getStringExtra(EXTRA_PROFILE_ID)
            }
            intent = Intent(Intent.ACTION_MAIN)
        } else if (isImplicitTorrentIntent(launchIntent) && (savedInstanceState != null ||
                    (launchIntent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0)
        ) {
            // Re-creation (rotation, process restore) or relaunch from recents
            // re-delivers the original launch intent; it was already consumed.
            Log.i(INTENT_TAG, "MainShellActivity.onCreate: dropping already-consumed " +
                    "intent action=${launchIntent.action} (restored=${savedInstanceState != null})")
            intent = Intent(Intent.ACTION_MAIN)
        } else if (isTorrentFlowIntent(launchIntent)) {
            Log.i(INTENT_TAG, "MainShellActivity.onCreate: cold start with torrent intent " +
                    "action=${launchIntent.action} data=${launchIntent.data?.scheme} type=${launchIntent.type}")
        }
        super.onCreate(savedInstanceState)
        if (isFinishing) return

        BrowserStore.actionHandler = this
        // fix17: site-browser Tor starts with the app UI if its switch is on
        // (idempotent; not from Application.onCreate, so boot / background
        // process starts never launch Tor).
        TorManager.init(applicationContext)
        SiteProfiles.ensureLoaded(applicationContext)
        if (shortcutProfile != null && SiteProfiles.find(shortcutProfile) != null &&
            SiteProfiles.activeId != shortcutProfile
        ) {
            // Activate before the first tab exists, so it opens the profile's home.
            Log.i(SiteProfiles.TAG, "shortcut: profile_id=$shortcutProfile")
            if (BrowserStore.tabs.isEmpty()) {
                BrowserStore.ensureTab(applicationContext)
            }
            SiteProfiles.activate(applicationContext, shortcutProfile)
        } else if (shortcutProfile != null) {
            Log.i(SiteProfiles.TAG, "shortcut: profile_id=$shortcutProfile (already active or unknown)")
        }
        BrowserStore.ensureTab(applicationContext)
        sitesOpen.value = savedInstanceState?.getBoolean(KEY_SITES_OPEN) == true

        val contentHost = findViewById<View>(R.id.shell_content_host)
        navHostContainer = findViewById(R.id.nav_host_fragment)
        val shellRoot = findViewById<ComposeView>(R.id.shell_root)
        val playerOverlay = findViewById<ComposeView>(R.id.player_overlay)

        // Move the View-based content into a detached holder now, while the
        // window is not attached yet (onCreate runs long before the first
        // traversal, so this removeView is a plain children-array edit).
        // It must NOT happen from the Compose AndroidView factory below:
        // initial composition runs in ComposeView.onAttachedToWindow, i.e.
        // inside the first dispatchAttachedToWindow. Removing a sibling then
        // leaves a null slot in the parent's mChildren for its cached-count
        // loop -> NPE on child.getVisibility().
        contentHolder = FrameLayout(this)
        (contentHost.parent as? ViewGroup)?.removeView(contentHost)
        contentHolder.addView(contentHost)

        // A torrent-flow intent (magnet/.torrent VIEW or SEND, e.g. from adb or
        // another app) opens the add-torrent flow on the Downloads section.
        // Decide here, before the nav host is ready: NavBarFragment routes the
        // intent (handleImplicitIntent) once its view is created and then
        // clears it with setIntent(new Intent()), so getIntent() is blank from
        // the first frame on.
        val startInDownloads = isTorrentFlowIntent(intent)
        torrentIntentActive.value = startInDownloads ||
                savedInstanceState?.getBoolean(KEY_TORRENT_INTENT_ACTIVE) == true

        shellRoot.setContent {
            BitMellisTheme {
                val tab = rememberSaveable {
                    mutableStateOf(if (startInDownloads) ShellTab.DOWNLOADS else ShellTab.SITE)
                }
                tabState = tab
                // Composition runs after updateSectionVisibility() below, when
                // tabState was still null (treated as Site); apply the real
                // section now so a torrent-intent cold start doesn't land on
                // an empty Downloads section.
                SideEffect { updateSectionVisibility() }
                ShellScaffold(
                    selected = tab.value,
                    highlighted = highlightedTab(innerDestination.intValue, settingsDestination.intValue),
                    onSelect = ::selectShellTab,
                    contentHolder = contentHolder,
                    onPlay = ::onLibraryPlay,
                    sitesOpen = sitesOpen.value,
                    onSites = { open ->
                        if (open) openSitesSettings() else sitesOpen.value = false
                    }
                )
                FirstRunHomePageDialog(suppressed = torrentIntentActive.value)
            }
        }
        playerOverlay.setContent {
            BitMellisTheme {
                Box(modifier = Modifier.exposeTestTags()) {
                    PlayerOverlay()
                }
            }
        }
        updateSectionVisibility()

        // LibreTorrent's inner Torrents/RSS/Settings bar (compact) and rail
        // (sw600dp-land / large-port) are hidden by NavBarFragment because
        // hidesInnerNavigation() is true: the shell suite is the only
        // navigation. Settings is the fourth shell tab (also offered by gear
        // buttons); RSS stays in the Downloads overflow menu.

        // Runs only when NavBarFragment's own callback is not active; the common
        // path goes through onBackPressedIntercept() below.
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (onBackPressedIntercept()) return
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
                isEnabled = true
            }
        })

        // Back on the expanded player must minimise it, whatever is on screen
        // behind it. Fragment callbacks (torrent details, settings, add screen)
        // are registered after the shell's (and again after every rotation)
        // and never ask onBackPressedIntercept(), so on a phone Back used to
        // pop the details screen while the full-screen player stayed open.
        // The dispatcher calls the newest enabled callback first, so this one
        // is re-added on top each time the player expands and on every resume.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                snapshotFlow { PlayerController.hasMedia && PlayerController.isExpanded }
                    .collect { expanded ->
                        playerBackCallback.isEnabled = expanded
                        if (expanded) {
                            playerBackCallback.remove()
                            onBackPressedDispatcher.addCallback(this@MainShellActivity, playerBackCallback)
                        }
                    }
            }
        }
    }

    private val playerBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            Log.i("PlayerController", "back: minimise expanded player (shell)")
            PlayerController.minimise()
            isEnabled = false
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_TORRENT_INTENT_ACTIVE, torrentIntentActive.value)
        outState.putBoolean(KEY_SITES_OPEN, sitesOpen.value)
    }

    override fun onBackPressedIntercept(): Boolean {
        if (PlayerController.hasMedia && PlayerController.isExpanded) {
            PlayerController.minimise()
            return true
        }
        if (currentTab() == ShellTab.SITE && sitesOpen.value) {
            sitesOpen.value = false
            return true
        }
        return currentTab() == ShellTab.SITE && BrowserStore.goBack()
    }

    override fun onNewIntent(intent: Intent) {
        if (intent.action == ACTION_OPEN_SITE) {
            // Pinned site shortcut while the app runs: Site tab, that profile.
            val id = intent.getStringExtra(EXTRA_PROFILE_ID)
            Log.i(SiteProfiles.TAG, "shortcut (running): profile_id=$id")
            if (PlayerController.hasMedia && PlayerController.isExpanded) {
                PlayerController.minimise()
            }
            sitesOpen.value = false
            selectShellTab(ShellTab.SITE)
            if (id != null && SiteProfiles.find(id) != null) {
                SiteProfiles.activate(applicationContext, id)
            }
            setIntent(Intent(Intent.ACTION_MAIN))
            return
        }
        val torrentFlow = isTorrentFlowIntent(intent)
        Log.i(INTENT_TAG, "MainShellActivity.onNewIntent: action=${intent.action} " +
                "data=${intent.data?.scheme} type=${intent.type} torrentFlow=$torrentFlow")
        if (torrentFlow) {
            // Show the Downloads section (it hosts the add-torrent screen),
            // get the player and the first-run dialog out of the way. Done
            // before routing so the nav host is visible when it navigates.
            torrentIntentActive.value = true
            if (PlayerController.hasMedia && PlayerController.isExpanded) {
                PlayerController.minimise()
            }
            selectShellTab(ShellTab.DOWNLOADS)
        }
        // MainActivity.onNewIntent: setIntent(intent) + routeImplicitIntent()
        // -> NavBarFragment.handleImplicitIntent() -> root action_add_torrent,
        // which consumes the intent (setIntent(new Intent())).
        super.onNewIntent(intent)
    }

    /** VIEW/SEND with a URI payload — the intents handleImplicitIntent consumes. */
    private fun isImplicitTorrentIntent(intent: Intent?): Boolean =
        (intent?.action == Intent.ACTION_VIEW || intent?.action == Intent.ACTION_SEND) &&
                NavBarFragment.hasImplicitUri(intent)

    /**
     * True for intents that belong on the Downloads section: VIEW with a
     * data URI (magnet:, file://, content://, http(s) .torrent) or SEND with
     * text/stream extra — the same intents NavBarFragment.handleImplicitIntent
     * handles, e.g. `adb shell am start -a android.intent.action.VIEW
     * -d <magnet:...> -n <pkg>/.ui.shell.MainShellActivity` — plus the
     * app-internal actions that open the torrent list (add-torrent shortcut,
     * open torrent details from the finished-notification).
     */
    private fun isTorrentFlowIntent(intent: Intent?): Boolean {
        intent ?: return false
        return when (intent.action) {
            Intent.ACTION_VIEW -> intent.data != null
            Intent.ACTION_SEND ->
                intent.hasExtra(Intent.EXTRA_TEXT) || intent.hasExtra(Intent.EXTRA_STREAM)
            MainActivity.ACTION_ADD_TORRENT_SHORTCUT,
            MainActivity.ACTION_OPEN_TORRENT_DETAILS -> true
            else -> false
        }
    }

    override fun hidesInnerNavigation(): Boolean = true

    override fun onInnerNavDestinationChanged(destinationId: Int) {
        val leavingSettings = innerDestination.intValue == R.id.settings_nav ||
                innerDestination.intValue == R.id.settingsFragment
        innerDestination.intValue = destinationId
        if (destinationId != R.id.settingsFragment && destinationId != R.id.settings_nav) {
            settingsDestination.intValue = 0
            if (leavingSettings && currentTab() == ShellTab.SETTINGS &&
                destinationId == R.id.homeFragment
            ) {
                tabState?.value = ShellTab.DOWNLOADS
            }
        }
    }

    override fun onSettingsDestinationChanged(destinationId: Int) {
        settingsDestination.intValue = destinationId
    }

    /** Plays a torrent stream URL (local stream server) in the in-app player. */
    fun playStreamUrl(url: String, mediaTitle: String) {
        PlayerController.play(this, Uri.parse(url), mediaTitle)
    }

    override fun onDestroy() {
        if (isFinishing) {
            PlayerController.release()
        }
        if (BrowserStore.actionHandler === this) {
            BrowserStore.actionHandler = null
        }
        super.onDestroy()
    }

    private fun currentTab(): ShellTab = tabState?.value ?: ShellTab.SITE

    private fun highlightedTab(innerDestinationId: Int, settingsDestinationId: Int): ShellTab {
        if (currentTab() != ShellTab.DOWNLOADS) return currentTab()
        return if (innerDestinationId == R.id.settingsFragment ||
            innerDestinationId == R.id.settings_nav || settingsDestinationId != 0
        ) {
            ShellTab.SETTINGS
        } else {
            ShellTab.DOWNLOADS
        }
    }

    fun openSettings() {
        sitesOpen.value = false
        tabState?.value = ShellTab.SETTINGS
        updateSectionVisibility()
        SettingsFragment.requestRoot()
        findCurrentNavBarFragment()?.navigateTo(R.id.settings_nav)
    }

    private fun openSettingsPage(key: String) {
        sitesOpen.value = false
        tabState?.value = ShellTab.SETTINGS
        updateSectionVisibility()
        SettingsFragment.requestOpen(key)
        findCurrentNavBarFragment()?.navigateTo(R.id.settings_nav)
    }

    fun openTorSettings() = openSettingsPage(getString(R.string.pref_key_site_browser_settings))

    private fun openSitesSettings() = openSettingsPage(getString(R.string.pref_key_sites_settings))

    fun showSite() = selectShellTab(ShellTab.SITE)

    private fun selectShellTab(tab: ShellTab) {
        sitesOpen.value = false
        if (tab == ShellTab.SETTINGS) {
            openSettings()
            return
        }
        if (tab == ShellTab.DOWNLOADS) {
            findCurrentNavBarFragment()?.popToStart()
        }
        tabState?.value = tab
        updateSectionVisibility()
    }

    private fun updateSectionVisibility() {
        if (!::navHostContainer.isInitialized) return
        val showViews = currentTab() == ShellTab.DOWNLOADS || currentTab() == ShellTab.SETTINGS
        navHostContainer.visibility = if (showViews) View.VISIBLE else View.GONE
    }

    override fun onMagnetLink(uri: Uri) {
        handUriToTorrentFlow(uri, null)
    }

    override fun onTorrentFile(file: File) {
        val uri = FileProvider.getUriForFile(this, "$packageName.provider", file)
        handUriToTorrentFlow(uri, "application/x-bittorrent")
    }

    override fun onUnsupportedDownload(name: String) {
        Toast.makeText(
            this,
            getString(R.string.shell_download_unsupported, name),
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun onLibraryPlay(file: LibraryFile) {
        PlayerController.play(this, file.uri, file.fileName)
    }

    /**
     * Hands a magnet link or torrent file to LibreTorrent's add-torrent flow,
     * exactly like an external VIEW intent would (see NavBarFragment.handleImplicitIntent).
     */
    private fun handUriToTorrentFlow(uri: Uri, mimeType: String?) {
        val intent = Intent(Intent.ACTION_VIEW, uri)
        if (mimeType != null) intent.setDataAndType(uri, mimeType)
        Log.i(INTENT_TAG, "MainShellActivity: browser hands ${uri.scheme} URI to the add flow")
        setIntent(intent)
        try {
            // Show the Downloads section so the user sees the add-torrent flow.
            selectShellTab(ShellTab.DOWNLOADS)
            routeImplicitIntent()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to open add-torrent flow for $uri", e)
            Toast.makeText(this, R.string.shell_add_torrent_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun findCurrentNavBarFragment(): NavBarFragment? {
        val navHost = supportFragmentManager
            .findFragmentById(R.id.nav_host_fragment) as? NavHostFragment ?: return null
        return navHost.childFragmentManager.fragments
            .filterIsInstance<NavBarFragment>()
            .firstOrNull()
    }

    companion object {
        private const val TAG = "MainShellActivity"
        private const val INTENT_TAG = MainActivity.INTENT_TAG
        private const val KEY_TORRENT_INTENT_ACTIVE = "bitmellis_torrent_intent_active"
        private const val KEY_SITES_OPEN = "bitmellis_sites_open"
    }
}

/**
 * Adaptive shell: Material 3 [NavigationSuiteScaffold] picks a bottom
 * navigation bar on compact width and a navigation rail on medium/expanded
 * width (default [androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffoldDefaults]
 * behaviour). The mini-player strip sits at the bottom of the content area:
 * directly above the bottom bar on compact, next to the rail on larger widths.
 */
@Composable
private fun ShellScaffold(
    selected: ShellTab,
    highlighted: ShellTab,
    onSelect: (ShellTab) -> Unit,
    contentHolder: FrameLayout,
    onPlay: (LibraryFile) -> Unit,
    sitesOpen: Boolean,
    onSites: (Boolean) -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val configuration = LocalConfiguration.current
    val compactLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE &&
            configuration.smallestScreenWidthDp < 600
    if (compactLandscape) {
        Column(modifier = Modifier.fillMaxSize().background(cs.background).exposeTestTags()) {
            ShellContent(
                selected = selected,
                contentHolder = contentHolder,
                onPlay = onPlay,
                sitesOpen = sitesOpen,
                onSites = onSites,
                modifier = Modifier.weight(1f).windowInsetsPadding(
                    WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)
                )
            )
            CompactLandscapeNavigation(highlighted = highlighted, onSelect = onSelect)
        }
        return
    }

    val navColors = NavigationSuiteDefaults.itemColors(
        navigationBarItemColors = NavigationBarItemDefaults.colors(
            selectedIconColor = cs.onPrimary,
            selectedTextColor = cs.primary,
            indicatorColor = cs.primary
        ),
        navigationRailItemColors = NavigationRailItemDefaults.colors(
            selectedIconColor = cs.onPrimary,
            selectedTextColor = cs.primary,
            indicatorColor = cs.primary
        ),
        navigationDrawerItemColors = NavigationDrawerItemDefaults.colors(
            selectedContainerColor = cs.primary,
            selectedIconColor = cs.onPrimary,
            selectedTextColor = cs.onPrimary
        )
    )
    NavigationSuiteScaffold(
        modifier = Modifier.exposeTestTags(),
        navigationSuiteItems = {
            item(
                selected = highlighted == ShellTab.SITE,
                onClick = { onSelect(ShellTab.SITE) },
                icon = { Icon(Icons.Filled.Public, contentDescription = null) },
                label = { Text(stringResource(R.string.shell_tab_site)) },
                colors = navColors,
                modifier = Modifier.testTag("shell_nav_site")
            )
            item(
                selected = highlighted == ShellTab.DOWNLOADS,
                onClick = { onSelect(ShellTab.DOWNLOADS) },
                icon = { Icon(Icons.Filled.Download, contentDescription = null) },
                label = { Text(stringResource(R.string.shell_tab_downloads)) },
                colors = navColors,
                modifier = Modifier.testTag("shell_nav_downloads")
            )
            item(
                selected = highlighted == ShellTab.LIBRARY,
                onClick = { onSelect(ShellTab.LIBRARY) },
                icon = { Icon(Icons.Filled.VideoLibrary, contentDescription = null) },
                label = { Text(stringResource(R.string.shell_tab_library)) },
                colors = navColors,
                modifier = Modifier.testTag("shell_nav_library")
            )
            item(
                selected = highlighted == ShellTab.SETTINGS,
                onClick = { onSelect(ShellTab.SETTINGS) },
                icon = {
                    Icon(painterResource(R.drawable.ic_settings_24px), contentDescription = null)
                },
                label = { Text(stringResource(R.string.settings)) },
                colors = navColors,
                modifier = Modifier.testTag("shell_nav_settings")
            )
        }
    ) {
        ShellContent(
            selected = selected,
            contentHolder = contentHolder,
            onPlay = onPlay,
            sitesOpen = sitesOpen,
            onSites = onSites
        )
    }
}

@Composable
private fun ShellContent(
    selected: ShellTab,
    contentHolder: FrameLayout,
    onPlay: (LibraryFile) -> Unit,
    sitesOpen: Boolean,
    onSites: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxSize()) {
        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
            AndroidView(
                factory = { contentHolder },
                modifier = Modifier.fillMaxSize()
            )
            when (selected) {
                ShellTab.SITE -> if (sitesOpen) {
                    BackHandler { onSites(false) }
                    SitesScreen(
                        inShell = true,
                        onClose = { onSites(false) },
                        onActivated = { onSites(false) }
                    )
                } else {
                    BrowserScreen(onOpenSites = { onSites(true) })
                }
                ShellTab.LIBRARY -> LibraryScreen(onPlay = onPlay)
                ShellTab.DOWNLOADS, ShellTab.SETTINGS -> Unit
            }
        }
        MiniPlayerBar()
    }
}

@Composable
private fun CompactLandscapeNavigation(highlighted: ShellTab, onSelect: (ShellTab) -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth().windowInsetsPadding(
            WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)
        ),
        color = MaterialTheme.colorScheme.surfaceContainer
    ) {
        Row(modifier = Modifier.fillMaxWidth().height(52.dp)) {
            CompactNavigationItem(
                tab = ShellTab.SITE,
                highlighted = highlighted,
                onSelect = onSelect,
                icon = { tint ->
                    Icon(Icons.Filled.Public, null, tint = tint, modifier = Modifier.size(22.dp))
                },
                label = R.string.shell_tab_site,
                tag = "shell_nav_site",
                modifier = Modifier.weight(1f)
            )
            CompactNavigationItem(
                tab = ShellTab.DOWNLOADS,
                highlighted = highlighted,
                onSelect = onSelect,
                icon = { tint ->
                    Icon(Icons.Filled.Download, null, tint = tint, modifier = Modifier.size(22.dp))
                },
                label = R.string.shell_tab_downloads,
                tag = "shell_nav_downloads",
                modifier = Modifier.weight(1f)
            )
            CompactNavigationItem(
                tab = ShellTab.LIBRARY,
                highlighted = highlighted,
                onSelect = onSelect,
                icon = { tint ->
                    Icon(Icons.Filled.VideoLibrary, null, tint = tint, modifier = Modifier.size(22.dp))
                },
                label = R.string.shell_tab_library,
                tag = "shell_nav_library",
                modifier = Modifier.weight(1f)
            )
            CompactNavigationItem(
                tab = ShellTab.SETTINGS,
                highlighted = highlighted,
                onSelect = onSelect,
                icon = { tint ->
                    Icon(
                        painterResource(R.drawable.ic_settings_24px),
                        null,
                        tint = tint,
                        modifier = Modifier.size(22.dp)
                    )
                },
                label = R.string.settings,
                tag = "shell_nav_settings",
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun CompactNavigationItem(
    tab: ShellTab,
    highlighted: ShellTab,
    onSelect: (ShellTab) -> Unit,
    icon: @Composable (Color) -> Unit,
    label: Int,
    tag: String,
    modifier: Modifier = Modifier
) {
    val selected = tab == highlighted
    val cs = MaterialTheme.colorScheme
    val contentColor = if (selected) cs.onPrimary else cs.onSurfaceVariant
    Row(
        modifier = modifier
            .height(52.dp)
            .testTag(tag)
            .selectable(selected = selected, role = Role.Tab) { onSelect(tab) }
            .padding(horizontal = 2.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(24.dp))
                .background(if (selected) cs.primary else Color.Transparent)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            icon(contentColor)
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = stringResource(label),
                color = contentColor,
                maxLines = 1,
                style = MaterialTheme.typography.labelSmall
            )
        }
    }
}

/**
 * One-time first-launch dialog ("Choose a home page", URL field + Skip).
 * Shown until the user saves or skips it; the choice is stored in
 * [ShellPreferences]. Saving a non-empty URL also navigates the current tab
 * there (it was showing the built-in start page).
 */
@Composable
private fun FirstRunHomePageDialog(suppressed: Boolean) {
    val context = LocalContext.current
    // Read the "already shown" flag off the main thread (SharedPreferences'
    // first load is disk I/O); null until known, nothing is shown meanwhile.
    var visible by rememberSaveable { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(Unit) {
        if (visible == null) {
            visible = withContext(Dispatchers.IO) {
                !ShellPreferences.homePagePromptShown(context)
            }
        }
    }
    // A torrent intent (cold start or onNewIntent) opens the add-torrent
    // screen; the dialog must not cover it. It is not marked as shown, so it
    // appears on a later normal launch.
    if (visible != true || suppressed) return
    HomePageDialog(
        firstRun = true,
        initialUrl = ShellPreferences.homePage(context),
        currentPageUrl = null,
        onSave = { input ->
            ShellPreferences.setHomePage(context, input)
            ShellPreferences.setHomePagePromptShown(context)
            visible = false
            if (input.isNotBlank()) {
                BrowserStore.currentTab?.session?.loadUri(BrowserStore.homeUrl(context))
            }
        },
        onDismiss = {
            ShellPreferences.setHomePagePromptShown(context)
            visible = false
        }
    )
}

/**
 * Exposes Compose test tags as uiautomator resource-ids (the emulator smoke
 * test selects shell_nav_*, player_overlay, home_page_skip, ... by tag).
 * Applied at the root of every composition / dialog window.
 */
@OptIn(ExperimentalComposeUiApi::class)
internal fun Modifier.exposeTestTags(): Modifier = semantics { testTagsAsResourceId = true }
