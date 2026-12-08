#!/usr/bin/env bash
# SiteTorrent emulator smoke test.
#
# Usage: emulator-smoke.sh <apk> <profile> [out-dir]
#
# Drives the app on a running emulator with adb + uiautomator text search:
#   a) install + launch          -> 01-launch-<profile>.png
#   b) open https://example.org  -> 02-site-<profile>.png
#   c) add Big Buck Bunny        -> 03-added-<profile>.png
#   d) wait for downloaded bytes -> 04-downloading-<profile>.png
#   e) play while downloading    -> 05-playing-<profile>.png
#   f) rotate to landscape       -> 06-landscape-<profile>.png
#   g) pause torrent, dump logcat
#
# Every step continues on failure and is recorded as PASS/FAIL/WARN in
# summary.md (and $GITHUB_STEP_SUMMARY). Exit status is non-zero only if the
# launch failed or a FATAL crash of the app was seen in logcat.
#
# Environment overrides:
#   PKG              application id (default: read from the APK, else com.mitroshenkov.sitetorrent)
#   TORRENT_URL      .torrent to add (default: Big Buck Bunny from webtorrent.io)
#   DOWNLOAD_WAIT    seconds to wait for downloaded bytes (default 180)

set -uo pipefail

APK="${1:?usage: emulator-smoke.sh <apk> <profile> [out-dir]}"
PROFILE="${2:?usage: emulator-smoke.sh <apk> <profile> [out-dir]}"
OUT="${3:-emulator-out/${PROFILE}}"
TORRENT_URL="${TORRENT_URL:-https://webtorrent.io/torrents/big-buck-bunny.torrent}"
DOWNLOAD_WAIT="${DOWNLOAD_WAIT:-180}"
DEFAULT_PKG="com.mitroshenkov.sitetorrent"
SHELL_ACTIVITY="org.proninyaroslav.libretorrent.ui.shell.MainShellActivity"
TORRENT_NAME_RE='Big Buck Bunny'
DEVICE_TORRENT="/sdcard/Download/big-buck-bunny.torrent"

mkdir -p "${OUT}"
OUT="$(cd "${OUT}" && pwd)"
SUMMARY="${OUT}/summary.md"
LOG="${OUT}/smoke.log"
UI_XML="${OUT}/ui-last.xml"
LAUNCH_OK=0
FATAL_SEEN=0
PASS_COUNT=0
FAIL_COUNT=0
WARN_COUNT=0

: > "${LOG}"
{
  echo "## Emulator smoke test — ${PROFILE}"
  echo
  echo "| Step | Result | Details |"
  echo "| --- | --- | --- |"
} > "${SUMMARY}"

log() { printf '[%s] %s\n' "$(date +%H:%M:%S)" "$*" | tee -a "${LOG}" >&2; }

# record <step> <PASS|FAIL|WARN> <details>
record() {
  local step="$1" status="$2" details="${3:-}"
  case "${status}" in
    PASS) PASS_COUNT=$((PASS_COUNT + 1)) ;;
    FAIL) FAIL_COUNT=$((FAIL_COUNT + 1)) ;;
    *) WARN_COUNT=$((WARN_COUNT + 1)) ;;
  esac
  details="${details//|/\\|}"
  details="${details//$'\n'/ }"
  echo "| ${step} | ${status} | ${details} |" >> "${SUMMARY}"
  log "RESULT ${step}: ${status} ${details}"
}

a() { adb "$@" 2>>"${LOG}"; }
ash() { adb shell "$@" 2>>"${LOG}"; }

shot() {
  local file="${OUT}/$1-${PROFILE}.png"
  if adb exec-out screencap -p > "${file}" 2>>"${LOG}" && [ -s "${file}" ]; then
    log "screenshot ${file##*/}"
  else
    log "screenshot $1 failed"
    rm -f "${file}"
  fi
}

app_pid() { ash pidof "${PKG}" | tr -d '\r'; }

# Dump the current UI hierarchy to ${UI_XML}.
dump_ui() {

  for _ in 1 2 3; do
    if ash uiautomator dump /sdcard/st-ui.xml > /dev/null \
      && adb exec-out cat /sdcard/st-ui.xml > "${UI_XML}" 2>>"${LOG}" \
      && grep -q '<hierarchy' "${UI_XML}"; then
      return 0
    fi
    sleep 1
  done
  log "uiautomator dump failed"
  return 1
}

