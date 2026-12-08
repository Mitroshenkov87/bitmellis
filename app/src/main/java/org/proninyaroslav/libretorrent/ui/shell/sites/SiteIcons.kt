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
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.util.LruCache
import androidx.core.content.ContextCompat
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

/** Decoding, caching and generating site icons (bitmaps). */
object SiteIcons {
    private const val BG = 0xFF0D0B08.toInt()
    private const val CYAN = 0xFF22E5FF.toInt()
    private const val HONEY = 0xFFF2A91E.toInt()

    private val cache = LruCache<String, Bitmap>(32)

    fun forget(fileName: String) {
        cache.remove(fileName)
    }

    /** Decoded cached icon file of [profile], or null (preset / none / unreadable). */
    fun loadFile(context: Context, iconSource: String?): Bitmap? {
        val file = SiteProfiles.iconFile(context, iconSource) ?: return null
        cache.get(file.name)?.let { return it }
        if (!file.isFile) return null
        val bmp = BitmapFactory.decodeFile(file.absolutePath) ?: return null
        cache.put(file.name, bmp)
        return bmp
    }

    /**
     * Icon of any profile as a square bitmap (shortcuts, packs): cached file,
     * preset vector drawable rendered, else the generated letter-in-hex icon.
     */
    fun bitmapFor(context: Context, profile: SiteProfile?, size: Int = 192): Bitmap {
        if (profile == null) return letterIcon("B", size)
        loadFile(context, profile.iconSource)?.let { return it }
        SiteProfiles.presetDrawable(profile.iconSource)?.let { res ->
            ContextCompat.getDrawable(context, res)?.let { d ->
                val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                d.setBounds(0, 0, size, size)
                d.draw(Canvas(bmp))
                return bmp
            }
        }
        return letterIcon(profile.name, size)
    }

    /** Scales a decoded web icon to at most [max] px (keeps small icons as they are). */
    fun normalize(src: Bitmap, max: Int = 192): Bitmap {
        val w = src.width
        val h = src.height
        if (w <= max && h <= max) return src
        val scale = max.toFloat() / maxOf(w, h)
        return Bitmap.createScaledBitmap(src, (w * scale).toInt().coerceAtLeast(1),
            (h * scale).toInt().coerceAtLeast(1), true)
    }

    /**
     * Fallback icon in the app's style: cyan circuit hex on #0D0B08 with the
     * first letter of [name] in honey.
     */
    fun letterIcon(name: String, size: Int = 192): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val s = size.toFloat()
        val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = BG }
        c.drawRoundRect(0f, 0f, s, s, s * 0.1f, s * 0.1f, bg)
        val hex = Path()
        val r = s * 0.36f
        for (i in 0 until 6) {
            val a = Math.toRadians((60.0 * i) - 90.0)
            val x = s / 2 + (r * cos(a)).toFloat()
            val y = s / 2 + (r * sin(a)).toFloat()
            if (i == 0) hex.moveTo(x, y) else hex.lineTo(x, y)
        }
        hex.close()
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = CYAN
            style = Paint.Style.STROKE
            strokeWidth = s * 0.035f
            strokeJoin = Paint.Join.ROUND
        }
        c.drawPath(hex, stroke)
        val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = CYAN }
        for (i in 0 until 6) {
            val a = Math.toRadians((60.0 * i) - 90.0)
            c.drawCircle(s / 2 + (r * cos(a)).toFloat(), s / 2 + (r * sin(a)).toFloat(), s * 0.03f, dot)
        }
        val letter = name.trim().firstOrNull { it.isLetterOrDigit() }
            ?.toString()?.uppercase(Locale.ROOT) ?: "?"
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = HONEY
            textSize = s * 0.34f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val y = s / 2 - (text.descent() + text.ascent()) / 2
        c.drawText(letter, s / 2, y, text)
        return bmp
    }
}
