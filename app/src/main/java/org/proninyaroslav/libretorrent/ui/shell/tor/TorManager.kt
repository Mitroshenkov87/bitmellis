/*
 * This file is part of BitMellis, a fork of LibreTorrent.
 *
 * BitMellis is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.proninyaroslav.libretorrent.ui.shell.tor

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.SharedPreferences
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import com.mitroshenkov.bitmellis.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.proninyaroslav.libretorrent.core.system.TorGuard
import org.torproject.jni.TorService
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Built-in Tor state for the site browser. */
sealed class TorState {
    data object Off : TorState()
    data class Starting(val progress: Int, val summary: String = "") : TorState()
    data class Connected(val socksPort: Int) : TorState()
    data class Error(val reason: String) : TorState()
}

/**
 * Built-in Tor for the SITE BROWSER ONLY (fix17).
 *
 * Tor (tor-android's in-process [TorService], bound, never started as a
 * foreground/background service) runs only while Settings > Site browser >
 * "Open sites through Tor" is on: bound when switched on (and at app start if
 * the pref is on), unbound when switched off. Optional bridges run through
 * IPtProxy (obfs4/meek_lite/webtunnel via lyrebird, snowflake).
 *
 * GeckoView is pointed at the SOCKS port by [GeckoTorProxy]. libtorrent never
 * uses this Tor (see core/system/TorGuard).
 *
 * Logs under [TAG] for CI: "bootstrap: NN%", "state: CONNECTED socks=127.0.0.1:PORT",
 * "state: OFF", "newnym: ok", "error: ...".
 */
object TorManager {
    const val TAG = "BitMellisTor"

    // Preference keys (stored in the shell's own SharedPreferences file).
    const val KEY_ENABLED = "pref_key_site_tor_enabled"
    const val KEY_BRIDGES = "pref_key_site_tor_bridges"
    const val KEY_CUSTOM_BRIDGES = "pref_key_site_tor_custom_bridges"
    private const val PREFS_NAME = "bitmellis_shell"

    private const val POLL_MS = 500L

    private val _state = MutableStateFlow<TorState>(TorState.Off)
    val state: StateFlow<TorState> = _state.asStateFlow()

