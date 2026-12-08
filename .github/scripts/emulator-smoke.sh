#!/usr/bin/env bash
# BitMellis emulator smoke test.
#
# Usage: emulator-smoke.sh <apk> <profile> [out-dir]
#
# Drives the app on a running emulator with adb + uiautomator dumps:
#   a) install + launch          -> 01-launch-<profile>.png
#      a0) app drawer with the launcher icon -> 00-launcher-icon-<profile>.png
#      first-run home-page dialog dismissed via "Skip"
#                                -> 01b-shell, 01c-shell-portrait, 01d-shell-landscape
#   b) open https://example.org  -> 02-site-<profile>.png
#   c) add Big Buck Bunny        -> 03-add-screen, 03-added
#      c2) the new torrent is listed STOPPED (no auto-start, "Start download"
#      unchecked by default); the row's Start button (id pause_button,
#      desc "Start") starts it (desc becomes "Stop")
#   d) wait for downloaded bytes -> 04-downloading
#   d2) global Start/Stop FAB (id global_toggle_fab): green "Stop all" while
#      anything downloads -> tap -> red "Start all", row 'Start' -> tap ->
#      downloading again -> 04b-global-running, 04c-global-stopped
#   j) .nomedia marker in the download dir (downloads hidden from gallery/
#      recent files): adb shell ls -a '/sdcard/Download/BitMellis Downloads'
#   e) play while downloading    -> 05-playing, 05c-player-landscape
#      (stream server, started right after the first bytes arrived)
#      e3) pause via player_playpause (state=Paused, position frozen)
#      e4) resume via player_playpause (state=Playing, position advances)
#      e5) player_fwd jumps the logged position forward by >= 8 s
#      e6) player controls in the bottom bar (no centre overlay): play/pause
#      centre below 70% of the screen height, seek bar above the buttons and
#      clear of player_close (dump bounds)  -> 05e-player-controls
#      Player taps like a human: control positions are learned once per
#      rotation from a dump; while playing, wait until the bar has auto-hidden,
#      tap the picture and tap the control ~0.6 s later (no dump in between);
#      while paused the bar stays up and the control is tapped directly.
#      e3 PASS needs the app's "toggle:" hook + state=Paused + a frozen
#      position (one retry); e4 FAILs unless e3 really paused; e5 needs the
#      app's "seek:" hook. 05e/05f/05c: reveal, screencap at once, confirm
#      tag:player_playpause with a quick dump (3 tries, paused fallback).
#      e7) player_fullscreen toggle -> landscape, controls -> 05f-player-landscape-controls
#      e1) the expanded player survives a system rotation to landscape (05c)
#      e2) the player is closed via player_close (verified by a dump) and the
#      Downloads list is visible again
#      e8) reopen the player, system Back closes it (overlay gone)
#   g) stop torrent (while still downloading), then start it -> 07-stopped
#   f) rotate shell              -> 06-landscape, 06b-portrait,
#      06c-downloads-landscape (torrent in the list), 06d-site-landscape;
#      f) settings: the gear (id settings_menu) in the torrent list's top bar
#      opens Settings, all six sections listed (Downloads, Network, Player,
#      Site browser, Appearance, Advanced) -> 09-settings (+ -landscape);
#      "f) settings sections": each section opens and returns -> 09a..09f;
#      Theme entries checked then Cancel -> 09g-theme-dialog; first Advanced
#      stock sub-screen -> 09h-advanced-sub; Sites page -> 09i-sites-page
#      f2) Settings > Downloads: 'Download folder' chooser + .nomedia switch,
#      chooser dialog opened (then cancelled) -> 09-storage-settings
#   s) site profiles: s1 Settings > Sites + the Site tab's "Sites" button list
#      the presets (Internet Archive, Academic Torrents, Linuxtracker,
#      etree.org) -> 10-sites, 10b-sites-from-tab; s2 Add site
#      https://fosstorrents.com -> Fetch (title FOSS, icon not fallback,
#      theme #5443b8 in logcat "SiteProfiles: fetch:"), one retry, then
#      fallback https://webtorrent.io/free-torrents -> 10c-add-site; URL text
#      is read back/retyped once, Save is verified/retried once;
#      s3 switch -> Site tab loads the host, a non-default applied accent and
#      site icon -> 10d-site-reskinned, Edit site -> 10e-edit-site (Back),
#      10f-sites-landscape; s4 Delete + confirm -> row gone, default active,
#      10g on the Sites list, then 10h-site-default-look on the Site tab;
#      s5 checks Import/Export pack menu entries without opening SAF. Raw
#      SiteProfiles logs are saved per operation. s1-s4: 300 s; s5: +90 s.
#   h) wait for completion, Library lists the file, play it from there
#                                -> 05b-library, 05d-library-playing
#   i) BitTorrent v2: a synthetic v2-only (urn:btmh) and a hybrid (btih+btmh)
#      magnet open the add screen (native libtorrent 2.0 parse), not added
#                                -> 08-v2-magnet, 08b-hybrid-magnet
#   t) Tor for the site browser only (fix17), <= 6 min (t1-t3 T_TOTAL 270 s):
#      t1 Settings > Site browser "Open sites through Tor" OFF -> ON, status
#      row shows a %  -> 11a-tor-setting-off, 11b-tor-bootstrapping
#      t2 logcat BitMellisTor "state: CONNECTED" within T_BUDGET (180 s), raw
#      log tor-log-t2.txt -> 11c-tor-connected; no bootstrap = WARN (CI net)
#      t3 check.torproject.org shows "Congratulations" (dump or logged title)
#      -> 11d-tor-check-page; onion content-desc "Tor active" in the toolbar
#      -> 11e-tor-toolbar-indicator; onion menu > New identity -> newnym: ok
#      t4 switch OFF -> "state: OFF" + "gecko: proxy=direct", onion gone,
#      example.org loads directly -> 11f-tor-off-page; "TorGuard: libtorrent
#      direct" (torrents never use Tor) -> PASS/WARN
#   logcat + crash scan
#
# Before every step the script checks that our package owns the foreground
# window, that MainShellActivity is the focused activity and that no crash
# dialog (ACRA ErrorReportActivity / "An app error occurred" / system
# "keeps stopping") is shown and no new FATAL entry hit the crash buffer.
# A crash is recorded as FAIL, the dialog is dismissed, MainShellActivity is
# relaunched once and the run continues.
#
# Safety: a tap can never confirm a torrent deletion (delete_guard); steps
# that need the torrent list verify it with a fresh dump (to_torrent_list:
# row + pause_button + global_toggle_fab, no action mode/dialog) and never tap
# cached coordinates.
#
# Every step continues on failure and is recorded as PASS/FAIL/WARN in
# summary.md (and $GITHUB_STEP_SUMMARY). Exit status is non-zero if the
# launch failed, the app crashed during the run, or a FATAL crash of the app
# is in logcat.
#
# UI selectors follow SPEC.md "Test hooks". The app enables
# testTagsAsResourceId on every Compose root/dialog, so Compose test tags are
# visible to uiautomator as bare resource-ids (tag:<name>); navigation queries
# keep a text fallback.
#
# System "isn't responding"/"has stopped" dialogs of OTHER apps (e.g. the
# Pixel Launcher on a cold emulator) are dismissed ("Wait"/"Close app") and
# logged; only dialogs naming BitMellis count as an app crash/ANR.
#
# Environment overrides:
#   PKG              application id (default: read from the APK, else com.mitroshenkov.bitmellis)
#   TORRENT_URL      .torrent to add (default: Big Buck Bunny from webtorrent.io)
#   DOWNLOAD_WAIT    seconds to wait for downloaded bytes (default 180)
#   PLAY_WAIT        seconds to wait for the player overlay + rendering (default 60)
#   COMPLETE_WAIT    seconds to wait for the download to finish before the Library step (default 420)

set -uo pipefail

APK="${1:?usage: emulator-smoke.sh <apk> <profile> [out-dir]}"
PROFILE="${2:?usage: emulator-smoke.sh <apk> <profile> [out-dir]}"
OUT="${3:-emulator-out/${PROFILE}}"
TORRENT_URL="${TORRENT_URL:-https://webtorrent.io/torrents/big-buck-bunny.torrent}"
DOWNLOAD_WAIT="${DOWNLOAD_WAIT:-180}"
PLAY_WAIT="${PLAY_WAIT:-60}"
COMPLETE_WAIT="${COMPLETE_WAIT:-420}"
SMOKE_MODE="${SMOKE_MODE:-full}"
case "${SMOKE_MODE}" in
  full|short) ;;
  *) echo "SMOKE_MODE must be full or short" >&2; exit 2 ;;
esac
DEFAULT_PKG="com.mitroshenkov.bitmellis"
SHELL_ACTIVITY="org.proninyaroslav.libretorrent.ui.shell.MainShellActivity"
TORRENT_NAME_RE='Big Buck Bunny'
VIDEO_RE='\.(mp4|m4v|mkv|webm|avi|mov)$'
DEVICE_TORRENT="/sdcard/Download/big-buck-bunny.torrent"
SITE_URL="https://example.org"

APP_LABEL="${APP_LABEL:-BitMellis}"
# Crash dialogs: ACRA activity/dialog and its message. System crash/ANR
# dialogs (android:id/aerr_*) are checked separately: they count only when the
# title (android:id/alertTitle) names ${APP_LABEL}.
CRASH_FOCUS_RE='ErrorReportActivity|org\.acra|CrashReportDialog'
CRASH_UI_RE='An app error occurred|org\.acra'
# Player overlay is shown: only the bare Compose test tag counts (the
# ComposeView host "<pkg>:id/player_overlay" is always in the layout).
PLAYER_Q='tag:player_overlay'
HOME_DIALOG_Q='tag:home_page_dialog_first_run || tag:home_page_skip || tag:home_page_url_field || text:(Choose a home page|Home page URL)'
HOME_SKIP_Q='tag:home_page_skip || text:Skip || tag:home_page_cancel || text:Cancel'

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
FINISH_CALLED=0
on_exit() {
  local status="$?"
  trap - EXIT
  if [ "${status}" -ne 0 ] && [ "${FINISH_CALLED}" -eq 0 ]; then
    log "unexpected script exit ${status}; collecting logcat, crash scan and summary"
    (finish) || true
  fi
  rm -rf "${WORK}"
  exit "${status}"
}
trap on_exit EXIT

