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
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import androidx.annotation.DrawableRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.core.graphics.ColorUtils
import com.mitroshenkov.bitmellis.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.proninyaroslav.libretorrent.ui.shell.BrowserStore
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

/**
 * A site profile: a home page plus a look (accent colour, icon) for the
 * Site tab. [iconSource] is "preset:<drawable name>" for the built-in
 * presets, "file:<name>.png" for an icon cached in filesDir/site_icons, or
 * null (a generated letter-in-hex icon is drawn).
 * [accentColor] is the raw colour the user chose (ARGB, null = default
 * honey); [themeColor] is the site's own theme-color as fetched (for the
 * editor's "From site" choice).
 */
data class SiteProfile(
    val id: String,
    val name: String,
    val homeUrl: String,
    val accentColor: Int?,
    val iconSource: String?,
    val isPreset: Boolean = false,
    val presetId: String? = null,
    val themeColor: Int? = null,
) {
    val host: String get() = SiteProfiles.hostOf(homeUrl)
}

/** Built-in preset: only legal, freely licensed / public domain / distro sites. */
private class Preset(
    val presetId: String,
    val name: String,
    val homeUrl: String,
    val accent: Int,
    @DrawableRes val icon: Int,
    val iconName: String,
)

/**
 * Site profiles store (app-private JSON file filesDir/site_profiles.json)
 * and the active profile. The empty id [DEFAULT_ID] is the default profile:
 * today's honey look with the home page from ShellPreferences.
 * All state is Compose-observable; main thread only (file writes are async).
 */
object SiteProfiles {
    const val TAG = "SiteProfiles"
    const val DEFAULT_ID = ""
    private const val FILE_NAME = "site_profiles.json"
    const val ICON_DIR = "site_icons"
    private const val PRESET_PREFIX = "preset:"

    private val PRESETS = listOf(
        Preset("archive", "Internet Archive", "https://archive.org/details/movies",
            0xFF22E5FF.toInt(), R.drawable.ic_site_archive, "ic_site_archive"),
        Preset("academic", "Academic Torrents", "https://academictorrents.com",
            0xFF5AA9FF.toInt(), R.drawable.ic_site_academic, "ic_site_academic"),
        Preset("linuxtracker", "Linuxtracker", "https://linuxtracker.org",
            0xFF7CD95A.toInt(), R.drawable.ic_site_linuxtracker, "ic_site_linuxtracker"),
        Preset("ubuntu", "Ubuntu torrents", "https://ubuntu.com/download/alternative-downloads",
            0xFFF0703C.toInt(), R.drawable.ic_site_ubuntu, "ic_site_ubuntu"),
        Preset("debian", "Debian torrents", "https://www.debian.org/CD/torrent-cd/",
            0xFFFF2E88.toInt(), R.drawable.ic_site_debian, "ic_site_debian"),
        Preset("fedora", "Fedora torrents", "https://torrent.fedoraproject.org",
            0xFF5DA9E9.toInt(), R.drawable.ic_site_fedora, "ic_site_fedora"),
        Preset("pdt", "Public Domain Torrents", "https://www.publicdomaintorrents.info",
            0xFFF2A91E.toInt(), R.drawable.ic_site_pdt, "ic_site_pdt"),
        Preset("etree", "etree.org", "https://bt.etree.org",
            0xFF3FE0C5.toInt(), R.drawable.ic_site_etree, "ic_site_etree"),
    )

    val presets: List<SiteProfile> = PRESETS.map {
        SiteProfile(
            id = PRESET_PREFIX + it.presetId,
            name = it.name,
            homeUrl = it.homeUrl,
            accentColor = it.accent,
            iconSource = PRESET_PREFIX + it.iconName,
            isPreset = true,
            presetId = it.presetId,
            themeColor = it.accent,
        )
    }

    /** User profiles, in list order. */
    val profiles = mutableStateListOf<SiteProfile>()

    /** Id of the active profile; [DEFAULT_ID] = default look/home. */
    var activeId by mutableStateOf(DEFAULT_ID)
        private set

    /** Accent applied to the UI (readable on dark), null = default honey. */
    var appliedAccent by mutableStateOf<Color?>(null)
        private set

