#!/usr/bin/env bash
# SiteTorrent emulator smoke test.
#
# Usage: emulator-smoke.sh <apk> <profile> [out-dir]
#
# Drives the app on a running emulator with adb + uiautomator dumps:
#   a) install + launch          -> 01-launch-<profile>.png
#      first-run home-page dialog dismissed via "Skip"
#                                -> 01b-shell, 01c-shell-portrait, 01d-shell-landscape
#   b) open https://example.org  -> 02-site-<profile>.png
#   c) add Big Buck Bunny        -> 03-add-screen, 03-added
#   d) wait for downloaded bytes -> 04-downloading
#   e) play while downloading    -> 05b-library, 05-playing
#   f) rotate                    -> 06-landscape, 06b-portrait
#   g) pause torrent             -> 07-paused; logcat + crash scan
#
# Before every step the script checks that our package owns the foreground
# window, that MainShellActivity is the focused activity and that no crash
# dialog (ACRA ErrorReportActivity / "An app error occurred" / system
# "keeps stopping") is shown and no new FATAL entry hit the crash buffer.
# A crash is recorded as FAIL, the dialog is dismissed, MainShellActivity is
# relaunched once and the run continues.
#
# Every step continues on failure and is recorded as PASS/FAIL/WARN in
# summary.md (and $GITHUB_STEP_SUMMARY). Exit status is non-zero if the
# launch failed, the app crashed during the run, or a FATAL crash of the app
# is in logcat.
#
# UI selectors follow SPEC.md "Test hooks". Compose test tags are only
# visible to uiautomator as resource-ids when the app enables
# testTagsAsResourceId, so every tag query also has a text/content-desc
# fallback.
#
# Environment overrides:
#   PKG              application id (default: read from the APK, else com.mitroshenkov.sitetorrent)
#   TORRENT_URL      .torrent to add (default: Big Buck Bunny from webtorrent.io)
#   DOWNLOAD_WAIT    seconds to wait for downloaded bytes (default 180)
#   PLAY_WAIT        seconds to wait for the player overlay (default 60)

set -uo pipefail

APK="${1:?usage: emulator-smoke.sh <apk> <profile> [out-dir]}"
PROFILE="${2:?usage: emulator-smoke.sh <apk> <profile> [out-dir]}"
OUT="${3:-emulator-out/${PROFILE}}"
TORRENT_URL="${TORRENT_URL:-https://webtorrent.io/torrents/big-buck-bunny.torrent}"
DOWNLOAD_WAIT="${DOWNLOAD_WAIT:-180}"
PLAY_WAIT="${PLAY_WAIT:-60}"
DEFAULT_PKG="com.mitroshenkov.sitetorrent"
SHELL_ACTIVITY="org.proninyaroslav.libretorrent.ui.shell.MainShellActivity"
TORRENT_NAME_RE='Big Buck Bunny'
VIDEO_RE='\.(mp4|m4v|mkv|webm|avi|mov)$'
DEVICE_TORRENT="/sdcard/Download/big-buck-bunny.torrent"
SITE_URL="https://example.org"

# Crash dialogs: ACRA activity/dialog, its message, system crash/ANR dialog ids.
CRASH_FOCUS_RE='ErrorReportActivity|org\.acra|CrashReportDialog|Application Error'
CRASH_UI_RE='An app error occurred|org\.acra|:id/aerr_(close|restart|report|app_info)|(has stopped|keeps stopping)'
# Player overlay is shown (SPEC "Test hooks"); "Play" alone is excluded because
# Library rows use it too. The ComposeView host "<pkg>:id/player_overlay" is
# always in the layout, so only the bare test tag counts.
PLAYER_Q='tag:player_overlay || tag:player_close || tag:player_minimise || text:(Close player|Minimise player|Rotate screen|Back 10 seconds|Forward 10 seconds)'
HOME_DIALOG_Q='tag:home_page_url_field || tag:home_page_save || text:(Choose a home page|Home page URL)'

mkdir -p "${OUT}"
OUT="$(cd "${OUT}" && pwd)"
SUMMARY="${OUT}/summary.md"
LOG="${OUT}/smoke.log"
UI_XML="${OUT}/ui-last.xml"
WORK="$(mktemp -d)"
UI_PY="${WORK}/ui.py"
LAUNCH_OK=0
FATAL_SEEN=0
PASS_COUNT=0
FAIL_COUNT=0
WARN_COUNT=0
CRASH_EVENTS=0
CRASH_SEEN=0   # FATAL entries of ${PKG} in the crash buffer already recorded
FAIL_DUMPS=0
NATURAL_LANDSCAPE=0
trap 'rm -rf "${WORK}"' EXIT

