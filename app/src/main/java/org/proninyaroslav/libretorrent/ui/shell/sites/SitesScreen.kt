/*
 * This file is part of BitMellis, a fork of LibreTorrent.
 *
 * BitMellis is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.proninyaroslav.libretorrent.ui.shell.sites

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AddToHomeScreen
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.mitroshenkov.bitmellis.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.proninyaroslav.libretorrent.ui.shell.BrowserStore
import org.proninyaroslav.libretorrent.ui.shell.ShellPreferences
import org.proninyaroslav.libretorrent.ui.shell.exposeTestTags

/** Intent action of pinned site shortcuts (extra [EXTRA_PROFILE_ID]). */
const val ACTION_OPEN_SITE = "com.mitroshenkov.bitmellis.action.OPEN_SITE"
const val EXTRA_PROFILE_ID = "profile_id"
private const val SHELL_ACTIVITY = "org.proninyaroslav.libretorrent.ui.shell.MainShellActivity"

/**
 * The Sites screen: default profile, own sites (rows with Add to home
 * screen / Edit / Delete) and the built-in presets as tiles (adaptive grid:
 * 3 columns on a phone in portrait, more on tablets / landscape).
 * Used by Settings > Sites ([inShell] false) and by the Site tab's "Sites"
 * button ([inShell] true: back arrow, [onClose]).
 * [onActivated] runs after a profile was switched (null = default).
 */
