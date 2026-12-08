/*
 * This file is part of BitMellis, a fork of LibreTorrent.
 *
 * BitMellis is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.proninyaroslav.libretorrent.ui.shell.sites

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.text.Html
import android.util.Log
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/** What "Fetch" found out about a site. */
data class SiteMeta(
    val url: String,
    val finalUrl: String,
    val title: String?,
    val themeColor: Int?,
    val icon: Bitmap,
    /** manifest | apple-touch-icon | link-icon | favicon.ico | fallback */
    val iconSource: String,
)

/**
 * Fetches a site's name, theme colour and icon with plain HttpURLConnection
 * (no extra dependency). Blocking: call from a background thread.
 * 10 s connect/read timeouts per request, redirects followed (also
 * http <-> https), desktop-like User-Agent, HTML read up to 1 MiB.
 * Icon preference: web manifest icon (largest) > apple-touch-icon >
 * link rel=icon (PNG/other bitmap first) > /favicon.ico > generated
 * letter-in-hex fallback. SVG is skipped (BitmapFactory can't decode it).
 */
object SiteMetaFetcher {
    private const val TAG = SiteProfiles.TAG
    private const val TIMEOUT_MS = 10_000
    // Overall bounds: a slow site must not keep the dialog busy for minutes.
    private const val MANIFEST_DEADLINE_MS = 12_000L
    private const val ICON_DEADLINE_MS = 18_000L
    private const val MAX_HTML = 1 shl 20
    private const val MAX_JSON = 256 * 1024
    private const val MAX_IMAGE = 1 shl 20
    private const val UA = "Mozilla/5.0 (X11; Linux x86_64; rv:128.0) Gecko/20100101 Firefox/128.0"

    private class Response(val finalUrl: URL, val contentType: String?, val body: ByteArray)

    private class IconCandidate(val url: URL, val source: String, val size: Int, val bitmapType: Boolean)