: > "${LOG}"
{
  echo "## Emulator smoke test — ${PROFILE}"
  echo
  echo "| Step | Result | Details |"
  echo "| --- | --- | --- |"
} > "${SUMMARY}"

log() { printf '[%s] %s\n' "$(date +%H:%M:%S)" "$*" | tee -a "${LOG}" >&2; }

# record <step> <PASS|FAIL|WARN> <details>
# A FAIL also keeps the UI dump of that moment as ui-fail-<n>.xml.
record() {
  local step="$1" status="$2" details="${3:-}"
  case "${status}" in
    PASS) PASS_COUNT=$((PASS_COUNT + 1)) ;;
    FAIL)
      FAIL_COUNT=$((FAIL_COUNT + 1))
      if [ -s "${UI_XML}" ] && [ "${FAIL_DUMPS}" -lt 10 ]; then
        FAIL_DUMPS=$((FAIL_DUMPS + 1))
        cp "${UI_XML}" "${OUT}/ui-fail-${FAIL_DUMPS}.xml"
        details="${details} [ui-fail-${FAIL_DUMPS}.xml]"
      fi
      ;;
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

# "mCurrentFocus=... mFocusedApp=..." on one line.
focus_info() {
  ash dumpsys window | grep -E 'mCurrentFocus|mFocusedApp' | head -n 2 | tr -d '\r' | tr -s ' \n' ' '
}

# Number of FATAL crashes of the main process in the crash buffer.
crash_count() {
  a logcat -d -b crash | grep -c "Process: ${PKG}, PID" | tr -d '\r'
}

# Exception line of the newest FATAL crash of ${PKG}.
last_crash_line() {
  a logcat -d -b crash | tr -d '\r' \
    | awk -v p="Process: ${PKG}, PID" 'index($0, p) {getline; line = $0} END {print line}' \
    | sed -E 's/^.*AndroidRuntime: *//' | cut -c1-220
}

# Dump the current UI hierarchy to ${UI_XML}.
dump_ui() {
  local i
  for i in 1 2 3 4; do
    if ash uiautomator dump /sdcard/st-ui.xml > /dev/null \
      && adb exec-out cat /sdcard/st-ui.xml > "${UI_XML}" 2>>"${LOG}" \
      && grep -q '<hierarchy' "${UI_XML}"; then
      return 0
    fi
    sleep "${i}"
  done
  log "uiautomator dump failed"
  return 1
}

cat > "${UI_PY}" <<'PY'
"""uiautomator dump helper.

find <xml> <query>  -> prints "x y" of the best match (exit 1 if none)
texts <xml>         -> visible texts/content-descs, one per line

Query: alternatives separated by "||", tried in order; each alternative is
conditions joined by "&&". Conditions:
  text:<re>      text or content-desc full match (case-insensitive)
  contains:<re>  text or content-desc search
  id:<name>      resource-id equals <name> or ends with "/<name>"
  tag:<name>     resource-id equals <name> exactly (Compose test tag)
  class:<name>   class equals <name>
  in:<name>      has an ancestor whose resource-id matches like id:
"""
import re
import sys
import xml.etree.ElementTree as ET


def load(path):
    try:
        return ET.parse(path).getroot()
    except Exception:
        return None


def id_match(rid, name):
    return rid == name or rid.endswith("/" + name)


def cond_ok(node, ancestors, cond):
    kind, _, pat = cond.strip().partition(":")
    txt, desc = node.get("text", ""), node.get("content-desc", "")
    rid, cls = node.get("resource-id", ""), node.get("class", "")
    if kind == "text":
        return any(re.fullmatch(pat, s.strip(), re.I) for s in (txt, desc) if s)
    if kind == "contains":
        return any(re.search(pat, s, re.I) for s in (txt, desc) if s)
    if kind == "id":
        return id_match(rid, pat)
    if kind == "tag":
        return rid == pat
    if kind == "class":
        return cls == pat
    if kind == "in":
        return any(id_match(a.get("resource-id", ""), pat) for a in ancestors)
    return False