: > "${LOG}"
{
  echo "## Emulator smoke test — ${PROFILE} — ${SMOKE_MODE} mode"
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
    ash rm -f /sdcard/st-ui.xml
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

# dump_ui_hard: patient dump for moments when the UI updates constantly
# (torrent downloading, player position ticking): uiautomator then often
# fails with "ERROR: could not get idle state", and a single failed dump
# must not abort a step (run7 phone e) FAIL: stale dump, no folder drill-down).
# Only a successful dump touches ${UI_XML}, so on success the content is fresh.
dump_ui_hard() {
  local i
  for i in 1 2 3 4 5 6 7 8; do
    # rm first: "could not get idle state" leaves the OLD file on the device,
    # and cat-ing it made run11's ui-fail-1.xml a stale 0:12 player dump.
    ash rm -f /sdcard/st-ui.xml
    if ash uiautomator dump /sdcard/st-ui.xml > /dev/null 2>>"${LOG}" \
      && adb exec-out cat /sdcard/st-ui.xml > "${UI_XML}" 2>>"${LOG}" \
      && grep -q '<hierarchy' "${UI_XML}"; then
      return 0
    fi
    sleep 2
  done
  log "uiautomator dump failed (hard)"
  return 1
}

cat > "${UI_PY}" <<'PY'
"""uiautomator dump helper.

find <xml> <query>  -> prints "x y" of the best match (exit 1 if none)
findtext <xml> <query> -> prints the text/content-desc of the best match
texts <xml>         -> visible texts/content-descs, one per line

Query: alternatives separated by "||", tried in order; each alternative is
conditions joined by "&&". Conditions:
  text:<re>      text or content-desc full match (case-insensitive)
  contains:<re>  text or content-desc search
  id:<name>      resource-id equals <name> or ends with "/<name>"
  tag:<name>     resource-id equals <name> exactly (Compose test tag)
  class:<name>   class equals <name>
  in:<name>      has an ancestor whose resource-id matches like id:
  notin:<name>   has NO ancestor whose resource-id matches like id:
  checked:<true|false>  the node's checked attribute (switches)
  selected:<true|false> the node's selected attribute (navigation items)

bounds <xml> <query> -> "x1 y1 x2 y2" of the best match (exit 1 if none)
rowswitch <xml> <title-re> [<header-re>] -> "<true|false> x y <how>" of the
  switch in the row titled <title-re> (exit 1 if none); see row_switch()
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
    if kind == "checked":
        return node.get("checked", "") == pat
    if kind == "selected":
        return node.get("selected", "") == pat
    if kind == "in":
        return any(id_match(a.get("resource-id", ""), pat) for a in ancestors)
    if kind == "notin":
        return not any(id_match(a.get("resource-id", ""), pat) for a in ancestors)
    return False


def centre(node):
    m = re.findall(r"-?\d+", node.get("bounds", ""))
    if len(m) != 4:
        return None
    x1, y1, x2, y2 = map(int, m)
    if x2 <= x1 or y2 <= y1:
        return None
    return (x1 + x2) // 2, (y1 + y2) // 2


SWITCH_CLASSES = (
    "android.widget.Switch",
    "androidx.appcompat.widget.SwitchCompat",
    "com.google.android.material.switchmaterial.SwitchMaterial",
    "com.google.android.material.materialswitch.MaterialSwitch",
)


def is_switch(node):
    rid = node.get("resource-id", "")
    short = rid.rsplit("/", 1)[-1]
    return (node.get("class", "") in SWITCH_CLASSES
            or short in ("switchWidget", "switch_widget")
            or rid.endswith("switchWidget") or rid.endswith("switch_widget"))


def ybox(node):
    m = re.findall(r"-?\d+", node.get("bounds", ""))
    if len(m) != 4:
        return None
    x1, y1, x2, y2 = map(int, m)
    return (x1, y1, x2, y2) if y2 > y1 and x2 > x1 else None


def row_switch(root, title_re, header_re=None):
    """Switch belonging to the preference row titled title_re.

    1) the nearest ancestor of the title that contains exactly one switch;
    2) a switch whose vertical centre lies in the title row's y band
       (title top - 40 px .. title bottom + 160 px, the summary lines);
    3) the first checkable switch below the header_re text.
    Returns (checked, x, y, how) or None.
    """
    nodes = list(walk(root, []))
    titles = [(n, a) for n, a in nodes
              if re.fullmatch(title_re, (n.get("text") or n.get("content-desc") or "").strip(), re.I)
              and ybox(n)]
    for t, anc in titles:
        for a in reversed(anc):
            sw = [n for n in a.iter("node") if is_switch(n) and ybox(n)]
            if len(sw) == 1:
                return sw[0], "row"
            if len(sw) > 1:
                break
    switches = [n for n, _ in nodes if is_switch(n) and ybox(n)]
    for t, _ in titles:
        tb = ybox(t)
        band = [n for n in switches
                if tb[1] - 40 <= (ybox(n)[1] + ybox(n)[3]) // 2 <= tb[3] + 160]
        if band:
            band.sort(key=lambda n: abs((ybox(n)[1] + ybox(n)[3]) // 2 - (tb[1] + tb[3]) // 2))
            return band[0], "yband"
    if header_re:
        heads = [n for n, _ in nodes
                 if re.fullmatch(header_re, (n.get("text") or "").strip(), re.I) and ybox(n)]
        for h in heads:
            below = [n for n in switches if ybox(n)[1] >= ybox(h)[3]
                     and n.get("checkable", "true") == "true"]
            if below:
                below.sort(key=lambda n: ybox(n)[1])
                return below[0], "below-header"
    return None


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
                best = (score, c, node)
        if best:
            return best
    return None


def main():
    cmd, path = sys.argv[1], sys.argv[2]
    root = load(path)
    if cmd == "find":
        hit = find(root, sys.argv[3]) if root is not None else None
        if hit is None:
            sys.exit(1)
        print(hit[1][0], hit[1][1])
    elif cmd == "bounds":
        hit = find(root, sys.argv[3]) if root is not None else None
        if hit is None:
            sys.exit(1)
        m = re.findall(r"-?\d+", hit[2].get("bounds", ""))
        print(" ".join(m[:4]))
    elif cmd == "rowswitch":
        hit = row_switch(root, sys.argv[3], sys.argv[4] if len(sys.argv) > 4 else None) \
            if root is not None else None
        if hit is None:
            sys.exit(1)
        n, how = hit
        x1, y1, x2, y2 = ybox(n)
        print(n.get("checked", "false"), (x1 + x2) // 2, (y1 + y2) // 2, how)
    elif cmd == "findtext":
        # findtext <xml> <query> -> text (or content-desc) of the best match
        hit = find(root, sys.argv[3]) if root is not None else None
        if hit is None:
            sys.exit(1)
        n = hit[2]
        print((n.get("text") or n.get("content-desc") or "").strip())
    elif cmd == "idtexts" and root is not None:
        # idtexts <xml> <id> [<id> ...] -> "<id>=<text>" for matching nodes
        for n in root.iter("node"):
            rid = n.get("resource-id", "")
            for name in sys.argv[3:]:
                if id_match(rid, name):
                    v = (n.get("text") or n.get("content-desc") or "").strip()
                    if v:
                        print(name + "=" + v)
    elif cmd == "aerr" and root is not None:
        # System crash/ANR dialog: prints its title, exit 1 if none.
        if not any(id_match(n.get("resource-id", ""), "aerr_close")
                   or id_match(n.get("resource-id", ""), "aerr_wait")
                   for n in root.iter("node")):
            # Fallback: an ANR/crash dialog without the aerr_* ids.
            for n in root.iter("node"):
                t = (n.get("text") or "").strip()
                if re.search(r"isn.t responding|has stopped|keeps stopping", t, re.I):
                    print(t)
                    sys.exit(0)
            sys.exit(1)
        title = ""
        for n in root.iter("node"):
            if id_match(n.get("resource-id", ""), "alertTitle"):
                title = (n.get("text") or "").strip()
        print(title or "(untitled)")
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
# Text of the first node matching <query> in the last dump ("" if none).
find_node_text() { python3 -I "${UI_PY}" findtext "${UI_XML}" "$1"; }
# node_bounds <query> -> "x1 y1 x2 y2" in the last dump.
node_bounds() { python3 -I "${UI_PY}" bounds "${UI_XML}" "$1"; }
# id_texts <id>...: "<id>=<text>" lines from the last dump.
id_texts() { python3 -I "${UI_PY}" idtexts "${UI_XML}" "$@"; }
# aerr_title: title of a system crash/ANR dialog in the last dump (exit 1 if none).
aerr_title() { python3 -I "${UI_PY}" aerr "${UI_XML}"; }

# ui_has <query>: true if the current screen has a matching node (fresh dump).
ui_has() { dump_ui && find_node "$1" > /dev/null; }

# SAFETY (run8b/run9 phone g/f): a tap must never be able to confirm a torrent
# deletion. While a delete confirmation is on screen only Cancel may be
# tapped (anything else cancels the dialog instead), and a node whose
# text/desc says "Delete" is never tapped.
DELETE_DIALOG_RE='Delete selected torrent|Delete with downloaded files|Deleting(…|\.\.\.)'
CANCEL_Q='id:button2 && text:(Cancel|CANCEL) || text:(Cancel|CANCEL) && in:buttonPanel || text:(Cancel|CANCEL)'

# cancel_dialog_fresh: tap Cancel of a dialog in the LAST dump (exit 1 if none).
cancel_dialog_fresh() {
  local xy x y
  xy="$(find_node "${CANCEL_Q}")" || return 1
  read -r x y <<< "${xy}"
  ash input tap "${x}" "${y}"
  log "cancelled a dialog (Cancel at ${x},${y})"
  sleep 1
  return 0
}

# delete_guard <query>: 0 = tap allowed (judged on the last dump).
delete_guard() {
  local q="$1" t
  case "${q}" in *Cancel*) return 0 ;; esac
  if grep -Eqi "${DELETE_DIALOG_RE}" "${UI_XML}" 2>/dev/null; then
    log "SAFETY: delete confirmation on screen; refusing to tap '${q}', cancelling it"
    cancel_dialog_fresh || ash input keyevent KEYCODE_BACK
    return 1
  fi
  t="$(find_node_text "${q}" 2>/dev/null)" || t=""
  if printf '%s' "${t}" | grep -qi 'delete'; then
    log "SAFETY: '${q}' matched a Delete control ('${t}'); not tapping"
    return 1
  fi
  return 0
}

# tap_node <query> [long]: dump, find, tap. Returns 1 if not found.
tap_node() {
  local q="$1" mode="${2:-}" xy x y
  dump_ui || return 1
  xy="$(find_node "${q}")" || return 1
  delete_guard "${q}" || return 1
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

# tap_node_fresh <query> [long]: tap using the LAST dump (no new dump) — for
# sequences that just made a hard dump and must not gamble on another one.
tap_node_fresh() {
  local q="$1" mode="${2:-}" xy x y
  xy="$(find_node "${q}")" || return 1
  delete_guard "${q}" || return 1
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

FOREIGN_DIALOGS=0
# names_app <title>: the dialog text names our app (label or package).
names_app() { printf '%s' "$1" | grep -Eqi "${APP_LABEL}|${PKG//./\\.}"; }

# clear_foreign_dialogs: crash/ANR dialogs of OTHER apps (run9 tablet: the
# cold emulator's "Pixel Launcher isn't responding" survived the old single
# Wait tap and every pre-check then called the app unhealthy). Up to 3
# rounds, 5 s apart: tap Wait (else Close app) from a fresh dump, from the
# 2nd round on also CLOSE_SYSTEM_DIALOGS + Back; still there -> relaunch the
# app. A dialog naming ${APP_LABEL}/${PKG} is left for health_problem.
# Returns 0 when no foreign dialog is left. Prints nothing on stdout.
clear_foreign_dialogs() {
  local title i xy x y
  for i in 1 2 3; do
    dump_ui > /dev/null || return 0
    title="$(aerr_title)" || return 0
    names_app "${title}" && return 0
    FOREIGN_DIALOGS=$((FOREIGN_DIALOGS + 1))
    log "foreign system dialog (round ${i}): '${title}' (not ${APP_LABEL}) -> dismissing"
    if xy="$(find_node "id:aerr_wait || text:(Wait|WAIT)")" \
      || xy="$(find_node "id:aerr_close || text:(Close app|Close|OK)")"; then
      read -r x y <<< "${xy}"
      ash input tap "${x}" "${y}" > /dev/null
    fi
    if [ "${i}" -ge 2 ] || [ -z "${xy:-}" ]; then
      ash am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS >> "${LOG}" 2>&1 || true
      ash input keyevent KEYCODE_BACK > /dev/null
    fi
    sleep 5
  done
  dump_ui > /dev/null || return 0
  title="$(aerr_title)" || return 0
  names_app "${title}" && return 0
  log "foreign dialog '${title}' still shown after 3 rounds -> relaunching ${APP_LABEL}"
  ash am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS >> "${LOG}" 2>&1 || true
  open_shell > /dev/null
  dump_ui > /dev/null || return 0
  title="$(aerr_title)" || return 0
  names_app "${title}"
}

# Dismiss permission dialogs and crash/ANR dialogs of OTHER apps. A crash/ANR
# dialog naming ${APP_LABEL} is left on screen for health_problem to record.
dismiss_system_dialogs() {
  local q='id:permission_allow_button || id:permission_allow_foreground_only_button || text:(Allow|While using the app|Got it|Not now|No thanks)'
  local title i
  for i in 1 2 3; do
    dump_ui || return 0
    if title="$(aerr_title)"; then
      names_app "${title}" && return 0
      clear_foreign_dialogs || true
      continue
    fi
    if find_node "${q}" > /dev/null; then
      tap_node "${q}" && log "dismissed a permission dialog"
      sleep 1
      continue
    fi
    return 0
  done
}

# First-run "Choose a home page" dialog -> Skip (Cancel for the settings flavour).
dismiss_home_dialog() {
  dismiss_system_dialogs
  if ui_has "${HOME_DIALOG_Q}"; then
    if tap_node "${HOME_SKIP_Q}"; then
      sleep 2
      if ui_has "${HOME_DIALOG_Q}"; then
        log "home page dialog still shown after Skip; pressing Back"
        ash input keyevent KEYCODE_BACK; sleep 2
      else
        log "home page dialog dismissed"
      fi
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
  clear_foreign_dialogs || true
  focus="$(focus_info)"
  dump_ui > /dev/null || true
  n="$(crash_count)"
  local title=""
  title="$(aerr_title 2>/dev/null)" || title=""
  if printf '%s' "${focus}" | grep -Eq "${CRASH_FOCUS_RE}"; then
    echo "crash:crash dialog in focus (${focus:0:160})"
  elif [ -n "${title}" ] && names_app "${title}"; then
    echo "crash:system dialog '${title}'"
  elif [ -n "${title}" ]; then
    # A dialog of another app that survived clear_foreign_dialogs: never a
    # reason to call our app unhealthy; only check that it still runs.
    if [ -z "$(app_pid)" ]; then
      echo "focus:${PKG} not running (foreign dialog '${title}' on top)"
    else
      log "health: ignoring foreign system dialog '${title}' (${PKG} running)"
    fi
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

# Compose dropdowns are separate popup windows without their main-window test
# tags. Dismiss the Site browser popup before looking for main-window nodes.
dismiss_menus() {
  dump_ui || return 0
  if find_node "text:Home page… && in:content || text:Home page\.\.\. && in:content" > /dev/null; then
    log "dismissing an open popup menu with Back"
    ash input keyevent KEYCODE_BACK
    sleep 1
    dump_ui > /dev/null || true
  fi
}

# go_section Site|Downloads|Library (shell navigation, SPEC test tags).
go_section() {
  dismiss_menus
  local tag
  tag="shell_nav_$(printf '%s' "$1" | tr '[:upper:]' '[:lower:]')"
  local q="tag:${tag} || text:$1"
  tap_node "${q}" || { open_shell; dismiss_menus; dismiss_home_dialog || true; tap_node "${q}"; }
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
  ash "for d in '/sdcard/Download/BitMellis Downloads' '/storage/emulated/0/Download/BitMellis Downloads' \
         /sdcard/Download /storage/emulated/0/Download /sdcard/Android/data/${PKG}/files /sdcard/Movies; do \
         for f in \"\$d\"/Big*Buck*Bunny*; do [ -e \"\$f\" ] && du -sk \"\$f\"; done; \
       done 2>/dev/null" | awk '{s += $1} END {print s + 0}' | tr -d '\r'
}

finish() {
  FINISH_CALLED=1
  # g) logcat, crash scan, summary
  local logcat="${OUT}/logcat-${PROFILE}.txt" crashes="${OUT}/crashes-${PROFILE}.txt"
  local full="${OUT}/logcat-full-${PROFILE}.txt" pid
  set_orientation natural
  a logcat -d -v threadtime > "${full}" || true
  grep -Ei "${PKG}|libretorrent|bitmellis|GeckoView|Gecko|VLC|libtorrent|AndroidRuntime|ACRA|DEBUG *:" \
    "${full}" > "${logcat}" 2>/dev/null || true
  a logcat -d -b crash -v threadtime > "${crashes}" || true
  if grep -h -A4 "FATAL EXCEPTION" "${crashes}" "${full}" 2>/dev/null | grep -q "Process: ${PKG}" \
     || grep -hq ">>> ${PKG}" "${crashes}" "${full}" 2>/dev/null; then
    FATAL_SEEN=1
    record "crash scan" FAIL "FATAL crash of ${PKG} in logcat ($(grep -c "Process: ${PKG}, PID" "${crashes}") in crash buffer; see crashes-${PROFILE}.txt): $(last_crash_line)"
  elif grep -hq "ANR in ${PKG}" "${full}" 2>/dev/null; then
    record "crash scan" FAIL "ANR of ${PKG} in logcat: $(grep -h -A3 "ANR in ${PKG}" "${full}" | grep -m1 -E 'Reason|Input dispatching' | cut -c1-200)"
  else
    record "crash scan" PASS "no FATAL exception for ${PKG}"
  fi
  grep -h "BitMellisIntent" "${full}" > "${OUT}/intent-trace-${PROFILE}.txt" 2>/dev/null || true
  [ "${FOREIGN_DIALOGS}" -gt 0 ] && log "dismissed ${FOREIGN_DIALOGS} crash/ANR dialog(s) of other apps"
  gzip -f -9 "${full}" || true
  pid="$(app_pid)"
  log "app pid at end: ${pid:-none}; focus: $(focus_info)"

  local warn_rows
  warn_rows="$(grep -F '| WARN |' "${SUMMARY}" | sed -E 's/^\| (.*) \| WARN \| (.*) \|$/- \1: \2/')"
  {
    echo
    echo "**${PASS_COUNT} passed, ${FAIL_COUNT} failed, ${WARN_COUNT} warnings, ${CRASH_EVENTS} crash(es) during the run** — package \`${PKG}\`, profile \`${PROFILE}\`"
    echo
    if [ -n "${warn_rows}" ]; then
      echo "### Warnings (${WARN_COUNT}, not failures)"
      echo
      printf '%s\n' "${warn_rows}"
      echo
    fi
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
log "APK=${APK} PKG=${PKG} PROFILE=${PROFILE} OUT=${OUT} SMOKE_MODE=${SMOKE_MODE}"

adb wait-for-device
ash getprop ro.build.version.sdk | tr -d '\r' | sed 's/^/sdk: /' | tee -a "${LOG}"
ash wm size | tee -a "${LOG}"
ash settings put global window_animation_scale 0 || true
ash settings put global transition_animation_scale 0 || true
ash settings put global animator_duration_scale 0 || true
ash settings put system screen_off_timeout 1800000 || true
# No "Viewing full screen / Got it" cling when the player goes immersive: it
# takes focus and hides the app window from uiautomator.
ash settings put secure immersive_mode_confirmations confirmed || true
# Cold emulators show ANR dialogs of system apps (run9: "Pixel Launcher isn't
# responding"). Hide background ANR/error dialogs where the build allows it;
# our own crashes are still detected via the crash buffer and logcat.
ash settings put global hide_error_dialogs 1 || true
ash settings put secure anr_show_background 0 || true
ash settings put global anr_show_background 0 || true
ash svc power stayon true || true
ash input keyevent KEYCODE_WAKEUP || true
ash wm dismiss-keyguard || true
detect_natural
set_orientation natural
a logcat -b all -c || a logcat -c || true

# ---------------------------------------------------------------------------
# a) install + launch, first-run home-page dialog, shell in both orientations
# ---------------------------------------------------------------------------
# a0) launcher icon shot: go to the home screen, open the app drawer (swipe up
# on Pixel Launcher; KEYCODE_ALL_APPS as a fallback), wait for the "BitMellis"
# label, screenshot -> 00-launcher-icon-<profile>.png. Never fails the run.
launcher_icon_shot() {
  local size w h tries
  ash input keyevent KEYCODE_HOME || true
  sleep 2
  size="$(ash wm size | tr -d '\r' | grep -Eo '[0-9]+x[0-9]+' | tail -n 1)"
  w="${size%x*}"; h="${size#*x}"
  if [ -n "${w}" ] && [ -n "${h}" ]; then
    ash input swipe $((w / 2)) $((h * 4 / 5)) $((w / 2)) $((h / 5)) 300 || true
  fi
  sleep 3
  if ! ui_has "text:${APP_LABEL}"; then
    ash input keyevent KEYCODE_ALL_APPS || true
    sleep 3
  fi
  for tries in 1 2 3; do
    ui_has "text:${APP_LABEL}" && break
    sleep 2
  done
  shot 00-launcher-icon
  if ui_has "text:${APP_LABEL}"; then
    record "a0) launcher icon" PASS "app drawer shows the ${APP_LABEL} icon (00-launcher-icon)"
  else
    record "a0) launcher icon" WARN "app drawer opened but '${APP_LABEL}' label not found in the dump (see 00-launcher-icon)"
  fi
  ash input keyevent KEYCODE_HOME || true
  sleep 1
}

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

  # ---------------------------------------------------------------------------
  # a0) launcher icon: home screen -> app drawer, screenshot 00-launcher-icon
  # ---------------------------------------------------------------------------
  launcher_icon_shot

  clear_foreign_dialogs || log "a) foreign system dialog still shown before launch"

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
    dismiss_system_dialogs
    if tap_node "${HOME_SKIP_Q}"; then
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
  dismiss_system_dialogs
  if ui_has "tag:shell_nav_site || text:Site" && ui_has "tag:shell_nav_library || text:Library" \
    && ui_has "tag:shell_nav_downloads || text:Downloads" && ui_has "tag:shell_nav_settings || text:Settings"; then
    record "a4) shell" PASS "Site/Downloads/Library/Settings navigation visible (portrait + landscape shots)"
  else
    record "a4) shell" FAIL "four-item shell navigation not found"
  fi
}
step_a

if [ "${LAUNCH_OK}" -ne 1 ]; then
  for s in "b) site" "c) add torrent" "d) downloading" "e) play" "g) stop" "f) rotate" "h) library"; do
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
# 14a/14b) GeckoView OnNewSession: target=_blank and window.open must return a
# fresh unopened session. Run in both modes, before any full-only test steps.
# ---------------------------------------------------------------------------
POPUP_TEST_URL="resource://android/assets/startpage/popup-test.html"
POPUP_TARGET_Q="contains:Popup target loaded && notin:browser_tab_selected && notin:browser_tab"

browser_tab_count() {
  python3 -I - "${UI_XML}" <<'PY'
import sys
import xml.etree.ElementTree as ET
try:
    root = ET.parse(sys.argv[1]).getroot()
except (ET.ParseError, OSError):
    print(0)
else:
    print(sum(n.get("resource-id") in ("browser_tab", "browser_tab_selected")
              for n in root.iter("node")))
PY
}

load_popup_test() {
  go_section Site > /dev/null 2>&1 || true
  sleep 2
  dismiss_home_dialog > /dev/null 2>&1 || true
  tap_node "${ADDRESS_Q}" || return 1
  sleep 1
  ash input keycombination 113 29 || true # Ctrl+A
  ash input keyevent KEYCODE_DEL
  ash input text "${POPUP_TEST_URL}"
  ash input keyevent KEYCODE_ENTER
  wait_for "text:Popup test page" 30
}

popup_dump() {
  dump_ui > /dev/null || dump_ui_hard > /dev/null
}

popup_dismiss_keyboard() {
  local step="$1"
  if ash dumpsys input_method | tr -d '\r' | grep -q 'mInputShown=true'; then
    log "${step}: keyboard visible; dismissing with Escape"
    ash input keyevent KEYCODE_ESCAPE
    sleep 1
  fi
}

tap_popup_control() {
  local label="$1" control="$2" step="${label%%)*}"
  local end=$((SECONDS + 10)) previous="" bounds="" xy x y x1 y1 x2 y2
  popup_dismiss_keyboard "${step}"
  while [ "${SECONDS}" -lt "${end}" ]; do
    bounds=""
    if popup_dump && bounds="$(node_bounds "${control}")" && [ "${bounds}" = "${previous}" ]; then
      xy="$(find_node "${control}")" || return 1
      read -r x y <<< "${xy}"
      read -r x1 y1 x2 y2 <<< "${bounds}"
      log "${step}: control bounds=[${x1},${y1}][${x2},${y2}] tap=${x},${y}"
      tap_node_fresh "${control}"
      return
    fi
    if [ -n "${bounds}" ]; then
      previous="${bounds}"
    else
      previous=""
    fi
    sleep 1
  done
  log "${step}: popup control did not have stable bounds within 10s"
  return 1
}

wait_popup_result() {
  local before_count="$1" end=$((SECONDS + 30))
  local count="${before_count}" target=0 metadata=0
  while [ "${SECONDS}" -lt "${end}" ]; do
    if dump_ui > /dev/null; then
      count="$(browser_tab_count)"
      target=0
      metadata=0
      find_node "${POPUP_TARGET_Q}" > /dev/null && target=1
      if find_node "contains:Popup target loaded && in:browser_tab_selected" > /dev/null \
        && find_node "tag:browser_address_bar && contains:popup-target.html" > /dev/null; then
        metadata=1
      fi
      if [ "${target}" -eq 1 ] && [ "${metadata}" -eq 1 ] \
        && [ "${count}" -eq $((before_count + 1)) ]; then
        break
      fi
    fi
    sleep 1
  done
  printf '%s %s %s\n' "${count}" "${target}" "${metadata}"
}

step_popup_case() {
  local label="$1" control="$2" shot_name="$3" step="${label%%)*}"
  local before_pid after_pid before_count after_count=0 target=0 metadata=0 problem="" details
  ensure_app "${label}" || { record "${label}" FAIL "skipped: app not healthy"; return 1; }
  if ! load_popup_test; then
    shot "${shot_name}"
    record "${label}" FAIL "new-session: bundled popup test page did not load through the address bar"
    return 1
  fi
  popup_dump || { record "${label}" FAIL "new-session: no UI dump before popup tap"; return 1; }
  before_count="$(browser_tab_count)"
  before_pid="$(app_pid)"
  if [ -z "${before_pid}" ] || ! tap_popup_control "${label}" "${control}"; then
    shot "${shot_name}"
    record "${label}" FAIL "new-session: popup control not tappable or app pid missing before tap"
    return 1
  fi

  read -r after_count target metadata <<< "$(wait_popup_result "${before_count}")"
  if [ "${after_count}" -eq "${before_count}" ] && [ "${target}" -eq 0 ]; then
    log "${step}: retry tap"
    if tap_popup_control "${label}" "${control}"; then
      read -r after_count target metadata <<< "$(wait_popup_result "${before_count}")"
    else
      log "${step}: retry tap could not find a stable control"
    fi
  fi
  after_pid="$(app_pid)"
  shot "${shot_name}"
  problem="$(health_problem)"
  details="new-session: pid=${before_pid}->${after_pid:-none}, tabs=${before_count}->${after_count}, target_text=${target}, tab_url_title=${metadata}, health=${problem:-ok}"
  if [ -n "${after_pid}" ] && [ "${after_pid}" = "${before_pid}" ] \
    && [ "${after_count}" -eq $((before_count + 1)) ] && [ "${target}" -eq 1 ] \
    && [ "${metadata}" -eq 1 ] && [ -z "${problem}" ]; then
    record "${label}" PASS "${details}"
  else
    record "${label}" FAIL "${details}"
  fi

  if [ -n "${problem}" ]; then
    ensure_app "${label} recovery" || true
  elif [ "${after_count}" -gt "${before_count}" ]; then
    if tap_node "text:Close tab && in:browser_tab_selected"; then
      wait_for "text:Popup test page" 10 || log "${label}: opener page not confirmed after closing popup tab"
    else
      log "${label}: selected popup tab could not be closed"
    fi
  fi
}

step_popup_case "14a) target blank new-session" "text:Screenshot thumbnail || text:Open screenshot in new tab" 14a-popup-target-blank
step_popup_case "14b) window.open new-session" "text:Open target with script" 14b-popup-window-open

a logcat -d -v threadtime BrowserStore:V '*:S' > "${OUT}/ublock-log-early.txt" 2>>"${LOG}" || true

if [ "${SMOKE_MODE}" = "full" ]; then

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
ROW_Q="id:name && contains:${TORRENT_NAME_RE} && notin:file_list"
# Row Start/Stop button (view id pause_button, content-desc "Start"/"Stop").
STOP_Q="id:pause_button && text:Stop"
START_Q="id:pause_button && text:Start"

# Logcat lines of the app's torrent-intent route (Log tag BitMellisIntent).
intent_trace() {
  a logcat -d -s BitMellisIntent:I | tr -d '\r' | grep -v '^-----' | tail -n "${1:-6}" \
    | sed -E 's/^.*BitMellisIntent: *//' | tr '\n' ';' | cut -c1-400
}

# content:// URI of the pushed .torrent via MediaStore (no app provider
# needed): scan the file, then look up its row id. Prints the URI or nothing.
media_store_uri() {
  local id
  ash am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE \
    -d "file://${DEVICE_TORRENT}" > /dev/null || true
  sleep 3
  id="$(ash content query --uri content://media/external/file --projection _id \
          --where "\"_data='/storage/emulated/0/Download/${DEVICE_TORRENT##*/}'\"" \
        | tr -d '\r' | grep -oE '_id=[0-9]+' | head -n 1 | cut -d= -f2)"
  [ -n "${id}" ] && echo "content://media/external/file/${id}"
}

# open_add_screen <uri> [mime]: VIEW intent targeted at MainShellActivity
# (SPEC "Test hooks"), so the add flow runs inside the shell. Works both as a
# cold start and as onNewIntent of the running shell.
open_add_screen() {
  local args=(-W -a android.intent.action.VIEW -d "'$1'" --grant-read-uri-permission)
  [ -n "${2:-}" ] && args+=(-t "$2")
  dismiss_home_dialog || true
  log "VIEW ${1:0:100} ${2:-}"
  ash am start "${args[@]}" -n "${PKG}/${SHELL_ACTIVITY}" >> "${LOG}"
  if wait_for "${ADD_Q}" 45; then
    log "intent trace: $(intent_trace)"
    return 0
  fi
  log "add screen not reached; intent trace: $(intent_trace)"
  # Leave a half-open add screen / error dialog before the next attempt.
  ash input keyevent KEYCODE_BACK; sleep 1
  return 1
}

# wait_row <seconds>: the torrent row (id:name) is listed in shell Downloads.
wait_row() {
  local end=$((SECONDS + $1))
  while [ "${SECONDS}" -lt "${end}" ]; do
    ui_has "${ROW_Q}" && return 0
    dismiss_system_dialogs
    ui_has "tag:shell_nav_downloads || text:Downloads" && go_section Downloads > /dev/null 2>&1
    sleep 3
  done
  return 1
}

step_c() {
  local how="" focus curi
  ensure_app "c) add torrent" || { record "c) add torrent" FAIL "skipped: app not healthy"; return 1; }
  # Storage access for file:// and MediaStore URIs (API 30+: all-files access).
  ash appops set "${PKG}" MANAGE_EXTERNAL_STORAGE allow || true
  ash pm grant "${PKG}" android.permission.READ_EXTERNAL_STORAGE 2>/dev/null || true
  fetch_torrent
  if [ -s "${TORRENT_LOCAL}" ] && open_add_screen "file://${DEVICE_TORRENT}" application/x-bittorrent; then
    how="file:// intent"
  elif [ -s "${TORRENT_LOCAL}" ] && curi="$(media_store_uri)" && [ -n "${curi}" ] \
       && open_add_screen "${curi}" application/x-bittorrent; then
    how="content:// (MediaStore) intent"
  elif open_add_screen "${TORRENT_URL}" application/x-bittorrent; then
    how="https .torrent intent"
  elif [ -n "${MAGNET}" ] && open_add_screen "${MAGNET}"; then
    how="magnet intent (with web seed)"
  else
    shot 03-added
    if crashed_now; then ensure_app "c) add torrent (add screen)"; fi
    record "c) add torrent" FAIL "add-torrent screen with 'Add' not reached (file://, content://, https, magnet); trace: $(intent_trace 10)"
    return 1
  fi
  focus="$(focus_info)"
  log "add screen focus: ${focus}"
  if printf '%s' "${focus}" | grep -q "mFocusedApp=.*${PKG}/${SHELL_ACTIVITY}"; then
    record "c1) add screen in shell" PASS "add-torrent screen hosted by MainShellActivity (${how})"
  else
    record "c1) add screen in shell" FAIL "add-torrent screen not in MainShellActivity: ${focus:0:200}"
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
  sleep 2
  if wait_row 30; then
    shot 03-added
    record "c) add torrent" PASS "added via ${how}; row '$(id_texts name | head -n 1 | cut -d= -f2- | cut -c1-60)' listed in shell Downloads"
  else
    shot 03-added
    record "c) add torrent" FAIL "tapped Add via ${how} but no '${TORRENT_NAME_RE}' row in shell Downloads"
    return 1
  fi
  start_added_torrent
}

# c2) No auto-start: the new row shows its Start button ("Start") and is not
# downloading; tapping it starts the torrent (button turns into "Stop").
start_added_torrent() {
  local st end ok=0
  sleep 2
  dump_ui; st="$(row_status)"
  if find_node "${START_Q}" > /dev/null; then
    record "c2) added stopped" PASS "new torrent waits for the user (row button 'Start'); row: ${st:0:160}"
  elif find_node "${STOP_Q}" > /dev/null; then
    record "c2) added stopped" FAIL "torrent started on its own after adding (row button 'Stop'); row: ${st:0:160}"
    return 0
  else
    record "c2) added stopped" FAIL "row Start/Stop button (id:pause_button) not found; row: ${st:0:160}"
    return 1
  fi
  tap_node "${START_Q}" || { record "c3) start from row" FAIL "row Start button disappeared before tap"; return 1; }
  end=$((SECONDS + 15))
  while [ "${SECONDS}" -lt "${end}" ]; do
    if ui_has "${STOP_Q}"; then ok=1; break; fi
    sleep 2
  done
  if [ "${ok}" -eq 1 ]; then
    record "c3) start from row" PASS "row Start button started the torrent (now 'Stop')"
  else
    record "c3) start from row" FAIL "tapped the row Start button, row did not switch to 'Stop': $(row_status | cut -c1-160)"
  fi
}
step_c

# ---------------------------------------------------------------------------
# d) wait for downloaded bytes
# ---------------------------------------------------------------------------
# row_status: "counter=...; speed=...; peers=...; status=..." of the torrent row.
row_status() {
  id_texts download_counter download_upload_speed peers status | head -n 8 \
    | sed -E 's/^download_counter=/counter=/; s/^download_upload_speed=/speed=/' | tr '\n' ';'
}

# row_progress_ok <status>: the download counter shows downloaded > 0
# ("12.3 MB/276 MB (4%)") or a non-zero percentage.
row_progress_ok() {
  local counter
  counter="$(printf '%s' "$1" | grep -oE 'counter=[^;]*' | head -n 1)"
  printf '%s' "${counter}" | grep -Eq 'counter=([0-9]*[1-9][0-9]*([.,][0-9]+)?|0[.,][0-9]*[1-9][0-9]*)[[:space:]]*[KMGT]?i?B/' \
    || printf '%s' "${counter}" | grep -Eq '\(([1-9][0-9]*)%\)'
}

step_d() {
  local end=$((SECONDS + DOWNLOAD_WAIT)) kib=0 progress="" ui_ok=0
  ensure_app "d) downloading" || { record "d) downloading" FAIL "skipped: app not healthy"; return 1; }
  ui_has "${ROW_Q}" || go_section Downloads
  while [ "${SECONDS}" -lt "${end}" ]; do
    kib="$(payload_kib)"
    ui_ok=0
    if dump_ui; then
      progress="$(row_status)"
      row_progress_ok "${progress}" && ui_ok=1
    fi
    log "payload ${kib:-0} KiB | ui_progress=${ui_ok} | ${progress}"
    [ "${kib:-0}" -gt 0 ] && [ "${ui_ok}" -eq 1 ] && break
    dismiss_system_dialogs
    ui_has "${ROW_Q}" || go_section Downloads > /dev/null 2>&1
    sleep 4
  done
  shot 04-downloading
  echo "${progress}" > "${OUT}/progress-${PROFILE}.txt"
  if [ "${kib:-0}" -gt 0 ] && [ "${ui_ok}" -eq 1 ]; then
    record "d) downloading" PASS "${kib} KiB on disk; row: ${progress:0:220}"
  else
    record "d) downloading" FAIL "after ${DOWNLOAD_WAIT}s: ${kib:-0} KiB on disk, UI progress=${ui_ok}; row: ${progress:0:220}"
  fi
}
step_d

# ---------------------------------------------------------------------------
# j) .nomedia marker in the download folder (downloads hidden from the
#    gallery and "Recent files"): the app must create it before the first
#    payload bytes, so by now it has to be inside the default download dir.
# ---------------------------------------------------------------------------
BM_DOWNLOAD_DIR='/sdcard/Download/BitMellis Downloads'

step_j() {
  local listing
  if ! ensure_app "j) nomedia"; then
    record "j) nomedia" FAIL "skipped: app not healthy"
    return 1
  fi
  listing="$(ash "ls -a '${BM_DOWNLOAD_DIR}'" | tr -d '\r' | tr '\n' ' ' | sed 's/  */ /g')"
  log "ls -a '${BM_DOWNLOAD_DIR}': ${listing}"
  if printf '%s\n' "${listing}" | tr ' ' '\n' | grep -qx '\.nomedia'; then
    record "j) nomedia" PASS ".nomedia present in ${BM_DOWNLOAD_DIR} (ls -a: ${listing:0:180})"
  else
    record "j) nomedia" FAIL "no .nomedia in ${BM_DOWNLOAD_DIR} (ls -a: ${listing:0:180})"
  fi
}
step_j

# ---------------------------------------------------------------------------
# d2) global Start/Stop FAB next to "+": while anything downloads = green +
#     stop icon ("Stop all"); everything stopped = red + download icon
#     ("Start all"). Colour is checked via the screenshots; the state via the
#     content-desc and the row button.
# ---------------------------------------------------------------------------
GLOBAL_Q='id:global_toggle_fab || tag:global_toggle_fab'
GLOBAL_RUNNING_Q='id:global_toggle_fab && text:Stop all'
GLOBAL_STOPPED_Q='id:global_toggle_fab && text:Start all'

wait_ui() { # wait_ui <query> <seconds> (no dialog handling, short polls)
  local end=$((SECONDS + $2))
  while [ "${SECONDS}" -lt "${end}" ]; do
    ui_has "$1" && return 0
    sleep 2
  done
  return 1
}

step_d2() {
  ensure_app "d2) global toggle" || { record "d2) global toggle" FAIL "skipped: app not healthy"; return 1; }
  to_torrent_list || true
  if ! wait_ui "${GLOBAL_Q}" 10; then
    shot 04b-global-running
    record "d2) global toggle" FAIL "global FAB (id:global_toggle_fab) not shown with a torrent in the list"
    return 1
  fi
  if ! ui_has "${GLOBAL_RUNNING_Q}"; then
    shot 04b-global-running
    record "d2) global toggle" FAIL "global FAB not in the running state ('Stop all'): $(id_texts global_toggle_fab | head -n 1)"
    # Leave it running for the next steps.
    ui_has "${GLOBAL_STOPPED_Q}" && tap_node "${GLOBAL_STOPPED_Q}" && sleep 3
    return 1
  fi
  shot 04b-global-running
  tap_node "${GLOBAL_RUNNING_Q}"
  if wait_ui "${GLOBAL_STOPPED_Q}" 10 && wait_ui "${START_Q}" 15; then
    shot 04c-global-stopped
    record "d2) global stop" PASS "FAB -> 'Start all' (red/download), row stopped ('Start')"
  else
    shot 04c-global-stopped
    record "d2) global stop" FAIL "after tapping the FAB: $(id_texts global_toggle_fab | head -n 1); row: $(row_status | cut -c1-140)"
  fi
  if ui_has "${GLOBAL_STOPPED_Q}"; then
    tap_node "${GLOBAL_STOPPED_Q}"
    if wait_ui "${GLOBAL_RUNNING_Q}" 10 && wait_ui "${STOP_Q}" 15; then
      record "d2) global start" PASS "FAB -> 'Stop all' (green/stop), row downloading ('Stop')"
    else
      record "d2) global start" FAIL "after tapping again: $(id_texts global_toggle_fab | head -n 1); row: $(row_status | cut -c1-140)"
    fi
  else
    record "d2) global start" FAIL "FAB not in the stopped state, Start all not tested"
  fi
  # Make sure the torrent keeps downloading for e)/g)/h).
  ui_has "${START_Q}" && tap_node "${START_Q}" && sleep 2
  ensure_app "d2) global toggle (after)" || true
}
step_d2

# ---------------------------------------------------------------------------
# e) play while downloading (right after the first bytes arrived)
#    Downloads -> torrent details -> Files -> (folder) -> long-press video
#    -> "Play in app" (action-mode overflow) = local stream server
#    (http://127.0.0.1) playback while the torrent is still downloading.
#    PASS needs the player overlay (tag player_overlay) AND PlayerController
#    logcat proof of rendering (vout=N>0 or an advancing position=).
#    Then 05c: the expanded player in landscape.
# ---------------------------------------------------------------------------
PLAYER_OPEN=0
PLAY_NOTE=""
# The action-mode overflow, NOT the torrent list toolbar's "More options"
# (tablet two-pane shows both; the list's comes first in the dump).
OVERFLOW_Q='text:More options && in:action_mode_bar || id:action_mode_overflow || text:More options'

# list_visible: the plain torrent list is the visible screen in the LAST dump:
# the torrent row (id name, not a Files-tab row), its Start/Stop button
# (id pause_button), the global FAB (hidden in list selection mode), no
# action mode, no expanded player, no delete confirmation.
list_visible() {
  find_node "${ROW_Q}" > /dev/null \
    && find_node "id:pause_button" > /dev/null \
    && find_node "id:global_toggle_fab" > /dev/null \
    && ! find_node "id:action_mode_bar || id:action_mode_close_button" > /dev/null \
    && ! find_node "${PLAYER_Q}" > /dev/null \
    && ! grep -Eqi "${DELETE_DIALOG_RE}" "${UI_XML}" 2>/dev/null \
    && ! details_cover_list
}

# details_cover_list: in the LAST dump the torrent Details pane (its tabs /
# toolbar inside sliding_pane_detail_container) lies over the row's
# Start/Stop button. uiautomator still lists the covered list nodes (run11
# phone g: landscape phone, Details over the list, the "Stop" tap at the
# list's coordinates landed on the Details status area and nothing happened).
# Tablet two-pane: Details sits right of the list -> not covering.
details_cover_list() {
  local pb db px1 py1 px2 py2 dx1 dy1 dx2 dy2 cx cy
  pb="$(node_bounds "id:pause_button && notin:file_list")" || return 1
  db="$(node_bounds "id:tab_layout && in:sliding_pane_detail_container || id:view_pager && in:sliding_pane_detail_container || id:app_bar && in:sliding_pane_detail_container")" || return 1
  read -r px1 py1 px2 py2 <<< "${pb}"
  read -r dx1 dy1 dx2 dy2 <<< "${db}"
  cx=$(((px1 + px2) / 2)); cy=$(((py1 + py2) / 2))
  # Horizontal overlap is enough: the pane spans the full height.
  [ "${cx}" -ge "${dx1}" ] && [ "${cx}" -le "${dx2}" ] && [ "${dy2}" -gt 0 ] && [ "${cy}" -ge 0 ]
}

# to_torrent_list: back to the torrent list, verified with fresh dumps
# (run8b phone: after e8 the Details/Files screen with a file selection was
# still shown, g)/f) then tapped into a Delete dialog). Per round: cancel an
# open dialog, end an action mode with Back, re-select the Downloads section
# (the app returns to the list on re-select: closes Settings/RSS, the phone's
# details pane and a list selection), else Back (max 6). Returns 1 if the
# list is still not visible; never taps blind coordinates.
to_torrent_list() {
  local i backs=0 focus
  ensure_natural_rotation || true
  for i in 1 2 3 4 5 6 7 8 9 10; do
    if ! dump_ui_hard; then sleep 2; continue; fi
    if list_visible; then
      [ "${i}" -gt 1 ] && log "to_torrent_list: list visible (round ${i}, ${backs} Back)"
      return 0
    fi
    if grep -Eqi "${DELETE_DIALOG_RE}" "${UI_XML}" 2>/dev/null \
      || find_node "id:alertTitle || id:parentPanel || id:buttonPanel" > /dev/null; then
      if cancel_dialog_fresh; then sleep 1; continue; fi
    fi
    focus="$(focus_info)"
    if ! printf '%s' "${focus}" | grep -q "${PKG}/"; then
      clear_foreign_dialogs || true
      focus="$(focus_info)"
      if ! printf '%s' "${focus}" | grep -q "${PKG}/"; then
        log "to_torrent_list: ${PKG} not in the foreground, relaunching"
        open_shell; dismiss_home_dialog || true
        continue
      fi
    fi
    if [ "${backs}" -ge 6 ]; then break; fi
    if find_node "id:action_mode_bar || id:action_mode_close_button || ${PLAYER_Q}" > /dev/null; then
      log "to_torrent_list: Back (action mode / expanded player)"
      ash input keyevent KEYCODE_BACK; backs=$((backs + 1)); sleep 2
      continue
    fi
    if details_cover_list; then
      log "to_torrent_list: Details pane covers the list (round ${i})"
    fi
    if [ "${i}" -le 2 ] && tap_node_fresh "tag:shell_nav_downloads || text:Downloads && notin:file_list"; then
      sleep 2
      continue
    fi
    log "to_torrent_list: Back #$((backs + 1)) (texts: $(text_lines | head -n 6 | tr '\n' ';' | cut -c1-120))"
    ash input keyevent KEYCODE_BACK; backs=$((backs + 1)); sleep 2
  done
  dump_ui_hard || true
  list_visible && return 0
  log "to_torrent_list: torrent list NOT visible after ${backs} Back (texts: $(text_lines | head -n 8 | tr '\n' ';' | cut -c1-160))"
  return 1
}

play_from_details() {
  local level opened=0 xy swipes=0 fb
  to_torrent_list || true
  if ! tap_node "${ROW_Q} || contains:${TORRENT_NAME_RE}"; then
    PLAY_NOTE="torrent not in Downloads list"; return 1
  fi
  sleep 3
  if ! { wait_for "text:Files" 15 && tap_node "text:Files"; }; then
    PLAY_NOTE="Files tab not found in details"; return 1
  fi
  sleep 2
  # The torrent keeps its files in a folder: descend until a video shows up.
  # While the torrent downloads, the UI updates every second and uiautomator
  # regularly fails to reach idle state ("could not get idle state"), so every
  # probe here re-dumps patiently and a single failed dump never ends the
  # search; taps use the fresh dump directly (run7 phone e) FAIL: the old loop
  # broke on the first failed dump and never opened the folder).
  # run11 phone e8: the Details pane REMEMBERS the folder opened in e)
  # (Files shows '..' + the folder's files, no 'Big Buck Bunny' folder row)
  # and on a short (landscape) screen the .mp4 row was below the fold, so
  # the old loop only re-tapped the Files tab. Now: inside a folder ('..'
  # row) without a visible video -> scroll the file list; rows that are not
  # there yet -> wait and re-tap Files.
  for level in 1 2 3 4 5 6 7 8 9 10 11 12; do
    if ! dump_ui_hard; then
      log "files tab: dump failed (round ${level}), retrying"
      sleep 3
      continue
    fi
    find_node "id:name && contains:${VIDEO_RE}" > /dev/null && break
    if [ "${swipes}" -lt 4 ] && find_node "id:name && in:file_list && text:\.\." > /dev/null \
      && ! find_node "id:name && in:file_list && text:(?!\.\.$)(?!.*\.\w{2,4}$).+" > /dev/null \
      && fb="$(node_bounds "id:file_list")"; then
      local lx1 ly1 lx2 ly2
      read -r lx1 ly1 lx2 ly2 <<< "${fb}"
      ash input swipe $(((lx1 + lx2) / 2)) $((ly1 + (ly2 - ly1) * 85 / 100)) \
        $(((lx1 + lx2) / 2)) $((ly1 + (ly2 - ly1) * 15 / 100)) 400
      swipes=$((swipes + 1))
      log "files tab: inside a folder, no video row visible -> scrolled the file list (${swipes})"
      sleep 2
      continue
    fi
    if [ "${opened}" -lt 3 ] \
      && xy="$(find_node "id:name && in:file_list && text:(?!\.\.$)(?!.*\.\w{2,4}$).+")"; then
      # A folder row: open it and wait until its row disappears (we are in).
      local fname fx fy
      fname="$(find_node_text "id:name && in:file_list && text:(?!\.\.$)(?!.*\.\w{2,4}$).+")"
      read -r fx fy <<< "${xy}"
      ash input tap "${fx}" "${fy}"
      log "tapped folder '${fname}' at ${fx},${fy} in Files tab"
      if wait_folder_opened "${fname}"; then
        opened=$((opened + 1))
        log "opened folder (level ${opened}) in Files tab"
      else
        log "folder '${fname}' did not open (tap missed?); will retry"
      fi
    else
      # No video and no folder row in this dump: the tab may not have
      # switched yet — tap Files again (harmless when already selected).
      log "files tab: no video/folder row yet (round ${level})"
      [ "${opened}" -eq 0 ] && tap_node_fresh "text:Files" || true
      sleep 3
    fi
  done
  dump_ui_hard || true
  if ! find_node "id:name && contains:${VIDEO_RE}" > /dev/null; then
    PLAY_NOTE="video file not found in Files tab after ${opened} folder level(s) (texts: $(text_lines | head -n 15 | tr '\n' ';' | cut -c1-200))"
    return 1
  fi
  if ! tap_node_fresh "id:name && in:file_list && contains:${VIDEO_RE} || id:name && contains:${VIDEO_RE}" long; then
    PLAY_NOTE="video row vanished before the long-press"
    return 1
  fi
  sleep 2
  local tries
  for tries in 1 2 3; do
    dump_ui_hard || { sleep 2; continue; }
    if tap_node_fresh "text:Play in app"; then
      return 0
    fi
    if tap_node_fresh "${OVERFLOW_Q}"; then
      sleep 1
      dump_ui_hard || true
      tap_node_fresh "text:Play in app" && return 0
    fi
    sleep 2
  done
  PLAY_NOTE="'Play in app' action not found (menu texts: $(text_lines | head -n 12 | tr '\n' ';' | cut -c1-200))"
  ash input keyevent KEYCODE_BACK
  return 1
}


# wait_folder_opened <name>: the tapped folder's row left the file list
# (its children + the ".." row are shown instead). Fresh dumps only.
wait_folder_opened() {
  local name="$1" end=$((SECONDS + 15))
  # The folder name goes into a full-match regex: escape it.
  name="$(printf '%s' "${name}" | sed 's/[][\.*^$/()+?{}|]/\\&/g')"
  while [ "${SECONDS}" -lt "${end}" ]; do
    dump_ui_hard || { sleep 2; continue; }
    if ! find_node "id:name && in:file_list && text:${name}" > /dev/null; then
      return 0
    fi
    sleep 2
  done
  return 1
}

# PlayerController logcat lines since the last "play scheme=<scheme>".
player_log() {
  a logcat -d -s PlayerController:* | tr -d '\r' \
    | awk -v s="play scheme=$1" '/play scheme=/ {cur = index($0, s) > 0; if (cur) buf = ""} cur {buf = buf $0 "\n"} END {printf "%s", buf}' \
    | grep -E "play scheme=$1|state=|vout=|position=|toggle:|seek:|fullscreen:" | sed -E 's/^.*PlayerController: *//'
}

# player_rendering <scheme>: libVLC created a video output or the position
# advanced for the media started last with that scheme.
player_rendering() {
  player_log "$1" | grep -q "play scheme=$1" \
    && player_log "$1" | grep -Eq 'vout=[1-9]|position=[1-9]'
}

# wait_player <scheme>: overlay visible and rendering within PLAY_WAIT.
# Sets PLAYER_STATE to "overlay=<0|1> rendering=<0|1>".
PLAYER_STATE=""
wait_player() {
  local scheme="$1" end=$((SECONDS + PLAY_WAIT)) overlay=0 render=0
  while [ "${SECONDS}" -lt "${end}" ]; do
    # "Viewing full screen / Got it" (immersive cling) hides the app window
    # from uiautomator on first use of immersive mode.
    dismiss_system_dialogs
    overlay=0; render=0
    ui_has "${PLAYER_Q}" && overlay=1
    player_rendering "${scheme}" && render=1
    if [ "${overlay}" -eq 1 ] && [ "${render}" -eq 1 ]; then
      sleep 4 # let a few frames render for the screenshot
      PLAYER_STATE="overlay=1 rendering=1"
      return 0
    fi
    crashed_now && break
    sleep 3
  done
  PLAYER_STATE="overlay=${overlay} rendering=${render}"
  return 1
}

# player_expanded: the full-screen player overlay (Compose tag) is in the dump.
player_expanded() { ui_has "${PLAYER_Q}"; }

# ---------------------------------------------------------------------------
# Player taps. The expanded player's controls auto-hide ~3 s after the last
# touch while playing (they stay up while paused). run11 e3/e4/e5 tapped the
# control ~3 s after the reveal tap (reveal -> sleep 1 -> patient dump ->
# python guards -> tap): the bar had just hidden, so the "pause" tap only
# re-revealed it (no "toggle:" line from the app, state stayed Playing).
# uiautomator also needs ~1 s without accessibility events to dump, and the
# visible seek bar/time ticks every 500 ms, so dumps of the shown controls are
# slow or fail. Hence:
#  - learn_player_controls: one dump with the controls shown (slow is fine)
#    caches every control's centre per display rotation (they never move
#    within a rotation);
#  - player_tap: if playing, wait until the bar is certainly hidden (>= 4 s
#    since our last touch), tap the picture (reveal) and tap the cached
#    control ~0.6 s later (after the 300 ms double-tap window) — no dump in
#    between, the whole sequence takes ~1 s of the 3 s window. If paused the
#    bar is permanently shown: tap the control directly.
# The effect of a tap is verified by the caller (app logcat "toggle:",
# "seek:", state=, rotation).
# ---------------------------------------------------------------------------
declare -A PXY=()
LAST_PLAYER_TOUCH_MS=0
PLAYER_TAGS="player_playpause player_rew player_fwd player_fullscreen player_close player_seek player_title"

now_ms() { date +%s%3N; }

# current_rotation -> ROTATION_0 / ROTATION_90 / ...
current_rotation() {
  ash dumpsys window displays | grep -oE 'mCurrentRotation=[^ ]+' | head -n 1 | tr -d '\r' | cut -d= -f2
}

# dump_ui_once: ONE uiautomator dump attempt, no back-off; ${UI_XML} only
# changes on success.
dump_ui_once() {
  ash rm -f /sdcard/st-ui.xml
  ash uiautomator dump /sdcard/st-ui.xml > /dev/null 2>>"${LOG}" \
    && adb exec-out cat /sdcard/st-ui.xml > "${UI_XML}.once" 2>>"${LOG}" \
    && grep -q '<hierarchy' "${UI_XML}.once" \
    && mv -f "${UI_XML}.once" "${UI_XML}"
}

# cache_player_controls <rot>: store the control centres of the LAST dump.
cache_player_controls() {
  local rot="$1" t xy b x1 y1 x2 y2
  for t in ${PLAYER_TAGS}; do
    xy="$(find_node "tag:${t}")" && PXY["${rot}:${t}"]="${xy}"
  done
  if b="$(node_bounds "${PLAYER_Q}")"; then
    read -r x1 y1 x2 y2 <<< "${b}"
    # Picture area: centre, 45% height (nothing of the UI is there).
    PXY["${rot}:video"]="$(((x1 + x2) / 2)) $((y1 + (y2 - y1) * 45 / 100))"
  fi
}

# player_paused: the newest libVLC state of the http stream / library file.
player_paused() { [ "$(last_player_state "${PLAYER_SCHEME:-http}")" = "Paused" ]; }

# touch_video <rot>: tap the picture area; records the touch time.
touch_video() {
  local xy x y
  xy="${PXY["$1:video"]:-}"
  [ -n "${xy}" ] || return 1
  read -r x y <<< "${xy}"
  ash input tap "${x}" "${y}"
  LAST_PLAYER_TOUCH_MS="$(now_ms)"
}

# wait_controls_hidden: while playing, sleep until >= 4 s after our last
# touch (auto-hide fires 3.0-3.5 s after it).
wait_controls_hidden() {
  local left
  player_paused && return 0
  left=$((4000 - ($(now_ms) - LAST_PLAYER_TOUCH_MS)))
  [ "${left}" -gt 0 ] && sleep "$(awk -v l="${left}" 'BEGIN { printf "%.1f", l / 1000 }')"
  return 0
}

# learn_player_controls: a fresh dump that shows the controls for the
# current rotation, cached (max 4 reveals). On success the LAST dump shows
# the controls. Returns 1 if the player is not expanded / never showed them.
learn_player_controls() {
  local i rot
  rot="$(current_rotation)"
  for i in 1 2 3 4; do
    dump_ui_hard || { sleep 1; continue; }
    find_node "${PLAYER_Q}" > /dev/null || return 1
    cache_player_controls "${rot}"
    if find_node "tag:player_playpause" > /dev/null; then
      [ "${i}" -gt 1 ] && log "learn_player_controls: controls cached for ${rot} (try ${i})"
      return 0
    fi
    [ "${i}" -eq 4 ] && break
    wait_controls_hidden
    touch_video "${rot}" || return 1
    log "learn_player_controls: tapped the video area (try ${i}, ${rot})"
    sleep 0.6
  done
  log "learn_player_controls: controls not shown (${rot})"
  return 1
}

# reveal_player_controls: make the bar visible NOW (for a screenshot or a
# geometry check). Paused: already shown. Playing: wait until hidden, tap
# the picture, 0.6 s. Learns the layout first if this rotation is new.
reveal_player_controls() {
  local rot
  rot="$(current_rotation)"
  if [ -z "${PXY["${rot}:video"]:-}" ] || [ -z "${PXY["${rot}:player_playpause"]:-}" ]; then
    learn_player_controls || return 1
    return 0
  fi
  if ! player_paused; then
    wait_controls_hidden
    touch_video "${rot}" || return 1
    sleep 0.6
  fi
  return 0
}
show_player_controls() { reveal_player_controls; }

# player_tap <tag>: tap a player control the way a human does (see above).
player_tap() {
  local tag="$1" rot xy x y t0 t1
  rot="$(current_rotation)"
  if [ -z "${PXY["${rot}:${tag}"]:-}" ] || [ -z "${PXY["${rot}:video"]:-}" ]; then
    learn_player_controls || return 1
    rot="$(current_rotation)"
  fi
  xy="${PXY["${rot}:${tag}"]:-}"
  if [ -z "${xy}" ]; then
    log "player_tap: no cached position for ${tag} (${rot})"
    return 1
  fi
  read -r x y <<< "${xy}"
  if player_paused; then
    ash input tap "${x}" "${y}"
    LAST_PLAYER_TOUCH_MS="$(now_ms)"
    log "player_tap: tapped ${tag} at ${x},${y} (paused: bar always shown, ${rot})"
  else
    wait_controls_hidden
    touch_video "${rot}" || return 1
    t0="${LAST_PLAYER_TOUCH_MS}"
    sleep 0.6
    ash input tap "${x}" "${y}"
    t1="$(now_ms)"
    LAST_PLAYER_TOUCH_MS="${t1}"
    log "player_tap: revealed + tapped ${tag} at ${x},${y} $((t1 - t0)) ms after the reveal tap (${rot})"
  fi
  sleep 0.5
  return 0
}

# player_shot <name>: screenshot with the bottom bar visible: reveal, shoot
# at once (screencap within ~1 s), then a single quick dump must still show
# tag:player_playpause (max 3 tries). Last resort: pause (the bar then stays
# up permanently), shoot, resume. Returns 1 if the bar was never confirmed.
player_shot() {
  local name="$1" i t0 t1
  for i in 1 2 3; do
    reveal_player_controls || { sleep 1; continue; }
    t0="$(now_ms)"
    shot "${name}"
    t1="$(now_ms)"
    if dump_ui_once && find_node "tag:player_playpause" > /dev/null; then
      log "player_shot ${name}: bar confirmed (shot $((t0 - LAST_PLAYER_TOUCH_MS))..$((t1 - LAST_PLAYER_TOUCH_MS)) ms after the reveal, try ${i})"
      return 0
    fi
    log "player_shot ${name}: bar not confirmed after the shot (try ${i})"
  done
  if ! player_paused && player_tap player_playpause && wait_state Paused 8; then
    shot "${name}"
    dump_ui_hard || true
    if find_node "tag:player_playpause" > /dev/null; then
      log "player_shot ${name}: taken while paused (bar permanently shown)"
      player_tap player_playpause && wait_state Playing 8 || log "player_shot: resume not confirmed"
      return 0
    fi
    player_tap player_playpause && wait_state Playing 8 || true
  fi
  return 1
}

# wait_state <Paused|Playing> <seconds>: newest state= line becomes <state>.
wait_state() {
  local end=$((SECONDS + $2))
  while [ "${SECONDS}" -lt "${end}" ]; do
    [ "$(last_player_state "${PLAYER_SCHEME:-http}")" = "$1" ] && return 0
    sleep 1
  done
  return 1
}

# player_line_count <regex>: number of PlayerController hook lines matching.
player_line_count() { player_log "${PLAYER_SCHEME:-http}" | grep -cE "$1"; }

# ensure_natural_rotation: the display is back in the harness's natural
# orientation (ROTATION_0) once nothing locks it (run11 phone stayed
# ROTATION_90 after the player, so e8/g ran on a landscape phone where the
# Details pane covers the torrent list).
ensure_natural_rotation() {
  local rot
  rot="$(current_rotation)"
  [ "${rot}" = "ROTATION_0" ] && return 0
  log "ensure_natural_rotation: ${rot}, re-applying the natural orientation"
  set_orientation natural
  [ "$(current_rotation)" = "ROTATION_0" ] && return 0
  ash settings put system user_rotation 1
  sleep 2
  set_orientation natural
  [ "$(current_rotation)" = "ROTATION_0" ] && return 0
  log "ensure_natural_rotation: still $(current_rotation)"
  return 1
}

# player_geometry: in the LAST dump (controls shown) the play/pause centre is
# in the bottom 30% of the overlay (= screen) height, the seek bar is above
# the transport buttons and does not overlap the close button. Sets
# GEOM_MSG; returns 1 on a violation.
GEOM_MSG=""
player_geometry() {
  local ob pb sb cb ox1 oy1 ox2 oy2 px1 py1 px2 py2 sx1 sy1 sx2 sy2 cx1 cy1 cx2 cy2 h cy pct ok=0
  ob="$(node_bounds "${PLAYER_Q}")" || { GEOM_MSG="no player_overlay"; return 1; }
  pb="$(node_bounds "tag:player_playpause")" || { GEOM_MSG="no player_playpause"; return 1; }
  sb="$(node_bounds "tag:player_seek")" || { GEOM_MSG="no player_seek"; return 1; }
  cb="$(node_bounds "tag:player_close")" || { GEOM_MSG="no player_close"; return 1; }
  read -r ox1 oy1 ox2 oy2 <<< "${ob}"
  read -r px1 py1 px2 py2 <<< "${pb}"
  read -r sx1 sy1 sx2 sy2 <<< "${sb}"
  read -r cx1 cy1 cx2 cy2 <<< "${cb}"
  h=$((oy2 - oy1)); [ "${h}" -gt 0 ] || h=1
  cy=$(((py1 + py2) / 2))
  pct=$(((cy - oy1) * 100 / h))
  GEOM_MSG="playpause y=${cy} (${pct}% of ${h}px), seek [${sx1},${sy1}][${sx2},${sy2}], close [${cx1},${cy1}][${cx2},${cy2}]"
  if [ "${pct}" -le 70 ]; then
    GEOM_MSG="play/pause NOT in the bottom 30%: ${GEOM_MSG}"; return 1
  fi
  if [ "${sy2}" -gt "$((py1 + 4))" ]; then
    GEOM_MSG="seek bar not above the buttons: ${GEOM_MSG}"; return 1
  fi
  if [ "${sx1}" -ge "${cx2}" ] || [ "${sx2}" -le "${cx1}" ] || [ "${sy1}" -ge "${cy2}" ] || [ "${sy2}" -le "${cy1}" ]; then
    ok=1
  fi
  if [ "${ok}" -ne 1 ]; then
    GEOM_MSG="seek bar overlaps the close button: ${GEOM_MSG}"; return 1
  fi
  return 0
}

# last_player_pos <scheme>: last logged position= value in ms (-1 if none).
last_player_pos() {
  local v
  v="$(player_log "$1" | grep -oE 'position=[0-9]+ms' | tail -n 1 | cut -d= -f2 | tr -d 'ms')"
  echo "${v:--1}"
}

# last_player_state <scheme>: value of the newest state= log line ("" if none).
last_player_state() {
  player_log "$1" | grep -oE 'state=[A-Za-z]+' | tail -n 1 | cut -d= -f2
}

# Close the expanded and the minimised player, verified by uiautomator dumps.
# 1) Back (the app minimises the expanded player on Back, whatever screen is
#    behind it) until the overlay is gone; 2) if Back did not do it, show the
#    auto-hidden controls with a tap and press close (stops playback);
# 3) close the mini-player strip. Returns 1 if anything of the player is
#    still shown.
close_player() {
  local i
  for i in 1 2 3 4; do
    dismiss_system_dialogs
    dump_ui_hard || true
    find_node "${PLAYER_Q}" > /dev/null || break
    if [ "${i}" -le 2 ]; then
      log "close_player: Back #${i} (expanded player shown)"
      ash input keyevent KEYCODE_BACK
    else
      player_tap player_close || true
    fi
    sleep 2
  done
  dump_ui_hard || true
  if find_node "${PLAYER_Q}" > /dev/null; then
    log "close_player: expanded player still shown after Back/close"
    return 1
  fi
  for i in 1 2; do
    dump_ui_hard || true
    find_node "tag:mini_player_close" > /dev/null || break
    tap_node_fresh "tag:mini_player_close"; sleep 2
  done
  dump_ui_hard || true
  if find_node "${PLAYER_Q} || tag:mini_player_bar" > /dev/null; then
    log "close_player: player still shown after close attempts"
    return 1
  fi
  PLAYER_OPEN=0
  return 0
}

# e2/g precondition: no player on screen and the Downloads list is visible.
# Records "<label>" PASS/FAIL; returns 1 if the list is not reachable.
ensure_list_clear() {
  local label="$1"
  close_player || true
  if player_expanded; then
    shot "${2:-07-stopped}"
    record "${label}" FAIL "expanded player still covers the screen after Back x2 + minimise"
    return 1
  fi
  if ! to_torrent_list; then
    record "${label}" FAIL "Downloads torrent list not visible (texts: $(text_lines | head -n 8 | tr '\n' ';' | cut -c1-160))"
    return 1
  fi
  record "${label}" PASS "player closed, Downloads list visible"
  return 0
}

# e3) pause via the player's play/pause button. PASS only on a real pause:
#     the app's "toggle: playing->paused" hook, state=Paused in logcat and a
#     frozen position (no newer position= line, state still Paused 6 s
#     later). One retry (reveal + tap again) if the first tap did not pause.
PLAYER_PAUSED_OK=0
player_pause_step() {
  local try paused=0 n0 n1 p0 p1 note=""
  PLAYER_PAUSED_OK=0
  for try in 1 2; do
    n0="$(player_line_count 'toggle: playing->paused')"
    if ! player_tap player_playpause; then
      note="${note}try ${try}: player_playpause not found; "
      continue
    fi
    if wait_state Paused 8; then paused=1; break; fi
    n1="$(player_line_count 'toggle: playing->paused')"
    note="${note}try ${try}: no state=Paused (app toggle lines ${n0}->${n1}); "
    log "e3: ${note}"
    # A late Paused after a toggle that did fire: do not toggle back.
    [ "${n1}" -gt "${n0}" ] && wait_state Paused 6 && { paused=1; break; }
  done
  if [ "${paused}" -ne 1 ]; then
    dump_ui_once || true
    record "e3) player pause" FAIL "${note}log: $(player_log http | tail -n 3 | tr '\n' ';' | cut -c1-200)"
    return 1
  fi
  p0="$(last_player_pos http)"
  sleep 6
  p1="$(last_player_pos http)"
  if [ "${p1}" -le "$((p0 + 500))" ] && player_paused; then
    PLAYER_PAUSED_OK=1
    record "e3) player pause" PASS "one tap on play/pause (try ${try}): toggle hook + state=Paused; position frozen at ${p1}ms for 6 s"
  else
    record "e3) player pause" FAIL "state=Paused but not frozen: position ${p0} -> ${p1}ms, state now $(last_player_state http)"
  fi
}

# e4) resume via the play/pause button: only meaningful after a real pause
#     (run11 "passed" without ever pausing). state=Playing + position moves.
player_resume_step() {
  local end playing=0 p0 p1
  if [ "${PLAYER_PAUSED_OK}" -ne 1 ] || ! player_paused; then
    record "e4) player resume" FAIL "the player was not paused before (e3 failed, state=$(last_player_state http)); resume not testable"
    # Leave it playing for the next steps.
    player_paused && { player_tap player_playpause || true; }
    return 1
  fi
  p0="$(last_player_pos http)"
  player_tap player_playpause || { record "e4) player resume" FAIL "player_playpause not tappable"; return 1; }
  if wait_state Playing 15; then playing=1; fi
  if [ "${playing}" -ne 1 ]; then
    record "e4) player resume" FAIL "no state=Playing after the tap; log: $(player_log http | tail -n 3 | tr '\n' ';' | cut -c1-200)"
    return 1
  fi
  end=$((SECONDS + 15))
  while [ "${SECONDS}" -lt "${end}" ]; do
    p1="$(last_player_pos http)"
    if [ "${p1}" -gt "${p0}" ]; then
      record "e4) player resume" PASS "was paused at ${p0}ms; one tap -> state=Playing; position advancing (${p0} -> ${p1}ms)"
      return 0
    fi
    sleep 2
  done
  record "e4) player resume" FAIL "state=Playing but the position is stuck at ${p0}ms"
}

# e5) +10 s: the app logs "seek: A -> B" with B >= A + 8 s after player_fwd
#     (natural playback alone can no longer pass this step).
player_seek_step() {
  local end n0 line=""
  n0="$(player_line_count 'seek: ')"
  player_tap player_fwd || { record "e5) player seek +10s" FAIL "player_fwd not tappable"; return 1; }
  end=$((SECONDS + 8))
  while [ "${SECONDS}" -lt "${end}" ]; do
    if [ "$(player_line_count 'seek: ')" -gt "${n0}" ]; then
      line="$(player_log http | grep 'seek: ' | tail -n 1)"
      break
    fi
    sleep 1
  done
  local a b
  a="$(printf '%s' "${line}" | grep -oE '[0-9]+ms -> ' | grep -oE '[0-9]+')"
  b="$(printf '%s' "${line}" | grep -oE -- '-> [0-9]+ms' | grep -oE '[0-9]+')"
  if [ -n "${a}" ] && [ -n "${b}" ] && [ "${b}" -ge "$((a + 8000))" ]; then
    record "e5) player seek +10s" PASS "player_fwd -> ${line}"
  else
    record "e5) player seek +10s" FAIL "no +10 s seek after player_fwd (hook line: '${line:-none}')"
  fi
}

# e6) 05e: the compact bottom bar (seek row above rew/playpause/fwd/
#     audio/fullscreen) is at the BOTTOM: play/pause centre below 70% of the
#     screen height, seek bar above the buttons and clear of the close button
#     (bounds from the dump that confirmed the bar right after the shot).
player_controls_shot() {
  if ! player_shot 05e-player-controls; then
    record "e6) player controls" FAIL "bottom bar not confirmed on 05e after 3 reveal+shot tries (and the paused fallback)"
    return 1
  fi
  if player_geometry && find_node "tag:player_title" > /dev/null \
    && find_node "tag:player_rew" > /dev/null && find_node "tag:player_fwd" > /dev/null \
    && find_node "tag:player_fullscreen" > /dev/null; then
    record "e6) player controls" PASS "bottom bar: ${GEOM_MSG}; slim top row with close+title"
  else
    record "e6) player controls" FAIL "${GEOM_MSG}; rew=$(find_node tag:player_rew > /dev/null && echo 1 || echo 0) fwd=$(find_node tag:player_fwd > /dev/null && echo 1 || echo 0) fullscreen=$(find_node tag:player_fullscreen > /dev/null && echo 1 || echo 0) title=$(find_node tag:player_title > /dev/null && echo 1 || echo 0)"
  fi
}

# e7) fullscreen toggle: the activity rotates to landscape (sensorLandscape),
#     the player survives and the controls are shown -> 05f; then back, and
#     the rotation must return (run11 phone: the toggle-back tap hit hidden
#     controls, the lock stayed on and the phone stayed landscape for e8/g).
player_fullscreen_step() {
  local rot ok=0 geom=0 i
  if ! player_tap player_fullscreen; then
    player_shot 05f-player-landscape-controls || true
    record "e7) player fullscreen" FAIL "player_fullscreen not tappable"
    return 1
  fi
  sleep 5 # activity recreation into sensorLandscape
  dismiss_system_dialogs
  rot="$(current_rotation)"
  log "after fullscreen tap: ${rot}"
  # The rotation recreated the overlay: reveal, shoot right away, confirm.
  player_shot 05f-player-landscape-controls && player_geometry && geom=1
  if player_expanded; then
    if [ "${NATURAL_LANDSCAPE}" -eq 1 ]; then
      # Tablet is already landscape: the toggle must simply keep the player.
      ok=1
    else
      printf '%s' "${rot}" | grep -qE 'ROTATION_90|ROTATION_270' && ok=1
    fi
  fi
  if [ "${ok}" -eq 1 ] && [ "${geom}" -eq 1 ]; then
    record "e7) player fullscreen" PASS "fullscreen toggle -> landscape (${rot}), bottom bar: ${GEOM_MSG}"
  elif [ "${ok}" -eq 1 ]; then
    record "e7) player fullscreen" FAIL "landscape (${rot}) but controls not at the bottom / not shown: ${GEOM_MSG}"
  else
    record "e7) player fullscreen" FAIL "after the fullscreen toggle: expanded=$(player_expanded && echo 1 || echo 0), ${rot}"
  fi
  # Toggle back (unspecified -> the natural orientation locked by the
  # harness); verified, one retry.
  # Retry only if the app did not log "fullscreen: locked=false" (a second
  # tap after a successful unlock would lock again).
  for i in 1 2; do
    player_tap player_fullscreen || true
    sleep 5
    dismiss_system_dialogs
    [ "$(player_log "${PLAYER_SCHEME:-http}" | grep 'fullscreen: locked=' | tail -n 1)" = "fullscreen: locked=false" ] && break
    log "e7: no 'fullscreen: locked=false' after the toggle-back tap (try ${i})"
  done
  ensure_natural_rotation
  log "after fullscreen toggle-back: $(current_rotation)"
}

# e8) reopen the player and close it with the system Back key.
step_back_close() {
  ensure_app "e8) back closes player" || { record "e8) back closes player" FAIL "skipped: app not healthy"; return 1; }
  if ! play_from_details; then
    record "e8) back closes player" FAIL "could not reopen the player: ${PLAY_NOTE}"
    return 1
  fi
  if ! wait_player http; then
    record "e8) back closes player" FAIL "player not rendering after reopen: ${PLAYER_STATE}; log: $(player_log http | tail -n 3 | tr '\n' ';' | cut -c1-160)"
    close_player || true
    return 1
  fi
  PLAYER_OPEN=1
  ash input keyevent KEYCODE_BACK
  sleep 3
  if player_expanded; then
    record "e8) back closes player" FAIL "expanded player still shown after the system Back key"
  else
    record "e8) back closes player" PASS "system Back closed the expanded player (overlay gone)"
  fi
  close_player || true
  # The player was started from Details -> Files (phone: full-screen details,
  # maybe a file selection): back to the plain torrent list before g)/f).
  to_torrent_list || log "e8: torrent list not reached after closing the player"
}

step_e() {
  local how="" kib
  ensure_app "e) play" || { record "e) play" FAIL "skipped: app not healthy"; return 1; }
  if play_from_details; then
    how="details -> Files -> Play in app (stream server)"
  else
    shot 05-playing
    record "e) play" FAIL "in-app 'Play in app' stream action not reached: ${PLAY_NOTE}"
    ash input keyevent KEYCODE_BACK
    return 1
  fi
  kib="$(payload_kib)"
  if wait_player http; then
    shot 05-playing
    PLAYER_OPEN=1
    record "e) play" PASS "player rendering via ${how}; ${kib} KiB on disk at start; $(player_log http | tail -n 4 | tr '\n' ';' | cut -c1-200)"
  else
    shot 05-playing
    if crashed_now; then
      ensure_app "e) play (after start)" || true
      record "e) play" FAIL "app crashed after starting playback via ${how}"
      return 1
    fi
    ui_has "${PLAYER_Q}" && PLAYER_OPEN=1
    record "e) play" FAIL "after ${PLAY_WAIT}s: ${PLAYER_STATE} via ${how}; log: $(player_log http | tail -n 4 | tr '\n' ';' | cut -c1-200)"
  fi
  if [ "${PLAYER_OPEN}" -eq 1 ]; then
    # Player controls while the torrent is still downloading (fix9).
    player_pause_step
    player_resume_step
    player_seek_step
    player_controls_shot
    player_fullscreen_step
    # e1) the expanded player also survives a SYSTEM rotation to landscape.
    set_orientation landscape
    dismiss_system_dialogs
    sleep 2
    player_shot 05c-player-landscape || shot 05c-player-landscape
    if ui_has "${PLAYER_Q}"; then
      record "e1) player landscape" PASS "expanded player survived rotation to landscape"
    else
      record "e1) player landscape" FAIL "player overlay gone after rotating to landscape"
    fi
    set_orientation natural
    dismiss_system_dialogs
    sleep 2
    # e2) close via the player's close button -> back to the Downloads list.
    player_tap player_close || true
    sleep 2
    ensure_natural_rotation || true
  fi
  ensure_list_clear "e2) close player" || true
  # e8) the system Back key closes the player too (reopen first).
  if [ "${PLAYER_OPEN}" -eq 1 ] || [ -z "${PLAY_NOTE}" ]; then
    step_back_close
  else
    record "e8) back closes player" FAIL "skipped: the player could not be opened in e)"
  fi
  close_player > /dev/null 2>&1 || true
  to_torrent_list || true
}
step_e

# ---------------------------------------------------------------------------
# g) stop the torrent (while it is still downloading, if possible), then
#    start it again so it can finish for the Library step
# ---------------------------------------------------------------------------
step_g() {
  local st before
  ensure_app "g) stop" || { record "g) stop" FAIL "skipped: app not healthy"; shot 07-stopped; return 1; }
  close_player > /dev/null 2>&1 || true
  if ! to_torrent_list; then
    shot 07-stopped
    record "g) stop" FAIL "torrent list (row + pause_button + global_toggle_fab, no action mode/dialog) not visible before the step; nothing tapped (player shown: $(player_expanded && echo expanded || echo no); texts: $(text_lines | head -n 8 | tr '\n' ';' | cut -c1-160))"
    return 1
  fi
  if find_node "${START_Q}" > /dev/null; then
    record "g) stop" FAIL "torrent was already stopped before the step (Start shown)"
    shot 07-stopped
    tap_node "${START_Q}" || true
    return 1
  fi
  dump_ui_hard || true; before="$(row_status)"
  # Tap Stop only from a fresh dump that shows the plain, uncovered list.
  if dump_ui_hard && list_visible && tap_node_fresh "${STOP_Q}"; then
    local end=$((SECONDS + 10)) ok=0 hook
    while [ "${SECONDS}" -lt "${end}" ]; do
      if ui_has "${START_Q}"; then ok=1; break; fi
      sleep 2
    done
    st="$(row_status)"
    shot 07-stopped
    if [ "${ok}" -eq 1 ] && printf '%s' "${st}" | grep -q 'status=Stopped'; then
      record "g) stop" PASS "Stop tapped; row button now 'Start', status Stopped; before: ${before:0:110}; after: ${st:0:110}"
    elif [ "${ok}" -eq 1 ]; then
      record "g) stop" FAIL "row button now 'Start' but status text is not 'Stopped'; after: ${st:0:140}"
    else
      hook="$(a logcat -d -s BitMellisList:I | tr -d '\r' | grep 'row start/stop' | tail -n 1 | sed -E 's/^.*BitMellisList: *//')"
      record "g) stop" FAIL "Stop tapped but row did not switch to 'Start' within 10 s; app handler: ${hook:-not fired}; before: ${before:0:110}; after: ${st:0:110}"
    fi
    # Start again so the download completes for the Library step.
    if [ "${ok}" -eq 1 ]; then
      tap_node "${START_Q}" && sleep 3
      ui_has "${STOP_Q}" && log "started again: $(row_status)" || log "start not confirmed: $(row_status)"
    fi
  else
    shot 07-stopped
    record "g) stop" FAIL "Stop control (id:pause_button, 'Stop') not found on an uncovered list (covered=$(details_cover_list && echo 1 || echo 0)); row: $(row_status | cut -c1-140)"
  fi
  ensure_app "g) stop (after)" || true
}
step_g

# ---------------------------------------------------------------------------
# f) rotate the shell to landscape and portrait
# ---------------------------------------------------------------------------
# landscape_shot <section> <name>: open a shell section, rotate to
# landscape, wait 2s, screenshot, rotate back (natural orientation).
landscape_shot() {
  go_section "$1" > /dev/null 2>&1 || log "landscape_shot: section $1 not selected"
  sleep 1
  set_orientation landscape
  sleep 2
  shot "$2"
  set_orientation natural
}

# The torrent list has no floating RSS/Settings buttons any more: Settings is
# a gear in its top bar (menu item settings_menu), RSS is in its overflow.
SETTINGS_Q='id:settings_menu || text:Settings && in:search_bar'

# BitMellis Settings (fix13): six top-level sections (title -> a row that
# only that section's page shows -> screenshot). The section rows live in
# the list pane (FragmentContainerView id header_fragment); the open section
# in the detail pane (sliding_pane_detail_container). Never tap anything
# inside a section here (no state changes, no data clearing).
SETTINGS_SECTIONS=(
  "Downloads|text:Download folder|09a-settings-downloads"
  "Network|text:Wi-Fi only|09b-settings-network"
  "Player|text:Seek step|09c-settings-player"
  "Site browser|text:Home page|09d-settings-sitebrowser"
  "Appearance|text:Theme|09e-settings-appearance"
  "Advanced|text:Storage and disk I/O|09f-settings-advanced|text:Connection"
)

# settings_header_q <title>: query for a top-level section row.
settings_header_q() {
  printf 'text:%s && in:header_fragment || text:%s && in:recycler_view && notin:sliding_pane_detail_container' "$1" "$1"
}

# settings_marker_q <query>: a section-page row, outside the section list.
settings_marker_q() {
  printf '%s && notin:header_fragment' "$1"
}

# settings_missing_titles: section titles NOT found in the LAST dump.
settings_missing_titles() {
  local entry title missing=""
  for entry in "${SETTINGS_SECTIONS[@]}"; do
    title="${entry%%|*}"
    find_node "$(settings_header_q "${title}")" > /dev/null || missing="${missing}${missing:+, }${title}"
  done
  printf '%s' "${missing}"
}

# settings_top_visible: Settings screen with its section list (LAST dump).
settings_top_visible() {
  find_node "text:Settings" > /dev/null || return 1
  find_node "id:search_bar" > /dev/null && return 1
  find_node "$(settings_header_q Advanced) || $(settings_header_q Downloads)" > /dev/null
}

# settings_two_pane: list and detail pane side by side (tablet), judged
# from the LAST dump (header_fragment ends left of the detail pane).
settings_two_pane() {
  local hb db hx1 hy1 hx2 hy2 dx1 dy1 dx2 dy2
  hb="$(node_bounds "id:header_fragment")" || return 1
  db="$(node_bounds "id:sliding_pane_detail_container")" || return 1
  read -r hx1 hy1 hx2 hy2 <<< "${hb}"
  read -r dx1 dy1 dx2 dy2 <<< "${db}"
  [ "${dx1}" -ge $((hx2 - 8)) ] && [ "${dx2}" -gt "${dx1}" ]
}

# open_settings_top: from anywhere, Settings top level on screen (gear from
# the verified torrent list). Returns 1 if it could not be reached.
open_settings_top() {
  dump_ui_hard > /dev/null && settings_top_visible && return 0
  to_torrent_list || return 1
  tap_node_fresh "${SETTINGS_Q}" || return 1
  sleep 3
  dump_ui_hard > /dev/null && settings_top_visible
}

# settings_scroll_list <up|down>: swipe inside the section list (LAST dump).
settings_scroll_list() {
  local hb x1 y1 x2 y2 x ya yb
  hb="$(node_bounds "id:header_fragment")" || return 1
  read -r x1 y1 x2 y2 <<< "${hb}"
  x=$(((x1 + x2) / 2))
  ya=$((y1 + (y2 - y1) * 3 / 4)); yb=$((y1 + (y2 - y1) / 4))
  if [ "$1" = "up" ]; then
    ash input swipe "${x}" "${ya}" "${x}" "${yb}" 400
  else
    ash input swipe "${x}" "${yb}" "${x}" "${ya}" 400
  fi
  sleep 1
}

check_settings_reachable() {
  close_player > /dev/null 2>&1 || true
  # A pending (e.g. Delete) dialog is cancelled first, never confirmed.
  dump_ui_hard > /dev/null && cancel_dialog_fresh > /dev/null 2>&1 || true
  if ! to_torrent_list; then
    shot 09-settings
    record "f) settings" FAIL "torrent list not visible (row + pause_button + global_toggle_fab), Settings gear not tapped; texts: $(text_lines | head -n 8 | tr '\n' ';' | cut -c1-160)"
    record "f) settings sections" FAIL "skipped: Settings not opened"
    return 1
  fi
  if ! tap_node_fresh "${SETTINGS_Q}"; then
    shot 09-settings
    record "f) settings" FAIL "Settings gear (id:settings_menu) not found in the Downloads top bar"
    record "f) settings sections" FAIL "skipped: Settings not opened"
    return 1
  fi
  sleep 3
  shot 09-settings
  local missing scrolled=0 entry title
  dump_ui_hard > /dev/null || true
  if ! find_node "text:Settings" > /dev/null || find_node "id:search_bar" > /dev/null; then
    record "f) settings" FAIL "tapped the Settings gear, settings screen not confirmed (texts: $(text_lines | head -n 8 | tr '\n' ';' | cut -c1-160))"
    record "f) settings sections" FAIL "skipped: Settings not confirmed"
    to_torrent_list > /dev/null 2>&1 || true
    return 1
  fi
  missing="$(settings_missing_titles)"
  if [ -n "${missing}" ]; then
    # Small screen: the rest of the list may be below the fold.
    local first_missing="${missing}" still=""
    settings_scroll_list up && scrolled=1
    dump_ui_hard > /dev/null || true
    for entry in "${SETTINGS_SECTIONS[@]}"; do
      title="${entry%%|*}"
      case ", ${first_missing}, " in *", ${title}, "*) ;; *) continue ;; esac
      find_node "$(settings_header_q "${title}")" > /dev/null || still="${still}${still:+, }${title}"
    done
    missing="${still}"
    settings_scroll_list down || true
  fi
  if [ -z "${missing}" ]; then
    record "f) settings" PASS "Settings opened from the Downloads top bar; all six sections listed (Downloads, Network, Player, Site browser, Appearance, Advanced)$([ "${scrolled}" -eq 1 ] && echo ', after one scroll')"
  else
    record "f) settings" FAIL "Settings opened, missing sections: ${missing} (texts: $(text_lines | head -n 14 | tr '\n' ';' | cut -c1-220))"
  fi

  # Landscape top level (phone and tablet), then back to natural.
  set_orientation landscape
  sleep 2
  shot 09-settings-landscape
  if [ "${NATURAL_LANDSCAPE}" -eq 0 ]; then
    local nav_bounds nx1 ny1 nx2 ny2 nav_tab
    dump_ui_hard > /dev/null || true
    for nav_tab in site downloads library settings; do
      if nav_bounds="$(node_bounds "tag:shell_nav_${nav_tab}")"; then
        read -r nx1 ny1 nx2 ny2 <<< "${nav_bounds}"
        log "phone landscape ${nav_tab} nav bounds=${nav_bounds} height=$((ny2 - ny1))px"
      else
        log "phone landscape ${nav_tab} nav bounds unavailable"
      fi
    done
  fi
  if [ "${NATURAL_LANDSCAPE}" -eq 1 ]; then
    set_orientation portrait
    sleep 2
    shot 09-settings-portrait
  fi
  set_orientation natural
  sleep 2

  # Each section: fresh dump, open, verify its page row, shot, back.
  local name marker sname extra ok=0 bad=0 details="" res two_pane
  for entry in "${SETTINGS_SECTIONS[@]}"; do
    IFS='|' read -r name marker sname extra <<< "${entry}"
    extra="${extra:-}"
    if ! open_settings_top; then
      shot "${sname}"
      bad=$((bad + 1)); details="${details}${name}: Settings top level not reachable; "
      continue
    fi
    if ! find_node "$(settings_header_q "${name}")" > /dev/null; then
      settings_scroll_list up || true
      dump_ui_hard > /dev/null || true
      # Seven cards (fix14): the list may already be scrolled past this row.
      if ! find_node "$(settings_header_q "${name}")" > /dev/null; then
        settings_scroll_list down || true
        dump_ui_hard > /dev/null || true
      fi
    fi
    if ! tap_node_fresh "$(settings_header_q "${name}")"; then
      shot "${sname}"
      bad=$((bad + 1)); details="${details}${name}: row not found; "
      settings_scroll_list down > /dev/null 2>&1 || true
      continue
    fi
    sleep 2
    dump_ui_hard > /dev/null || true
    shot "${sname}"
    if [ "${name}" = "Site browser" ]; then
      local selected_tab="none" tab
      for tab in Site Downloads Library Settings; do
        if find_node "tag:shell_nav_$(printf '%s' "${tab}" | tr '[:upper:]' '[:lower:]') && selected:true" > /dev/null; then
          selected_tab="${tab}"
          break
        fi
      done
      log "09d Settings > Site browser: selected bottom nav tab=${selected_tab}; uBO summary=$(find_node_text 'contains:(Active, version|Starting|Failed to load)' 2>/dev/null || echo unavailable)"
      if [ "${selected_tab}" != "Settings" ]; then
        record "f) site settings nav" WARN "Site browser is open but ${selected_tab} is highlighted instead of Settings"
      fi
    fi
    res="opened"
    if ! find_node "$(settings_marker_q "${marker}")" > /dev/null; then
      bad=$((bad + 1))
      details="${details}${name}: '${marker#*:}' not shown (texts: $(text_lines | head -n 6 | tr '\n' ',' | cut -c1-90)); "
      ash input keyevent KEYCODE_BACK; sleep 2
      continue
    fi
    if [ -n "${extra}" ] && ! find_node "$(settings_marker_q "${extra}")" > /dev/null; then
      bad=$((bad + 1))
      details="${details}${name}: '${extra#*:}' not shown; "
      ash input keyevent KEYCODE_BACK; sleep 2
      continue
    fi
    find_node "text:${name} && in:sliding_pane_detail_container" > /dev/null && res="${res}+title"
    if settings_two_pane; then
      two_pane=1
    else
      two_pane=0
      ash input keyevent KEYCODE_BACK
      sleep 2
      dump_ui_hard > /dev/null || true
    fi
    if settings_top_visible && { [ "${two_pane}" -eq 1 ] || ! find_node "$(settings_marker_q "${marker}")" > /dev/null; }; then
      ok=$((ok + 1))
      details="${details}${name}: ${res}, $([ "${two_pane}" -eq 1 ] && echo 'two-pane, list stays' || echo 'Back -> top level'); "
    else
      bad=$((bad + 1))
      details="${details}${name}: ${res}, top level NOT back after $([ "${two_pane}" -eq 1 ] && echo 'two-pane check' || echo 'Back'); "
    fi
  done
  if [ "${bad}" -eq 0 ]; then
    record "f) settings sections" PASS "${ok}/6 sections open with their page and return: ${details}"
  else
    record "f) settings sections" FAIL "${ok}/6 ok, ${bad} failed: ${details}"
  fi
  to_torrent_list > /dev/null 2>&1 || true
}

# f2) Settings > Downloads: the download location chooser and the .nomedia
#     switch must be listed; the chooser dialog is opened for the screenshot
#     and always cancelled (never confirmed).
check_storage_settings() {
  close_player > /dev/null 2>&1 || true
  if ! to_torrent_list; then
    shot 09-storage-settings
    record "f2) downloads settings" FAIL "torrent list not visible (row + pause_button + global_toggle_fab), Settings gear not tapped; texts: $(text_lines | head -n 8 | tr '\n' ';' | cut -c1-160)"
    return 1
  fi
  if ! tap_node_fresh "${SETTINGS_Q}"; then
    shot 09-storage-settings
    record "f2) downloads settings" FAIL "Settings gear (id:settings_menu) not found in the Downloads top bar"
    return 1
  fi
  sleep 3
  dump_ui_hard > /dev/null || true
  if ! tap_node_fresh "$(settings_header_q Downloads)"; then
    shot 09-storage-settings
    record "f2) downloads settings" FAIL "no 'Downloads' section on the Settings screen (texts: $(text_lines | head -n 10 | tr '\n' ';' | cut -c1-160))"
    to_torrent_list > /dev/null 2>&1 || true
    return 1
  fi
  sleep 2
  dump_ui_hard > /dev/null || true
  local rows_ok=1
  find_node "$(settings_marker_q 'text:Download folder')" > /dev/null || rows_ok=0
  find_node "$(settings_marker_q 'contains:nomedia')" > /dev/null || rows_ok=0
  # Open the location chooser dialog for the screenshot.
  local chooser_ok=1
  if tap_node_fresh "$(settings_marker_q 'text:Download folder')"; then
    sleep 2
    dump_ui || true
    if ! find_node "contains:Custom folder" > /dev/null \
      || ! find_node "contains:Internal storage" > /dev/null; then
      chooser_ok=0
    fi
  else
    chooser_ok=0
  fi
  shot 09-storage-settings
  if [ "${rows_ok}" -eq 1 ] && [ "${chooser_ok}" -eq 1 ]; then
    record "f2) downloads settings" PASS "Settings > Downloads lists 'Download folder' + the .nomedia switch; chooser dialog shows the presets (09-storage-settings), cancelled"
  else
    record "f2) downloads settings" FAIL "downloads rows ok=${rows_ok}, chooser ok=${chooser_ok} (texts: $(text_lines | head -n 12 | tr '\n' ';' | cut -c1-200))"
  fi
  # Chooser dialog -> Cancel (never confirm), Settings -> list (verified dumps).
  dump_ui > /dev/null 2>&1 && cancel_dialog_fresh > /dev/null 2>&1 || true
  to_torrent_list > /dev/null 2>&1 || true
}

# f) Appearance > Theme: inspect and Cancel; never select an entry.
check_theme_dialog() {
  local ok=1
  if ! open_settings_top; then
    shot 09g-theme-dialog
    record "f) theme dialog" FAIL "Settings top level not reachable"
    return 1
  fi
  if ! find_node "$(settings_header_q Appearance)" > /dev/null; then
    settings_scroll_list up || true
    dump_ui_hard > /dev/null || true
  fi
  if ! tap_node_fresh "$(settings_header_q Appearance)"; then
    shot 09g-theme-dialog
    record "f) theme dialog" FAIL "Appearance row not found"
    return 1
  fi
  sleep 2
  dump_ui_hard > /dev/null || true
  if ! tap_node_fresh "$(settings_marker_q 'text:Theme')"; then
    shot 09g-theme-dialog
    record "f) theme dialog" FAIL "Theme row not found"
    to_torrent_list > /dev/null 2>&1 || true
    return 1
  fi
  sleep 2
  dump_ui_hard > /dev/null || true
  shot 09g-theme-dialog
  find_node "text:Cancel" > /dev/null || ok=0
  find_node "text:Dark honey( \\(default\\))?" > /dev/null || ok=0
  find_node "text:Black \\(AMOLED\\)" > /dev/null || ok=0
  if find_node "text:Light.* || text:Follow system" > /dev/null; then
    ok=0
  fi
  cancel_dialog_fresh > /dev/null 2>&1 || { ash input keyevent KEYCODE_BACK; sleep 1; }
  if [ "${ok}" -eq 1 ]; then
    record "f) theme dialog" PASS "09g shows Dark honey and Black (AMOLED), no Light or Follow system; Cancelled without picking"
  else
    record "f) theme dialog" FAIL "unexpected Theme entries (texts: $(text_lines | head -n 12 | tr '\n' ';' | cut -c1-180))"
  fi
  to_torrent_list > /dev/null 2>&1 || true
}

# f) Advanced > Storage and disk I/O: first stock sub-screen, read-only.
check_advanced_subscreen() {
  local ok=0
  if open_settings_top; then
    if ! find_node "$(settings_header_q Advanced)" > /dev/null; then
      settings_scroll_list up || true
      dump_ui_hard > /dev/null || true
    fi
    if tap_node_fresh "$(settings_header_q Advanced)"; then
      sleep 2
      dump_ui_hard > /dev/null || true
      if tap_node_fresh "$(settings_marker_q 'text:Storage and disk I/O')"; then
        sleep 2
        dump_ui_hard > /dev/null || true
        find_node "$(settings_marker_q 'contains:POSIX')" > /dev/null && ok=1
      fi
    fi
  fi
  shot 09h-advanced-sub
  ash input keyevent KEYCODE_BACK
  sleep 2
  if [ "${ok}" -eq 1 ]; then
    record "f) advanced sub-screen" PASS "Advanced > Storage and disk I/O opened (POSIX row shown), 09h captured, Back"
  else
    record "f) advanced sub-screen" FAIL "first stock Advanced sub-screen not confirmed (texts: $(text_lines | head -n 10 | tr '\n' ';' | cut -c1-180))"
  fi
  to_torrent_list > /dev/null 2>&1 || true
}

step_f() {
  local problem
  ensure_app "f) rotate" || { record "f) rotate" FAIL "skipped: app not healthy"; return 1; }
  close_player > /dev/null 2>&1 || true
  set_orientation landscape
  shot 06-landscape
  set_orientation portrait
  shot 06b-portrait
  set_orientation natural
  # Before/after comparison of the landscape toolbars (fix6).
  landscape_shot Downloads 06c-downloads-landscape
  landscape_shot Site 06d-site-landscape
  problem="$(health_problem)"
  case "${problem}" in
    "") record "f) rotate" PASS "MainShellActivity healthy after landscape + portrait" ;;
    crash:*)
      ensure_app "f) rotate (after)" || true
      record "f) rotate" FAIL "crash after rotation: ${problem#crash:}"
      ;;
    *) record "f) rotate" FAIL "after rotation: ${problem}" ;;
  esac
  if [ -z "${problem}" ]; then
    check_settings_reachable
    check_theme_dialog
    check_advanced_subscreen
    check_storage_settings
  else
    record "f) settings" FAIL "skipped: app not healthy after rotation"
    record "f) settings sections" FAIL "skipped: app not healthy after rotation"
    record "f) theme dialog" FAIL "skipped: app not healthy after rotation"
    record "f) advanced sub-screen" FAIL "skipped: app not healthy after rotation"
    record "f2) downloads settings" FAIL "skipped: app not healthy after rotation"
  fi
}
step_f

# ---------------------------------------------------------------------------
# s) site profiles (fix14): Settings > Sites and the Site tab's "Sites"
#    button show the same screen (presets as tiles); add a site by URL with
#    fetched metadata; switch to it (home page + accent); edit screen;
#    landscape; delete it again (own confirm dialog) -> default look.
#    Never taps a torrent Delete: the only Delete taps here go through
#    tap_site_control, which requires the Sites screen / its own confirm
#    dialog (Compose test tags) and no torrent delete dialog on screen.
#    Bounded: S_BUDGET for s1-s4, plus S5_BUDGET for the pack-menu check.
# ---------------------------------------------------------------------------
SITES_SCREEN_Q='tag:sites_screen'
SITES_BUTTON_Q='tag:browser_sites_button || text:Sites && notin:header_fragment && notin:sites_screen'
SITES_PRESETS=("Internet Archive" "Academic Torrents" "Linuxtracker" "etree.org")
S_BUDGET=300
S5_BUDGET=90
S_START=0
SITE_LOG_MARK=0
SITE_LOG_FILE=""

s_over() { [ $((SECONDS - S_START)) -ge "${S_BUDGET}" ]; }

# One tag filter and one global silent filter work with both the emulator's
# brief and threadtime formatters. Do not repeat the same tag with -s: run15's
# '-s SiteProfiles:I SiteProfiles:W' reader returned no lines even though the
# full threadtime log contained every fetch result.
site_log_lines() {
  a logcat -d -v threadtime SiteProfiles:V '*:S' | tr -d '\r' \
    | awk 'index($0, "SiteProfiles:") { print }'
}

# Clear immediately before an operation. If the image forbids clearing, use a
# whole-buffer line-count mark; all reads still go through the same reader.
site_begin_log() {
  local step="$1"
  SITE_LOG_FILE="${OUT}/sites-log-${step}.txt"
  SITE_LOG_MARK=0
  : > "${SITE_LOG_FILE}"
  if a logcat -c >> "${LOG}" 2>&1; then
    log "${step}: logcat buffer cleared"
  else
    SITE_LOG_MARK="$(site_log_lines | awk 'NF { n++ } END { print n + 0 }')"
    log "${step}: logcat clear blocked; using whole-buffer mark ${SITE_LOG_MARK}"
  fi
}

# Read, save the raw filtered log, and print only this operation's lines.
site_log_read() {
  local all
  all="$(site_log_lines)"
  printf '%s\n' "${all}" > "${SITE_LOG_FILE}"
  if [ "${SITE_LOG_MARK}" -gt 0 ]; then
    printf '%s\n' "${all}" | tail -n "+$((SITE_LOG_MARK + 1))"
  else
    printf '%s\n' "${all}"
  fi
}

# sites_missing_presets: SITES_PRESETS not in the LAST dump (comma list).
sites_missing_presets() {
  local p missing=""
  for p in "${SITES_PRESETS[@]}"; do
    find_node "contains:${p//./\\.}" > /dev/null || missing="${missing}${missing:+, }${p}"
  done
  printf '%s' "${missing}"
}

# sites_scroll <up|down>: swipe inside the Sites list (LAST dump).
sites_scroll() {
  local b x1 y1 x2 y2 x ya yb
  b="$(node_bounds "tag:sites_list")" || return 1
  read -r x1 y1 x2 y2 <<< "${b}"
  x=$(((x1 + x2) / 2)); ya=$((y1 + (y2 - y1) * 3 / 4)); yb=$((y1 + (y2 - y1) / 4))
  if [ "$1" = "up" ]; then
    ash input swipe "${x}" "${ya}" "${x}" "${yb}" 400
  else
    ash input swipe "${x}" "${yb}" "${x}" "${ya}" 400
  fi
  sleep 1
}

# sites_presets_check: prints the presets still missing after at most one
# scroll (list scrolled back to the top afterwards).
sites_presets_check() {
  local missing still="" p
  dump_ui_hard > /dev/null || true
  missing="$(sites_missing_presets)"
  [ -z "${missing}" ] && return 0
  sites_scroll up
  dump_ui_hard > /dev/null || true
  for p in "${SITES_PRESETS[@]}"; do
    case ", ${missing}, " in *", ${p}, "*) ;; *) continue ;; esac
    find_node "contains:${p//./\\.}" > /dev/null || still="${still}${still:+, }${p}"
  done
  sites_scroll down; sites_scroll down
  printf '%s' "${still}"
}

# tap_site_control <tag>: tap a Sites-screen control by its Compose tag
# (LAST dump). Allowed only on the Sites screen or its own delete dialog,
# never while a torrent delete confirmation is shown.
tap_site_control() {
  local q="tag:$1" xy x y
  if grep -Eqi "${DELETE_DIALOG_RE}" "${UI_XML}" 2>/dev/null; then
    log "SAFETY: torrent delete dialog on screen; not tapping ${q}"
    cancel_dialog_fresh || ash input keyevent KEYCODE_BACK
    return 1
  fi
  find_node "${SITES_SCREEN_Q} || tag:site_delete_dialog" > /dev/null || return 1
  xy="$(find_node "${q}")" || return 1
  read -r x y <<< "${xy}"
  ash input tap "${x}" "${y}"
  log "tapped site control '${q}' at ${x},${y}"
  sleep 1
}

# open_sites_settings: Settings > Sites (scroll the section list if needed).
open_sites_settings() {
  open_settings_top || return 1
  if ! find_node "$(settings_header_q Sites)" > /dev/null; then
    settings_scroll_list up || true
    dump_ui_hard > /dev/null || true
  fi
  tap_node_fresh "$(settings_header_q Sites)" || return 1
  sleep 3
  dump_ui_hard > /dev/null || true
  find_node "${SITES_SCREEN_Q}" > /dev/null
}

# open_sites_tab: Site tab -> "Sites" button -> Settings > Sites.
open_sites_tab() {
  go_section Site > /dev/null 2>&1 || return 1
  sleep 2
  dump_ui_hard > /dev/null || true
  if find_node "${SITES_SCREEN_Q}" > /dev/null \
    && find_node "tag:shell_nav_settings && selected:true" > /dev/null; then
    return 0
  fi
  tap_node_fresh "${SITES_BUTTON_Q}" || return 1
  sleep 2
  dump_ui_hard > /dev/null || true
  find_node "${SITES_SCREEN_Q}" > /dev/null \
    && find_node "tag:shell_nav_settings && selected:true" > /dev/null
}

S_FETCH_NOTE=""
# site_type_url <url>: type into add_site_url and read the field back. One
# retype is allowed because input text occasionally drops its final character.
site_type_url() {
  local url="$1" attempt actual
  for attempt in 1 2; do
    dump_ui_hard > /dev/null || return 1
    tap_node_fresh "tag:add_site_url" || return 1
    ash input keycombination 113 29 || true # Ctrl+A
    ash input keyevent KEYCODE_DEL
    ash input text "${url}"
    sleep 1
    dump_ui_hard > /dev/null || return 1
    actual="$(find_node_text "tag:add_site_url")"
    if [ "${actual}" = "${url}" ]; then
      return 0
    fi
    if [ "${attempt}" -eq 1 ]; then
      log "s2: URL field mismatch ('${actual}' != '${url}'); retyping once"
    fi
  done
  S_FETCH_NOTE="URL field still differs after one retype: '${actual}' != '${url}'"
  return 1
}

# sites_fetch_try <url> <title-re> <theme|""> <seconds> <log-id>: type and
# verify the URL, clear logcat immediately before the attempt, start Fetch and
# poll the app's own result. Returns 0 = all checks ok, 1 = metadata check
# failed, 2 = no successful fetch, 3 = URL input failed (never fall back on 3).
sites_fetch_try() {
  local url="$1" title_re="$2" theme="$3" t="$4" log_id="$5" end line="" ok=0
  S_FETCH_NOTE=""
  if ! site_type_url "${url}"; then
    [ -n "${S_FETCH_NOTE}" ] || S_FETCH_NOTE="Add site URL field (tag add_site_url) not found"
    return 3
  fi
  site_begin_log "s2-${log_id}"
  ash input keyevent KEYCODE_ENTER
  sleep 3
  if ! site_log_read | grep -q 'fetch start:'; then
    log "s2: Enter did not start a fetch; tapping Fetch once"
    dump_ui_hard > /dev/null || true
    tap_node_fresh "tag:add_site_fetch || text:Fetch" || true
  fi
  end=$((SECONDS + t))
  while [ "${SECONDS}" -lt "${end}" ]; do
    line="$(site_log_read | grep -E 'fetch: url=|fetch failed: url=' \
      | grep -F "${url}" | tail -n 1 | sed -E 's/^.*SiteProfiles: *//')"
    [ -n "${line}" ] && break
    sleep 2
  done
  site_log_read > /dev/null
  if [ -z "${line}" ]; then
    S_FETCH_NOTE="${url}: no fetch result within ${t}s (raw sites-log-s2-${log_id}.txt)"
    return 2
  fi
  if printf '%s' "${line}" | grep -q 'fetch failed'; then
    S_FETCH_NOTE="${url}: ${line:0:160}"
    return 2
  fi
  sleep 1
  dump_ui_hard > /dev/null || true
  local title_ok=0 icon_ok=0 theme_ok=1
  if find_node "tag:add_site_fetched_title && contains:${title_re}" > /dev/null \
    || printf '%s' "${line}" | grep -Eqi "title=.*${title_re}"; then
    title_ok=1
  fi
  if printf '%s' "${line}" | grep -Eq 'icon=(manifest|apple-touch-icon|link-icon|favicon\.ico) '; then
    icon_ok=1
  fi
  if [ -n "${theme}" ] && ! printf '%s' "${line}" | grep -qi "theme=${theme}"; then
    theme_ok=0
  fi
  S_FETCH_NOTE="${line:0:200} [title_ok=${title_ok} icon_ok=${icon_ok} theme_ok=${theme_ok}]"
  [ "${title_ok}" -eq 1 ] && [ "${icon_ok}" -eq 1 ] && [ "${theme_ok}" -eq 1 ] && ok=1
  [ "${ok}" -eq 1 ] && return 0
  return 1
}

step_s() {
  S_START=${SECONDS}
  local s1="" s2="" s3="" s4="" s5="" missing note site_url="" site_host="" site_title_re="" site_theme=""
  local r1=FAIL r2=FAIL r3=FAIL r4=FAIL r5=FAIL rc
  if ! ensure_app "s) site profiles"; then
    for r in "s1) sites presets" "s2) add site fosstorrents" "s3) switch profile" "s4) delete profile" "s5) site packs export/import"; do
      record "${r}" FAIL "skipped: app not healthy"
    done
    record "s) site profiles" FAIL "skipped: app not healthy"
    return 1
  fi
  close_player > /dev/null 2>&1 || true

  # --- s1: Settings > Sites, then the Site tab's Sites button --------------
  if open_sites_settings; then
    missing="$(sites_presets_check)"
    dump_ui_hard > /dev/null || true
    shot 10-sites
    if [ -z "${missing}" ]; then
      s1="Settings > Sites lists the presets (${SITES_PRESETS[*]})"
      r1=PASS
    else
      s1="Settings > Sites opened, presets missing: ${missing} (texts: $(text_lines | head -n 12 | tr '\n' ';' | cut -c1-160))"
    fi
  else
    shot 10-sites
    s1="Settings > Sites not reached (texts: $(text_lines | head -n 10 | tr '\n' ';' | cut -c1-160))"
  fi
  shot 09i-sites-page
  # Settings stays open (hidden) in Downloads; to_torrent_list closes it at the end.
  if open_sites_tab; then
    missing="$(sites_presets_check)"
    dump_ui_hard > /dev/null || true
    shot 10b-sites-from-tab
    if [ -n "${missing}" ]; then
      r1=FAIL; s1="${s1}; from the Site tab: presets missing: ${missing}"
    else
      s1="${s1}; same screen from the Site tab's 'Sites' button"
    fi
  else
    shot 10b-sites-from-tab
    r1=FAIL
    s1="${s1}; Site tab 'Sites' button (tag browser_sites_button) did not open the Sites screen (texts: $(text_lines | head -n 8 | tr '\n' ';' | cut -c1-140))"
  fi
  record "s1) sites presets" "${r1}" "${s1}"

  # --- s2: Add site -> fetch metadata -> save ------------------------------
  dump_ui_hard > /dev/null || true
  if find_node "${SITES_SCREEN_Q}" > /dev/null && tap_site_control sites_add \
    && sleep 2 && dump_ui_hard > /dev/null && find_node "tag:add_site_dialog || text:Add site" > /dev/null; then
    local primary=1 save_input_ok=1
    site_url="https://fosstorrents.com"; site_host="fosstorrents.com"; site_title_re="FOSS|Free Open-Source"; site_theme="#5443b8"
    sites_fetch_try "${site_url}" "${site_title_re}" "${site_theme}" 25 1; rc=$?
    note="primary: ${S_FETCH_NOTE}"
    if [ "${rc}" -eq 2 ] && ! s_over; then
      log "s2: primary fetch failed (${S_FETCH_NOTE}); retrying once"
      sites_fetch_try "${site_url}" "${site_title_re}" "${site_theme}" 20 2; rc=$?
      note="${note}; retry: ${S_FETCH_NOTE}"
    fi
    if [ "${rc}" -eq 2 ] && ! s_over; then
      log "s2: primary site returned no successful fetch after two tries; using fallback"
      primary=0
      site_url="https://webtorrent.io/free-torrents"; site_host="webtorrent.io"; site_title_re="WebTorrent"; site_theme=""
      sites_fetch_try "${site_url}" "${site_title_re}" "" 20 fallback; rc=$?
      note="${note}; FALLBACK webtorrent.io: ${S_FETCH_NOTE}"
    fi
    # Catch a final composing-character drop after the fetch as well as the
    # initial input. Back hides the IME only when it covers both dialog actions.
    site_type_url "${site_url}" || save_input_ok=0
    dump_ui_hard > /dev/null || true
    if ! find_node "tag:add_site_save" > /dev/null || ! find_node "tag:add_site_cancel" > /dev/null; then
      ash input keyevent KEYCODE_BACK
      sleep 2
      dump_ui_hard > /dev/null || true
    fi
    shot 10c-add-site
    local save_attempt saved=0 row_found=0
    if [ "${save_input_ok}" -eq 1 ] && find_node "tag:add_site_dialog" > /dev/null; then
      for save_attempt in 1 2; do
        [ "${save_attempt}" -eq 2 ] && log "s2: Add site dialog is still open; retrying Save once"
        tap_node_fresh "tag:add_site_save || text:Save" || break
        sleep 2
        dump_ui_hard > /dev/null || true
        if ! find_node "tag:add_site_dialog" > /dev/null; then
          saved=1
          break
        fi
      done
    fi
    if [ "${saved}" -eq 1 ]; then
      local row_end=$((SECONDS + 15))
      while [ "${SECONDS}" -lt "${row_end}" ]; do
        if find_node "tag:site_row || tag:site_row_active" > /dev/null; then
          row_found=1
          break
        fi
        find_node "tag:sites_list" > /dev/null && sites_scroll down
        sleep 2
        dump_ui_hard > /dev/null || true
      done
    fi
    if [ "${row_found}" -eq 1 ]; then
      if [ "${rc}" -eq 0 ] && [ "${primary}" -eq 1 ]; then
        r2=PASS
        s2="site used: ${site_host}; primary title + non-fallback icon + ${site_theme} verified; saved and listed; ${note}"
      else
        s2="site used: ${site_host}; saved but primary metadata incomplete (primary=${primary}); ${note}"
      fi
    else
      s2="site used: ${site_host}; after Save dialog_closed=${saved}, input_ok=${save_input_ok}, no own site row (tag site_row) listed; ${note}"
      find_node "tag:add_site_dialog" > /dev/null && { ash input keyevent KEYCODE_BACK; sleep 1; }
    fi
  else
    shot 10c-add-site
    s2="Add site dialog not opened (texts: $(text_lines | head -n 8 | tr '\n' ';' | cut -c1-140))"
  fi
  record "s2) add site fosstorrents" "${r2}" "${s2}"

  # --- s3: switch, reskin, edit screen, landscape --------------------------
  dump_ui_hard > /dev/null || true
  if [ -n "${site_host}" ] && find_node "tag:site_row || tag:site_row_active" > /dev/null; then
    site_begin_log s3
    tap_site_control site_row || tap_site_control site_row_active || true
    go_section Site > /dev/null 2>&1 || true
    sleep 2
    local end=$((SECONDS + 30)) loaded=0 accent_ok=0 icon_ok=0 host_re="${site_host//./\\.}" accent_line=""
    while [ "${SECONDS}" -lt "${end}" ]; do
      if dump_ui_hard > /dev/null && ! find_node "${SITES_SCREEN_Q}" > /dev/null \
        && find_node "tag:browser_address_bar && contains:${host_re} || contains:${host_re}" > /dev/null; then
        loaded=1
      fi
      accent_line="$(site_log_read | grep 'accent:' | tail -n 1 | sed -E 's/^.*SiteProfiles: *//')"
      if [ -n "${site_theme}" ]; then
        printf '%s' "${accent_line}" | grep -Eqi "accent: raw=${site_theme} applied=#[0-9a-f]{6}" && accent_ok=1
      else
        printf '%s' "${accent_line}" | grep -Eqi 'accent: raw=#[0-9a-f]{6} applied=#[0-9a-f]{6}' && accent_ok=1
      fi
      [ "${loaded}" -eq 1 ] && [ "${accent_ok}" -eq 1 ] && break
      sleep 2
    done
    site_log_read > /dev/null
    find_node "text:Site icon || tag:browser_site_icon" > /dev/null && icon_ok=1
    # Site tab, loaded host and applied accent are all confirmed before 10d.
    shot 10d-site-reskinned
    s3="home ${site_host} loaded=${loaded}, site icon=${icon_ok}, non-default applied accent=${accent_ok} (${accent_line:-none}; raw sites-log-s3.txt)"
    # Edit screen (never saved).
    local edit_ok=0
    if open_sites_tab && tap_site_control site_edit && sleep 2 && dump_ui_hard > /dev/null; then
      if find_node "text:Edit site" > /dev/null && find_node "tag:edit_site_name" > /dev/null \
        && find_node "tag:edit_site_url" > /dev/null; then
        edit_ok=1
      fi
      shot 10e-edit-site
      ash input keyevent KEYCODE_BACK; sleep 2
      dump_ui_hard > /dev/null || true
      if find_node "tag:edit_site_dialog" > /dev/null; then
        ash input keyevent KEYCODE_BACK; sleep 2; dump_ui_hard > /dev/null || true
      fi
    else
      shot 10e-edit-site
    fi
    find_node "text:Add to home screen || tag:site_pin" > /dev/null && s3="${s3}; 'Add to home screen' listed"
    s3="${s3}; Edit site screen=${edit_ok}"
    # Landscape Sites screen, then natural rotation.
    find_node "${SITES_SCREEN_Q}" > /dev/null || open_sites_tab > /dev/null 2>&1 || true
    set_orientation landscape
    sleep 2
    local land_ok=0
    dump_ui_hard > /dev/null && find_node "${SITES_SCREEN_Q}" > /dev/null && land_ok=1
    shot 10f-sites-landscape
    set_orientation natural
    sleep 2
    s3="${s3}; landscape Sites screen=${land_ok}"
    if [ "${loaded}" -eq 1 ] && [ "${accent_ok}" -eq 1 ] && [ "${icon_ok}" -eq 1 ] \
      && [ "${edit_ok}" -eq 1 ] && [ "${land_ok}" -eq 1 ]; then
      r3=PASS
    fi
  else
    s3="skipped: no own site to switch to$(s_over && echo " (time budget ${S_BUDGET}s used up)")"
  fi
  record "s3) switch profile" "${r3}" "${s3}"

  # --- s4: delete the profile -> default look/home -------------------------
  dump_ui_hard > /dev/null || true
  find_node "${SITES_SCREEN_Q}" > /dev/null || open_sites_tab > /dev/null 2>&1 || true
  dump_ui_hard > /dev/null || true
  if find_node "tag:site_delete" > /dev/null; then
    site_begin_log s4
    if tap_site_control site_delete && sleep 2 && dump_ui_hard > /dev/null \
      && find_node "tag:site_delete_dialog || text:Delete site\\?" > /dev/null \
      && tap_site_control site_delete_confirm; then
      sleep 3
      dump_ui_hard > /dev/null || true
      site_log_read > /dev/null
      local gone=0 def=0
      if ! find_node "tag:site_row || tag:site_row_active" > /dev/null; then gone=1; fi
      if find_node "tag:site_default_row_active" > /dev/null \
        || site_log_read | grep -q 'switch: id=default'; then
        def=1
      fi
      note="$(site_log_read | grep -m1 -E 'accent:|switch: id=default' | sed -E 's/^.*SiteProfiles: *//' | cut -c1-100)"
      if [ "${gone}" -eq 1 ] && [ "${def}" -eq 1 ]; then
        r4=PASS
        s4="profile deleted, row gone from the Sites list, default active (${note:-default row active}; raw sites-log-s4.txt)"
      else
        s4="after delete: row gone=${gone}, default active=${def}; ${note:-no switch log}"
      fi
    else
      s4="Delete or its confirm dialog (tag site_delete_confirm) not reachable (texts: $(text_lines | head -n 8 | tr '\n' ';' | cut -c1-140))"
      dump_ui > /dev/null && find_node "tag:site_delete_dialog" > /dev/null && tap_site_control site_delete_cancel
    fi
  else
    s4="no own site with a Delete button (tag site_delete) on the Sites screen"
  fi
  # This shot is deliberately taken while the Sites list is still visible.
  shot 10g-sites-after-delete
  record "s4) delete profile" "${r4}" "${s4}"

  # Only now return to the Site tab for the separate default-look evidence.
  dump_ui_hard > /dev/null || true
  find_node "tag:sites_back" > /dev/null && tap_site_control sites_back
  go_section Site > /dev/null 2>&1 || true
  sleep 2
  dump_ui_hard > /dev/null || true
  shot 10h-site-default-look
  local s14_took=$((SECONDS - S_START))

  # --- s5: pack entry points only; no fragile SAF picker automation --------
  local s5_start=${SECONDS} menu_ok=0
  if open_sites_tab && tap_site_control sites_menu; then
    sleep 1
    dump_ui > /dev/null || true
    if find_node "text:Import pack" > /dev/null && find_node "text:Export pack" > /dev/null; then
      menu_ok=1
    fi
    ash input keyevent KEYCODE_BACK; sleep 1
  fi
  local s5_took=$((SECONDS - s5_start))
  if [ "${menu_ok}" -eq 1 ] && [ "${s5_took}" -le "${S5_BUDGET}" ]; then
    r5=PASS
    s5="Import pack / Export pack menu items exist; SAF Save/Open not driven; pack JVM tests skipped because offline unit tests were not already available on this box"
  else
    s5="menu_ok=${menu_ok}, took=${s5_took}s (budget ${S5_BUDGET}s); SAF picker not driven and no offline pack JVM test added"
  fi
  record "s5) site packs export/import" "${r5}" "${s5}"

  # Leave: Sites screen closed, torrent list, natural rotation.
  dump_ui_hard > /dev/null || true
  find_node "tag:sites_back" > /dev/null && tap_site_control sites_back
  to_torrent_list > /dev/null 2>&1 || true

  if [ "${s14_took}" -gt "${S_BUDGET}" ]; then
    record "s) site profiles" FAIL "s1-s4 took ${s14_took}s (> ${S_BUDGET}s budget); s1=${r1} s2=${r2} s3=${r3} s4=${r4} s5=${r5}"
  elif [ "${r1}${r2}${r3}${r4}${r5}" = "PASSPASSPASSPASSPASS" ]; then
    record "s) site profiles" PASS "presets, add (${site_host}), visible reskin, edit, landscape, delete + pack menus in ${s14_took}s + ${s5_took}s"
  else
    record "s) site profiles" FAIL "s1=${r1} s2=${r2} s3=${r3} s4=${r4} s5=${r5} (s1-s4 ${s14_took}s, s5 ${s5_took}s)"
  fi
}
step_s

# ---------------------------------------------------------------------------
# h) finished file in the Library (05b) and playback from it (05d)
# ---------------------------------------------------------------------------
LIBRARY_FILE_Q="tag:library_file || contains:${VIDEO_RE}"

wait_complete() {
  local end=$((SECONDS + COMPLETE_WAIT)) st=""
  to_torrent_list || true
  while [ "${SECONDS}" -lt "${end}" ]; do
    if dump_ui; then
      st="$(row_status)"
      if printf '%s' "${st}" | grep -Eq '100%|status=(Seeding|Finished)'; then
        log "download complete: ${st}"
        return 0
      fi
      # Start it if the torrent was left stopped.
      find_node "${START_Q}" > /dev/null && tap_node "${START_Q}"
    fi
    dismiss_system_dialogs
    ui_has "${ROW_Q}" || go_section Downloads > /dev/null 2>&1
    sleep 10
  done
  log "download not complete after ${COMPLETE_WAIT}s: ${st}"
  return 1
}

step_h() {
  local complete=0
  ensure_app "h) library" || { record "h) library" FAIL "skipped: app not healthy"; return 1; }
  close_player > /dev/null 2>&1 || true
  wait_complete && complete=1
  go_section Library || true
  sleep 3
  wait_for "${LIBRARY_FILE_Q}" 20 || true
  shot 05b-library
  dump_ui && log "library texts: $(text_lines | head -n 20 | tr '\n' ';' | cut -c1-300)"
  if ! ui_has "${LIBRARY_FILE_Q}"; then
    record "h) library" FAIL "no video in Library (download complete=${complete}); texts: $(text_lines | head -n 10 | tr '\n' ';' | cut -c1-160)"
    record "h1) play from Library" FAIL "skipped: no finished file in Library"
    return 1
  fi
  record "h) library" PASS "finished video listed: $(text_lines | grep -E "${VIDEO_RE}" | head -n 1)"
  tap_node "tag:library_play || ${LIBRARY_FILE_Q}" || true
  PLAYER_SCHEME=content
  if wait_player content; then
    shot 05d-library-playing
    PLAYER_OPEN=1
    record "h1) play from Library" PASS "player rendering the finished file; $(player_log content | tail -n 3 | tr '\n' ';' | cut -c1-200)"
  else
    shot 05d-library-playing
    ui_has "${PLAYER_Q}" && PLAYER_OPEN=1
    record "h1) play from Library" FAIL "after ${PLAY_WAIT}s: ${PLAYER_STATE}; log: $(player_log content | tail -n 4 | tr '\n' ';' | cut -c1-200)"
  fi
  close_player || true
  PLAYER_SCHEME=http
}
step_h

# ---------------------------------------------------------------------------
# i) BitTorrent v2 (BEP 52) magnets: v2-only and hybrid reach the add screen.
#    Synthetic hashes (no swarm); the add screen is left with Back.
# ---------------------------------------------------------------------------
V2_HASH="$(head -c 32 /dev/urandom | od -An -tx1 | tr -d ' \n')"
V1_HASH="$(head -c 20 /dev/urandom | od -An -tx1 | tr -d ' \n')"
V2B_HASH="$(head -c 32 /dev/urandom | od -An -tx1 | tr -d ' \n')"

probe_magnet() { # probe_magnet <label> <magnet> <dn> <shot>
  local label="$1" uri="$2" dn="$3" name="$4"
  ensure_app "${label}" || { record "${label}" FAIL "skipped: app not healthy"; return 1; }
  go_section Downloads > /dev/null 2>&1 || true
  if open_add_screen "${uri}"; then
    sleep 2
    shot "${name}"
    if ui_has "contains:${dn}"; then
      record "${label}" PASS "add screen shows '${dn}'"
    else
      record "${label}" WARN "add screen reached, name '${dn}' not visible (texts: $(text_lines | head -n 8 | tr '\n' ';' | cut -c1-160))"
    fi
    ash input keyevent KEYCODE_BACK; sleep 2
    ui_has "${ADD_Q}" && { ash input keyevent KEYCODE_BACK; sleep 2; }
  else
    shot "${name}"
    record "${label}" FAIL "add screen not reached for ${uri:0:90}; trace: $(intent_trace 6)"
  fi
}

step_i() {
  probe_magnet "i) v2-only magnet" \
    "magnet:?xt=urn:btmh:1220${V2_HASH}&dn=bitmellis-v2-probe" bitmellis-v2-probe 08-v2-magnet
  probe_magnet "i) hybrid magnet" \
    "magnet:?xt=urn:btih:${V1_HASH}&xt=urn:btmh:1220${V2B_HASH}&dn=bitmellis-hybrid-probe" \
    bitmellis-hybrid-probe 08b-hybrid-magnet
}
step_i

# ---------------------------------------------------------------------------
# t) Tor for the site browser only (fix17). t1 switch on in Settings > Site
#    browser, t2 bootstrap (T_BUDGET), t3 check.torproject.org + toolbar onion
#    + New identity, t4 switch off -> direct page load + libtorrent guard.
#    A CI network that cannot bootstrap Tor is a WARN, never a FAIL. The whole
#    group stays within 6 minutes (T_TOTAL for t1-t3, t4 bounded waits).
# ---------------------------------------------------------------------------
T_BUDGET="${T_BUDGET:-180}"
# t1-t3 are capped at T_TOTAL; t4 (switch off + direct load) adds <= ~90 s,
# so the whole group stays within 6 minutes per device.
T_TOTAL="${T_TOTAL:-270}"
T_START=0
T_LOG_ALL=""
TOR_CHECK_URL="https://check.torproject.org"
TOR_SWITCH_Q='text:Open sites through Tor'
TOR_ONION_Q='text:Tor active'

t_left() { echo $((T_TOTAL - (SECONDS - T_START))); }

# Same reader shape as the SiteProfiles one: one tag filter, threadtime.
tor_log_lines() {
  a logcat -d -v threadtime BitMellisTor:V '*:S' | tr -d '\r' \
    | awk 'index($0, "BitMellisTor") { print }'
}

# tor_begin_log: keep what we have, then clear the main buffer.
tor_begin_log() {
  tor_log_lines >> "${T_LOG_ALL}" 2>/dev/null || true
  a logcat -b main -c >> "${LOG}" 2>&1 || a logcat -c >> "${LOG}" 2>&1 || log "t: logcat clear failed"
}

# tor_wait_log <regex> <seconds>: 0 once a BitMellisTor line matches.
tor_wait_log() {
  local re="$1" end=$((SECONDS + $2))
  while [ "${SECONDS}" -lt "${end}" ]; do
    tor_log_lines | grep -Eq "${re}" && return 0
    sleep 3
  done
  return 1
}

# tor_open_site_browser_settings: Settings > Site browser page on screen with
# the Tor switch row visible (scrolls the page up to 3 times).
tor_open_site_browser_settings() {
  local b x1 y1 x2 y2 x i
  open_settings_top || return 1
  if ! find_node "$(settings_header_q 'Site browser')" > /dev/null; then
    settings_scroll_list up || true
    dump_ui_hard > /dev/null || true
  fi
  tap_node_fresh "$(settings_header_q 'Site browser')" || return 1
  sleep 2
  for i in 0 1 2 3; do
    dump_ui_hard > /dev/null || true
    if find_node "${TOR_SWITCH_Q}" > /dev/null && find_node "contains:^Tor: " > /dev/null; then
      return 0
    fi
    [ "${i}" -eq 3 ] && break
    # Scroll the section page (detail pane on tablets, whole screen on phones).
    if b="$(node_bounds "id:sliding_pane_detail_container")"; then
      read -r x1 y1 x2 y2 <<< "${b}"
    else
      read -r x1 y1 x2 y2 <<< "0 300 $(ash wm size | tr -d '\r' | grep -Eo '[0-9]+x[0-9]+' | tail -n 1 | tr 'x' ' ')"
    fi
    x=$(((x1 + x2) / 2))
    ash input swipe "${x}" $((y1 + (y2 - y1) * 3 / 4)) "${x}" $((y1 + (y2 - y1) / 4)) 400
    sleep 1
  done
  find_node "${TOR_SWITCH_Q}" > /dev/null
}

# tor_switch_state: "true" / "false" / "none" for the switch of the
# "Open sites through Tor" row in the LAST dump. The resource id is
# switchWidget (camelCase, androidx.preference) — run17 looked for
# switch_widget and never matched, so a checked switch read as OFF.
tor_switch_state() {
  local out
  out="$(python3 -I "${UI_PY}" rowswitch "${UI_XML}" "${TOR_SWITCH_Q#text:}" 'Tor' 2>/dev/null)" || { echo none; return 0; }
  echo "${out%% *}"
}
tor_switch_checked() { [ "$(tor_switch_state)" = "true" ]; }
tor_switch_unchecked() { [ "$(tor_switch_state)" = "false" ]; }

# tor_log_running: the BitMellisTor log (current window) shows Tor starting
# or running (no later 'state: OFF').
tor_log_running() {
  tor_log_lines | grep -E 'bootstrap: [0-9]+%|state: CONNECTED|state: OFF|switch: (ON|OFF)' | tail -n 1 \
    | grep -Eq 'bootstrap: [0-9]+%|state: CONNECTED|switch: ON'
}

# tor_onion_absent <seconds>: polls the Site tab until no 'Tor active' node.
tor_onion_absent() {
  local end=$((SECONDS + $1))
  while :; do
    dump_ui_hard > /dev/null || true
    find_node "${TOR_ONION_Q}" > /dev/null || return 0
    [ "${SECONDS}" -ge "${end}" ] && return 1
    sleep 2
  done
}

# tor_load_url <url>: Site tab, type into the address bar.
tor_load_url() {
  go_section Site > /dev/null 2>&1 || true
  sleep 2
  dismiss_home_dialog > /dev/null 2>&1 || true
  tap_node "${ADDRESS_Q}" || return 1
  sleep 1
  ash input keycombination 113 29 || true # Ctrl+A
  ash input keyevent KEYCODE_DEL
  ash input text "$1"
  ash input keyevent KEYCODE_ENTER
  sleep 2
  return 0
}

step_t() {
  T_START=${SECONDS}
  T_LOG_ALL="${OUT}/tor-log-all.txt"
  : > "${T_LOG_ALL}"
  local connected=0 st="" t1ok=0 port=""
  local labels=("t1) tor switch" "t2) tor connected" "t3) tor check page" "t3) tor indicator" "t3) new identity" "t4) tor off" "t4) libtorrent never tor")
  if ! ensure_app "t) tor"; then
    for st in "${labels[@]}"; do record "${st}" FAIL "skipped: app not healthy"; done
    return 1
  fi

  # --- t1: switch visible and OFF, turn ON, status shows a % -------------
  if ! tor_open_site_browser_settings; then
    shot 11a-tor-setting-off
    record "t1) tor switch" FAIL "Settings > Site browser: '${TOR_SWITCH_Q#text:}' row not found (texts: $(text_lines | head -n 10 | tr '\n' ';' | cut -c1-180))"
  else
    shot 11a-tor-setting-off
    if tor_switch_checked; then
      log "t1: Tor switch already ON before the test (not tapped)"
    fi
    tor_begin_log
    tor_switch_checked || tap_node_fresh "${TOR_SWITCH_Q}" || true
    local pct="" end=$((SECONDS + 30))
    while [ "${SECONDS}" -lt "${end}" ]; do
      dump_ui_hard > /dev/null || true
      pct="$(find_node_text "contains:^Tor: (Starting|Connected)" 2>/dev/null)" || pct=""
      [ -n "${pct}" ] && break
      sleep 1
    done
    shot 11b-tor-bootstrapping
    local swst logrun=0
    swst="$(tor_switch_state)"
    tor_log_running && logrun=1
    log "t1: switch checked=${swst} status='${pct}' log_running=${logrun} ($(tor_log_lines | grep -o 'ui: .*' | tail -n 1))"
    # The checked attribute decides; status/log only confirm or expose a desync.
    if [ "${swst}" = "true" ] && [ -n "${pct}" ]; then
      t1ok=1
      record "t1) tor switch" PASS "switch OFF by default, ON after tap (checked=true); status '${pct}'"
    elif [ "${swst}" = "true" ]; then
      t1ok=1
      record "t1) tor switch" WARN "switch ON (checked=true), status row did not show Starting/Connected within 30s ($(find_node_text 'contains:^Tor: ' 2>/dev/null))"
    elif [ -n "${pct}" ] || [ "${logrun}" -eq 1 ]; then
      record "t1) tor switch" FAIL "switch UI out of sync with Tor state (checked=${swst}, status '${pct}', log_running=${logrun})"
    else
      record "t1) tor switch" FAIL "switch not ON after tap (checked=${swst}; status: $(find_node_text 'contains:^Tor: ' 2>/dev/null))"
    fi
  fi

  # --- t2: bootstrap ------------------------------------------------------
  if [ "${t1ok}" -eq 1 ]; then
    local budget="${T_BUDGET}" took
    [ "$(t_left)" -lt "${budget}" ] && budget="$(t_left)"
    if tor_wait_log 'state: CONNECTED socks=127\.0\.0\.1:[0-9]+' "${budget}"; then
      connected=1
      port="$(tor_log_lines | grep -Eo 'socks=127\.0\.0\.1:[0-9]+' | tail -n 1)"
    fi
    took=$((SECONDS - T_START))
    tor_log_lines > "${OUT}/tor-log-t2.txt"
    # Still on Settings > Site browser: wait (<= 10 s) for the status row.
    local st2="" end3=$((SECONDS + 10))
    while :; do
      dump_ui_hard > /dev/null || true
      st2="$(find_node_text 'contains:^Tor: ' 2>/dev/null)" || st2=""
      [ "${connected}" -eq 0 ] || [ "${st2}" = "Tor: Connected" ] || [ "${SECONDS}" -ge "${end3}" ] && break
      sleep 1
    done
    shot 11c-tor-connected
    if [ "${connected}" -eq 1 ] && [ "$(tor_switch_state)" = "false" ]; then
      record "t2) tor connected" FAIL "switch UI out of sync with Tor state (state: CONNECTED ${port} but switch checked=false; status '${st2}')"
    elif [ "${connected}" -eq 1 ]; then
      record "t2) tor connected" PASS "state: CONNECTED ${port} after ~${took}s; status '${st2}'"
    else
      record "t2) tor connected" WARN "CI network could not bootstrap Tor within ${budget}s (last: $(grep -Eo 'bootstrap: [0-9]+%|error: .*' "${OUT}/tor-log-t2.txt" | tail -n 1 | cut -c1-120))"
    fi
  else
    record "t2) tor connected" FAIL "skipped: Tor switch not on"
  fi

  # --- t3: Site tab through Tor -------------------------------------------
  if [ "${t1ok}" -eq 1 ] && [ "${connected}" -eq 1 ] && [ "$(t_left)" -gt 30 ]; then
    tor_load_url "${TOR_CHECK_URL}" || log "t3: address bar not found"
    local how="" w=60 end2
    [ "$(t_left)" -lt "${w}" ] && w="$(t_left)"
    end2=$((SECONDS + w))
    while [ "${SECONDS}" -lt "${end2}" ]; do
      if ui_has "contains:Congratulations"; then how="'Congratulations' in the page (uiautomator)"; break; fi
      if tor_log_lines | grep -q 'title: .*Congratulations'; then how="page title 'Congratulations…' (logcat)"; break; fi
      sleep 3
    done
    shot 11d-tor-check-page
    if [ -n "${how}" ] && tor_log_lines | grep -q 'gecko: proxy=tor'; then
      record "t3) tor check page" PASS "${TOR_CHECK_URL}: ${how}; gecko: proxy=tor"
    elif [ -n "${how}" ]; then
      record "t3) tor check page" PASS "${TOR_CHECK_URL}: ${how} (gecko proxy line not in the current log window)"
    elif tor_log_lines | grep -q 'gecko: proxy=tor'; then
      record "t3) tor check page" WARN "gecko: proxy=tor logged but 'Congratulations' not detectable in ${w}s (title: $(tor_log_lines | grep -o 'title: .*' | tail -n 1 | cut -c1-80))"
    else
      record "t3) tor check page" WARN "neither 'Congratulations' nor 'gecko: proxy=tor' seen in ${w}s"
    fi
  else
    if [ "${t1ok}" -eq 1 ]; then
      record "t3) tor check page" WARN "skipped: Tor not connected (CI network)"
    else
      record "t3) tor check page" FAIL "skipped: Tor switch not on"
    fi
    # Still look at the Site tab: onion + 'Connecting to Tor' instead of pages.
    go_section Site > /dev/null 2>&1 || true
    sleep 2
  fi

  # Toolbar onion (visible whenever the switch is on).
  dump_ui_hard > /dev/null || true
  shot 11e-tor-toolbar-indicator
  if [ "${t1ok}" -ne 1 ]; then
    record "t3) tor indicator" FAIL "skipped: Tor switch not on"
  elif find_node "${TOR_ONION_Q}" > /dev/null; then
    if [ "${connected}" -eq 1 ]; then
      record "t3) tor indicator" PASS "onion with content-desc 'Tor active' in the Site toolbar"
    elif find_node "contains:Connecting to Tor || tag:browser_tor_wait" > /dev/null; then
      record "t3) tor indicator" PASS "onion 'Tor active' shown; page area shows 'Connecting to Tor…' (no direct loads)"
    else
      record "t3) tor indicator" PASS "onion 'Tor active' shown (not connected; wait overlay not in the dump)"
    fi
  else
    record "t3) tor indicator" FAIL "content-desc 'Tor active' not in the Site tab dump"
  fi

  # New identity from the onion menu.
  if [ "${connected}" -eq 1 ] && [ "$(t_left)" -gt 20 ]; then
    if tap_node_fresh "${TOR_ONION_Q}" && tap_node "text:New identity"; then
      if tor_wait_log 'newnym: ok' 10; then
        record "t3) new identity" PASS "onion menu > New identity -> newnym: ok"
      else
        record "t3) new identity" WARN "tapped New identity, no 'newnym: ok' within 10s ($(tor_log_lines | grep -o 'error: newnym.*' | tail -n 1 | cut -c1-100))"
      fi
    else
      ash input keyevent KEYCODE_BACK; sleep 1
      record "t3) new identity" WARN "onion menu or its 'New identity' item not found"
    fi
  else
    record "t3) new identity" WARN "skipped: Tor not connected"
  fi
  tor_log_lines >> "${T_LOG_ALL}" 2>/dev/null || true

  # --- t4: switch OFF -> direct ------------------------------------------
  local off_details="" off_ok=1
  if tor_open_site_browser_settings; then
    local sw4
    sw4="$(tor_switch_state)"
    if [ "${sw4}" = "true" ]; then
      tor_begin_log
      tap_node_fresh "${TOR_SWITCH_Q}" || true
      sleep 2
      tor_wait_log 'state: OFF' 15 || { off_ok=0; off_details="${off_details}no 'state: OFF'; "; }
      tor_wait_log 'gecko: proxy=direct' 15 || { off_ok=0; off_details="${off_details}no 'gecko: proxy=direct'; "; }
      dump_ui_hard > /dev/null || true
      sw4="$(tor_switch_state)"
      if [ "${sw4}" = "false" ]; then
        off_details="${off_details}switch checked=false; status '$(find_node_text 'contains:^Tor: ' 2>/dev/null)'; "
      else
        off_ok=0; off_details="${off_details}switch checked=${sw4} after tapping OFF; "
      fi
    else
      off_ok=0; off_details="switch was not ON before t4 (checked=${sw4}); "
    fi
  else
    off_ok=0; off_details="Settings > Site browser Tor switch not reachable; "
  fi
  if tor_load_url "${SITE_URL}"; then
    if wait_example 30; then
      off_details="${off_details}${SITE_URL} loaded directly; "
    else
      off_ok=0; off_details="${off_details}${SITE_URL} not loaded in 30s; "
    fi
  else
    off_ok=0; off_details="${off_details}address bar not found; "
  fi
  if tor_onion_absent 10; then
    off_details="${off_details}onion gone; "
  else
    off_ok=0; off_details="${off_details}onion 'Tor active' still in the toolbar after 10s; "
  fi
  shot 11f-tor-off-page
  tor_log_lines > "${OUT}/tor-log-t4.txt"
  if [ "${off_ok}" -eq 1 ]; then
    record "t4) tor off" PASS "state: OFF + gecko: proxy=direct; ${off_details}"
  else
    record "t4) tor off" FAIL "${off_details}"
  fi

  # libtorrent: the session's proxy guard logs under the same tag on every
  # Tor state change.
  cat "${OUT}/tor-log-t2.txt" "${OUT}/tor-log-t4.txt" >> "${T_LOG_ALL}" 2>/dev/null || true
  if grep -q 'TorGuard: libtorrent direct' "${T_LOG_ALL}" "${OUT}/tor-log-t4.txt" 2>/dev/null; then
    record "t4) libtorrent never tor" PASS "$(grep -ho 'TorGuard: libtorrent direct.*' "${T_LOG_ALL}" | tail -n 1 | cut -c1-120)"
  else
    record "t4) libtorrent never tor" WARN "'TorGuard: libtorrent direct' not in the BitMellisTor log"
  fi
  log "t) tor group took $((SECONDS - T_START))s (cap ${T_TOTAL}s)"
}
step_t

fi

# ---------------------------------------------------------------------------
# fix20: uBlock Origin and Settings entry points. Short mode runs only these
# after a/b; full mode runs them after the original long sequence.
# ---------------------------------------------------------------------------
ublock_log() {
  cat "${OUT}/ublock-log-early.txt" 2>/dev/null || true
  a logcat -d -v threadtime BrowserStore:V '*:S' 2>/dev/null | tr -d '\r'
}

step_ubo() {
  ensure_app "12) uBlock Origin" || { record "12) uBO install" FAIL "app not healthy"; return 1; }
  local end=$((SECONDS + 120)) line="" failure="" took=""
  while [ "${SECONDS}" -lt "${end}" ]; do
    failure="$(ublock_log | grep 'uBlock Origin install failed' | tail -n 1)"
    if [ -n "${failure}" ]; then
      record "12) uBO install" FAIL "${failure}"
      break
    fi
    line="$(ublock_log | grep 'uBlock Origin installed, version' | tail -n 1)"
    [ -n "${line}" ] && break
    sleep 2
  done
  if [ -z "${failure}" ]; then
    if [ -n "${line}" ]; then
      took="$(printf '%s' "${line}" | grep -oE 'took [0-9]+ ms' | tail -n 1)"
      record "12) uBO install" PASS "$(printf '%s' "${line}" | sed -E 's/^.*BrowserStore: *//'); ${took:-timing unavailable}"
    else
      record "12) uBO install" FAIL "no 'uBlock Origin installed, version' line within 120s"
    fi
  fi

  go_section Site > /dev/null 2>&1 || true
  sleep 2
  local dashboard=0 pane=0 opened_ms=0 elapsed_ms=0
  if tap_node "text:Browser menu" && tap_node "tag:browser_menu_ublock || text:uBlock Origin"; then
    opened_ms="$(date +%s%3N)"
    local dend=$((SECONDS + 30))
    while [ "${SECONDS}" -lt "${dend}" ]; do
      if dump_ui > /dev/null; then
        find_node "contains:(Filter lists|My filters|Dashboard)" > /dev/null && dashboard=1
        if find_node "contains:(Hide placeholders of blocked elements|Show the number of blocked requests on the icon)" > /dev/null; then
          pane=1
          break
        fi
      fi
      sleep 1
    done
    elapsed_ms=$(($(date +%s%3N) - opened_ms))
  fi
  if [ "${pane}" -eq 1 ]; then
    log "12a: pane accessibility content found; waiting 5 s for compositor settle before screenshot"
    sleep 5
  fi
  shot 12a-ubo-dashboard
  if [ "${pane}" -eq 1 ]; then
    record "12a) uBO dashboard" PASS "dashboard pane content rendered (took ${elapsed_ms} ms after open; 5 s settle before screenshot)"
  elif [ "${dashboard}" -eq 1 ]; then
    record "12a) uBO dashboard" FAIL "uBO dashboard pane blank: tab strip visible, no pane content after 30 s"
  else
    record "12a) uBO dashboard" FAIL "dashboard content not visible after Site menu > uBlock Origin (texts: $(text_lines | head -n 12 | tr '\n' ';' | cut -c1-180))"
  fi

  local filters=0 filter_tab=0 filter_attempt
  if [ "${dashboard}" -eq 1 ]; then
    for filter_attempt in 1 2 3 4 5; do
      if tap_node "text:Filter lists || contains:Filter lists"; then
        filter_tab=1
        break
      fi
      log "12b: Filter lists tab not found on fresh dump ${filter_attempt}/5; retrying"
      sleep 1
    done
  fi
  if [ "${filter_tab}" -eq 1 ]; then
    local filter_end=$((SECONDS + 15))
    while [ "${SECONDS}" -lt "${filter_end}" ]; do
      if dump_ui > /dev/null && find_node "contains:(Purge all caches|Auto-update filter lists|Update now)" > /dev/null; then
        filters=1
        break
      fi
      sleep 1
    done
    log "uBO filter-list counts: $(text_lines | grep -Ei '[0-9][0-9,.]* (filters?|rules?|entries)|[0-9]+ lists?' | head -n 12 | tr '\n' ';' | cut -c1-240)"
  else
    log "12b: Filter lists tab could not be tapped after 5 fresh dumps"
  fi
  shot 12b-ubo-filter-lists
  if [ "${filters}" -eq 1 ]; then
    record "12b) uBO filter lists" PASS "Filter lists pane content rendered; visible counts logged when exposed"
  else
    record "12b) uBO filter lists" WARN "Filter lists pane content not reachable by accessibility text (best effort; tab_tapped=${filter_tab})"
  fi
  if ! tap_node "text:Close tab && in:browser_tab_selected"; then
    record "12c) uBO tab close" WARN "selected dashboard tab close control not found"
    ash input keyevent KEYCODE_BACK
    sleep 2
  fi
}

settings_root_visible() {
  find_node "text:Settings" > /dev/null \
    && ! find_node "id:search_bar" > /dev/null \
    && find_node "text:Downloads && in:header_fragment || text:Downloads && in:recycler_view && notin:sliding_pane_detail_container" > /dev/null
}

settings_nav_selected() { find_node "tag:shell_nav_settings && selected:true" > /dev/null; }

settings_open_check() {
  local label="$1" name="$2"
  sleep 2
  dump_ui_hard > /dev/null || true
  shot "${name}"
  if settings_root_visible && settings_nav_selected; then
    record "${label}" PASS "Settings root visible; Settings navigation item selected"
    return 0
  fi
  record "${label}" FAIL "Settings root/highlight not confirmed (texts: $(text_lines | head -n 10 | tr '\n' ';' | cut -c1-180))"
  return 1
}

step_settings_entrypoints() {
  ensure_app "13) Settings entries" || { record "13) Settings entries" FAIL "app not healthy"; return 1; }

  dismiss_menus
  go_section Site > /dev/null 2>&1 || true
  sleep 2
  if tap_node "tag:browser_settings_button"; then
    settings_open_check "13a) Site toolbar gear" 13a-gear-site || true
  else
    shot 13a-gear-site
    record "13a) Site toolbar gear" FAIL "browser_settings_button not found"
  fi

  dismiss_menus
  go_section Site > /dev/null 2>&1 || true
  sleep 2
  # text: also matches content-desc; TextView selects the popup label rather
  # than the toolbar gear, whose content description is also "Settings".
  if tap_node "text:Browser menu" && tap_node "tag:browser_menu_settings || text:Settings && class:android.widget.TextView && in:content"; then
    settings_open_check "13b) Site menu Settings" 13b-site-menu-settings || { dismiss_menus; true; }
  else
    shot 13b-site-menu-settings
    record "13b) Site menu Settings" FAIL "Site overflow or Settings menu item not found"
    dismiss_menus
  fi

  dismiss_menus
  go_section Library > /dev/null 2>&1 || true
  sleep 2
  if tap_node "tag:library_settings_button"; then
    settings_open_check "13c) Library gear" 13c-gear-library || true
  else
    shot 13c-gear-library
    record "13c) Library gear" FAIL "library_settings_button not found"
  fi

  dismiss_menus
  go_section Downloads > /dev/null 2>&1 || true
  sleep 2
  if tap_node "id:settings_menu || text:Settings && in:search_bar"; then
    settings_open_check "13d) Downloads gear" 13d-gear-downloads || true
  else
    shot 13d-gear-downloads
    record "13d) Downloads gear" FAIL "settings_menu not found with the Downloads list empty or populated"
  fi

  local spec tab name marker selected ok
  for spec in \
    "Site|13e-nav-site|tag:browser_address_bar" \
    "Downloads|13f-nav-downloads|id:search_bar" \
    "Library|13g-nav-library|tag:library_settings_button" \
    "Settings|13h-nav-settings|text:Downloads && in:header_fragment"; do
    IFS='|' read -r tab name marker <<< "${spec}"
    dismiss_menus
    go_section "${tab}" > /dev/null 2>&1 || true
    sleep 2
    dump_ui_hard > /dev/null || true
    shot "${name}"
    selected="tag:shell_nav_$(printf '%s' "${tab}" | tr '[:upper:]' '[:lower:]') && selected:true"
    ok=1
    find_node "${selected}" > /dev/null || ok=0
    if [ "${tab}" = "Settings" ]; then
      settings_root_visible > /dev/null || ok=0
    else
      find_node "${marker}" > /dev/null || ok=0
    fi
    if [ "${ok}" -eq 1 ]; then
      record "${name}" PASS "${tab} content visible and its navigation item selected"
    else
      record "${name}" FAIL "${tab} tap did not show the expected content/selected item"
    fi
  done

  dismiss_menus
  set_orientation landscape
  sleep 2
  dump_ui_hard > /dev/null || true
  shot 13i-nav4-landscape
  local nav_tab bounds missing="" labels
  labels="$(text_lines)"
  for nav_tab in site downloads library settings; do
    if bounds="$(node_bounds "tag:shell_nav_${nav_tab}")"; then
      log "13i ${nav_tab} nav bounds=${bounds}"
    else
      missing="${missing}${missing:+, }${nav_tab}"
    fi
  done
  local title
  for title in Site Downloads Library Settings; do
    printf '%s\n' "${labels}" | grep -Fxq "${title}" || missing="${missing}${missing:+, }${title} label"
  done
  if [ -z "${missing}" ]; then
    record "13i) four-nav landscape" PASS "all four item ids and untruncated labels present; bounds logged"
  else
    record "13i) four-nav landscape" FAIL "missing: ${missing}"
  fi
  set_orientation natural
  sleep 2
}

short_open_settings_section() {
  local title="$1"
  local q="text:${title} && in:header_fragment || text:${title} && in:recycler_view && notin:sliding_pane_detail_container"
  go_section Settings > /dev/null 2>&1 || return 1
  sleep 2
  tap_node "${q}" && return 0
  local b x1 y1 x2 y2
  if b="$(node_bounds id:header_fragment)"; then
    read -r x1 y1 x2 y2 <<< "${b}"
    ash input swipe $(((x1 + x2) / 2)) $((y1 + (y2 - y1) * 3 / 4)) \
      $(((x1 + x2) / 2)) $((y1 + (y2 - y1) / 4)) 400
    sleep 1
  fi
  tap_node "${q}"
}

check_short_settings_pages() {
  go_section Settings > /dev/null 2>&1 || true
  sleep 2
  dump_ui_hard > /dev/null || true
  shot 09-settings
  if settings_root_visible && settings_nav_selected; then
    record "09) Settings root" PASS "read-only root shot; all entry points use the Settings tab"
  else
    record "09) Settings root" FAIL "Settings root not visible"
  fi

  local ok=1
  if short_open_settings_section "Site browser"; then
    sleep 2
    dump_ui_hard > /dev/null || true
  else
    ok=0
  fi
  shot 09d-settings-sitebrowser
  find_node "text:Home page && notin:header_fragment" > /dev/null || ok=0
  find_node "contains:Active, version && notin:header_fragment" > /dev/null || ok=0
  settings_nav_selected || ok=0
  if [ "${ok}" -eq 1 ]; then
    record "09d) Site browser + uBO" PASS "uBO row reports Active with its version; Settings tab selected"
  else
    record "09d) Site browser + uBO" FAIL "Home page / Active uBO summary / Settings highlight missing (texts: $(text_lines | head -n 12 | tr '\n' ';' | cut -c1-180))"
  fi

  ok=1
  if short_open_settings_section "Appearance"; then
    sleep 2
    dump_ui_hard > /dev/null || true
  else
    ok=0
  fi
  shot 09e-settings-appearance
  find_node "text:Theme && notin:header_fragment" > /dev/null || ok=0
  settings_nav_selected || ok=0
  if [ "${ok}" -eq 1 ]; then
    record "09e) Appearance" PASS "Appearance page is read-only and Settings stays selected"
  else
    record "09e) Appearance" FAIL "Appearance page or Settings highlight not confirmed"
  fi
  go_section Settings > /dev/null 2>&1 || true
}

step_ubo
step_settings_entrypoints
if [ "${SMOKE_MODE}" = "short" ]; then
  log "short mode: torrent, player, library-file, magnet, site-profile and Tor steps skipped"
  check_short_settings_pages
fi

finish