# find_node <query> -> prints "x y" (centre of the best matching node).
# Query forms: "text:<regex>" (text or content-desc, full match, case-insensitive),
#              "contains:<regex>", "id:<resource-id suffix>", "class:<class name>".
find_node() {
  python3 -I - "${UI_XML}" "$1" <<'PY'
import re, sys, xml.etree.ElementTree as ET
path, query = sys.argv[1], sys.argv[2]
kind, _, pat = query.partition(":")
try:
    root = ET.parse(path).getroot()
except Exception:
    sys.exit(1)
def bounds(n):
    m = re.findall(r"\d+", n.get("bounds", ""))
    if len(m) != 4:
        return None
    x1, y1, x2, y2 = map(int, m)
    if x2 <= x1 or y2 <= y1:
        return None
    return (x1 + x2) // 2, (y1 + y2) // 2
best = None
for n in root.iter("node"):
    txt, desc = n.get("text", ""), n.get("content-desc", "")
    rid, cls = n.get("resource-id", ""), n.get("class", "")
    if kind == "text":
        ok = any(re.fullmatch(pat, s.strip(), re.I) for s in (txt, desc) if s)
    elif kind == "contains":
        ok = any(re.search(pat, s, re.I) for s in (txt, desc) if s)
    elif kind == "id":
        ok = rid.endswith(pat)
    elif kind == "class":
        ok = cls == pat
    else:
        ok = False
    if not ok or n.get("enabled") == "false":
        continue
    c = bounds(n)
    if c is None:
        continue
    score = (n.get("clickable") == "true") + (n.get("visible-to-user", "true") == "true")
    if best is None or score > best[0]:
        best = (score, c)
if best is None:
    sys.exit(1)
print(best[1][0], best[1][1])
PY
}

# ui_has <query>: true if the current screen has a matching node (fresh dump).
ui_has() { dump_ui && find_node "$1" > /dev/null; }

# tap_node <query> [long]: dump, find, tap. Returns 1 if not found.
tap_node() {
  local q="$1" mode="${2:-}" xy x y
  dump_ui || return 1
  xy="$(find_node "${q}")" || return 1
  read -r x y <<< "${xy}"
  if [ "${mode}" = "long" ]; then
    ash input swipe "${x}" "${y}" "${x}" "${y}" 900
  else
    ash input tap "${x}" "${y}"
  fi
  log "tapped '${q}' at ${x},${y} ${mode}"
  sleep 1
  return 0
}

# wait_for <query> <seconds>
wait_for() {
  local q="$1" t="$2" end=$((SECONDS + $2))
  while [ "${SECONDS}" -lt "${end}" ]; do
    ui_has "${q}" && return 0
    dismiss_system_dialogs
    sleep 2
  done
  log "timeout (${t}s) waiting for ${q}"
  return 1
}

# Dismiss permission/ANR/first-run dialogs that would block the flow.
dismiss_system_dialogs() {
  local q
  for q in \
    "id:permission_allow_button" \
    "id:permission_allow_foreground_only_button" \
    "id:aerr_wait" \
    "text:(Allow|While using the app|Got it|Not now|No thanks|Wait)"; do
    if dump_ui && find_node "${q}" > /dev/null; then
      tap_node "${q}" && log "dismissed dialog via ${q}"
    fi
  done
}

text_lines() {
  # Visible texts/descriptions of the last dump, one per line.
  python3 -I - "${UI_XML}" <<'PY'
import sys, xml.etree.ElementTree as ET
try:
    root = ET.parse(sys.argv[1]).getroot()
except Exception:
    sys.exit(0)
for n in root.iter("node"):
    for k in ("text", "content-desc"):
        v = (n.get(k) or "").strip()
        if v:
            print(v)
PY
}

open_shell() {
  ash am start -W -n "${PKG}/${SHELL_ACTIVITY}" > /dev/null || \
    ash monkey -p "${PKG}" -c android.intent.category.LAUNCHER 1 > /dev/null
  sleep 3
}