def centre(node):
    m = re.findall(r"-?\d+", node.get("bounds", ""))
    if len(m) != 4:
        return None
    x1, y1, x2, y2 = map(int, m)
    if x2 <= x1 or y2 <= y1:
        return None
    return (x1 + x2) // 2, (y1 + y2) // 2


def walk(node, ancestors):
    for child in node.findall("node"):
        yield child, ancestors
        yield from walk(child, ancestors + [child])


def find(root, query):
    for alt in query.split("||"):
        conds = [c for c in alt.split("&&") if c.strip()]
        best = None
        for node, anc in walk(root, []):
            if node.get("enabled") == "false":
                continue
            if not all(cond_ok(node, anc, c) for c in conds):
                continue
            c = centre(node)
            if c is None:
                continue
            score = (node.get("clickable") == "true") + (node.get("long-clickable") == "true")
            if best is None or score > best[0]:
                best = (score, c)
        if best:
            return best[1]
    return None


def main():
    cmd, path = sys.argv[1], sys.argv[2]
    root = load(path)
    if cmd == "find":
        hit = find(root, sys.argv[3]) if root is not None else None
        if hit is None:
            sys.exit(1)
        print(hit[0], hit[1])
    elif cmd == "texts" and root is not None:
        for n in root.iter("node"):
            for k in ("text", "content-desc"):
                v = (n.get(k) or "").strip()
                if v:
                    print(v)


main()
PY

# find_node <query> -> "x y" in the last dump.
find_node() { python3 -I "${UI_PY}" find "${UI_XML}" "$1"; }
text_lines() { python3 -I "${UI_PY}" texts "${UI_XML}"; }

# ui_has <query>: true if the current screen has a matching node (fresh dump).
ui_has() { dump_ui && find_node "$1" > /dev/null; }

# tap_node <query> [long]: dump, find, tap. Returns 1 if not found.
tap_node() {
  local q="$1" mode="${2:-}" xy x y
  dump_ui || return 1
  xy="$(find_node "${q}")" || return 1
  read -r x y <<< "${xy}"
  if [ "${mode}" = "long" ]; then
    ash input swipe "${x}" "${y}" "${x}" "${y}" 1000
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

# Dismiss permission/ANR/first-run system dialogs (never the crash dialog).
dismiss_system_dialogs() {
  local q='id:permission_allow_button || id:permission_allow_foreground_only_button || id:aerr_wait || text:(Allow|While using the app|Got it|Not now|No thanks|Wait)'
  if dump_ui && find_node "${q}" > /dev/null; then
    tap_node "${q}" && log "dismissed a system dialog"
  fi
}

# First-run "Choose a home page" dialog -> Skip (Cancel on later runs).
dismiss_home_dialog() {
  if ui_has "${HOME_DIALOG_Q}"; then
    if tap_node "text:Skip" || tap_node "text:Cancel"; then
      log "home page dialog dismissed"
      sleep 2
      return 0
    fi
    ash input keyevent KEYCODE_BACK
    sleep 2
    return 0
  fi
  return 1
}

open_shell() {
  ash am start -W -n "${PKG}/${SHELL_ACTIVITY}" >> "${LOG}" || \
    ash monkey -p "${PKG}" -c android.intent.category.LAUNCHER 1 > /dev/null
  sleep 4
}

# health_problem -> prints "" when healthy, else "crash:<why>", "focus:<why>"
# or "activity:<why>". Leaves a fresh dump in ${UI_XML}.
health_problem() {
  local focus n
  focus="$(focus_info)"
  dump_ui || true
  n="$(crash_count)"
  if printf '%s' "${focus}" | grep -Eq "${CRASH_FOCUS_RE}"; then
    echo "crash:crash dialog in focus (${focus:0:160})"
  elif grep -Eq "${CRASH_UI_RE}" "${UI_XML}" 2>/dev/null; then
    echo "crash:crash dialog on screen ($(grep -Eo "${CRASH_UI_RE}" "${UI_XML}" | head -n 1))"
  elif [ "${n:-0}" -gt "${CRASH_SEEN}" ]; then
    echo "crash:new FATAL exception in crash buffer"
  elif ! printf '%s' "${focus}" | grep -q "mCurrentFocus=[^ ]* [^ ]* ${PKG}/"; then
    echo "focus:foreground is not ${PKG} (${focus:0:160})"
  elif ! printf '%s' "${focus}" | grep -q "mFocusedApp=.*${PKG}/${SHELL_ACTIVITY}"; then
    echo "activity:focused activity is not MainShellActivity (${focus:0:160})"
  fi
}

crashed_now() { health_problem | grep -q '^crash:'; }

# Dismiss the crash dialog and relaunch the shell.
recover() {
  local why="$1"
  log "recovering from: ${why}"
  case "${why}" in
    crash:*)
      tap_node "text:Cancel && in:buttonPanel" || tap_node "id:aerr_close" \
        || tap_node "text:(Close app|Close)" || ash input keyevent KEYCODE_BACK
      sleep 2
      ;;
    focus:*)
      dismiss_system_dialogs
      ;;
  esac
  open_shell
  sleep 6
  dismiss_system_dialogs
  dismiss_home_dialog || true
}