    /** Bumped when a cached icon file changes (Compose re-reads it). */
    var iconVersion by mutableIntStateOf(0)
        private set

    private var loaded = false
    private var appContext: Context? = null
    private val io = Executors.newSingleThreadExecutor()
    private val fetchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Loads the store once (small file; main thread). Idempotent. */
    fun ensureLoaded(context: Context) {
        if (loaded) return
        appContext = context.applicationContext
        loaded = true
        val file = File(context.applicationContext.filesDir, FILE_NAME)
        var active = DEFAULT_ID
        if (file.isFile) {
            try {
                val root = JSONObject(file.readText())
                active = root.optString("active", DEFAULT_ID)
                val arr = root.optJSONArray("sites") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.str("id") ?: continue
                    val home = o.str("homeUrl") ?: continue
                    profiles.add(
                        SiteProfile(
                            id = id,
                            name = o.str("name") ?: hostOf(home),
                            homeUrl = home,
                            accentColor = parseHex(o.str("accent")),
                            iconSource = o.str("icon"),
                            themeColor = parseHex(o.str("theme")),
                        )
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "store: cannot read $FILE_NAME", e)
            }
        }
        activeId = if (find(active) != null) active else DEFAULT_ID
        applyAccent(activeProfile())
        Log.i(TAG, "store: ${profiles.size} own profile(s), active=${activeId.ifEmpty { "default" }}")
    }

    /** Non-blank string value, null for missing / JSON null / blank. */
    internal fun JSONObject.str(key: String): String? =
        if (isNull(key)) null else optString(key).trim().ifBlank { null }

    fun find(id: String?): SiteProfile? {
        if (id.isNullOrEmpty()) return null
        return presets.firstOrNull { it.id == id } ?: profiles.firstOrNull { it.id == id }
    }

    fun activeProfile(): SiteProfile? = find(activeId)

    /** Home URL of the active profile, null for the default profile. */
    fun activeHomeUrl(context: Context): String? {
        ensureLoaded(context)
        return activeProfile()?.homeUrl
    }

    @DrawableRes
    fun presetDrawable(iconSource: String?): Int? {
        if (iconSource == null || !iconSource.startsWith(PRESET_PREFIX)) return null
        val name = iconSource.removePrefix(PRESET_PREFIX)
        return PRESETS.firstOrNull { it.iconName == name }?.icon
    }

    fun iconFile(context: Context, iconSource: String?): File? {
        if (iconSource == null || !iconSource.startsWith("file:")) return null
        val name = iconSource.removePrefix("file:").replace("/", "_")
        return File(File(context.applicationContext.filesDir, ICON_DIR), name)
    }

    /**
     * Switches to [id] (DEFAULT_ID = default): accent, persisted active id,
     * and the Site tab loads the profile's home page right away.
     */
    fun activate(context: Context, id: String) {
        ensureLoaded(context)
        val profile = find(id)
        activeId = profile?.id ?: DEFAULT_ID
        applyAccent(profile)
        save(context)
        val home = BrowserStore.homeUrl(context)
        Log.i(TAG, "switch: id=${activeId.ifEmpty { "default" }} name=${profile?.name ?: "default"} home=$home")
        BrowserStore.ensureTab(context)
        BrowserStore.currentTab?.session?.loadUri(home)
    }

    /** Adds a new own profile; [icon] is cached as PNG. Returns it. */
    fun add(
        context: Context,
        name: String,
        homeUrl: String,
        accent: Int?,
        themeColor: Int?,
        icon: Bitmap?,
        presetIconSource: String? = null,
    ): SiteProfile {
        ensureLoaded(context)
        val id = newId()
        val iconSource = presetIconSource ?: icon?.let { saveIcon(context, id, it) }
        val profile = SiteProfile(
            id = id,
            name = name.ifBlank { hostOf(homeUrl) },
            homeUrl = homeUrl,
            accentColor = accent,
            iconSource = iconSource,
            themeColor = themeColor,
        )
        profiles.add(profile)
        save(context)
        Log.i(TAG, "add: id=$id name=${profile.name} home=$homeUrl icon=${iconSource ?: "generated"}")
        return profile
    }