@Composable
fun SitesScreen(
    inShell: Boolean,
    onClose: () -> Unit,
    onActivated: (SiteProfile?) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showAdd by rememberSaveable { mutableStateOf(false) }
    var editId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteId by rememberSaveable { mutableStateOf<String?>(null) }
    var menuOpen by remember { mutableStateOf(false) }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val own = SiteProfiles.profiles.toList()
        val app = context.applicationContext
        scope.launch {
            val msg = try {
                withContext(Dispatchers.IO) {
                    SitePacks.write(app, uri, SitePacks.buildPack(app, own))
                }
                app.getString(R.string.sites_exported, own.size)
            } catch (e: Exception) {
                app.getString(R.string.sites_export_failed, e.message ?: e.javaClass.simpleName)
            }
            Toast.makeText(app, msg, Toast.LENGTH_SHORT).show()
        }
    }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val app = context.applicationContext
        scope.launch {
            val msg = try {
                val entries = withContext(Dispatchers.IO) { SitePacks.read(app, uri) }
                val added = SitePacks.merge(app, entries)
                app.getString(R.string.sites_imported, added, entries.size - added)
            } catch (e: Exception) {
                app.getString(R.string.sites_import_failed, e.message ?: e.javaClass.simpleName)
            }
            Toast.makeText(app, msg, Toast.LENGTH_LONG).show()
        }
    }

    fun activate(profile: SiteProfile?) {
        SiteProfiles.activate(context, profile?.id ?: SiteProfiles.DEFAULT_ID)
        onActivated(profile)
    }

    val activeId = SiteProfiles.activeId
    val cs = MaterialTheme.colorScheme
    Surface(
        color = if (inShell) cs.background else cs.surface,
        modifier = Modifier
            .fillMaxSize()
            .exposeTestTags()
            .testTag("sites_screen")
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
                )
        ) {
            // Top bar: [back] Sites ........ [+] [more]
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .padding(horizontal = 4.dp)
            ) {
                if (inShell) {
                    IconButton(onClick = onClose, modifier = Modifier.testTag("sites_back")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.sites_back))
                    }
                } else {
                    Spacer(Modifier.width(12.dp))
                }
                Text(
                    text = stringResource(R.string.sites_title),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = { showAdd = true }, modifier = Modifier.testTag("sites_add")) {
                    Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.sites_add),
                        tint = cs.primary)
                }
                Box {
                    IconButton(onClick = { menuOpen = true }, modifier = Modifier.testTag("sites_menu")) {
                        Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.sites_more))
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.sites_add)) },
                            onClick = { menuOpen = false; showAdd = true }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.sites_import)) },
                            modifier = Modifier.testTag("sites_import"),
                            onClick = {
                                menuOpen = false
                                importLauncher.launch(
                                    arrayOf("application/json", "text/plain", "application/octet-stream")
                                )
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.sites_export)) },
                            modifier = Modifier.testTag("sites_export"),
                            onClick = {
                                menuOpen = false
                                if (SiteProfiles.profiles.isEmpty()) {
                                    Toast.makeText(context, R.string.sites_export_empty,
                                        Toast.LENGTH_SHORT).show()
                                } else {
                                    exportLauncher.launch(SitePacks.FILE_NAME)
                                }
                            }
                        )
                    }
                }
            }
            HorizontalDivider(color = cs.outlineVariant)

            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 112.dp),
                contentPadding = PaddingValues(
                    start = 12.dp,
                    top = 12.dp,
                    end = 12.dp,
                    bottom = 92.dp + WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)
                        .asPaddingValues().calculateBottomPadding(),
                ),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("sites_list")
            ) {
                item(span = { GridItemSpan(maxLineSpan) }, key = "default") {
                    DefaultRow(active = activeId == SiteProfiles.DEFAULT_ID, onClick = { activate(null) })
                }
                item(span = { GridItemSpan(maxLineSpan) }, key = "h_own") {
                    SectionHeader(stringResource(R.string.sites_your_sites))
                }
                if (SiteProfiles.profiles.isEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }, key = "empty") {
                        Text(
                            text = stringResource(R.string.sites_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp)
                        )
                    }
                }
                items(SiteProfiles.profiles, key = { it.id }, span = { GridItemSpan(maxLineSpan) }) { p ->
                    SiteRow(
                        profile = p,
                        active = p.id == activeId,
                        onClick = { activate(p) },
                        onPin = { pinShortcut(context, p) },
                        onEdit = { editId = p.id },
                        onDelete = { deleteId = p.id },
                    )
                }
                item(span = { GridItemSpan(maxLineSpan) }, key = "h_presets") {
                    SectionHeader(stringResource(R.string.sites_presets))
                }
                items(SiteProfiles.presets, key = { it.id }) { p ->
                    PresetTile(profile = p, active = p.id == activeId, onClick = { activate(p) })
                }
            }
        }
    }

    if (showAdd) {
        AddSiteDialog(onDismiss = { showAdd = false })
    }
    editId?.let { id ->
        val p = SiteProfiles.find(id)
        if (p == null || p.isPreset) {
            editId = null
        } else {
            EditSiteDialog(profile = p, onDismiss = { editId = null })
        }
    }
    deleteId?.let { id ->
        val p = SiteProfiles.find(id)
        if (p == null) {
            deleteId = null
        } else {
            AlertDialog(
                onDismissRequest = { deleteId = null },
                modifier = Modifier.exposeTestTags().testTag("site_delete_dialog"),
                title = { Text(stringResource(R.string.sites_delete_title)) },
                text = { Text(stringResource(R.string.sites_delete_msg, p.name)) },
                confirmButton = {
                    TextButton(
                        onClick = {
                            deleteId = null
                            val wasActive = p.id == SiteProfiles.activeId
                            SiteProfiles.delete(context, p.id)
                            if (wasActive) onActivated(null)
                        },
                        modifier = Modifier.testTag("site_delete_confirm")
                    ) { Text(stringResource(R.string.sites_delete), color = cs.error) }
                },
                dismissButton = {
                    TextButton(
                        onClick = { deleteId = null },
                        modifier = Modifier.testTag("site_delete_cancel")
                    ) { Text(stringResource(R.string.cancel)) }
                }
            )
        }
    }
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 4.dp, top = 8.dp, bottom = 2.dp)
    )
}

@Composable
private fun activeBorder(active: Boolean): BorderStroke =
    if (active) BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
    else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)