# ensure_app <step>: verify the app is healthy before a step; on a crash
# record it, relaunch MainShellActivity once and re-check.
ensure_app() {
  local step="$1" problem attempt n exc
  for attempt in 1 2; do
    problem="$(health_problem)"
    if [ -z "${problem}" ]; then
      [ "${attempt}" -eq 2 ] && log "pre-check ${step}: healthy after relaunch"
      return 0
    fi
    log "pre-check ${step} (attempt ${attempt}): ${problem}"
    case "${problem}" in
      crash:*)
        n="$(crash_count)"
        exc="$(last_crash_line)"
        CRASH_EVENTS=$((CRASH_EVENTS + 1))
        record "${step} pre-check" FAIL "app crashed before this step: ${problem#crash:}; ${exc:-no exception in crash buffer}"
        CRASH_SEEN="${n:-0}"
        shot "crash-$(printf '%02d' "${CRASH_EVENTS}")"
        ;;
    esac
    [ "${attempt}" -eq 2 ] && break
    recover "${problem}"
  done
  record "${step} pre-check" FAIL "app not healthy after one relaunch: ${problem}"
  return 1
}

# go_section Site|Downloads|Library (shell navigation, SPEC test tags).
go_section() {
  local tag
  tag="shell_nav_$(printf '%s' "$1" | tr '[:upper:]' '[:lower:]')"
  local q="tag:${tag} || text:$1"
  tap_node "${q}" || { open_shell; dismiss_home_dialog || true; tap_node "${q}"; }
}

# Display rotation helpers. user_rotation 0 is the natural orientation, which
# is landscape on tablets (wm size WxH with W > H).
detect_natural() {
  local size w h
  size="$(ash wm size | tr -d '\r' | grep -Eo '[0-9]+x[0-9]+' | head -n 1)"
  w="${size%x*}"; h="${size#*x}"
  if [ -n "${w}" ] && [ -n "${h}" ] && [ "${w}" -gt "${h}" ]; then NATURAL_LANDSCAPE=1; fi
  log "natural orientation: $([ "${NATURAL_LANDSCAPE}" -eq 1 ] && echo landscape || echo portrait) (${size})"
}

# set_orientation portrait|landscape|natural
set_orientation() {
  local rot=0
  case "$1" in
    portrait) [ "${NATURAL_LANDSCAPE}" -eq 1 ] && rot=1 ;;
    landscape) [ "${NATURAL_LANDSCAPE}" -eq 1 ] || rot=1 ;;
  esac
  ash settings put system accelerometer_rotation 0
  ash settings put system user_rotation "${rot}"
  sleep 5
  log "orientation $1 -> $(ash dumpsys window displays | grep -oE 'mCurrentRotation=[^ ]+' | head -n 1 | tr -d '\r')"
}

# Bytes on disk of the torrent payload (KiB), 0 if not found.
payload_kib() {
  ash "for d in /sdcard/Download /storage/emulated/0/Download /sdcard/Android/data/${PKG}/files /sdcard/Movies; do \
         for f in \"\$d\"/Big*Buck*Bunny*; do [ -e \"\$f\" ] && du -sk \"\$f\"; done; \
       done 2>/dev/null" | awk '{s += $1} END {print s + 0}' | tr -d '\r'
}