    fun update(context: Context, profile: SiteProfile) {
        val idx = profiles.indexOfFirst { it.id == profile.id }
        if (idx < 0) return
        profiles[idx] = profile
        if (profile.id == activeId) applyAccent(profile)
        save(context)
        Log.i(TAG, "edit: id=${profile.id} name=${profile.name} home=${profile.homeUrl}")
    }

    fun updateAfterLateFetch(
        context: Context,
        id: String,
        homeUrl: String,
        updateName: Boolean,
        updateAccent: Boolean,
    ) {
        val app = context.applicationContext
        fetchScope.launch {
            try {
                val meta = SiteMetaFetcher.fetch(homeUrl)
                withContext(Dispatchers.Main) {
                    val current = profiles.firstOrNull { it.id == id && it.homeUrl == homeUrl }
                        ?: return@withContext
                    val keepPresetIcon = current.iconSource?.startsWith(PRESET_PREFIX) == true
                    val icon = if (meta.iconSource != "fallback" && !keepPresetIcon) {
                        saveIcon(app, id, meta.icon)
                    } else {
                        null
                    }
                    update(
                        app,
                        current.copy(
                            name = if (updateName) {
                                meta.title?.trim()?.ifBlank { null } ?: hostOf(meta.finalUrl)
                            } else {
                                current.name
                            },
                            accentColor = if (updateAccent) meta.themeColor else current.accentColor,
                            iconSource = icon ?: current.iconSource,
                            themeColor = meta.themeColor ?: current.themeColor,
                        )
                    )
                    Log.i(TAG, "update: id=$id after late fetch")
                }
            } catch (e: Exception) {
                Log.w(TAG, "late fetch failed: id=$id url=$homeUrl", e)
            }
        }
    }

    /** Deletes an own profile; deleting the active one falls back to the default. */
    fun delete(context: Context, id: String) {
        val idx = profiles.indexOfFirst { it.id == id }
        if (idx < 0) return
        val removed = profiles.removeAt(idx)
        iconFile(context, removed.iconSource)?.delete()
        Log.i(TAG, "delete: id=$id name=${removed.name}")
        if (activeId == id) {
            activate(context, DEFAULT_ID)
        } else {
            save(context)
        }
    }

    /** True if an own profile already has this home URL (normalised). */
    fun hasHomeUrl(url: String): Boolean {
        val key = urlKey(url)
        return profiles.any { urlKey(it.homeUrl) == key }
    }