go_section() { # Site | Downloads | Library
  tap_node "text:$1" || { open_shell; tap_node "text:$1"; }
}

# Bytes on disk of the torrent payload (KiB), 0 if not found.
payload_kib() {
  ash "for d in /sdcard/Download /storage/emulated/0/Download /sdcard/Android/data/${PKG}/files /sdcard/Movies; do \
         for f in \"\$d\"/Big*Buck*Bunny*; do [ -e \"\$f\" ] && du -sk \"\$f\"; done; \
       done 2>/dev/null" | awk '{s += $1} END {print s + 0}' | tr -d '\r'
}

finish() {
  # g) logcat, crash scan, summary
  local logcat="${OUT}/logcat-${PROFILE}.txt" crashes="${OUT}/crashes-${PROFILE}.txt" pid
  a logcat -d -v threadtime > "${OUT}/logcat-full-${PROFILE}.txt" || true
  grep -Ei "${PKG}|libretorrent|sitetorrent|GeckoView|Gecko|VLC|libtorrent|AndroidRuntime|DEBUG *:" \
    "${OUT}/logcat-full-${PROFILE}.txt" > "${logcat}" 2>/dev/null || true
  a logcat -d -b crash -v threadtime > "${crashes}" || true
  local full="${OUT}/logcat-full-${PROFILE}.txt"
  if grep -h -A4 "FATAL EXCEPTION" "${crashes}" "${full}" 2>/dev/null | grep -q "Process: ${PKG}" \
     || grep -hq ">>> ${PKG}" "${crashes}" "${full}" 2>/dev/null; then
    FATAL_SEEN=1
    record "crash scan" FAIL "FATAL crash of ${PKG} in logcat (see crashes-${PROFILE}.txt)"
  elif grep -hq "ANR in ${PKG}" "${full}" 2>/dev/null; then
    record "crash scan" WARN "ANR of ${PKG} in logcat"
  else
    record "crash scan" PASS "no FATAL exception for ${PKG}"
  fi
  pid="$(app_pid)"
  log "app pid at end: ${pid:-none}"

  {
    echo
    echo "**${PASS_COUNT} passed, ${FAIL_COUNT} failed, ${WARN_COUNT} warnings** — package \`${PKG}\`, profile \`${PROFILE}\`"
    echo
  } >> "${SUMMARY}"
  if [ -n "${GITHUB_STEP_SUMMARY:-}" ]; then
    cat "${SUMMARY}" >> "${GITHUB_STEP_SUMMARY}"
  fi
  cat "${SUMMARY}"

  if [ "${LAUNCH_OK}" -ne 1 ]; then
    log "launch failed -> exit 1"
    exit 1
  fi
  if [ "${FATAL_SEEN}" -ne 0 ]; then
    log "fatal crash seen -> exit 1"
    exit 1
  fi
  exit 0
}

# ---------------------------------------------------------------------------
# Setup
# ---------------------------------------------------------------------------
if [ -z "${PKG:-}" ]; then
  aapt2_bin="$(find "${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/nonexistent}}/build-tools" -name aapt2 -type f 2>/dev/null | sort -V | tail -n 1)"
  if [ -n "${aapt2_bin}" ]; then
    PKG="$("${aapt2_bin}" dump packagename "${APK}" 2>/dev/null | tr -d '\r' | head -n 1)"
  fi
  PKG="${PKG:-${DEFAULT_PKG}}"
fi
log "APK=${APK} PKG=${PKG} PROFILE=${PROFILE} OUT=${OUT}"

adb wait-for-device
ash getprop ro.build.version.sdk | tr -d '\r' | sed 's/^/sdk: /' | tee -a "${LOG}"
ash wm size | tee -a "${LOG}"
ash settings put global window_animation_scale 0 || true
ash settings put global transition_animation_scale 0 || true
ash settings put global animator_duration_scale 0 || true
ash settings put system screen_off_timeout 1800000 || true
ash svc power stayon true || true
ash input keyevent KEYCODE_WAKEUP || true
ash wm dismiss-keyguard || true
ash settings put system accelerometer_rotation 0 || true
ash settings put system user_rotation 0 || true
a logcat -c || true