finish() {
  # g) logcat, crash scan, summary
  local logcat="${OUT}/logcat-${PROFILE}.txt" crashes="${OUT}/crashes-${PROFILE}.txt"
  local full="${OUT}/logcat-full-${PROFILE}.txt" pid
  set_orientation natural
  a logcat -d -v threadtime > "${full}" || true
  grep -Ei "${PKG}|libretorrent|sitetorrent|GeckoView|Gecko|VLC|libtorrent|AndroidRuntime|ACRA|DEBUG *:" \
    "${full}" > "${logcat}" 2>/dev/null || true
  a logcat -d -b crash -v threadtime > "${crashes}" || true
  if grep -h -A4 "FATAL EXCEPTION" "${crashes}" "${full}" 2>/dev/null | grep -q "Process: ${PKG}" \
     || grep -hq ">>> ${PKG}" "${crashes}" "${full}" 2>/dev/null; then
    FATAL_SEEN=1
    record "crash scan" FAIL "FATAL crash of ${PKG} in logcat ($(grep -c "Process: ${PKG}, PID" "${crashes}") in crash buffer; see crashes-${PROFILE}.txt): $(last_crash_line)"
  elif grep -hq "ANR in ${PKG}" "${full}" 2>/dev/null; then
    record "crash scan" WARN "ANR of ${PKG} in logcat"
  else
    record "crash scan" PASS "no FATAL exception for ${PKG}"
  fi
  gzip -f -9 "${full}" || true
  pid="$(app_pid)"
  log "app pid at end: ${pid:-none}; focus: $(focus_info)"

  {
    echo
    echo "**${PASS_COUNT} passed, ${FAIL_COUNT} failed, ${WARN_COUNT} warnings, ${CRASH_EVENTS} crash(es) during the run** — package \`${PKG}\`, profile \`${PROFILE}\`"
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
  if [ "${FATAL_SEEN}" -ne 0 ] || [ "${CRASH_EVENTS}" -ne 0 ]; then
    log "crash seen -> exit 1"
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
detect_natural
set_orientation natural
a logcat -b all -c || a logcat -c || true

# ---------------------------------------------------------------------------
# a) install + launch, first-run home-page dialog, shell in both orientations
# ---------------------------------------------------------------------------
step_a() {
  local problem launcher pid exc
  if ! a install -r -g "${APK}" >> "${LOG}"; then
    record "a) launch" FAIL "adb install failed"
    return 1
  fi
  ash pm grant "${PKG}" android.permission.POST_NOTIFICATIONS || true
  ash appops set "${PKG}" MANAGE_EXTERNAL_STORAGE allow || true
  ash appops set "${PKG}" SCHEDULE_EXACT_ALARM allow || true
  ash dumpsys deviceidle whitelist "+${PKG}" > /dev/null || true

  launcher="$(ash cmd package resolve-activity --brief -c android.intent.category.LAUNCHER "${PKG}" | tr -d '\r' | tail -n 1)"
  log "launcher activity: ${launcher}"
  ash am start -W -n "${PKG}/${SHELL_ACTIVITY}" >> "${LOG}"
  sleep 20 # GeckoView + uBlock Origin first start
  dismiss_system_dialogs
  sleep 2
  problem="$(health_problem)"
  shot 01-launch
  case "${problem}" in
    "")
      LAUNCH_OK=1
      record "a) launch" PASS "pid $(app_pid), MainShellActivity in focus, no crash dialog"
      ;;
    crash:*)
      CRASH_EVENTS=$((CRASH_EVENTS + 1))
      CRASH_SEEN="$(crash_count)"
      exc="$(last_crash_line)"
      record "a) launch" FAIL "crashed on launch: ${problem#crash:}; ${exc:-no exception in crash buffer}"
      recover "${problem}"
      sleep 10
      problem="$(health_problem)"
      if [ -z "${problem}" ]; then
        LAUNCH_OK=1
        record "a2) relaunch" PASS "MainShellActivity healthy after one relaunch"
      else
        case "${problem}" in crash:*) CRASH_EVENTS=$((CRASH_EVENTS + 1)) ;; esac
        shot 01-relaunch
        record "a2) relaunch" FAIL "still not healthy after relaunch: ${problem}; $(last_crash_line)"
        return 1
      fi
      ;;
    *)
      pid="$(app_pid)"
      if [ -n "${pid}" ]; then
        LAUNCH_OK=1
        record "a) launch" WARN "pid ${pid} running but ${problem}"
      else
        record "a) launch" FAIL "process not running after start: ${problem}"
        return 1
      fi
      ;;
  esac

  # First-run home page dialog -> Skip.
  if wait_for "${HOME_DIALOG_Q}" 30; then
    if tap_node "text:Skip"; then
      sleep 3
      if ui_has "${HOME_DIALOG_Q}"; then
        record "a3) home page dialog" FAIL "tapped Skip but dialog still shown"
      else
        record "a3) home page dialog" PASS "first-run dialog dismissed via Skip"
      fi
    else
      record "a3) home page dialog" FAIL "dialog shown but no Skip button"
      ash input keyevent KEYCODE_BACK
    fi
  else
    record "a3) home page dialog" WARN "first-run home page dialog not shown within 30s"
  fi
  shot 01b-shell
  set_orientation portrait
  dismiss_home_dialog || true
  shot 01c-shell-portrait
  set_orientation landscape
  dismiss_home_dialog || true
  shot 01d-shell-landscape
  set_orientation natural
  if ui_has "tag:shell_nav_site || text:Site" && ui_has "tag:shell_nav_library || text:Library"; then
    record "a4) shell" PASS "Site/Downloads/Library navigation visible (portrait + landscape shots)"
  else
    record "a4) shell" FAIL "shell navigation (Site/Library) not found"
  fi
}
step_a