    private val _enabled = MutableStateFlow(false)
    /** The "Open sites through Tor" switch (observable copy of the pref). */
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private var appContext: Context? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "BitMellisTor").apply { isDaemon = true }
    }

    // Main-thread state.
    private var generation = 0
    private var bound = false
    private var connection: ServiceConnection? = null
    @Volatile private var service: TorService? = null
    private var receiverRegistered = false

    // Worker-thread state.
    private var ptController: IPtProxy.Controller? = null
    private val ptStarted = mutableSetOf<String>()

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, false)

    fun bridgeMode(context: Context): BridgeMode =
        BridgeMode.fromId(prefs(context).getString(KEY_BRIDGES, BridgeMode.NONE.id))

    fun customBridges(context: Context): String =
        prefs(context).getString(KEY_CUSTOM_BRIDGES, "").orEmpty()

    /** Application.onCreate: starts Tor if the switch was left on. Nothing happens when off. */
    @JvmStatic
    fun init(context: Context) {
        appContext = context.applicationContext
        _enabled.value = isEnabled(context)
        if (_enabled.value) start()
    }

    /** Settings switch. */
    fun setEnabled(context: Context, enabled: Boolean) {
        appContext = context.applicationContext
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
        _enabled.value = enabled
        if (enabled) start() else stop()
    }

    /** Bridges changed: stores them and restarts Tor if it is on. */
    fun setBridges(context: Context, mode: BridgeMode, customText: String? = null) {
        appContext = context.applicationContext
        prefs(context).edit().apply {
            putString(KEY_BRIDGES, mode.id)
            if (customText != null) putString(KEY_CUSTOM_BRIDGES, customText)
        }.apply()
        Log.i(TAG, "bridges: ${mode.id}")
        if (isEnabled(context)) {
            stop(logOff = false)
            start()
        }
    }

    /** True if Tor is on (switch) — the browser must then never load directly. */
    fun wantsTor(): Boolean = _enabled.value

    private fun setState(s: TorState) {
        _state.value = s
        TorGuard.setTorSocksPort((s as? TorState.Connected)?.socksPort ?: 0)
        mainHandler.post { GeckoTorProxy.onTorStateChanged() }
    }

    private fun torLibraryAvailable(): Boolean = try {
        System.loadLibrary("tor")
        true
    } catch (t: Throwable) {
        Log.e(TAG, "error: libtor.so not loadable: $t")
        false
    }

    private fun start() {
        val context = appContext ?: return
        if (bound) return
        if (!torLibraryAvailable()) {
            setState(TorState.Error(context.getString(R.string.tor_error_abi)))
            Log.e(TAG, "error: Tor not available on this device ABI")
            return
        }
        val gen = ++generation
        setState(TorState.Starting(0))
        Log.i(TAG, "bootstrap: 0%")
        TorGuard.relog()
        registerReceiver(context)
        val mode = bridgeMode(context)
        val custom = customBridges(context)
        worker.execute {
            val torrc = try {
                buildTorrc(context, mode, custom)
            } catch (t: Throwable) {
                Log.e(TAG, "error: bridges: $t")
                mainHandler.post {
                    if (gen == generation) {
                        setState(TorState.Error(context.getString(R.string.tor_error_bridges,
                            t.message ?: t.javaClass.simpleName)))
                    }
                }
                return@execute
            }
            try {
                TorService.getTorrc(context).writeText(torrc)
            } catch (t: Throwable) {
                Log.e(TAG, "error: torrc: $t")
            }
            mainHandler.post { if (gen == generation) bind(context, gen) }
        }
    }

    private fun bind(context: Context, gen: Int) {
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                if (gen != generation) return
                service = (binder as? TorService.LocalBinder)?.service
                worker.execute { poll(gen) }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                if (gen != generation) return
                service = null
                fail("Tor service stopped")
            }
        }
        connection = conn
        bound = try {
            context.bindService(Intent(context, TorService::class.java), conn, Context.BIND_AUTO_CREATE)
        } catch (t: Throwable) {
            Log.e(TAG, "error: bind: $t")
            false
        }
        if (!bound) {
            connection = null
            fail("Could not start Tor")
        }
    }

    /** Worker thread: follows bootstrap progress until 100%, then reads the SOCKS port. */
    private fun poll(gen: Int) {
        if (gen != generation) return
        val control = service?.torControlConnection
        if (control == null) {
            worker.schedule({ poll(gen) }, POLL_MS, TimeUnit.MILLISECONDS)
            return
        }
        try {
            val phase = control.getInfo("status/bootstrap-phase").orEmpty()
            val progress = Regex("""PROGRESS=(\d+)""").find(phase)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val summary = Regex("""SUMMARY="([^"]*)"""").find(phase)?.groupValues?.get(1).orEmpty()
            if (phase.startsWith("WARN")) {
                val warning = Regex("""WARNING="([^"]*)"""").find(phase)?.groupValues?.get(1).orEmpty()
                Log.w(TAG, "bootstrap warning: $warning ($summary)")
            }
            if (progress >= 100) {
                val listeners = control.getInfo("net/listeners/socks").orEmpty()
                val port = Regex(""":(\d+)""").findAll(listeners).lastOrNull()
                    ?.groupValues?.get(1)?.toIntOrNull() ?: 0
                if (port <= 0) {
                    worker.schedule({ poll(gen) }, POLL_MS, TimeUnit.MILLISECONDS)
                    return
                }
                mainHandler.post {
                    if (gen != generation) return@post
                    Log.i(TAG, "bootstrap: 100%")
                    Log.i(TAG, "state: CONNECTED socks=127.0.0.1:$port")
                    setState(TorState.Connected(port))
                    TorGuard.relog()
                }
                return
            }
            mainHandler.post {
                if (gen != generation) return@post
                val current = _state.value
                if (current !is TorState.Starting || current.progress != progress) {
                    Log.i(TAG, "bootstrap: $progress%")
                    setState(TorState.Starting(progress, summary))
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "control: $t")
            if (service?.torControlConnection == null || t is java.io.IOException) {
                mainHandler.post { if (gen == generation) fail("Tor stopped: ${t.message ?: t.javaClass.simpleName}") }
                return
            }
        }
        worker.schedule({ poll(gen) }, POLL_MS, TimeUnit.MILLISECONDS)
    }

    private fun fail(reason: String) {
        Log.e(TAG, "error: $reason")
        setState(TorState.Error(reason))
    }

    /** Stops Tor and the pluggable transports; state OFF. Main thread. */
    private fun stop(logOff: Boolean = true) {
        val context = appContext ?: return
        generation++
        connection?.let {
            try {
                context.unbindService(it)
            } catch (t: Throwable) {
                Log.w(TAG, "unbind: $t")
            }
        }
        connection = null
        bound = false
        service = null
        worker.execute { stopTransports() }
        setState(TorState.Off)
        if (logOff) {
            Log.i(TAG, "state: OFF")
            TorGuard.relog()
        }
    }

    /** Settings / toolbar "New identity": SIGNAL NEWNYM. */
    fun newIdentity(context: Context) {
        val app = context.applicationContext
        if (_state.value !is TorState.Connected) return
        worker.execute {
            val ok = try {
                val control = service?.torControlConnection ?: throw IllegalStateException("no control connection")
                control.signal("NEWNYM")
                Log.i(TAG, "newnym: ok")
                true
            } catch (t: Throwable) {
                Log.e(TAG, "error: newnym: $t")
                false
            }
            mainHandler.post {
                Toast.makeText(
                    app,
                    if (ok) R.string.tor_new_identity_done else R.string.tor_new_identity_failed,
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun registerReceiver(context: Context) {
        if (receiverRegistered) return
        receiverRegistered = true
        LocalBroadcastManager.getInstance(context).registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                // Only errors are used: status broadcasts carry no instance id, a
                // previous instance's STOPPING would race with a bridge restart.
                val text = intent?.getStringExtra(Intent.EXTRA_TEXT) ?: "unknown"
                if (bound && _state.value !is TorState.Off) {
                    fail(text.take(120))
                }
            }
        }, IntentFilter(TorService.ACTION_ERROR))
    }

    // ---- torrc / pluggable transports (worker thread) ----

    private fun buildTorrc(context: Context, mode: BridgeMode, custom: String): String {
        stopTransports()
        val sb = StringBuilder()
        sb.append("# Written by BitMellis (site browser Tor). Rewritten on every start.\n")
        sb.append("SocksPort 127.0.0.1:auto\n")
        sb.append("HTTPTunnelPort 0\n")
        sb.append("ClientOnly 1\n")
        sb.append("AvoidDiskWrites 1\n")
        val bridges: List<String> = when (mode) {
            BridgeMode.NONE -> emptyList()
            BridgeMode.OBFS4 -> TorBridges.OBFS4
            BridgeMode.SNOWFLAKE -> TorBridges.SNOWFLAKE
            BridgeMode.CUSTOM -> TorBridges.parseCustom(custom)
                ?: throw IllegalArgumentException("custom bridge lines are invalid")
        }
        if (bridges.isNotEmpty()) {
            val transports = bridges.map { TorBridges.transportOf(it) }.toSet() - "vanilla"
            for (t in transports) {
                val port = startTransport(context, t)
                sb.append("ClientTransportPlugin ").append(t).append(" socks5 127.0.0.1:")
                    .append(port).append('\n')
            }
            sb.append("UseBridges 1\n")
            bridges.forEach { sb.append("Bridge ").append(it).append('\n') }
        }
        Log.i(TAG, "torrc: bridges=${mode.id} lines=${bridges.size}")
        return sb.toString()
    }

    private fun ptName(transport: String): String = when (transport) {
        "obfs4" -> IPtProxy.IPtProxy.Obfs4
        "meek_lite" -> IPtProxy.IPtProxy.MeekLite
        "webtunnel" -> IPtProxy.IPtProxy.Webtunnel
        "snowflake" -> IPtProxy.IPtProxy.Snowflake
        else -> throw IllegalArgumentException("unsupported transport $transport")
    }

    private fun startTransport(context: Context, transport: String): Long {
        val controller = ptController ?: run {
            val dir = File(context.filesDir, "tor_pt_state").apply { mkdirs() }
            IPtProxy.IPtProxy.newController(dir.absolutePath, false, false, "WARN", ptEvents)
                .also { ptController = it }
        }
        val name = ptName(transport)
        if (transport == "snowflake") {
            controller.snowflakeBrokerUrl = TorBridges.SNOWFLAKE_BROKER
            controller.snowflakeFrontDomains = TorBridges.SNOWFLAKE_FRONTS
            controller.snowflakeIceServers = TorBridges.SNOWFLAKE_ICE
        }
        controller.start(name, "")
        ptStarted.add(name)
        val port = controller.port(name)
        Log.i(TAG, "transport: $transport socks5=127.0.0.1:$port")
        if (port <= 0) throw IllegalStateException("$transport did not start")
        return port
    }

    private val ptEvents = object : IPtProxy.OnTransportEvents {
        override fun connected(name: String?) {
            Log.i(TAG, "transport connected: $name")
        }

        override fun error(name: String?, error: java.lang.Exception?) {
            Log.w(TAG, "transport error: $name: ${error?.message}")
        }

        override fun stopped(name: String?, error: java.lang.Exception?) {
            Log.i(TAG, "transport stopped: $name${error?.message?.let { " ($it)" } ?: ""}")
        }
    }

    private fun stopTransports() {
        val controller = ptController ?: return
        for (name in ptStarted) {
            try {
                controller.stop(name)
            } catch (t: Throwable) {
                Log.w(TAG, "transport stop $name: $t")
            }
        }
        ptStarted.clear()
    }
}
