/*
 * This file is part of BitMellis, a fork of LibreTorrent.
 *
 * BitMellis is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.proninyaroslav.libretorrent.ui.shell

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.StorageController
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebResponse
import com.mitroshenkov.bitmellis.R
import org.proninyaroslav.libretorrent.ui.shell.sites.SiteProfiles
import org.proninyaroslav.libretorrent.ui.shell.tor.GeckoTorProxy
import org.proninyaroslav.libretorrent.ui.shell.tor.TorManager
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Callbacks from the embedded browser into the shell activity. */
interface BrowserActionHandler {
    /** A magnet: link was activated; hand it to LibreTorrent's add-torrent flow. */
    fun onMagnetLink(uri: Uri)

    /** A .torrent download was saved to [file]; hand it to the add-torrent flow. */
    fun onTorrentFile(file: File)

    /** Any other download; not supported yet. */
    fun onUnsupportedDownload(name: String)
}

/** One browser tab: a GeckoSession plus observable UI state. */
class BrowserTab(val session: GeckoSession) {
    var title by mutableStateOf("")
    var url by mutableStateOf("")
    var progress by mutableIntStateOf(0)
    var loading by mutableStateOf(false)
    var canGoBack by mutableStateOf(false)
    var canGoForward by mutableStateOf(false)
    /** Web load refused while Tor is on but not connected; loaded once routing is ready. */
    var pendingUri: String? = null
}

sealed interface UBlockState {
    data object Installing : UBlockState
    data class Ready(val version: String, val optionsUrl: String?, val tookMs: Long) : UBlockState
    data class Failed(val reason: String) : UBlockState
}

/**
 * App-wide singleton holding the single GeckoRuntime and all open browser tabs.
 * Living outside the activity lets tabs survive bottom-nav switches and
 * activity recreation; nothing survives process death, by design.
 *
 * Sessions are regular (non-private), so cookies and logins persist in the
 * default Gecko profile across restarts.
 */
object BrowserStore {
    private const val TAG = "BrowserStore"

    /**
     * Built-in neutral start page (APK asset), used as the home page when the
     * user has not configured one (see [ShellPreferences.homePage]).
     */
    const val START_PAGE_URL = "resource://android/assets/startpage/index.html"

    /** DuckDuckGo HTML endpoint for address-bar input that is not a URL. */
    private const val SEARCH_URL_PREFIX = "https://html.duckduckgo.com/html/?q="

    /** Bundled uBlock Origin (GPL-3.0), installed as a built-in WebExtension. */
    private const val UBLOCK_EXTENSION_URI = "resource://android/assets/extensions/ublock0/"
    private const val UBLOCK_EXTENSION_ID = "uBlock0@raymondhill.net"

    val tabs = mutableStateListOf<BrowserTab>()
    var currentIndex by mutableIntStateOf(0)
    var actionHandler: BrowserActionHandler? = null

    private var runtime: GeckoRuntime? = null
    private var uBlockExtension: WebExtension? = null
    private var appContext: Context? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val _uBlockState = MutableStateFlow<UBlockState>(UBlockState.Installing)
    val uBlockState = _uBlockState.asStateFlow()

    /**
     * Home page of the active site profile (fix14); for the default profile
     * the configured home page, or the built-in start page when unset.
     */
    fun homeUrl(context: Context): String {
        SiteProfiles.activeHomeUrl(context)?.let { return it }
        val configured = ShellPreferences.homePage(context)
        return configured.ifBlank { START_PAGE_URL }
    }

    fun isStartPage(url: String): Boolean = url == START_PAGE_URL

