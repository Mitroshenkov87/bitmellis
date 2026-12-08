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
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * Site packs: a JSON file with the user's own profiles (presets excluded)
 * {"format":"bitmellis-sites","version":1,"sites":[{name,homeUrl,accent,icon}]}
 * where accent is "#rrggbb" or null and icon a base64 PNG or null.
 */
object SitePacks {
    const val FORMAT = "bitmellis-sites"
    const val FILE_NAME = "bitmellis-sites.json"
    private const val MAX_PACK = 8 shl 20

    /** Pack JSON of the own profiles; builds icons from the cache (background thread). */
    fun buildPack(context: Context, profiles: List<SiteProfile>): String {
        val arr = JSONArray()
        for (p in profiles) {
            val icon = SiteIcons.loadFile(context, p.iconSource)?.let { bmp ->
                val out = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
            }
            arr.put(JSONObject().apply {
                put("name", p.name)
                put("homeUrl", p.homeUrl)
                put("accent", p.accentColor?.let { SiteProfiles.hex(it) } ?: JSONObject.NULL)
                put("icon", icon ?: JSONObject.NULL)
            })
        }
        return JSONObject().apply {
            put("format", FORMAT)
            put("version", 1)
            put("sites", arr)
        }.toString(2)
    }

    fun write(context: Context, uri: Uri, json: String) {
        context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(json.toByteArray()) }
            ?: throw IOException("cannot open $uri")
    }

    /** A parsed, validated pack entry (icon decoded). */
    class Entry(val name: String, val homeUrl: String, val accent: Int?, val icon: Bitmap?)

    /** Reads and validates a pack (background thread). Throws on a bad file. */
    fun read(context: Context, uri: Uri): List<Entry> {
        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                if (out.size() > MAX_PACK) throw IOException("pack too large")
            }
            out.toByteArray()
        } ?: throw IOException("cannot open $uri")
        val root = JSONObject(String(bytes, Charsets.UTF_8))
        if (root.optString("format") != FORMAT) throw IOException("not a BitMellis sites pack")
        if (root.optInt("version", -1) != 1) throw IOException("unsupported pack version")
        val sites = root.optJSONArray("sites") ?: throw IOException("no sites in the pack")
        val list = mutableListOf<Entry>()
        for (i in 0 until sites.length()) {
            val o = sites.optJSONObject(i) ?: continue
            val home = (if (o.isNull("homeUrl")) null else o.optString("homeUrl"))
                ?.let { SiteProfiles.normalizeUrl(it) } ?: continue
            val name = (if (o.isNull("name")) "" else o.optString("name")).trim().take(80)
            val accent = if (o.isNull("accent")) null else SiteProfiles.parseHex(o.optString("accent"))
            val icon = if (o.isNull("icon")) null else try {
                val raw = Base64.decode(o.optString("icon"), Base64.DEFAULT)
                BitmapFactory.decodeByteArray(raw, 0, raw.size)?.let { SiteIcons.normalize(it) }
            } catch (e: IllegalArgumentException) {
                null
            }
            list += Entry(name, home, accent, icon)
        }
        Log.i(SiteProfiles.TAG, "pack: read ${list.size} valid site(s) of ${sites.length()}")
        return list
    }

    /** Merges entries (main thread); duplicates by home URL are skipped. Returns added count. */
    fun merge(context: Context, entries: List<Entry>): Int {
        var added = 0
        for (e in entries) {
            if (SiteProfiles.hasHomeUrl(e.homeUrl)) continue
            SiteProfiles.add(context, e.name, e.homeUrl, e.accent, e.accent, e.icon)
            added++
        }
        Log.i(SiteProfiles.TAG, "pack: imported $added, skipped ${entries.size - added}")
        return added
    }
}
