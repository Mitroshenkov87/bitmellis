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

    /** Short label for logs: OFF, STARTING(NN), CONNECTED, ERROR(reason). */
    fun label(): String = when (this) {
        Off -> "OFF"
        is Starting -> "STARTING($progress)"
        is Connected -> "CONNECTED"
        is Error -> "ERROR(${reason.take(60)})"
    }
}

/**
 * fix18: the ONE Tor state holder for every view (Settings switch, status row,
 * toolbar onion, wait overlay, Gecko routing). [enabled] mirrors the persisted
 * pref (the single persisted truth); [phase] is the runtime phase. Invariant:
 * enabled == false implies phase == Off (both are written together).
 */
data class TorUi(val enabled: Boolean, val phase: TorState) {
    fun label(): String = "switch=${if (enabled) "ON" else "OFF"} phase=${phase.label()}"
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

    private val _ui = MutableStateFlow(TorUi(enabled = false, phase = TorState.Off))
    /** Single source of truth for all Tor UI (see [TorUi]). */
    val ui: StateFlow<TorUi> = _ui.asStateFlow()

    /** Current runtime phase (shortcut for ui.value.phase). */
    val phase: TorState get() = _ui.value.phase

    private var appContext: Context? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "BitMellisTor").apply { isDaemon = true }
    }

    // Main-thread state.
    private var generation = 0
    private var bound = false
    /** start() posted torrc work but has not bound yet (a second start would restart it). */
    private var startPending = false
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

    /**
     * Loads the persisted switch and starts Tor if it was left on. Idempotent;
     * called by MainShellActivity.onCreate and by the Site browser settings
     * page (restored fragments are created before the activity's call).
     * Nothing happens when the switch is off. Main thread.
     */
    @JvmStatic
    fun init(context: Context) {
        appContext = context.applicationContext
        val on = isEnabled(context)
        if (on) {
            start()
        } else if (_ui.value.enabled || _ui.value.phase !is TorState.Off) {
            stop(enabledAfter = false)
        }
    }

    /**
     * Settings switch / "Turn Tor off". Pref first (persisted truth), then the
     * state holder, then the service. All start/stop work is serialised on the
     * main thread (posted there if called elsewhere); TorService itself waits
     * for a previous tor instance to exit (its static run lock).
     */
    fun setEnabled(context: Context, enabled: Boolean) {
        appContext = context.applicationContext
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { setEnabled(context, enabled) }
            return
        }
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
        Log.i(TAG, "switch: ${if (enabled) "ON" else "OFF"}")
        if (enabled) {
            start()
        } else {
            stop(enabledAfter = false)
        }
    }

    /** Views log every (re)bind so CI can cross-check the switch, status and onion. */
    fun logUi(source: String, ui: TorUi, extra: String = "") {
        Log.i(TAG, "ui: ${ui.label()} src=$source${if (extra.isEmpty()) "" else " $extra"}")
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
            // Restart without passing through Off (switch and onion stay on).
            stop(enabledAfter = true, publish = false)
            start()
        }
    }

    /** True if Tor is on (switch) — the browser must then never load directly. */
    fun wantsTor(): Boolean = _ui.value.enabled

    private fun setState(s: TorState, enabled: Boolean = _ui.value.enabled) {
        _ui.value = TorUi(enabled, if (enabled) s else TorState.Off)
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
        // enabled=true is published together with the new phase (no
        // transient "switch=ON phase=OFF").
        if (bound || startPending) {
            if (!_ui.value.enabled) _ui.value = _ui.value.copy(enabled = true)
            return
        }
        if (!torLibraryAvailable()) {
            setState(TorState.Error(context.getString(R.string.tor_error_abi)), enabled = true)
            Log.e(TAG, "error: Tor not available on this device ABI")
            return
        }
        val gen = ++generation
        startPending = true
        setState(TorState.Starting(0), enabled = true)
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
                        startPending = false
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
        startPending = false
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
                val current = _ui.value.phase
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

    /**
     * Stops Tor and the pluggable transports. Main thread. [enabledAfter] is
     * written together with phase Off (one emission); [publish] = false keeps
     * the current state for a restart (start() publishes Starting next).
     */
    private fun stop(enabledAfter: Boolean, publish: Boolean = true) {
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
        startPending = false
        service = null
        worker.execute { stopTransports() }
        if (publish) {
            setState(TorState.Off, enabledAfter)
            Log.i(TAG, "state: OFF")
            TorGuard.relog()
        }
    }

    /** Settings / toolbar "New identity": SIGNAL NEWNYM. */
    fun newIdentity(context: Context) {
        val app = context.applicationContext
        if (_ui.value.phase !is TorState.Connected) return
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
                if (bound && _ui.value.phase !is TorState.Off) {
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