if [ "${LAUNCH_OK}" -ne 1 ]; then
  for s in "b) site" "c) add torrent" "d) downloading" "e) play" "f) rotate" "g) pause"; do
    record "${s}" FAIL "skipped: launch failed"
  done
  finish
fi

# ---------------------------------------------------------------------------
# b) open https://example.org in the browser
# ---------------------------------------------------------------------------
ADDRESS_Q='tag:browser_address_bar || text:(Search or enter address|Address bar) || class:android.widget.EditText && in:browser_address_bar'

wait_example() { wait_for "contains:Example Domain" "$1"; }

step_b() {
  local how="" bar=0
  ensure_app "b) site" || { record "b) site" FAIL "skipped: app not healthy"; return 1; }
  go_section Site || log "Site navigation item not found"
  sleep 2
  dismiss_home_dialog || true
  if tap_node "${ADDRESS_Q}"; then
    bar=1
    sleep 1
    ensure_app "b) site (address bar focused)" \
      || { record "b) site" FAIL "app not healthy after tapping the address bar"; return 1; }
    ash input keycombination 113 29 || true # Ctrl+A
    ash input keyevent KEYCODE_DEL
    ash input text "${SITE_URL}"
    ash input keyevent KEYCODE_ENTER
    how="typed into address bar"
    if ! wait_example 30; then
      log "example.org not confirmed after typing; trying VIEW intent"
      how=""
    fi
  else
    log "address bar (browser_address_bar) not found"
  fi
  if [ -z "${how}" ]; then
    ash am start -W -a android.intent.action.VIEW -d "${SITE_URL}" -n "${PKG}/${SHELL_ACTIVITY}" >> "${LOG}"
    how="VIEW intent to MainShellActivity$([ "${bar}" -eq 1 ] && echo ' (after typing failed)')"
    wait_example 30 || true
  fi
  shot 02-site
  if ! ensure_app "b) site (after load)"; then
    record "b) site" FAIL "app not healthy after loading ${SITE_URL} (${how})"
  elif ui_has "contains:Example Domain"; then
    record "b) site" PASS "'Example Domain' in GeckoView accessibility tree (${how})"
  elif ui_has "contains:example\.org"; then
    record "b) site" WARN "example.org in address bar but page text not visible to uiautomator (${how})"
  else
    record "b) site" FAIL "example.org not loaded (${how})"
  fi
}
step_b

# ---------------------------------------------------------------------------
# c) add Big Buck Bunny torrent
# ---------------------------------------------------------------------------
TORRENT_LOCAL="${WORK}/big-buck-bunny.torrent"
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
top, _ = dec(0)
key = b"4:info"; start = data.index(key) + len(key)
_, end = dec(start)
ih = hashlib.sha1(data[start:end]).hexdigest()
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

ADD_Q='id:add_button || text:Add'

# open_add_screen <uri> [mime]: VIEW intent targeted at MainShellActivity
# (SPEC "Test hooks"), so the add flow runs inside the shell.
open_add_screen() {
  local args=(-W -a android.intent.action.VIEW -d "'$1'")
  [ -n "${2:-}" ] && args+=(-t "$2")
  ash am start "${args[@]}" -n "${PKG}/${SHELL_ACTIVITY}" >> "${LOG}"
  wait_for "${ADD_Q}" 45
}