@Composable
private fun ActiveLabel() {
    Text(
        text = stringResource(R.string.sites_active),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
private fun DefaultRow(active: Boolean, onClick: () -> Unit) {
    val context = LocalContext.current
    val home = remember(active) { ShellPreferences.homePage(context) }
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        color = if (active) MaterialTheme.colorScheme.surfaceContainerHigh
        else MaterialTheme.colorScheme.surfaceContainer,
        border = activeBorder(active),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(if (active) "site_default_row_active" else "site_default_row")
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(12.dp)) {
            SiteIconImage(profile = null, size = 40.dp)
            Column(Modifier.padding(start = 12.dp).weight(1f)) {
                Text(stringResource(R.string.sites_default_name),
                    style = MaterialTheme.typography.titleSmall, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
                Text(
                    text = if (home.isBlank()) stringResource(R.string.sites_default_builtin)
                    else SiteProfiles.hostOf(home),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
            if (active) ActiveLabel()
        }
    }
}

@Composable
private fun SiteRow(
    profile: SiteProfile,
    active: Boolean,
    onClick: () -> Unit,
    onPin: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        color = if (active) MaterialTheme.colorScheme.surfaceContainerHigh
        else MaterialTheme.colorScheme.surfaceContainer,
        border = activeBorder(active),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(if (active) "site_row_active" else "site_row")
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp)
        ) {
            SiteIconImage(profile = profile, size = 40.dp)
            Column(Modifier.padding(start = 12.dp).weight(1f)) {
                Text(profile.name, style = MaterialTheme.typography.titleSmall, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
                Text(profile.host, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
                if (active) ActiveLabel()
            }
            IconButton(onClick = onPin, modifier = Modifier.testTag("site_pin")) {
                Icon(Icons.Filled.AddToHomeScreen, contentDescription = stringResource(R.string.sites_pin))
            }
            IconButton(onClick = onEdit, modifier = Modifier.testTag("site_edit")) {
                Icon(Icons.Filled.Edit, contentDescription = stringResource(R.string.sites_edit))
            }
            IconButton(onClick = onDelete, modifier = Modifier.testTag("site_delete")) {
                Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.sites_delete))
            }
        }
    }
}

