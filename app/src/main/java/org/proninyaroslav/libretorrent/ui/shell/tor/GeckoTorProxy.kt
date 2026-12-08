/*
 * This file is part of BitMellis, a fork of LibreTorrent.
 *
 * BitMellis is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.proninyaroslav.libretorrent.ui.shell.tor

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.WebExtension
import org.proninyaroslav.libretorrent.ui.shell.BrowserStore

/**
 * Routes GeckoView (and only GeckoView) through the built-in Tor.
 *
 * Mechanism (a): a tiny built-in WebExtension (assets/extensions/bitmellis_tor)
 * uses browser.proxy.onRequest; the app sends it the mode over native
 * messaging. While Tor is on but not connected every request goes to a dead
 * local proxy (never direct), and [BrowserStore] additionally refuses top-level
 * loads until the extension confirms "tor" with the current SOCKS port.
 * Runtime prefs (YAML, see BrowserStore.writeGeckoConfig) add
 * network.proxy.failover_direct=false and socks_remote_dns=true.
 *
 * Logs (TorManager.TAG): "gecko: proxy=tor socks=127.0.0.1:PORT",
 * "gecko: proxy=direct", "gecko: proxy=blocked (waiting for Tor)".
 */
object GeckoTorProxy {
    private const val TAG = TorManager.TAG
    const val EXTENSION_URI = "resource://android/assets/extensions/bitmellis_tor/"
    const val EXTENSION_ID = "tor-routing@bitmellis.app"
    private const val NATIVE_APP = "bitmellisTor"

    /** Mode the extension last confirmed ("direct", "block", "tor"); null = not yet. */
    var appliedMode by mutableStateOf<String?>(null)
        private set
    private var appliedPort = 0

    private var runtimeStarted = false
    private var port: WebExtension.Port? = null
    private var installFailed = false
    private var lastSentMode: String? = null
    private var lastLoggedDirectWithoutRuntime = false

    /**
     * True when the site browser may load pages: Tor off (direct), or Tor
     * connected and the extension confirmed routing to the current port.
     */
    val canLoad: Boolean
        get() {
            if (!TorManager.wantsTor()) return true
            val s = TorManager.state.value
            return s is TorState.Connected && appliedMode == "tor" && appliedPort == s.socksPort
        }

    /** BrowserStore: the GeckoRuntime was just created. Main thread. */
    fun install(runtime: GeckoRuntime) {
        runtimeStarted = true
        try {
            runtime.webExtensionController
                .ensureBuiltIn(EXTENSION_URI, EXTENSION_ID)
                .accept({ extension ->
                    if (extension == null) {
                        installFailed = true
                        Log.e(TAG, "error: gecko proxy extension missing")
                        return@accept
                    }
                    Log.i(TAG, "gecko: routing extension ${extension.metaData.version} installed")
                    extension.setMessageDelegate(messageDelegate, NATIVE_APP)
                }, { throwable ->
                    installFailed = true
                    // Fail closed: with Tor on, canLoad stays false (no direct loads).
                    Log.e(TAG, "error: gecko proxy extension install failed: $throwable")
                })
        } catch (e: Exception) {
            installFailed = true
            Log.e(TAG, "error: gecko proxy extension install failed: $e")
        }
    }

    private val messageDelegate = object : WebExtension.MessageDelegate {
        override fun onConnect(p: WebExtension.Port) {
            port = p
            lastSentMode = null
            p.setDelegate(portDelegate)
            push()
        }

        override fun onMessage(
            nativeApp: String,
            message: Any,
            sender: WebExtension.MessageSender
        ): GeckoResult<Any>? = null
    }

    private val portDelegate = object : WebExtension.PortDelegate {
        override fun onPortMessage(message: Any, p: WebExtension.Port) {
            val json = message as? JSONObject ?: return
            val mode = json.optString("applied")
            val confirmedPort = json.optInt("port", 0)
            val previous = appliedMode
            appliedPort = confirmedPort
            appliedMode = mode
            when (mode) {
                "tor" -> Log.i(TAG, "gecko: proxy=tor socks=127.0.0.1:$confirmedPort")
                "direct" -> Log.i(TAG, "gecko: proxy=direct")
                else -> Log.i(TAG, "gecko: proxy=blocked (waiting for Tor)")
            }
            if (canLoad && mode == desired().first) {
                // Loads refused while waiting for Tor run now; pages loaded
                // before Tor was switched on are reloaded through Tor.
                BrowserStore.onTorRoutingReady(reloadLoaded = mode == "tor" && previous != "tor")
            }
        }

        override fun onDisconnect(p: WebExtension.Port) {
            if (port === p) {
                port = null
                appliedMode = null
            }
        }
    }

    /** TorManager state or switch changed. Main thread. */
    fun onTorStateChanged() {
        if (!runtimeStarted) {
            // No browser yet: nothing to reroute. Still log for the record.
            if (!TorManager.wantsTor() && !lastLoggedDirectWithoutRuntime) {
                lastLoggedDirectWithoutRuntime = true
                Log.i(TAG, "gecko: proxy=direct (browser not started)")
            }
            if (TorManager.wantsTor()) lastLoggedDirectWithoutRuntime = false
            return
        }
        push()
    }

    private fun desired(): Pair<String, Int> {
        if (!TorManager.wantsTor()) return "direct" to 0
        val s = TorManager.state.value
        return if (s is TorState.Connected) "tor" to s.socksPort else "block" to 0
    }

    private fun push() {
        val (mode, socks) = desired()
        // Anything other than a confirmed "tor" with the right port blocks loads.
        if (mode != "tor" || appliedPort != socks) {
            if (appliedMode == "tor" && mode != "tor") appliedMode = "pending"
        }
        val p = port
        if (p == null) {
            if (installFailed && mode == "direct") Log.i(TAG, "gecko: proxy=direct (no routing extension)")
            return
        }
        val key = "$mode:$socks"
        if (key == lastSentMode) return
        lastSentMode = key
        try {
            p.postMessage(JSONObject().put("mode", mode).put("port", socks))
        } catch (e: Exception) {
            Log.e(TAG, "error: gecko proxy message: $e")
            lastSentMode = null
        }
    }
}
