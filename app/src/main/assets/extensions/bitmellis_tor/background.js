/*
 * BitMellis built-in extension (GPL-3.0-or-later): Tor routing for the site
 * browser. The app tells it the mode over native messaging (port name
 * "bitmellisTor"):
 *   {mode: "direct"}            -> no change (system / VPN route)
 *   {mode: "block"}             -> Tor is on but not connected: every request
 *                                  goes to a dead local proxy (fails, never direct)
 *   {mode: "tor", port: <int>}  -> SOCKS5 127.0.0.1:<port>, DNS through Tor
 * It answers {applied: mode, port} so the app knows when routing is in place.
 */
"use strict";

const PORT_NAME = "bitmellisTor";
const DEAD_PROXY = { type: "socks", host: "127.0.0.1", port: 9, proxyDNS: true, failoverTimeout: 1 };

let state = { mode: "direct", port: 0 };
let fromNative = false;
let nativePort = null;

// Until the app answers, use the last known mode: "tor" from the previous run
// becomes "block" (fail closed), anything else is direct.
const initialised = browser.storage.local.get("mode").then((stored) => {
  if (!fromNative && stored && (stored.mode === "tor" || stored.mode === "block")) {
    state = { mode: "block", port: 0 };
  }
}).catch(() => {});

function decide() {
  if (state.mode === "tor" && state.port > 0) {
    return { type: "socks", host: "127.0.0.1", port: state.port, proxyDNS: true, failoverTimeout: 5 };
  }
  if (state.mode === "block" || state.mode === "tor") {
    return DEAD_PROXY;
  }
  return undefined; // direct: keep the default (system) proxy decision
}

browser.proxy.onRequest.addListener(async () => {
  await initialised;
  return decide();
}, { urls: ["<all_urls>"] });

browser.proxy.onError.addListener((error) => {
  console.warn("BitMellis Tor routing: proxy error", error && error.message);
});

async function applyWebRtc() {
  try {
    const setting = browser.privacy.network.peerConnectionEnabled;
    if (state.mode === "direct") {
      await setting.clear({});
    } else {
      await setting.set({ value: false });
    }
  } catch (e) {
    console.warn("BitMellis Tor routing: WebRTC setting not available", e && e.message);
  }
}

function connect() {
  try {
    nativePort = browser.runtime.connectNative(PORT_NAME);
  } catch (e) {
    nativePort = null;
    setTimeout(connect, 1000);
    return;
  }
  nativePort.onMessage.addListener(async (message) => {
    if (!message || typeof message.mode !== "string") return;
    fromNative = true;
    const port = Number(message.port) || 0;
    state = { mode: message.mode, port: port };
    try {
      await browser.storage.local.set({ mode: message.mode });
    } catch (e) {
      // storage is a convenience for the next start only
    }
    await applyWebRtc();
    if (nativePort) {
      nativePort.postMessage({ applied: state.mode, port: state.port });
    }
  });
  nativePort.onDisconnect.addListener(() => {
    nativePort = null;
    setTimeout(connect, 1000);
  });
}

connect();