    @Throws(IOException::class)
    fun fetch(input: String): SiteMeta {
        val start = SiteProfiles.normalizeUrl(input) ?: throw IOException("not a web address: $input")
        val t0 = SystemClock.elapsedRealtime()
        Log.i(TAG, "fetch start: $start")
        try {
            val page = get(URL(start), MAX_HTML, "text/html,application/xhtml+xml,*/*;q=0.8")
            val html = String(page.body, charsetOf(page.contentType))
            val base = page.finalUrl

            val tags = TAG_RE.findAll(html).map { m ->
                m.groupValues[1].lowercase(Locale.ROOT) to attrs(m.groupValues[2])
            }.toList()
            val metas = tags.filter { it.first == "meta" }.map { it.second }
            val links = tags.filter { it.first == "link" }.map { it.second }

            val title = TITLE_RE.find(html)?.groupValues?.get(1)?.let(::clean)?.ifBlank { null }
                ?: metas.firstOrNull { it["property"] == "og:site_name" }?.get("content")
                    ?.let(::clean)?.ifBlank { null }

            var theme = metas.firstOrNull { it["name"]?.lowercase(Locale.ROOT) == "theme-color" }
                ?.get("content")?.let(::parseCssColor)

            val candidates = mutableListOf<IconCandidate>()
            // 1. web app manifest icons (largest first)
            links.firstOrNull { rels(it).contains("manifest") }?.get("href")
                ?.takeIf { SystemClock.elapsedRealtime() - t0 < MANIFEST_DEADLINE_MS }?.let { href ->
                try {
                    val murl = URL(base, href)
                    val m = get(murl, MAX_JSON, "application/manifest+json,application/json,*/*")
                    val json = JSONObject(String(m.body, Charsets.UTF_8))
                    if (theme == null) {
                        theme = json.optString("theme_color").takeIf { it.isNotBlank() }
                            ?.let(::parseCssColor)
                    }
                    val icons = json.optJSONArray("icons")
                    val list = mutableListOf<IconCandidate>()
                    if (icons != null) {
                        for (i in 0 until icons.length()) {
                            val o = icons.optJSONObject(i) ?: continue
                            val src = o.optString("src").ifBlank { null } ?: continue
                            val type = o.optString("type")
                            if (isSvg(src, type)) continue
                            val purpose = o.optString("purpose")
                            if (purpose.contains("monochrome") && !purpose.contains("any")) continue
                            list += IconCandidate(URL(m.finalUrl, src), "manifest",
                                largestSize(o.optString("sizes")), true)
                        }
                    }
                    candidates += list.sortedByDescending { it.size }
                } catch (e: Exception) {
                    Log.w(TAG, "fetch: manifest skipped (${e.javaClass.simpleName}: ${e.message})")
                }
            }
            // 2. apple-touch-icon
            candidates += links.filter { l ->
                rels(l).any { it.startsWith("apple-touch-icon") } && l["href"] != null &&
                        !isSvg(l["href"]!!, l["type"])
            }.map { IconCandidate(URL(base, it["href"]), "apple-touch-icon", largestSize(it["sizes"]), true) }
                .sortedByDescending { it.size }
            // 3. link rel=icon (bitmap formats before .ico)
            candidates += links.filter { l ->
                val r = rels(l)
                (r.contains("icon")) && l["href"] != null && !isSvg(l["href"]!!, l["type"])
            }.map {
                val href = it["href"]!!
                val ico = href.substringBefore('?').endsWith(".ico", true) ||
                        it["type"]?.contains("icon") == true
                IconCandidate(URL(base, href), "link-icon", largestSize(it["sizes"]), !ico)
            }.sortedWith(compareByDescending<IconCandidate> { it.bitmapType }.thenByDescending { it.size })
            // 4. /favicon.ico
            candidates += IconCandidate(URL(base, "/favicon.ico"), "favicon.ico", 0, false)

            var icon: Bitmap? = null
            var iconSource = "fallback"
            val tried = HashSet<String>()
            for (c in candidates) {
                if (SystemClock.elapsedRealtime() - t0 > ICON_DEADLINE_MS) {
                    Log.w(TAG, "fetch: icon search stopped after ${ICON_DEADLINE_MS / 1000} s")
                    break
                }
                if (!tried.add(c.url.toString())) continue
                if (c.url.protocol != "http" && c.url.protocol != "https") continue
                try {
                    val r = get(c.url, MAX_IMAGE, "image/png,image/*;q=0.9,*/*;q=0.5")
                    val bmp = BitmapFactory.decodeByteArray(r.body, 0, r.body.size)
                    if (bmp != null && bmp.width >= 8 && bmp.height >= 8) {
                        icon = SiteIcons.normalize(bmp)
                        iconSource = c.source
                        break
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "fetch: icon ${c.source} ${c.url} skipped " +
                            "(${e.javaClass.simpleName}: ${e.message ?: "no message"})")
                }
            }
            val name = title ?: SiteProfiles.hostOf(base.toString())
            val bmp = icon ?: SiteIcons.letterIcon(name)
            Log.i(TAG, "fetch: url=$start title=${title ?: "-"} theme=" +
                    (theme?.let { SiteProfiles.hex(it) } ?: "none") +
                    " icon=$iconSource size=${bmp.width}x${bmp.height}")
            return SiteMeta(start, base.toString(), title, theme, bmp, iconSource)
        } catch (e: Exception) {
            Log.w(TAG, "fetch failed: url=$start ${e.javaClass.simpleName}: ${e.message}")
            throw if (e is IOException) e else IOException(e.message ?: e.javaClass.simpleName, e)
        }
    }