# ---------------------------------------------------------------------------
# a) install + launch
# ---------------------------------------------------------------------------
if a install -r -g "${APK}" >> "${LOG}"; then
  ash pm grant "${PKG}" android.permission.POST_NOTIFICATIONS || true
  ash appops set "${PKG}" MANAGE_EXTERNAL_STORAGE allow || true
  ash appops set "${PKG}" SCHEDULE_EXACT_ALARM allow || true
  ash dumpsys deviceidle whitelist "+${PKG}" > /dev/null || true

  launcher="$(ash cmd package resolve-activity --brief -c android.intent.category.LAUNCHER "${PKG}" | tr -d '\r' | tail -n 1)"
  case "${launcher}" in
    */*) ;;
    *) launcher="${PKG}/${SHELL_ACTIVITY}" ;;
  esac
  log "launcher: ${launcher}"
  ash am start -W -n "${launcher}" | tee -a "${LOG}"
  sleep 20 # GeckoView + uBlock Origin first start
  dismiss_system_dialogs
  sleep 2
  pid="$(app_pid)"
  focus="$(ash dumpsys window | grep -E 'mCurrentFocus|mFocusedApp' | head -n 2 | tr -d '\r')"
  log "focus: ${focus}"
  shot 01-launch
  if [ -n "${pid}" ] && printf '%s' "${focus}" | grep -q "${PKG}"; then
    LAUNCH_OK=1
    record "a) launch" PASS "pid ${pid}, ${launcher##*/} in focus"
  elif [ -n "${pid}" ]; then
    LAUNCH_OK=1
    record "a) launch" WARN "pid ${pid} running but not in focus: ${focus}"
  else
    record "a) launch" FAIL "process not running after start"
  fi
else
  record "a) launch" FAIL "adb install failed"
fi

if [ "${LAUNCH_OK}" -ne 1 ]; then
  for s in "b) site" "c) add torrent" "d) downloading" "e) play" "f) rotate" "g) pause"; do
    record "${s}" FAIL "skipped: launch failed"
  done
  finish
fi

# ---------------------------------------------------------------------------
# b) open https://example.org in the browser
# ---------------------------------------------------------------------------
step_b() {
  local url="https://example.org" how=""
  go_section Site || log "Site tab not found (maybe already shown)"
  sleep 2
  if tap_node "class:android.widget.EditText"; then
    sleep 1
    ash input keycombination 113 29 || ash input keyevent KEYCODE_MOVE_END # Ctrl+A
    ash input keyevent KEYCODE_DEL
    ash input text "${url}"
    ash input keyevent KEYCODE_ENTER
    how="typed into address bar"
  else
    log "address bar not found, using VIEW intent"
    ash am start -a android.intent.action.VIEW -d "${url}" -n "${PKG}/${SHELL_ACTIVITY}" > /dev/null
    how="VIEW intent"
  fi
  sleep 15
  if ! ash dumpsys window | grep -E 'mCurrentFocus' | grep -q "${PKG}"; then open_shell; fi
  shot 02-site
  if ui_has "contains:Example Domain|example\.org"; then
    record "b) site" PASS "example.org loaded (${how})"
  else
    record "b) site" WARN "page text not visible to uiautomator (${how}); check screenshot"
  fi
}
step_b