step_c() {
  local how="" focus
  ensure_app "c) add torrent" || { record "c) add torrent" FAIL "skipped: app not healthy"; return 1; }
  fetch_torrent
  if [ -s "${TORRENT_LOCAL}" ] && open_add_screen "file://${DEVICE_TORRENT}" application/x-bittorrent; then
    how="file:// intent"
  elif open_add_screen "${TORRENT_URL}" application/x-bittorrent; then
    how="https .torrent intent"
  elif [ -n "${MAGNET}" ] && open_add_screen "${MAGNET}"; then
    how="magnet intent (with web seed)"
  else
    shot 03-added
    if crashed_now; then ensure_app "c) add torrent (add screen)"; fi
    record "c) add torrent" FAIL "add-torrent screen with 'Add' not reached"
    return 1
  fi
  focus="$(focus_info)"
  log "add screen focus: ${focus}"
  if printf '%s' "${focus}" | grep -q "mFocusedApp=.*${PKG}/${SHELL_ACTIVITY}"; then
    record "c1) add screen in shell" PASS "add-torrent screen hosted by MainShellActivity (${how})"
  else
    record "c1) add screen in shell" WARN "add-torrent screen not in MainShellActivity: ${focus:0:200}"
  fi
  sleep 3 # let metadata/file list settle
  shot 03-add-screen
  tap_node "${ADD_Q}" || { record "c) add torrent" FAIL "'Add' disappeared before tap (${how})"; return 1; }
  sleep 5
  dismiss_system_dialogs
  if ui_has "${ADD_Q}"; then
    log "'Add' still visible, tapping once more"
    tap_node "${ADD_Q}"; sleep 5
  fi
  focus="$(focus_info)"
  log "after Add focus: ${focus}"
  ensure_app "c) add torrent (after Add)" || true
  go_section Downloads || true
  sleep 3
  shot 03-added
  if ui_has "contains:${TORRENT_NAME_RE}"; then
    record "c) add torrent" PASS "added via ${how}; listed in shell Downloads"
  else
    record "c) add torrent" FAIL "tapped Add via ${how} but torrent not listed in shell Downloads"
  fi
}
step_c