    @Throws(IOException::class)
    private fun get(url: URL, limit: Int, accept: String): Response {
        var current = url
        for (hop in 0..6) {
            val conn = current.openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = TIMEOUT_MS
                conn.readTimeout = TIMEOUT_MS
                conn.instanceFollowRedirects = false
                conn.setRequestProperty("User-Agent", UA)
                conn.setRequestProperty("Accept", accept)
                conn.setRequestProperty("Accept-Language", "en-US,en;q=0.8")
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location") ?: throw IOException("HTTP $code without Location")
                    current = URL(current, loc)
                    continue
                }
                if (code !in 200..299) throw IOException("HTTP $code for $current")
                val out = ByteArrayOutputStream()
                conn.inputStream.use { input ->
                    val buf = ByteArray(16 * 1024)
                    while (out.size() < limit) {
                        val n = input.read(buf, 0, minOf(buf.size, limit - out.size()))
                        if (n < 0) break
                        out.write(buf, 0, n)
                    }
                }
                return Response(current, conn.contentType, out.toByteArray())
            } finally {
                conn.disconnect()
            }
        }
        throw IOException("too many redirects for $url")
    }

    private fun charsetOf(contentType: String?): java.nio.charset.Charset {
        val cs = contentType?.substringAfter("charset=", "")?.trim()?.trim('"')
        return try {
            if (cs.isNullOrEmpty()) Charsets.UTF_8 else charset(cs)
        } catch (e: Exception) {
            Charsets.UTF_8
        }
    }

    private val TAG_RE = Regex("""<(meta|link)\b([^>]*)>""", RegexOption.IGNORE_CASE)
    private val TITLE_RE = Regex("""<title[^>]*>(.*?)</title>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val ATTR_RE = Regex("""([a-zA-Z_:][-a-zA-Z0-9_:.]*)\s*=\s*("([^"]*)"|'([^']*)'|([^\s"'>]+))""")

    private fun attrs(s: String): Map<String, String> {
        val map = HashMap<String, String>()
        for (m in ATTR_RE.findAll(s)) {
            val key = m.groupValues[1].lowercase(Locale.ROOT)
            val v = m.groups[3]?.value ?: m.groups[4]?.value ?: m.groups[5]?.value ?: ""
            if (!map.containsKey(key)) map[key] = Html.fromHtml(v, Html.FROM_HTML_MODE_LEGACY).toString()
        }
        return map
    }

    private fun rels(l: Map<String, String>): List<String> =
        l["rel"]?.lowercase(Locale.ROOT)?.split(Regex("\\s+"))?.filter { it.isNotEmpty() } ?: emptyList()

    private fun isSvg(href: String, type: String?): Boolean =
        href.substringBefore('?').endsWith(".svg", true) || type?.contains("svg", true) == true

    private fun largestSize(sizes: String?): Int {
        if (sizes.isNullOrBlank()) return 0
        if (sizes.contains("any", true)) return 512
        return sizes.split(Regex("\\s+")).mapNotNull {
            it.lowercase(Locale.ROOT).substringBefore('x').toIntOrNull()
        }.maxOrNull() ?: 0
    }

    private fun clean(s: String): String =
        Html.fromHtml(s, Html.FROM_HTML_MODE_LEGACY).toString().replace(Regex("\\s+"), " ").trim()

    /** #rgb, #rrggbb, #rrggbbaa, rgb()/rgba(), or a named colour Android knows. */
    fun parseCssColor(value: String): Int? {
        val v = value.trim().lowercase(Locale.ROOT)
        if (v.startsWith("#")) return SiteProfiles.parseHex(v)
        Regex("""rgba?\(\s*(\d{1,3})[\s,]+(\d{1,3})[\s,]+(\d{1,3})""").find(v)?.let { m ->
            val (r, g, b) = m.destructured
            return (0xFF shl 24) or (r.toInt().coerceIn(0, 255) shl 16) or
                    (g.toInt().coerceIn(0, 255) shl 8) or b.toInt().coerceIn(0, 255)
        }
        return try {
            android.graphics.Color.parseColor(v) or 0xFF000000.toInt()
        } catch (e: IllegalArgumentException) {
            null
        }
    }
}