@Composable
private fun PresetTile(profile: SiteProfile, active: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        color = if (active) MaterialTheme.colorScheme.surfaceContainerHigh
        else MaterialTheme.colorScheme.surfaceContainer,
        border = activeBorder(active),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(if (active) "site_preset_tile_active" else "site_preset_tile")
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 10.dp)
        ) {
            SiteIconImage(profile = profile, size = 44.dp)
            Text(
                text = profile.name,
                style = MaterialTheme.typography.labelLarge,
                textAlign = TextAlign.Center,
                maxLines = 2,
                minLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 6.dp)
            )
            Text(
                text = if (active) stringResource(R.string.sites_active) else profile.host,
                style = MaterialTheme.typography.labelSmall,
                color = if (active) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                minLines = 2,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Icon of a profile: preset vector, cached file, generated letter-in-hex;
 * null profile = the app's own mark (default profile).
 */
@Composable
fun SiteIconImage(profile: SiteProfile?, size: Dp, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val shape = RoundedCornerShape(size * 0.2f)
    val boxModifier = modifier
        .size(size)
        .clip(shape)
        .background(Color(0xFF0D0B08))
    if (profile == null) {
        Box(boxModifier) {
            Image(painterResource(R.drawable.ic_launcher_foreground), contentDescription = null,
                modifier = Modifier.fillMaxSize())
        }
        return
    }
    val preset = SiteProfiles.presetDrawable(profile.iconSource)
    if (preset != null) {
        Image(painterResource(preset), contentDescription = null, modifier = boxModifier)
        return
    }
    val version = SiteProfiles.iconVersion
    val bitmap by produceState<ImageBitmap?>(null, profile.iconSource, profile.name, version) {
        value = withContext(Dispatchers.IO) {
            (SiteIcons.loadFile(context, profile.iconSource) ?: SiteIcons.letterIcon(profile.name, 128))
                .asImageBitmap()
        }
    }
    Box(boxModifier, contentAlignment = Alignment.Center) {
        bitmap?.let { Image(it, contentDescription = null, modifier = Modifier.fillMaxSize()) }
    }
}

/** Pins a home-screen shortcut that opens the Site tab with [profile] active. */
fun pinShortcut(context: Context, profile: SiteProfile) {
    if (!ShortcutManagerCompat.isRequestPinShortcutSupported(context)) {
        Toast.makeText(context, R.string.sites_pin_unsupported, Toast.LENGTH_SHORT).show()
        return
    }
    val intent = Intent(ACTION_OPEN_SITE)
        .setClassName(context.packageName, SHELL_ACTIVITY)
        .putExtra(EXTRA_PROFILE_ID, profile.id)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    val info = ShortcutInfoCompat.Builder(context, "site_${profile.id}")
        .setShortLabel(profile.name.take(24).ifBlank { profile.host })
        .setLongLabel(profile.name.ifBlank { profile.host })
        .setIcon(IconCompat.createWithBitmap(SiteIcons.bitmapFor(context, profile, 192)))
        .setIntent(intent)
        .build()
    val ok = try {
        ShortcutManagerCompat.requestPinShortcut(context, info, null)
    } catch (e: Exception) {
        android.util.Log.w(SiteProfiles.TAG, "pin: failed", e)
        false
    }
    android.util.Log.i(SiteProfiles.TAG, "pin: id=${profile.id} requested=$ok")
    Toast.makeText(context,
        if (ok) R.string.sites_pin_requested else R.string.sites_pin_unsupported,
        Toast.LENGTH_SHORT).show()
}

/** Presets matching [query], as a compact suggestion list (address bar / Add site). */
@Composable
fun PresetSuggestions(
    query: String,
    onPick: (SiteProfile) -> Unit,
    modifier: Modifier = Modifier,
) {
    val matches = remember(query) { SiteProfiles.suggest(query) }
    if (matches.isEmpty()) return
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = MaterialTheme.shapes.small,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.testTag("site_suggestions")
    ) {
        Column {
            for (p in matches) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onPick(p) }
                        .testTag("site_suggestion")
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    SiteIconImage(profile = p, size = 28.dp)
                    Column(Modifier.padding(start = 10.dp)) {
                        Text(p.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                        Text(p.host, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

private val PALETTE = listOf(
    0xFF22E5FF.toInt(), 0xFFFF2E88.toInt(), 0xFF7CD95A.toInt(),
    0xFF5AA9FF.toInt(), 0xFFB388FF.toInt(), 0xFFF0703C.toInt(),
)

/**
 * Accent choice: Honey (default, null), palette swatches, "From site"
 * (the site's theme-color, when known) and an optional hex field.
 */
@Composable
private fun AccentPicker(
    selected: Int?,
    siteColor: Int?,
    showHex: Boolean,
    onSelect: (Int?) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Column {
        Text(stringResource(R.string.sites_accent), style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(bottom = 6.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Swatch(color = 0xFFF2A91E.toInt(), selected = selected == null,
                label = stringResource(R.string.sites_accent_default)) { onSelect(null) }
            for (c in PALETTE) {
                Swatch(color = c, selected = selected == c, label = SiteProfiles.hex(c)) { onSelect(c) }
            }
            if (siteColor != null) {
                FilledTonalButton(
                    onClick = { onSelect(siteColor) },
                    modifier = Modifier.testTag("site_accent_from_site")
                ) {
                    Box(Modifier.size(14.dp).clip(CircleShape)
                        .background(Color(SiteProfiles.readableAccent(siteColor))))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.sites_accent_from_site))
                }
            }
        }
        if (showHex) {
            var hex by remember(selected) {
                mutableStateOf(selected?.let { SiteProfiles.hex(it) } ?: "")
            }
            OutlinedTextField(
                value = hex,
                onValueChange = { v ->
                    hex = v.take(7)
                    SiteProfiles.parseHex(hex)?.let { if (hex.trim().removePrefix("#").length == 6) onSelect(it) }
                },
                label = { Text(stringResource(R.string.sites_accent_hex)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                modifier = Modifier
                    .padding(top = 8.dp)
                    .fillMaxWidth()
                    .testTag("site_accent_hex")
            )
        }
        val applied = selected?.let { SiteProfiles.readableAccent(it) }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
            Box(Modifier.size(16.dp).clip(CircleShape)
                .background(applied?.let { Color(it) } ?: Color(0xFFF2A91E)))
            Text(
                text = selected?.let {
                    if (applied != it or 0xFF000000.toInt()) "${SiteProfiles.hex(it)} → ${SiteProfiles.hex(applied!!)}"
                    else SiteProfiles.hex(it)
                } ?: stringResource(R.string.sites_accent_default),
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp)
            )
        }
    }
}

@Composable
private fun Swatch(color: Int, selected: Boolean, label: String, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .size(32.dp)
            .clip(CircleShape)
            .background(Color(color))
            .border(if (selected) 3.dp else 1.dp, if (selected) cs.onSurface else cs.outlineVariant, CircleShape)
            .clickable(onClick = onClick)
            .semantics { contentDescription = label }
    )
}

/** Shared frame for the add / edit dialogs: title, scrollable body, buttons. */
@Composable
private fun SiteDialogFrame(
    title: String,
    tag: String,
    onDismiss: () -> Unit,
    buttons: @Composable () -> Unit,
    body: @Composable () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        )
    ) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier
                .exposeTestTags()
                .testTag(tag)
                .fillMaxWidth(0.94f)
                .widthIn(max = 560.dp)
                .padding(vertical = 16.dp)
                .imePadding()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
        ) {
            Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 12.dp)) {
                Text(title, style = MaterialTheme.typography.headlineSmall)
                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                        .padding(top = 12.dp)
                ) { body() }
                Row(
                    horizontalArrangement = Arrangement.End,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                ) { buttons() }
            }
        }
    }
}

