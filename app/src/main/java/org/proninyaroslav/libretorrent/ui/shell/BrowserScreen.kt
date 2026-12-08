/*
 * This file is part of BitMellis, a fork of LibreTorrent.
 *
 * BitMellis is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.proninyaroslav.libretorrent.ui.shell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import org.mozilla.geckoview.GeckoView
import androidx.compose.foundation.border
import androidx.compose.material.icons.filled.GridView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import org.proninyaroslav.libretorrent.ui.shell.sites.PresetSuggestions
import org.proninyaroslav.libretorrent.ui.shell.sites.SiteIconImage
import org.proninyaroslav.libretorrent.ui.shell.sites.SiteProfiles
import org.proninyaroslav.libretorrent.ui.shell.tor.GeckoTorProxy
import org.proninyaroslav.libretorrent.ui.shell.tor.TorManager
import org.proninyaroslav.libretorrent.ui.shell.tor.TorState
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.TextButton
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import com.mitroshenkov.bitmellis.R

/**
 * Site section: tab strip (with the "Sites" button), navigation toolbar with
 * the active site's icon and the address bar (preset suggestions while
 * typing), and the GeckoView. [onOpenSites] opens the Sites screen.
 */
@Composable
fun BrowserScreen(onOpenSites: () -> Unit = {}) {
    val context = LocalContext.current
    var showHomePageDialog by remember { mutableStateOf(false) }

    // Status bar on top plus display cutout / system bars on the sides (phone
    // landscape puts the camera cutout at the left or right edge). Insets
    // already consumed by the shell's navigation rail are not applied twice.
    Column(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(
                WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
            )
    ) {
        TabStrip(onOpenSites = onOpenSites)
        BrowserToolbar(onHomePageSettings = { showHomePageDialog = true })
        Box(modifier = Modifier.fillMaxSize().weight(1f)) {
            GeckoContainer(modifier = Modifier.fillMaxSize())
            TorWaitOverlay()
        }
    }

    if (showHomePageDialog) {
        HomePageDialog(
            firstRun = false,
            initialUrl = ShellPreferences.homePage(context),
            currentPageUrl = BrowserStore.currentTab?.url
                ?.takeIf { !BrowserStore.isStartPage(it) },
            onSave = { input ->
                ShellPreferences.setHomePage(context, input)
                showHomePageDialog = false
            },
            onDismiss = { showHomePageDialog = false }
        )
    }
}

@Composable
private fun TabStrip(onOpenSites: () -> Unit) {
    val context = LocalContext.current
    Row(
        modifier = Modifier.fillMaxWidth().height(TabStripHeight),
        verticalAlignment = Alignment.CenterVertically
    ) {
    // Site profiles (fix14): opens the Sites screen; tinted with the accent.
    IconButton(
        onClick = onOpenSites,
        modifier = Modifier.padding(start = ToolbarHorizontalPadding).testTag("browser_sites_button")
    ) {
        Icon(
            Icons.Filled.GridView,
            contentDescription = stringResource(R.string.sites_open),
            tint = MaterialTheme.colorScheme.primary
        )
    }
    LazyRow(
        modifier = Modifier.weight(1f).height(TabStripHeight),
        contentPadding = PaddingValues(horizontal = ToolbarHorizontalPadding),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        itemsIndexed(BrowserStore.tabs, key = { _, tab -> tab.session.hashCode() }) { index, tab ->
            val selected = index == BrowserStore.currentIndex
            Surface(
                onClick = { BrowserStore.selectTab(index) },
                color = if (selected) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surface
                },
                contentColor = if (selected) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                border = if (selected) {
                    androidx.compose.foundation.BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
                } else {
                    null
                },
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.testTag(if (selected) "browser_tab_selected" else "browser_tab")
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(start = 12.dp, end = 4.dp)
                ) {
                    Text(
                        text = tab.title.ifBlank { tab.url },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.widthIn(max = 140.dp)
                    )
                    IconButton(
                        onClick = { BrowserStore.closeTab(index) },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = stringResource(R.string.shell_browser_close_tab)
                        )
                    }
                }
            }
        }
        item {
            IconButton(onClick = { BrowserStore.newTab(context) }) {
                Icon(
                    Icons.Filled.Add,
                    contentDescription = stringResource(R.string.shell_browser_new_tab)
                )
            }
        }
    }
    }
}

