/*
 * This file is part of SiteTorrent, a fork of LibreTorrent.
 *
 * SiteTorrent is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.proninyaroslav.libretorrent.ui.shell

import android.content.Context
import android.content.SharedPreferences

/**
 * Shell-specific preferences (browser home page, one-time prompts), kept in
 * their own SharedPreferences file, separate from LibreTorrent's settings.
 */
object ShellPreferences {
    private const val PREFS_NAME = "sitetorrent_shell"
    private const val KEY_HOME_PAGE = "home_page"
    private const val KEY_HOME_PAGE_PROMPT_SHOWN = "home_page_prompt_shown"

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /**
     * The user-configured home page URL. Empty means the built-in start page
     * ([BrowserStore.START_PAGE_URL]).
     */
    /**
     * Starts loading the preferences file on SharedPreferences' own background
     * thread (getSharedPreferences only kicks off the load), so the shell's
     * first reads on the main thread (BrowserStore.homeUrl at startup) don't
     * block on disk. Call from Application.onCreate.
     */
    @JvmStatic
    fun preload(context: Context) {
        prefs(context)
    }

    fun homePage(context: Context): String =
        prefs(context).getString(KEY_HOME_PAGE, "").orEmpty()

    /** Stores the home page; blank input resets to the built-in start page. */
    fun setHomePage(context: Context, url: String) {
        prefs(context).edit().putString(KEY_HOME_PAGE, normalizeHomePage(url)).apply()
    }

    fun homePagePromptShown(context: Context): Boolean =
        prefs(context).getBoolean(KEY_HOME_PAGE_PROMPT_SHOWN, false)

    fun setHomePagePromptShown(context: Context) {
        prefs(context).edit().putBoolean(KEY_HOME_PAGE_PROMPT_SHOWN, true).apply()
    }

    /**
     * Normalizes user input for the home page: trims, and adds https:// when
     * no scheme is given. Blank stays blank (= built-in start page).
     */
    fun normalizeHomePage(input: String): String {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return ""
        return if (trimmed.contains("://")) trimmed else "https://$trimmed"
    }
}