# ---------------------------------------------------------------------------
# c) add Big Buck Bunny torrent
# ---------------------------------------------------------------------------
TORRENT_LOCAL="${OUT}/big-buck-bunny.torrent"
MAGNET=""
fetch_torrent() {
  if curl -fsSL --retry 3 --max-time 60 -o "${TORRENT_LOCAL}" "${TORRENT_URL}"; then
    a push "${TORRENT_LOCAL}" "${DEVICE_TORRENT}" > /dev/null || log "adb push failed"
    MAGNET="$(python3 -I - "${TORRENT_LOCAL}" <<'PY'
import hashlib, sys, urllib.parse
data = open(sys.argv[1], "rb").read()
def dec(i):
    c = data[i:i+1]
    if c == b"i":
        e = data.index(b"e", i); return int(data[i+1:e]), e + 1
    if c in (b"l", b"d"):
        i += 1; out = [] if c == b"l" else {}
        while data[i:i+1] != b"e":
            if c == b"l":
                v, i = dec(i); out.append(v)
            else:
                k, i = dec(i); v, i = dec(i); out[k] = v
        return out, i + 1
    colon = data.index(b":", i); n = int(data[i:colon]); s = colon + 1
    return data[s:s+n], s + n
def info_span():
    # locate the raw bencoded "info" dict for the infohash
    top, _ = dec(0)
    key = b"4:info"; start = data.index(key) + len(key)
    _, end = dec(start)
    return top, data[start:end]
top, raw = info_span()
ih = hashlib.sha1(raw).hexdigest()
name = top[b"info"].get(b"name", b"").decode("utf-8", "replace")
params = [("xt", "urn:btih:" + ih), ("dn", name)]
trackers = [top.get(b"announce", b"")] + [t for tier in top.get(b"announce-list", []) for t in tier]
for t in dict.fromkeys(x for x in trackers if x):
    params.append(("tr", t.decode()))
ws = top.get(b"url-list", [])
for w in ([ws] if isinstance(ws, bytes) else ws):
    params.append(("ws", w.decode()))
print("magnet:?" + "&".join(k + "=" + urllib.parse.quote(v, safe=":/") for k, v in params))
PY
)" || MAGNET=""
    log "magnet: ${MAGNET:0:120}..."
  else
    log "could not download ${TORRENT_URL}"
  fi
}

open_add_screen() { # $1 = uri, $2 = optional mime
  if [ -n "${2:-}" ]; then
    ash am start -W -a android.intent.action.VIEW -d "'$1'" -t "$2" -p "${PKG}" >> "${LOG}"
  else
    ash am start -W -a android.intent.action.VIEW -d "'$1'" -p "${PKG}" >> "${LOG}"
  fi
  wait_for "text:Add" 45
}

step_c() {
  local how=""
  fetch_torrent
  if [ -s "${TORRENT_LOCAL}" ] && open_add_screen "file://${DEVICE_TORRENT}" application/x-bittorrent; then
    how="file:// intent"
  elif open_add_screen "${TORRENT_URL}" application/x-bittorrent; then
    how="https .torrent intent"
  elif [ -n "${MAGNET}" ] && open_add_screen "${MAGNET}"; then
    how="magnet intent (with web seed)"
  else
    shot 03-added
    record "c) add torrent" FAIL "add-torrent screen with 'Add' not reached"
    return 1
  fi
  sleep 3 # let metadata/file list settle
  shot 03-add-screen
  tap_node "text:Add" || { record "c) add torrent" FAIL "'Add' disappeared before tap (${how})"; return 1; }
  sleep 5
  dismiss_system_dialogs
  if ui_has "text:Add"; then
    log "'Add' still visible, tapping once more"
    tap_node "text:Add"; sleep 5
  fi
  # Show the torrent list
  if ! ui_has "contains:${TORRENT_NAME_RE}"; then
    open_shell
    go_section Downloads
    sleep 3
  fi
  shot 03-added
  if ui_has "contains:${TORRENT_NAME_RE}"; then
    record "c) add torrent" PASS "added via ${how}; listed in Downloads"
  else
    record "c) add torrent" FAIL "tapped Add via ${how} but torrent not listed"
  fi
}
step_c

# ---------------------------------------------------------------------------
# d) wait for downloaded bytes
# ---------------------------------------------------------------------------
step_d() {
  local end=$((SECONDS + DOWNLOAD_WAIT)) kib=0 progress=""
  ui_has "contains:${TORRENT_NAME_RE}" || { open_shell; go_section Downloads; }
  while [ "${SECONDS}" -lt "${end}" ]; do
    kib="$(payload_kib)"
    if dump_ui; then
      progress="$(text_lines | grep -Ei '%|peer|seed|[kmg]i?b|eta|download' | head -n 8 | tr '\n' ';')"
    fi
    log "payload ${kib:-0} KiB | ${progress}"
    [ "${kib:-0}" -gt 0 ] && break
    if printf '%s' "${progress}" | grep -Eq '(^|[^0-9.])([1-9][0-9]*(\.[0-9]+)?|0\.[0-9]*[1-9])[[:space:]]*%'; then
      break
    fi
    dismiss_system_dialogs
    sleep 10
  done
  shot 04-downloading
  echo "${progress}" > "${OUT}/progress-${PROFILE}.txt"
  if [ "${kib:-0}" -gt 0 ]; then
    record "d) downloading" PASS "${kib} KiB on disk; UI: ${progress:0:200}"
  elif printf '%s' "${progress}" | grep -Eq '[1-9][0-9]*(\.[0-9]+)?[[:space:]]*%'; then
    record "d) downloading" PASS "progress shown in UI: ${progress:0:200}"
  else
    record "d) downloading" FAIL "no bytes after ${DOWNLOAD_WAIT}s; UI: ${progress:0:200}"
  fi
}
step_d