@Composable
private fun BrowserToolbar(onHomePageSettings: () -> Unit) {
    val context = LocalContext.current
    val tab = BrowserStore.currentTab
    val focusManager = LocalFocusManager.current
    // Text typed into the address bar (null = not typing): preset suggestions.
    var typed by remember { mutableStateOf<String?>(null) }
    val activeProfile = SiteProfiles.activeProfile()
    val showReload = LocalConfiguration.current.screenWidthDp >= 400
    Column {
        // Fixed height: the 48dp icon buttons and the 48dp address field share
        // one vertical centre in every orientation / size class.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(ToolbarHeight)
                .padding(horizontal = ToolbarHorizontalPadding),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = { tab?.session?.goBack() },
                enabled = tab?.canGoBack == true
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.shell_browser_back)
                )
            }
            IconButton(
                onClick = { tab?.session?.goForward() },
                enabled = tab?.canGoForward == true
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowForward,
                    contentDescription = stringResource(R.string.shell_browser_forward)
                )
            }
            if (activeProfile != null) {
                // Active site profile: its icon in an accent frame.
                SiteIconImage(
                    profile = activeProfile,
                    size = 30.dp,
                    modifier = Modifier
                        .padding(start = 4.dp)
                        .border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(6.dp))
                        .semantics { contentDescription = context.getString(R.string.sites_site_icon) }
                        .testTag("browser_site_icon")
                )
            }
            AddressBar(
                tab,
                onTyping = { typed = it },
                modifier = Modifier.weight(1f)
            )
            TorIndicator()
            if (showReload) {
                IconButton(onClick = { tab?.session?.reload() }) {
                    Icon(
                        Icons.Filled.Refresh,
                        contentDescription = stringResource(R.string.shell_browser_reload)
                    )
                }
            }
            IconButton(
                onClick = { context.findShellActivity()?.openSettings() },
                modifier = Modifier.testTag("browser_settings_button")
            ) {
                Icon(
                    painterResource(R.drawable.ic_settings_24px),
                    contentDescription = stringResource(R.string.settings),
                    tint = MaterialTheme.colorScheme.primary
                )
            }
            Box {
                var menuExpanded by remember { mutableStateOf(false) }
                IconButton(onClick = { menuExpanded = true }) {
                    Icon(
                        Icons.Filled.MoreVert,
                        contentDescription = stringResource(R.string.shell_browser_menu)
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false }
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.settings)) },
                        onClick = {
                            menuExpanded = false
                            context.findShellActivity()?.openSettings()
                        },
                        modifier = Modifier.testTag("browser_menu_settings")
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.shell_browser_home)) },
                        onClick = {
                            menuExpanded = false
                            tab?.session?.loadUri(BrowserStore.homeUrl(context))
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.shell_browser_home_page)) },
                        onClick = {
                            menuExpanded = false
                            onHomePageSettings()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.shell_browser_ublock)) },
                        onClick = {
                            menuExpanded = false
                            BrowserStore.openUBlockDashboard(context)
                        },
                        modifier = Modifier.testTag("browser_menu_ublock")
                    )
                }
            }
        }
        typed?.let { q ->
            PresetSuggestions(
                query = q,
                onPick = { p ->
                    typed = null
                    focusManager.clearFocus()
                    tab?.session?.loadUri(p.homeUrl)
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp)
            )
        }
        if (tab?.loading == true) {
            LinearProgressIndicator(
                progress = { tab.progress / 100f },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

/**
 * Editable address bar: shows the current page URL (empty on the built-in
 * start page), Enter/Go loads the input — see [BrowserStore.normalizeAddress]
 * for how non-URL text becomes a DuckDuckGo search.
 */
@Composable
private fun AddressBar(
    tab: BrowserTab?,
    onTyping: (String?) -> Unit,
    modifier: Modifier = Modifier
) {
    val focusManager = LocalFocusManager.current
    var text by remember { mutableStateOf("") }
    var focused by remember { mutableStateOf(false) }
    // Follow the loaded page, but never clobber the field while the user types.
    val pageUrl = tab?.url?.takeUnless { BrowserStore.isStartPage(it) }.orEmpty()
    LaunchedEffect(pageUrl) {
        if (!focused) text = pageUrl
    }
    val textColor = MaterialTheme.colorScheme.onSurface
    // BasicTextField: a Material TextField has a 56dp minimum height and an
    // underline, which made the address bar taller than (and offset from)
    // the 48dp toolbar buttons. This is a 48dp pill with the same centre.
    BasicTextField(
        value = text,
        onValueChange = {
            text = it
            onTyping(it.takeIf { focused && it != pageUrl })
        },
        modifier = modifier
            .padding(horizontal = 4.dp)
            .height(48.dp)
            .onFocusChanged {
                focused = it.isFocused
                if (!it.isFocused) onTyping(null)
            }
            .testTag("browser_address_bar"),
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyMedium.copy(color = textColor),
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        decorationBox = { innerTextField ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        MaterialTheme.colorScheme.surfaceContainerHighest,
                        RoundedCornerShape(24.dp)
                    )
                    .border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(24.dp))
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                if (text.isEmpty()) {
                    Text(
                        text = stringResource(R.string.shell_browser_address_hint),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                innerTextField()
            }
        },
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Uri,
            imeAction = ImeAction.Go
        ),
        keyboardActions = KeyboardActions(
            onGo = {
                onTyping(null)
                BrowserStore.normalizeAddress(text)?.let { tab?.session?.loadUri(it) }
                focusManager.clearFocus()
            }
        )
    )
}

private val TabStripHeight = 48.dp
private val ToolbarHeight = 56.dp
private val ToolbarHorizontalPadding = 4.dp

