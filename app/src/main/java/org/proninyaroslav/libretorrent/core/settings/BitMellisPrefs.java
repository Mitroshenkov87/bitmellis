/*
 * This file is part of BitMellis, a fork of LibreTorrent.
 *
 * BitMellis is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.proninyaroslav.libretorrent.core.settings;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;
import androidx.preference.PreferenceManager;

import com.mitroshenkov.bitmellis.R;

/**
 * BitMellis-only preferences (Settings > Network seeding limits, Settings >
 * Player). They live in the default SharedPreferences next to the stock
 * LibreTorrent keys, are written directly by the (persistent) Preference
 * widgets and read here; SettingsRepository is not involved.
 * Stored as strings (ListPreference values).
 */
public final class BitMellisPrefs {
    /* Defaults reproduce the behaviour before these settings existed. */
    public static final long DEFAULT_PLAYER_HIDE_DELAY_MS = 3000L;
    public static final int DEFAULT_PLAYER_SEEK_STEP_S = 10;
    public static final String AUDIO_LANGUAGE_AUTO = "auto";

    private BitMellisPrefs() {
    }

    private static SharedPreferences prefs(@NonNull Context context) {
        return PreferenceManager.getDefaultSharedPreferences(context.getApplicationContext());
    }

    private static String string(@NonNull Context context, int keyRes, @NonNull String def) {
        try {
            String v = prefs(context).getString(context.getString(keyRes), def);
            return v == null ? def : v;
        } catch (ClassCastException e) {
            return def;
        }
    }

    private static double number(@NonNull Context context, int keyRes, double def) {
        try {
            return Double.parseDouble(string(context, keyRes, Double.toString(def)));
        } catch (NumberFormatException e) {
            return def;
        }
    }

    /** Stop seeding when the share ratio reaches this value; 0 = never. */
    public static double seedRatioLimit(@NonNull Context context) {
        return Math.max(0, number(context, R.string.pref_key_seed_ratio_limit, 0));
    }

    /** Stop seeding after this many minutes of seeding; 0 = never. */
    public static long seedTimeLimitMinutes(@NonNull Context context) {
        return Math.max(0, (long) number(context, R.string.pref_key_seed_time_limit, 0));
    }

    /** Player bar auto-hide delay while playing, in ms. */
    public static long playerHideDelayMs(@NonNull Context context) {
        long v = (long) number(context, R.string.pref_key_player_hide_delay,
                DEFAULT_PLAYER_HIDE_DELAY_MS);
        return v >= 1000 ? v : DEFAULT_PLAYER_HIDE_DELAY_MS;
    }

    /** Rewind/forward step of the player, in seconds. */
    public static int playerSeekStepSeconds(@NonNull Context context) {
        int v = (int) number(context, R.string.pref_key_player_seek_step,
                DEFAULT_PLAYER_SEEK_STEP_S);
        return v > 0 ? v : DEFAULT_PLAYER_SEEK_STEP_S;
    }

    /**
     * Preferred audio track language (ISO 639-1, e.g. "en"), or null for the
     * player's own choice.
     */
    public static String playerAudioLanguage(@NonNull Context context) {
        String v = string(context, R.string.pref_key_player_audio_language, AUDIO_LANGUAGE_AUTO).trim();
        return v.isEmpty() || AUDIO_LANGUAGE_AUTO.equals(v) ? null : v;
    }
}