# ---------------------------------------------------------------------------
# e) play while downloading (details -> Files -> long-press file -> Play in app)
# ---------------------------------------------------------------------------
PLAYER_OPEN=0
step_e() {
  ui_has "contains:${TORRENT_NAME_RE}" || { open_shell; go_section Downloads; }
  if ! tap_node "contains:${TORRENT_NAME_RE}"; then
    record "e) play" FAIL "torrent not found in list"; return 1
  fi
  sleep 3
  if ! { wait_for "text:Files" 15 && tap_node "text:Files"; }; then
    log "Files tab not found"
  fi
  sleep 2
  if ! tap_node "contains:\.(mp4|mkv|webm|avi|m4v)$" long; then
    record "e) play" FAIL "video file not found in Files tab"; return 1
  fi
  sleep 2
  if ! tap_node "text:Play in app"; then
    tap_node "text:(More options|Ещё|Weitere Optionen)" || tap_node "id:action_mode_overflow" || true
    sleep 1
    tap_node "text:Play in app" || { record "e) play" FAIL "'Play in app' action not found"; return 1; }
  fi
  sleep 20
  shot 05-playing
  if ui_has "text:(Pause|Close player|Minimise player|Rotate screen)"; then
    PLAYER_OPEN=1
    record "e) play" PASS "player controls visible after 'Play in app'"
  elif ash dumpsys media_session 2>/dev/null | grep -q "${PKG}"; then
    PLAYER_OPEN=1
    record "e) play" PASS "media session of ${PKG} active"
  else
    record "e) play" WARN "'Play in app' tapped; player controls not detected (check screenshot)"
  fi
}
step_e

# ---------------------------------------------------------------------------
# f) rotate to landscape and back
# ---------------------------------------------------------------------------
step_f() {
  local rot
  ash settings put system accelerometer_rotation 0
  ash settings put system user_rotation 1
  sleep 6
  rot="$(ash dumpsys window displays | grep -oE 'mCurrentRotation=[^ ]+' | head -n 1 | tr -d '\r')"
  shot 06-landscape
  ash settings put system user_rotation 0
  sleep 4
  if [ -n "$(app_pid)" ]; then
    record "f) rotate" PASS "app alive after rotation (${rot:-rotation unknown})"
  else
    record "f) rotate" FAIL "app process gone after rotation"
  fi
}
step_f

# ---------------------------------------------------------------------------
# g) pause the torrent
# ---------------------------------------------------------------------------
step_g() {
  if [ "${PLAYER_OPEN}" -eq 1 ]; then
    tap_node "text:Close player" || ash input keyevent KEYCODE_BACK
    sleep 2
  fi
  # Torrent details toolbar: "Pause" (or in the overflow)
  if ! ui_has "text:(Pause|Resume)"; then
    ash input keyevent KEYCODE_BACK; sleep 2 # leave files action mode
  fi
  if ! ui_has "text:(Pause|Resume)" && ! ui_has "contains:${TORRENT_NAME_RE}"; then
    open_shell; go_section Downloads
  fi
  if tap_node "text:Pause" || { tap_node "text:More options" && tap_node "text:Pause"; } \
     || tap_node "id:pause_button"; then
    sleep 3
    if ui_has "text:Resume" || ui_has "contains:Paused"; then
      record "g) pause" PASS "torrent paused"
    else
      record "g) pause" WARN "Pause tapped; paused state not confirmed"
    fi
  else
    record "g) pause" FAIL "Pause control not found"
  fi
  shot 07-paused
}
step_g

finish