@Composable
private fun GeckoContainer(modifier: Modifier = Modifier) {
    val tab = BrowserStore.currentTab
    AndroidView(
        modifier = modifier,
        factory = { context -> GeckoView(context) },
        update = { view ->
            val session = tab?.session
            if (view.session !== session) {
                view.releaseSession()
                if (session != null) {
                    view.setSession(session)
                }
            }
        },
        onRelease = { view -> view.releaseSession() }
    )
}

// ---- fix17: Tor (site browser only) ----

private val TorHoney = Color(0xFFF2A91E)
private val TorCyan = Color(0xFF22E5FF)
private val TorMagenta = Color(0xFFFF2E88)

internal fun Context.findShellActivity(): MainShellActivity? {
    var c: Context? = this
    while (c != null) {
        if (c is MainShellActivity) return c
        c = (c as? ContextWrapper)?.baseContext
    }
    return null
}

@Composable
private fun torStatusText(state: TorState): String = when (state) {
    TorState.Off -> stringResource(R.string.tor_status_off)
    is TorState.Starting -> stringResource(R.string.tor_status_starting, state.progress)
    is TorState.Connected -> stringResource(R.string.tor_status_connected)
    is TorState.Error -> stringResource(R.string.tor_status_error, state.reason)
}

/**
 * Onion in the toolbar, only while "Open sites through Tor" is on: honey and
 * pulsing while bootstrapping, solid cyan when connected, magenta on error.
 * Tap: status, New identity, Tor settings.
 */
@Composable
private fun TorIndicator() {
    // Same holder as the Settings switch/status (TorManager.ui), collected
    // lifecycle-aware; visible iff the switch is on (phase != Off).
    val ui by TorManager.ui.collectAsStateWithLifecycle()
    val shown = ui.enabled || ui.phase !is TorState.Off
    LaunchedEffect(ui) {
        TorManager.logUi("toolbar", ui, "indicator=${if (shown) "shown" else "hidden"}")
    }
    if (!shown) return
    val context = LocalContext.current
    val state = ui.phase
    var menu by remember { mutableStateOf(false) }
    val pulse = rememberInfiniteTransition(label = "torPulse")
    val pulseAlpha by pulse.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(700), RepeatMode.Reverse),
        label = "torPulseAlpha"
    )
    val (tint, alpha) = when (state) {
        is TorState.Connected -> TorCyan to 1f
        is TorState.Error -> TorMagenta to 1f
        else -> TorHoney to pulseAlpha
    }
    val description = stringResource(R.string.tor_active)
    Box {
        IconButton(
            onClick = { menu = true },
            modifier = Modifier.size(40.dp).testTag("browser_tor_indicator")
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_bm_onion),
                contentDescription = description,
                tint = tint,
                modifier = Modifier.size(22.dp).alpha(alpha)
            )
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            Text(
                text = torStatusText(state),
                style = MaterialTheme.typography.labelLarge,
                color = tint,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
            )
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text(stringResource(R.string.tor_new_identity)) },
                enabled = state is TorState.Connected,
                onClick = {
                    menu = false
                    TorManager.newIdentity(context)
                }
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.tor_settings)) },
                onClick = {
                    menu = false
                    context.findShellActivity()?.openTorSettings()
                }
            )
        }
    }
}

/**
 * While Tor is on but routing is not ready, the page area shows this instead
 * of letting anything load directly (BrowserStore also refuses the loads).
 */
@Composable
private fun TorWaitOverlay() {
    val ui by TorManager.ui.collectAsStateWithLifecycle()
    val enabled = ui.enabled
    val state = ui.phase
    // appliedMode is snapshot state; reading canLoad subscribes to it.
    val ready = !enabled || GeckoTorProxy.canLoad
    if (ready) return
    val context = LocalContext.current
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .testTag("browser_tor_wait"),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(32.dp).widthIn(max = 420.dp)
        ) {
            val s = state
            Icon(
                painter = painterResource(R.drawable.ic_bm_onion),
                contentDescription = null,
                tint = if (s is TorState.Error) TorMagenta else TorHoney,
                modifier = Modifier.size(56.dp)
            )
            Spacer(Modifier.height(16.dp))
            val title = when (s) {
                is TorState.Starting -> stringResource(R.string.tor_connecting, s.progress)
                is TorState.Error -> stringResource(R.string.tor_error_overlay, s.reason)
                is TorState.Connected -> stringResource(R.string.tor_waiting_browser)
                TorState.Off -> stringResource(R.string.tor_connecting, 0)
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = if (s is TorState.Error) TorMagenta else TorHoney,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(12.dp))
            if (s !is TorState.Error) {
                val progress = (s as? TorState.Starting)?.progress ?: if (s is TorState.Connected) 100 else 0
                LinearProgressIndicator(
                    progress = { progress / 100f },
                    color = TorHoney,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(12.dp))
            }
            Text(
                text = stringResource(R.string.tor_connecting_note),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { context.findShellActivity()?.openTorSettings() }) {
                    Text(stringResource(R.string.tor_settings), color = TorCyan)
                }
                if (s is TorState.Error) {
                    TextButton(onClick = { TorManager.setEnabled(context, false) }) {
                        Text(stringResource(R.string.tor_turn_off), color = TorHoney)
                    }
                }
            }
        }
    }
}