    /**
     * Turns address-bar input into a loadable URL: text with a scheme is used
     * as-is; text whose host part contains a dot gets an https:// prefix;
     * anything else is searched via DuckDuckGo (HTML endpoint). Returns null
     * for blank input.
     */
    fun normalizeAddress(input: String): String? {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.contains("://") || trimmed.startsWith("about:") ||
            trimmed.startsWith("moz-extension:") || trimmed.startsWith("magnet:")
        ) {
            return trimmed
        }
        val hostPart = trimmed.substringBefore('/')
        return if (hostPart.contains('.')) {
            "https://$trimmed"
        } else {
            SEARCH_URL_PREFIX + Uri.encode(trimmed)
        }
    }

    private fun runtime(context: Context): GeckoRuntime {
        return runtime ?: synchronized(this) {
            runtime ?: createRuntime(context.applicationContext).also {
                runtime = it
                installUBlockOrigin(it)
                // fix17: built-in Tor routing extension (site browser only).
                GeckoTorProxy.install(it)
            }
        }
    }

    /**
     * fix17: static Gecko prefs via GeckoView's config file (read at runtime
     * creation, also in release builds when the path is set explicitly):
     * a proxy that fails (Tor not ready) must never fall back to a direct
     * connection, DNS goes through SOCKS, WebRTC ICE stays behind a proxy.
     * Harmless while Tor is off (no proxy configured by the app).
     */
    private fun createRuntime(context: Context): GeckoRuntime {
        val builder = GeckoRuntimeSettings.Builder()
        try {
            val config = File(context.filesDir, "geckoview-config.yaml")
            config.writeText(
                "prefs:\n" +
                        "  network.proxy.failover_direct: false\n" +
                        "  network.proxy.socks_remote_dns: true\n" +
                        "  media.peerconnection.ice.proxy_only_if_behind_proxy: true\n"
            )
            builder.configFilePath(config.absolutePath)
        } catch (e: Exception) {
            Log.e(TAG, "gecko config not written", e)
        }
        return GeckoRuntime.create(context, builder.build())
    }

    /**
     * fix17: Tor routing became ready (or Tor was switched off): run the
     * loads refused while waiting; with [reloadLoaded] also reload pages that
     * were loaded before Tor was switched on, so they come through Tor.
     */
    fun onTorRoutingReady(reloadLoaded: Boolean) {
        for (tab in tabs) {
            val pending = tab.pendingUri
            if (pending != null) {
                tab.pendingUri = null
                tab.session.loadUri(pending)
            } else if (reloadLoaded && (tab.url.startsWith("http://") || tab.url.startsWith("https://"))) {
                tab.session.reload()
            }
        }
    }

    private fun installUBlockOrigin(runtime: GeckoRuntime) {
        _uBlockState.value = UBlockState.Installing
        uBlockExtension = null
        val startedAt = android.os.SystemClock.elapsedRealtime()
        try {
            runtime.webExtensionController
                .ensureBuiltIn(UBLOCK_EXTENSION_URI, UBLOCK_EXTENSION_ID)
                .accept({ extension ->
                    if (extension == null) {
                        uBlockInstallFailed(IllegalStateException("ensureBuiltIn returned no extension"))
                        return@accept
                    }
                    val tookMs = android.os.SystemClock.elapsedRealtime() - startedAt
                    uBlockExtension = extension
                    val version = extension.metaData?.version.orEmpty()
                    val optionsUrl = extension.metaData?.optionsPageUrl
                    _uBlockState.value = UBlockState.Ready(version, optionsUrl, tookMs)
                    Log.i(
                        TAG,
                        "uBlock Origin installed, version $version, options: $optionsUrl, took $tookMs ms"
                    )
                }, { throwable ->
                    uBlockInstallFailed(throwable ?: Throwable("unknown error"))
                })
        } catch (e: Exception) {
            uBlockInstallFailed(e)
        }
    }

    private fun uBlockInstallFailed(throwable: Throwable) {
        val reason = throwable.message ?: throwable.javaClass.simpleName
        uBlockExtension = null
        _uBlockState.value = UBlockState.Failed(reason)
        Log.e(TAG, "uBlock Origin install failed: $reason", throwable)
    }

    fun retryUBlockInstall(context: Context) {
        appContext = context.applicationContext
        installUBlockOrigin(runtime(context))
    }

    /** Opens uBlock Origin's options page, or reports/retries a failed install. */
    fun openUBlockDashboard(context: Context) {
        appContext = context.applicationContext
        when (val state = _uBlockState.value) {
            UBlockState.Installing -> showUBlockToast(context, R.string.shell_ublock_not_ready)
            is UBlockState.Failed -> {
                showUBlockToast(context, R.string.shell_ublock_failed)
                retryUBlockInstall(context)
            }
            is UBlockState.Ready -> {
                val url = state.optionsUrl
                if (url == null) {
                    showUBlockToast(context, R.string.shell_ublock_failed)
                    retryUBlockInstall(context)
                    return
                }
                val tab = newTab(context, loadHome = false)
                tab.session.loadUri(url)
            }
        }
    }

    private fun showUBlockToast(context: Context, message: Int) {
        mainHandler.post { Toast.makeText(context, message, Toast.LENGTH_SHORT).show() }
    }

    /**
     * Settings > Site browser > Clear browsing data: cookies, site storage,
     * cache, history and permissions of the Gecko profile (open tabs stay
     * open). [onDone] runs on the main thread with true on success.
     * Main thread only (may create the GeckoRuntime).
     */
    fun clearBrowsingData(context: Context, onDone: (Boolean) -> Unit) {
        try {
            runtime(context).storageController
                .clearData(StorageController.ClearFlags.ALL)
                .accept({
                    Log.i(TAG, "browsing data cleared")
                    mainHandler.post { onDone(true) }
                }, { throwable ->
                    Log.e(TAG, "clear browsing data failed", throwable)
                    mainHandler.post { onDone(false) }
                })
        } catch (e: Exception) {
            Log.e(TAG, "clear browsing data failed", e)
            mainHandler.post { onDone(false) }
        }
    }

    fun ensureTab(context: Context) {
        appContext = context.applicationContext
        if (tabs.isEmpty()) newTab(context)
    }

    val currentTab: BrowserTab?
        get() = tabs.getOrNull(currentIndex)

    fun newTab(
        context: Context,
        loadHome: Boolean = true,
        openSession: Boolean = true
    ): BrowserTab {
        appContext = context.applicationContext
        val session = GeckoSession()
        val tab = BrowserTab(session)

        session.setNavigationDelegate(object : GeckoSession.NavigationDelegate {
            override fun onLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest
            ): GeckoResult<AllowOrDeny> {
                val uri = request.uri
                return when {
                    uri.startsWith("magnet:") -> {
                        actionHandler?.onMagnetLink(Uri.parse(uri))
                        GeckoResult.fromValue(AllowOrDeny.DENY)
                    }
                    // fix17: Tor on but routing not ready -> never load directly.
                    (uri.startsWith("http://") || uri.startsWith("https://")) &&
                            !GeckoTorProxy.canLoad -> {
                        tab.pendingUri = uri
                        Log.i(TorManager.TAG, "gecko: load held until Tor is connected")
                        GeckoResult.fromValue(AllowOrDeny.DENY)
                    }
                    uri.startsWith("http://") ||
                            uri.startsWith("https://") ||
                            // Built-in start page and other bundled assets.
                            uri.startsWith("resource://android/") ||
                            // Built-in extensions (uBlock Origin dashboard).
                            uri.startsWith("moz-extension:") ||
                            uri.startsWith("about:") ->
                        GeckoResult.fromValue(AllowOrDeny.ALLOW)
                    // Never hand anything to the system browser or other apps.
                    else -> GeckoResult.fromValue(AllowOrDeny.DENY)
                }
            }

            override fun onNewSession(
                session: GeckoSession,
                uri: String
            ): GeckoResult<GeckoSession>? {
                return try {
                    val context = appContext ?: return null
                    val tab = newTab(context, loadHome = false, openSession = false)
                    Log.i(TAG, "new-session: returned unopened tab for $uri")
                    GeckoResult.fromValue(tab.session)
                } catch (throwable: Throwable) {
                    Log.e(TAG, "new-session: failed for $uri", throwable)
                    null
                }
            }

            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
                tab.canGoBack = canGoBack
            }

            override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
                tab.canGoForward = canGoForward
            }
        })

        session.setContentDelegate(object : GeckoSession.ContentDelegate {
            override fun onTitleChange(session: GeckoSession, title: String?) {
                tab.title = title.orEmpty()
                if (TorManager.wantsTor() && tab.url.startsWith("http")) {
                    Log.i(TorManager.TAG, "title: ${tab.title.take(120)}")
                }
            }

            override fun onExternalResponse(session: GeckoSession, response: WebResponse) {
                handleExternalResponse(response)
            }
        })

        session.setProgressDelegate(object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) {
                tab.url = url
                tab.loading = true
                tab.progress = 0
            }

            override fun onPageStop(session: GeckoSession, success: Boolean) {
                tab.loading = false
                tab.progress = 100
            }

            override fun onProgressChange(session: GeckoSession, progress: Int) {
                tab.progress = progress
            }
        })

        if (openSession) {
            session.open(runtime(context))
            if (loadHome) {
                session.loadUri(homeUrl(context))
            }
        }
        tabs.add(tab)
        currentIndex = tabs.lastIndex
        return tab
    }

    fun selectTab(index: Int) {
        if (index in tabs.indices) currentIndex = index
    }

    fun closeTab(index: Int) {
        if (index !in tabs.indices) return
        tabs.removeAt(index).session.close()
        when {
            tabs.isEmpty() -> appContext?.let { newTab(it) }
            currentIndex > tabs.lastIndex -> currentIndex = tabs.lastIndex
        }
    }

    /** Navigates back in the current tab; returns true if the press was consumed. */
    fun goBack(): Boolean {
        val tab = currentTab ?: return false
        if (!tab.canGoBack) return false
        tab.session.goBack()
        return true
    }

    private fun handleExternalResponse(response: WebResponse) {
        val contentType = header(response, "Content-Type")
            ?.substringBefore(';')?.trim()?.lowercase()
        val fileName = fileNameFromDisposition(header(response, "Content-Disposition"))
            ?: Uri.parse(response.uri).lastPathSegment
        val isTorrent = contentType == "application/x-bittorrent" ||
                response.uri.substringBefore('?').endsWith(".torrent", ignoreCase = true) ||
                fileName?.endsWith(".torrent", ignoreCase = true) == true
        val body = response.body
        if (!isTorrent || body == null) {
            mainHandler.post { actionHandler?.onUnsupportedDownload(fileName ?: response.uri) }
            return
        }
        val context = appContext ?: return
        val name = (fileName?.takeIf { it.endsWith(".torrent", ignoreCase = true) }
            ?: "download.torrent").replace(Regex("""[/\\]"""), "_")
        ioExecutor.execute {
            try {
                val dir = File(context.cacheDir, "torrents").apply { mkdirs() }
                val outFile = File(dir, "${System.currentTimeMillis()}-$name")
                body.use { input -> FileOutputStream(outFile).use { input.copyTo(it) } }
                mainHandler.post { actionHandler?.onTorrentFile(outFile) }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to save torrent file", e)
                mainHandler.post { actionHandler?.onUnsupportedDownload(name) }
            }
        }
    }

    private fun header(response: WebResponse, name: String): String? =
        response.headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    private fun fileNameFromDisposition(disposition: String?): String? {
        if (disposition == null) return null
        val encoded = Regex("""filename\*=(?:UTF-8|utf-8)''([^;]+)""").find(disposition)
        if (encoded != null) return Uri.decode(encoded.groupValues[1].trim().trim('"'))
        return Regex("""filename="?([^";]+)"?""").find(disposition)?.groupValues?.get(1)?.trim()
    }
}
