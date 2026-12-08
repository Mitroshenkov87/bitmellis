/*
 * This file is part of BitMellis, a fork of LibreTorrent.
 *
 * BitMellis is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.proninyaroslav.libretorrent.core.system;

import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * BitMellis (fix17): libtorrent must NEVER go through the built-in Tor. Tor is
 * for the site browser only (GeckoView, see ui/shell/tor/TorManager). The
 * session code never sets a Tor proxy; this guard is the explicit assertion
 * at the point where the libtorrent SettingsPack proxy fields are built
 * (TorrentSessionImpl.applyProxy). If the user's own (stock) proxy setting
 * happens to point at the built-in Tor SOCKS listener, the proxy is dropped
 * for libtorrent and an error is logged.
 */
public final class TorGuard {
    public static final String TAG = "BitMellisTor";

    /** Current SOCKS port of the built-in Tor, 0 while Tor is not connected. */
    private static volatile int torSocksPort = 0;
    private static volatile String lastVerdict = "TorGuard: libtorrent direct (session not started)";

    private TorGuard() {
    }

    public static void setTorSocksPort(int port) {
        torSocksPort = port;
    }

    /**
     * Called for every libtorrent SettingsPack. Returns false if the proxy must
     * not be applied (it points at the built-in Tor), true otherwise.
     */
    public static boolean checkLibtorrentProxy(boolean proxyEnabled, @Nullable String host, int port) {
        int tor = torSocksPort;
        boolean loopback = host != null && (host.equals("127.0.0.1") || host.equalsIgnoreCase("localhost")
                || host.equals("::1"));
        if (proxyEnabled && loopback && tor > 0 && port == tor) {
            lastVerdict = "TorGuard: libtorrent direct (user proxy " + host + ":" + port
                    + " is the built-in Tor port; ignored for torrents)";
            Log.e(TAG, lastVerdict);
            return false;
        }
        lastVerdict = proxyEnabled
                ? "TorGuard: libtorrent direct (own proxy " + host + ":" + port + ", never Tor)"
                : "TorGuard: libtorrent direct";
        Log.i(TAG, lastVerdict);
        return true;
    }

    /** Re-logs the last verdict (TorManager calls this on each Tor state change). */
    public static void relog() {
        Log.i(TAG, lastVerdict);
    }

    @NonNull
    public static String lastVerdict() {
        return lastVerdict;
    }
}