    fun saveIcon(context: Context, id: String, bitmap: Bitmap): String? {
        return try {
            val dir = File(context.applicationContext.filesDir, ICON_DIR).apply { mkdirs() }
            val name = "${id}.png"
            File(dir, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            SiteIcons.forget(name)
            iconVersion++
            "file:$name"
        } catch (e: Exception) {
            Log.e(TAG, "icon: cannot cache icon for $id", e)
            null
        }
    }

    /**
     * Presets whose name or host matches the typed text (scheme and "www."
     * ignored, at least 2 characters). Used by the address bar and the Add
     * site URL field.
     */
    fun suggest(input: String, limit: Int = 4): List<SiteProfile> {
        val q = input.trim().lowercase(Locale.ROOT)
            .removePrefix("https://").removePrefix("http://").removePrefix("www.")
            .trimEnd('/')
        if (q.length < 2) return emptyList()
        return presets.filter { p ->
            val host = p.host
            p.name.lowercase(Locale.ROOT).contains(q) || host.contains(q) ||
                    (q.contains('.') && q.startsWith(host))
        }.take(limit)
    }

    // ---- accent -----------------------------------------------------------

    private fun applyAccent(profile: SiteProfile?) {
        val raw = profile?.accentColor
        if (raw == null) {
            if (appliedAccent != null || profile == null) {
                Log.i(TAG, "accent: default (honey)")
            }
            appliedAccent = null
            return
        }
        val opaque = raw or 0xFF000000.toInt()
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(opaque, hsl)
        if (hsl[1] < 0.15f || ColorUtils.calculateLuminance(opaque) > 0.85) {
            appliedAccent = null
            Log.i(TAG, "accent: raw=${hex(raw)} applied=default (neutral)")
            return
        }
        val applied = readableAccent(opaque)
        appliedAccent = Color(applied)
        Log.i(TAG, "accent: raw=${hex(raw)} applied=${hex(applied)}")
    }

    /**
     * Makes a (theme-)colour readable as an accent on the very dark honey
     * background: opaque, and lightened in HSL until its relative luminance
     * reaches ~0.25.
     */
    fun readableAccent(raw: Int): Int {
        val opaque = raw or 0xFF000000.toInt()
        if (ColorUtils.calculateLuminance(opaque) >= MIN_LUMINANCE) return opaque
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(opaque, hsl)
        var c = opaque
        var steps = 0
        while (ColorUtils.calculateLuminance(c) < MIN_LUMINANCE && hsl[2] < 0.96f && steps < 50) {
            hsl[2] = (hsl[2] + 0.02f).coerceAtMost(0.96f)
            c = ColorUtils.HSLToColor(hsl)
            steps++
        }
        return c
    }

    private const val MIN_LUMINANCE = 0.25

    fun hex(color: Int): String = String.format(Locale.ROOT, "#%06x", color and 0xFFFFFF)

    fun parseHex(s: String?): Int? {
        val t = s?.trim()?.removePrefix("#") ?: return null
        return when {
            t.length == 6 && t.all { it.isLetterOrDigit() } ->
                t.toLongOrNull(16)?.let { (it.toInt() or 0xFF000000.toInt()) }
            t.length == 3 && t.all { it.isLetterOrDigit() } ->
                "${t[0]}${t[0]}${t[1]}${t[1]}${t[2]}${t[2]}".toLongOrNull(16)
                    ?.let { (it.toInt() or 0xFF000000.toInt()) }
            t.length == 8 && t.all { it.isLetterOrDigit() } -> // #RRGGBBAA (CSS)
                t.substring(0, 6).toLongOrNull(16)?.let { (it.toInt() or 0xFF000000.toInt()) }
            else -> null
        }
    }

    // ---- helpers ----------------------------------------------------------

    fun hostOf(url: String): String =
        (Uri.parse(url).host ?: url).lowercase(Locale.ROOT).removePrefix("www.")

    /** Normalised home-URL key for duplicate checks (host + path, no slash). */
    fun urlKey(url: String): String {
        val u = Uri.parse(url.trim())
        val host = (u.host ?: return url.trim().lowercase(Locale.ROOT)).lowercase(Locale.ROOT)
            .removePrefix("www.")
        return host + (u.path ?: "").trimEnd('/')
    }

    /** "https://" added when missing; null if it is not an http(s) URL with a host. */
    fun normalizeUrl(input: String): String? {
        val t = input.trim()
        if (t.isEmpty()) return null
        val withScheme = if (t.contains("://")) t else "https://$t"
        val u = Uri.parse(withScheme)
        if (u.scheme != "http" && u.scheme != "https") return null
        val host = u.host ?: return null
        if (!host.contains('.') && host != "localhost") return null
        return withScheme
    }

    private fun newId(): String =
        "s" + java.lang.Long.toString(System.currentTimeMillis(), 36) +
                Integer.toString((Math.random() * 1296).toInt(), 36)

    private fun save(context: Context) {
        val root = JSONObject()
        root.put("version", 1)
        root.put("active", activeId)
        val arr = JSONArray()
        for (p in profiles) {
            arr.put(JSONObject().apply {
                put("id", p.id)
                put("name", p.name)
                put("homeUrl", p.homeUrl)
                put("accent", p.accentColor?.let { hex(it) } ?: JSONObject.NULL)
                put("icon", p.iconSource ?: JSONObject.NULL)
                put("theme", p.themeColor?.let { hex(it) } ?: JSONObject.NULL)
            })
        }
        root.put("sites", arr)
        val text = root.toString(1)
        val dir = context.applicationContext.filesDir
        io.execute {
            try {
                val tmp = File(dir, "$FILE_NAME.tmp")
                tmp.writeText(text)
                if (!tmp.renameTo(File(dir, FILE_NAME))) {
                    File(dir, FILE_NAME).writeText(text)
                    tmp.delete()
                }
            } catch (e: Exception) {
                Log.e(TAG, "store: cannot write $FILE_NAME", e)
            }
        }
    }
}