# ---------------------------------------------------------------------------
# d) wait for downloaded bytes
# ---------------------------------------------------------------------------
step_d() {
  local end=$((SECONDS + DOWNLOAD_WAIT)) kib=0 progress=""
  ensure_app "d) downloading" || { record "d) downloading" FAIL "skipped: app not healthy"; return 1; }
  ui_has "contains:${TORRENT_NAME_RE}" || go_section Downloads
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
# e) play while downloading
#    1. Downloads -> torrent details -> Files -> (folder) -> long-press video
#       -> "Play in app" (action mode overflow)
#    2. fallback: Library section -> tap the video row (one-tap playback)
#    PASS only if the player overlay is visible within PLAY_WAIT seconds.
# ---------------------------------------------------------------------------
PLAYER_OPEN=0
PLAY_NOTE=""

play_from_details() {
  local level
  go_section Downloads || true
  sleep 2
  if ! tap_node "id:name && contains:${TORRENT_NAME_RE} || contains:${TORRENT_NAME_RE}"; then
    PLAY_NOTE="torrent not in Downloads list"; return 1
  fi
  sleep 3
  if ! { wait_for "text:Files" 15 && tap_node "text:Files"; }; then
    PLAY_NOTE="Files tab not found in details"; return 1
  fi
  sleep 2
  # The torrent keeps its files in a folder: descend until a video shows up.
  for level in 1 2 3; do
    ui_has "contains:${VIDEO_RE}" && break
    if ! tap_node "id:name && in:file_list && text:(?!\.\.$)(?!.*\.\w{2,4}$).+"; then
      break
    fi
    log "opened folder (level ${level}) in Files tab"
    sleep 2
  done
  if ! tap_node "id:name && contains:${VIDEO_RE} || contains:${VIDEO_RE}" long; then
    PLAY_NOTE="video file not found in Files tab (texts: $(text_lines | head -n 15 | tr '\n' ';' | cut -c1-200))"
    return 1
  fi
  sleep 2
  if ! tap_node "text:Play in app"; then
    tap_node "text:More options || id:action_mode_overflow" || true
    sleep 1
    tap_node "text:Play in app" || { PLAY_NOTE="'Play in app' action not found"; ash input keyevent KEYCODE_BACK; return 1; }
  fi
  return 0
}

play_from_library() {
  local end=$((SECONDS + 90))
  while [ "${SECONDS}" -lt "${end}" ]; do
    go_section Downloads || true # re-enter Library to reload its list
    sleep 1
    go_section Library || { PLAY_NOTE="${PLAY_NOTE}; Library section not found"; return 1; }
    sleep 3
    if tap_node "contains:${VIDEO_RE}"; then
      return 0
    fi
    sleep 10
  done
  PLAY_NOTE="${PLAY_NOTE}; no video in Library after 90s"
  return 1
}

wait_player() {
  local end=$((SECONDS + PLAY_WAIT)) poked=0
  while [ "${SECONDS}" -lt "${end}" ]; do
    ui_has "${PLAYER_Q}" && return 0
    crashed_now && return 1
    # Controls may auto-hide: tap the middle of the screen once to show them.
    if [ "${poked}" -eq 0 ] && ash dumpsys media_session 2>/dev/null | grep -q "package=${PKG}"; then
      local size w h
      size="$(ash wm size | tr -d '\r' | grep -Eo '[0-9]+x[0-9]+' | tail -n 1)"
      w="${size%x*}"; h="${size#*x}"
      ash input tap $((w / 2)) $((h / 2))
      poked=1
      continue
    fi
    sleep 3
  done
  return 1
}

step_e() {
  local how=""
  ensure_app "e) play" || { record "e) play" FAIL "skipped: app not healthy"; return 1; }
  # Library overview for the artifacts.
  if go_section Library; then
    sleep 3
    shot 05b-library
    dump_ui && log "library texts: $(text_lines | head -n 20 | tr '\n' ';' | cut -c1-300)"
  else
    log "Library section not reachable for 05b screenshot"
  fi
  if play_from_details; then
    how="details -> Files -> Play in app"
  else
    log "details route failed: ${PLAY_NOTE}"
    ash input keyevent KEYCODE_BACK
    ensure_app "e) play (library fallback)" || { record "e) play" FAIL "${PLAY_NOTE}; app not healthy"; return 1; }
    if play_from_library; then
      how="Library row (details route failed: ${PLAY_NOTE})"
    else
      shot 05-playing
      record "e) play" FAIL "${PLAY_NOTE}"
      return 1
    fi
  fi
  if wait_player; then
    shot 05-playing
    PLAYER_OPEN=1
    record "e) play" PASS "player overlay visible via ${how}"
  else
    shot 05-playing
    if crashed_now; then
      ensure_app "e) play (after start)" || true
      record "e) play" FAIL "app crashed after starting playback via ${how}"
    elif ash dumpsys media_session 2>/dev/null | grep -q "package=${PKG}"; then
      record "e) play" FAIL "media session of ${PKG} active but player overlay not visible after ${PLAY_WAIT}s (${how})"
    else
      record "e) play" FAIL "player overlay not visible after ${PLAY_WAIT}s (${how})"
    fi
  fi
}
step_e

# ---------------------------------------------------------------------------
# f) rotate to landscape and portrait
# ---------------------------------------------------------------------------
step_f() {
  local problem
  ensure_app "f) rotate" || { record "f) rotate" FAIL "skipped: app not healthy"; return 1; }
  set_orientation landscape
  shot 06-landscape
  set_orientation portrait
  shot 06b-portrait
  set_orientation natural
  problem="$(health_problem)"
  case "${problem}" in
    "") record "f) rotate" PASS "MainShellActivity healthy after landscape + portrait" ;;
    crash:*)
      ensure_app "f) rotate (after)" || true
      record "f) rotate" FAIL "crash after rotation: ${problem#crash:}"
      ;;
    *) record "f) rotate" FAIL "after rotation: ${problem}" ;;
  esac
}
step_f

# ---------------------------------------------------------------------------
# g) pause the torrent
# ---------------------------------------------------------------------------
step_g() {
  if [ "${PLAYER_OPEN}" -eq 1 ]; then
    tap_node "tag:player_close || text:Close player" || ash input keyevent KEYCODE_BACK
    sleep 2
  fi
  ash input keyevent KEYCODE_BACK; sleep 1 # leave files action mode, if any
  ensure_app "g) pause" || { record "g) pause" FAIL "skipped: app not healthy"; shot 07-paused; return 1; }
  if ! ui_has "text:(Pause|Resume)"; then
    go_section Downloads || true
    sleep 2
  fi
  if tap_node "text:Pause && id:pause_button || text:Pause" \
     || { tap_node "text:More options" && tap_node "text:Pause"; }; then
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
  ensure_app "g) pause (after)" || true
}
step_g

finish