@Composable
private fun AddSiteDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var url by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    var nameEdited by rememberSaveable { mutableStateOf(false) }
    var accent by rememberSaveable { mutableStateOf<Int?>(null) }
    var accentPicked by rememberSaveable { mutableStateOf(false) }
    var presetIcon by rememberSaveable { mutableStateOf<String?>(null) }
    var fetching by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var meta by remember { mutableStateOf<SiteMeta?>(null) }
    var fetchedTarget by rememberSaveable { mutableStateOf<String?>(null) }
    var showSuggest by remember { mutableStateOf(true) }

    fun fetch() {
        val target = SiteProfiles.normalizeUrl(url)
        if (target == null) {
            error = context.getString(R.string.sites_invalid_url)
            return
        }
        focus.clearFocus()
        keyboard?.hide()
        showSuggest = false
        fetching = true
        error = null
        meta = null
        fetchedTarget = null
        scope.launch {
            try {
                val m = withContext(Dispatchers.IO) { SiteMetaFetcher.fetch(target) }
                meta = m
                fetchedTarget = target
                presetIcon = null
                if (!nameEdited) name = m.title ?: SiteProfiles.hostOf(m.finalUrl)
                if (!accentPicked) accent = m.themeColor
            } catch (e: Exception) {
                meta = null
                error = context.getString(R.string.sites_fetch_failed, e.message ?: e.javaClass.simpleName)
            } finally {
                fetching = false
            }
        }
    }

    SiteDialogFrame(
        title = stringResource(R.string.sites_add_title),
        tag = "add_site_dialog",
        onDismiss = onDismiss,
        buttons = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("add_site_cancel")) {
                Text(stringResource(R.string.cancel))
            }
            Button(
                onClick = {
                    focus.clearFocus()
                    keyboard?.hide()
                    val target = SiteProfiles.normalizeUrl(url)
                    if (target == null) {
                        error = context.getString(R.string.sites_invalid_url)
                        return@Button
                    }
                    if (SiteProfiles.hasHomeUrl(target)) {
                        error = context.getString(R.string.sites_duplicate)
                        return@Button
                    }
                    val matchingMeta = meta?.takeIf { fetchedTarget == target }
                    val profile = SiteProfiles.add(
                        context,
                        name = name.trim(),
                        homeUrl = target,
                        accent = accent,
                        themeColor = matchingMeta?.themeColor,
                        icon = matchingMeta?.takeIf { it.iconSource != "fallback" }?.icon,
                        presetIconSource = presetIcon,
                    )
                    if (matchingMeta == null) {
                        SiteProfiles.updateAfterLateFetch(
                            context,
                            id = profile.id,
                            homeUrl = target,
                            updateName = !nameEdited,
                            updateAccent = !accentPicked,
                        )
                    }
                    onDismiss()
                },
                modifier = Modifier.padding(start = 8.dp).testTag("add_site_save")
            ) { Text(stringResource(R.string.save)) }
        }
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = url,
                onValueChange = { url = it; showSuggest = true; error = null },
                label = { Text(stringResource(R.string.sites_url)) },
                placeholder = { Text("https://") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { fetch() }),
                modifier = Modifier.weight(1f).testTag("add_site_url")
            )
            Spacer(Modifier.width(8.dp))
            FilledTonalButton(
                onClick = { fetch() },
                enabled = !fetching && url.isNotBlank(),
                modifier = Modifier.testTag("add_site_fetch")
            ) { Text(stringResource(R.string.sites_fetch)) }
        }
        if (showSuggest && !fetching) {
            PresetSuggestions(
                query = url,
                onPick = { p ->
                    url = p.homeUrl
                    if (!nameEdited) name = p.name
                    accent = p.accentColor
                    presetIcon = p.iconSource
                    meta = null
                    showSuggest = false
                    focus.clearFocus()
                    keyboard?.hide()
                },
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
            )
        }
        OutlinedTextField(
            value = name,
            onValueChange = { name = it; nameEdited = true },
            label = { Text(stringResource(R.string.sites_name_optional)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag("add_site_name")
        )
        when {
            fetching -> Row(verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(top = 12.dp)) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                Text(stringResource(R.string.sites_fetching), style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(start = 10.dp).testTag("add_site_status"))
            }
            error != null -> Text(error!!, color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 10.dp).testTag("add_site_status"))
        }
        val m = meta
        if (m != null || presetIcon != null) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp).testTag("add_site_preview")
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(12.dp)) {
                    if (m != null) {
                        Image(m.icon.asImageBitmap(), contentDescription = stringResource(R.string.sites_site_icon),
                            modifier = Modifier.size(56.dp).clip(RoundedCornerShape(12.dp))
                                .background(Color(0xFF0D0B08)))
                    } else {
                        SiteIconImage(SiteProfiles.presets.firstOrNull { it.iconSource == presetIcon }, 56.dp)
                    }
                    Column(Modifier.padding(start = 12.dp)) {
                        Text(m?.title ?: name, style = MaterialTheme.typography.titleSmall, maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("add_site_fetched_title"))
                        Text(SiteProfiles.hostOf(m?.finalUrl ?: url), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (m != null) {
                            Text(stringResource(R.string.sites_icon_source, m.iconSource),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.testTag("add_site_icon_source"))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                m.themeColor?.let {
                                    Box(Modifier.size(14.dp).clip(CircleShape).background(Color(it)))
                                    Spacer(Modifier.width(6.dp))
                                }
                                Text(
                                    m.themeColor?.let { stringResource(R.string.sites_theme_color, SiteProfiles.hex(it)) }
                                        ?: stringResource(R.string.sites_no_theme),
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.testTag("add_site_theme")
                                )
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        AccentPicker(
            selected = accent,
            siteColor = meta?.themeColor,
            showHex = false,
            onSelect = { accent = it; accentPicked = true }
        )
    }
}

@Composable
private fun EditSiteDialog(profile: SiteProfile, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var name by rememberSaveable(profile.id) { mutableStateOf(profile.name) }
    var url by rememberSaveable(profile.id) { mutableStateOf(profile.homeUrl) }
    var accent by rememberSaveable(profile.id) { mutableStateOf(profile.accentColor) }
    var urlError by remember { mutableStateOf(false) }
    SiteDialogFrame(
        title = stringResource(R.string.sites_edit_title),
        tag = "edit_site_dialog",
        onDismiss = onDismiss,
        buttons = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("edit_site_cancel")) {
                Text(stringResource(R.string.cancel))
            }
            Button(
                onClick = {
                    focus.clearFocus()
                    keyboard?.hide()
                    val home = SiteProfiles.normalizeUrl(url)
                    if (home == null) {
                        urlError = true
                        return@Button
                    }
                    val wasActive = profile.id == SiteProfiles.activeId
                    val homeChanged = home != profile.homeUrl
                    SiteProfiles.update(
                        context,
                        profile.copy(name = name.trim().ifBlank { SiteProfiles.hostOf(home) },
                            homeUrl = home, accentColor = accent)
                    )
                    if (wasActive && homeChanged) {
                        BrowserStore.currentTab?.session?.loadUri(home)
                    }
                    onDismiss()
                },
                modifier = Modifier.padding(start = 8.dp).testTag("edit_site_save")
            ) { Text(stringResource(R.string.save)) }
        }
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 8.dp)) {
            SiteIconImage(profile, 48.dp)
            Text(profile.host, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 12.dp))
        }
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text(stringResource(R.string.sites_name)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("edit_site_name")
        )
        OutlinedTextField(
            value = url,
            onValueChange = { url = it; urlError = false },
            label = { Text(stringResource(R.string.sites_home_url)) },
            singleLine = true,
            isError = urlError,
            supportingText = if (urlError) {
                { Text(stringResource(R.string.sites_invalid_url)) }
            } else null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag("edit_site_url")
        )
        Spacer(Modifier.height(12.dp))
        AccentPicker(
            selected = accent,
            siteColor = profile.themeColor,
            showHex = true,
            onSelect = { accent = it }
        )
    }
}
