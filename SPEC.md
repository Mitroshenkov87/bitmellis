# BitMellis — Android app (fork of LibreTorrent)

BitMellis is a free, open-source (GPL-3.0) Android app that combines a tabbed
web browser, a BitTorrent engine and a media player in one app. It is a fork of
LibreTorrent; all upstream licence notices and LICENSE.md are kept.
Third-party components: GeckoView (MPL-2.0), libtorrent4j (MIT), uBlock Origin
1.77.4 (GPL-3.0, © Raymond Hill — bundled as a built-in browser extension) and
libVLC 3.7.8 (LGPL-2.1+, © VideoLAN). Notices are shown in the app's About dialog.

## Features
- **Site** — a real browser on GeckoView with a tab strip (open, switch, close
  tabs), an address bar (Enter loads; text without a scheme and without dots is
  searched via DuckDuckGo's HTML endpoint, otherwise https:// is prepended),
  and `.torrent`/`magnet:` interception: torrent downloads and magnet links go
  straight to the app's add-torrent flow, never to the system browser.
- **Configurable home page** — no hard-coded site. A "Home page" preference
  (Settings entry in the Site toolbar overflow, plus a one-time "Choose a home
  page" dialog on first launch) stores a URL in SharedPreferences; when empty,
  a neutral built-in start page (APK asset) is shown with a hint to type an
  address or set a home page.
- **Downloads** — LibreTorrent's torrent engine (libtorrent4j): download,
  Start/Stop (two user states: downloading or stopped), seed, sequential download, folder/SD-card chooser, RSS feeds,
  themes, and a local HTTP stream server.
- **Library** — downloaded media files of finished/seeding torrents (or any
  file at 100%, "All files" toggle), one-tap playback, seed on/off per torrent.
- **Player** — in-app libVLC player: full-screen immersive overlay,
  "watch while downloading" via the stream server (sequential download is
  enabled automatically), mini-player strip above the navigation bar.
- **uBlock Origin** — bundled as a built-in GeckoView WebExtension
  (downloaded at build time, see below); its dashboard opens in a browser tab
  from the Site toolbar overflow.

## Platform and versions (checked 2026-12-06)
- JDK 21, Gradle 9.9.3 wrapper, AGP 9.5.3, Kotlin 2.5.0
- Jetpack Compose BOM 2026.12.00, Material 3, dark theme by default
- GeckoView 161.0.20261130185826 (release channel, maven.mozilla.org)
- libtorrent4j 2.1.0-39
- libVLC (org.videolan.android:libvlc-all) 3.7.8
- uBlock Origin 1.77.4 (`ublock.version` / `ublock.sha256` in gradle.properties)
- compileSdk 37.2 (required by GeckoView 161 and Compose BOM 2026.12 AAR
  metadata), targetSdk 36, minSdk 35
- applicationId `com.mitroshenkov.bitmellis`, app name "BitMellis"
  (the Java/Kotlin namespace stays `org.proninyaroslav.libretorrent` to keep
  the fork close to upstream)

## UI principles
- Very dark honey theme by default (background #0D0B08, primary #F2A91E), Material 3, clear labelled icons. Not cluttered, no
  hidden gestures.
- Universal for phones and tablets, free rotation (see "Adaptive layout").
- Adaptive navigation, always visible, three labelled sections: Site,
  Downloads, Library. The player opens full screen over everything and
  minimises back to a strip above the navigation bar.

## Adaptive layout
- No locked orientation anywhere: no `android:screenOrientation` in the
  manifest, no `setRequestedOrientation` calls (the only exception is the
  player's temporary rotate lock below); `resizeableActivity="true"` on the
  shell and the upstream-facing activity.
- Navigation uses Material 3 adaptive
  `androidx.compose.material3:material3-adaptive-navigation-suite`
  (`NavigationSuiteScaffold`, version from the Compose BOM) with the same three
  labelled destinations (Site, Downloads, Library): bottom navigation bar on
  compact width, navigation rail on medium/expanded width (its default
  adaptive mapping). The mini-player strip sits at the bottom of the content
  area — directly above the bottom bar on compact, next to the rail on
  medium/expanded.
- Rotation recreates the activity (no `configChanges` opt-out), so
  resource-qualified layouts (`layout-sw600dp-land`, `values-large-*`)
  re-inflate correctly. Nothing is lost: browser tabs and the player live in
  app-wide singletons (`BrowserStore`, `PlayerController`) and re-attach to
  their new views without reloading/restarting, the download state lives in
  the engine, and the selected shell section is `rememberSaveable`.
- Player: expanded is always immersive full screen with system bars hidden;
  in portrait the video is letterboxed. A rotate button in the expanded player
  toggles `requestedOrientation` between sensorLandscape and unspecified; the
  lock resets to unspecified when the player minimises or closes.
- Layouts work from 360dp phone width up to 1280x800dp tablets: the Library
  switches to a grid of ~400dp cells (full-width torrent headers) on expanded
  width (≥840dp), and the browser tab strip scrolls horizontally.

## Build
- `./gradlew assembleBaseDebug` / `assembleBaseRelease` (flavors: base, play).
- `-PstAbi=<abi>` selects the single packaged ABI (default `arm64-v8a`;
  use `-PstAbi=x86_64` for an emulator).
- Release is R8-minified with keep rules for GeckoView, libtorrent4j and libVLC.
- Signing: release uses the keystore from the environment variables
  `BITMELLIS_KEYSTORE_FILE`, `BITMELLIS_KEYSTORE_PASSWORD`,
  `BITMELLIS_KEY_ALIAS`, `BITMELLIS_KEY_PASSWORD` when set, else
  `key.properties` in the project root (see key.properties.example), else the
  default debug signing config — so every build produces an installable APK
  without any private key.
- uBlock Origin: the `unpackUblockOrigin<Variant>` tasks (app/build.gradle)
  download the signed XPI from the official gorhill/uBlock GitHub release,
  verify its SHA-256 (pinned in gradle.properties, build fails on mismatch),
  cache it under the Gradle build dir and unpack it into generated assets at
  `extensions/ublock0/`, wired into the variant via the AGP Variant API. The
  app installs it with GeckoView's
  `ensureBuiltIn("resource://android/assets/extensions/ublock0/", ...)`.

## Stage status (2026-12-06)
- Stage 1: done — Compose shell (Site/Downloads/Library), GeckoView browser,
  magnet/.torrent interception.
- Stage 2: done — uBlock Origin bundled as a built-in WebExtension
  (`ensureBuiltIn` right after GeckoRuntime creation); Site toolbar overflow
  opens its dashboard in a tab; GPL-3.0 notice in About.
- Stage 3: done — in-app player on libVLC: full-screen immersive overlay,
  mini-player strip above the navigation bar, Library one-tap playback,
  "Play in app" action in torrent-details files (stream server URL + sequential
  download enabled; external players still via "Share stream URL").
- Stage 4: done — Library lists media files of finished/seeding downloads (or
  any file at 100%), "All files" toggle, Seed on/off per torrent.
- Rebrand/home page: done — app name "BitMellis", applicationId
  `com.mitroshenkov.bitmellis`, `-PstAbi` ABI property, no hard-coded home
  page (built-in start page + preference + first-run dialog), address bar.

## Test hooks
Stable identifiers for UI tests (Compose `testTag` unless noted):

- Bottom navigation / rail items: `shell_nav_site`, `shell_nav_downloads`,
  `shell_nav_library`.
- Browser address bar: `browser_address_bar` (text field; Enter/Go loads).
  Toolbar buttons expose contentDescriptions: "Back", "Forward", "Reload",
  "Browser menu"; the overflow menu has "Home", "Home page…", "uBlock Origin".
- Home page dialogs: `home_page_url_field`, `home_page_save`,
  `home_page_use_current` (settings flavour only); dismiss button text is
  "Skip" on first run, "Cancel" otherwise.
- Player: `player_overlay` (root), `player_minimise`, `player_rotate`,
  `player_close`, `player_rewind`, `player_play_pause`, `player_forward`,
  `player_seek_bar`; mini-player: `mini_player_bar`, `mini_player_play_pause`,
  `mini_player_expand`, `mini_player_close`. All player controls also have
  contentDescriptions ("Play", "Pause", "Close player", "Minimise player",
  "Expand player", "Back 10 seconds", "Forward 10 seconds", "Rotate screen").
- Add-torrent flow: launched by VIEW/SEND intents (magnet:, file://,
  content://, http(s) .torrent) — e.g.
  `adb shell am start -a android.intent.action.VIEW -d '<magnet:...>' -n <pkg>/.ui.shell.MainShellActivity`
  opens the add-torrent screen on the Downloads section. Its confirm button
  keeps the upstream resource id `R.id.add_button` (layout
  `fragment_add_torrent.xml`) with text "Add" (`@string/add`).
