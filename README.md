<div align="center">

<img src="docs/screenshots/icon.svg" alt="BitMellis hexagon circuit icon" width="120">

# BitMellis

**A dark, honey-coloured Android app that puts a tabbed browser, a BitTorrent client and a media player in one place.**

[![License: GPL-3.0-or-later](https://img.shields.io/badge/license-GPL--3.0--or--later-blue.svg)](LICENSE.md)
[![Latest release](https://img.shields.io/github/v/release/Mitroshenkov87/bitmellis)](https://github.com/Mitroshenkov87/bitmellis/releases/latest)

[Website](https://mitroshenkov87.github.io/bitmellis/) · [Download](https://github.com/Mitroshenkov87/bitmellis/releases/latest) · [Source](https://github.com/Mitroshenkov87/bitmellis)

</div>

BitMellis is a fork of [LibreTorrent](https://gitlab.com/proninyaroslav/libretorrent)
by Yaroslav Pronin. Its name combines **Bit**, for BitTorrent, with **mellis**, Latin
for “of honey”. It retains LibreTorrent's full torrent engine and adds a GeckoView
browser, an in-app libVLC player and a Library for downloaded media.

## Key features

- **Site browser** — Mozilla GeckoView with tabs and built-in **uBlock Origin**.
  `.torrent` files and `magnet:` links go straight to the add-torrent screen.
- **Site profiles** — add, edit and delete custom sites. BitMellis fetches each site's
  title, icon and theme colour automatically and reskins the Site tab with its accent.
  Includes legal presets, home-screen shortcuts and JSON pack import/export.
- **Built-in Tor for the site browser only** — enable it under **Settings > Site browser >
  Tor**, with obfs4, Snowflake or custom bridges, a new-identity control and a toolbar
  onion indicator. **Torrents never go through Tor.**
- **Full LibreTorrent / libtorrent engine** — BitTorrent v2 and hybrid magnets, seeding,
  sequential download, file selection, DHT, PeX, LSD, UPnP/NAT-PMP, µTP, encryption,
  proxy support, IP filtering, scheduling, RSS/Atom auto-download and torrent creation.
- **Explicit transfer controls** — every torrent is either **Downloading** or **Stopped**.
  Start or stop torrents individually, or use the global **Start all / Stop all** button.
  Torrents do not auto-start by default; an optional start-after-add setting is available.
- **Play while downloading** — stream media through the built-in libVLC player, then keep
  watching from the mini-player or use fullscreen controls with 10-second seeking.
- **Media Library** — downloaded media in one place, one tap to play and a per-torrent
  seeding switch.
- **Phones and tablets** — an adaptive **Site / Downloads / Library** shell with bottom
  navigation on phones and a navigation rail on tablets, free rotation and compact
  landscape navigation.
- **Very dark honey look** — choose the **Dark honey** or **Black (AMOLED)** theme.

## Screenshots

Screenshots are produced automatically by the [emulator test workflow](.github/workflows/emulator-test.yml)
on phone and tablet profiles.

<!-- screenshots:start -->
<table>
  <tr>
    <td><img src="docs/screenshots/phone-browser.png" alt="Phone Site tab with the tabbed browser, address pill and bottom navigation" width="220"></td>
    <td><img src="docs/screenshots/phone-downloads.png" alt="Phone Downloads list showing progress, speed, peers and torrent controls" width="220"></td>
    <td><img src="docs/screenshots/phone-sites.png" alt="Phone Sites screen with custom-site controls and legal presets" width="220"></td>
    <td><img src="docs/screenshots/phone-tor.png" alt="Phone browser connected through Tor with a cyan onion indicator" width="220"></td>
    <td><img src="docs/screenshots/phone-player.png" alt="Phone fullscreen media player with seeking and playback controls" width="220"></td>
    <td><img src="docs/screenshots/phone-library.png" alt="Phone Library with downloaded media and per-torrent seeding control" width="220"></td>
  </tr>
</table>

<table>
  <tr>
    <td><img src="docs/screenshots/tablet-downloads.png" alt="Tablet Downloads screen with left navigation rail and two-pane torrent view" width="420"></td>
    <td><img src="docs/screenshots/tablet-settings-tor.png" alt="Tablet two-pane Settings screen showing Site browser Tor controls" width="420"></td>
  </tr>
</table>
<!-- screenshots:end -->

## Install

Download a signed APK from [GitHub Releases](https://github.com/Mitroshenkov87/bitmellis/releases).
The latest release is [v1.0.0](https://github.com/Mitroshenkov87/bitmellis/releases/tag/v1.0.0).

| APK | Devices |
| --- | --- |
| `BitMellis-<version>-arm64-v8a.apk` | Almost all modern phones and tablets |
| `BitMellis-<version>-x86_64.apk` | x86_64 emulators and Chromebooks |

**Requirements:** Android 15 (API 35) or newer. Android will ask you to allow installs
from unknown sources for the browser or file manager used to open the APK.

### Verify the download

Download `SHA256SUMS.txt` from the same release, place it beside the APKs and run:

```sh
sha256sum -c SHA256SUMS.txt
```

The release signing certificate has this SHA-256 fingerprint:

```text
DF:02:34:A7:72:E6:ED:68:0C:C0:05:A7:93:50:CF:18:E8:40:0A:FC:BB:F8:74:75:DC:3F:4D:DD:2F:D7:F8:BB
```

Check an APK's signing certificate with:

```sh
apksigner verify --print-certs <apk>
```

Development builds of every commit are available as artifacts of the
[Build workflow](https://github.com/Mitroshenkov87/bitmellis/actions/workflows/build.yml).

## Build from source

Requirements:

- JDK 21
- Android SDK with platform **android-37.2** (`sdkmanager "platforms;android-37.2"`)
- Internet access during the build (Gradle dependencies, and the uBlock Origin
  release that a Gradle task downloads and bundles as a built-in extension)

```sh
git clone https://github.com/Mitroshenkov87/bitmellis.git && cd bitmellis

# Phones/tablets (default ABI)
./gradlew assembleBaseRelease -PstAbi=arm64-v8a

# x86_64 emulator
./gradlew assembleBaseRelease -PstAbi=x86_64
```

The APK is written to `app/build/outputs/apk/base/release/app-base-release.apk`.
Every build contains exactly one ABI, chosen with the `stAbi` Gradle property
(`arm64-v8a` by default).

### Signing

Local release builds are signed with your own key when these environment variables are
set, otherwise with the Android debug key:

| Variable | Meaning |
| --- | --- |
| `BITMELLIS_KEYSTORE_FILE` | Path to the `.jks` keystore |
| `BITMELLIS_KEYSTORE_PASSWORD` | Keystore password |
| `BITMELLIS_KEY_ALIAS` | Key alias |
| `BITMELLIS_KEY_PASSWORD` | Key password |

Never commit keystores, `key.properties` or APKs — they are ignored by `.gitignore`.

## Continuous integration

GitHub Actions workflows in [`.github/workflows/`](.github/workflows/):

- **build.yml** — on every push and pull request to `main`: builds release APKs for
  `arm64-v8a` and `x86_64` and uploads them as artifacts (`bitmellis-<abi>.apk`).
- **emulator-test.yml** — boots an API 35 x86_64 emulator as a phone (Pixel 7) and a
  tablet (Pixel Tablet) and runs [`emulator-smoke.sh`](.github/scripts/emulator-smoke.sh):
  launch, open a web page, add the public-domain *Big Buck Bunny* torrent, wait for
  data, play while downloading, rotate, stop/start. Each step is reported as PASS/FAIL in
  the job summary; screenshots and logcat are uploaded as artifacts.
- **release.yml** — on a `v*` tag: builds both ABIs and publishes a GitHub Release with
  `BitMellis-<tag>-<abi>.apk`, `SHA256SUMS.txt` and release notes extracted from the
  matching version section in [`CHANGELOG.md`](CHANGELOG.md). If no release keystore is
  configured, the workflow fails instead of publishing a debug-signed APK.

To sign CI builds, add these repository secrets: `BITMELLIS_KEYSTORE_BASE64`
(`base64 -w0 release.jks`), `BITMELLIS_KEYSTORE_PASSWORD`, `BITMELLIS_KEY_ALIAS` and
`BITMELLIS_KEY_PASSWORD`. Development build artifacts can still use the debug key;
tagged releases require the release signing configuration.

## Known limitations

- `arm64-v8a` APKs are built in CI but not run there; emulator tests use `x86_64`.
- Tor bridge transports are included but not exercised in CI.
- Once enabled, Tor runs until it is switched off or the app process is killed.

## Credits and third-party licences

- **[LibreTorrent](https://gitlab.com/proninyaroslav/libretorrent)** by
  [Yaroslav Pronin](https://gitlab.com/proninyaroslav) and contributors — the torrent
  client this app is built on, licensed under **GPL-3.0-or-later**. If you like the
  torrent part, please consider [supporting the original project](https://gitlab.com/proninyaroslav/libretorrent#-donations).
- [libtorrent4j](https://github.com/aldenml/libtorrent4j) (**MIT**) and
  [libtorrent](https://github.com/arvidn/libtorrent) (**BSD-3-Clause**) — BitTorrent engine.
- [GeckoView](https://mozilla.github.io/geckoview/) by Mozilla (**MPL-2.0**) — browser engine.
- [libVLC](https://www.videolan.org/vlc/libvlc.html) by VideoLAN (**LGPL-2.1-or-later**) —
  media playback.
- [uBlock Origin](https://github.com/gorhill/uBlock) by Raymond Hill (**GPL-3.0**) —
  content blocker.
- [tor-android](https://github.com/guardianproject/tor-android) (**BSD-3-Clause**) and
  [IPtProxy](https://github.com/tladesignz/IPtProxy) (**MIT**; lyrebird **GPL-3.0**,
  Snowflake **BSD-3-Clause**) — optional Tor for the site browser only. Torrents never use Tor.
- Test video: *Big Buck Bunny* © Blender Foundation, CC-BY-3.0.

The full list of third-party components and their licences is in [NOTICE](NOTICE).

## Legal note

BitMellis is a general-purpose browser and BitTorrent client. It does not host,
index or link to any content. Use it only to download and share content you have the
right to download and share, and follow the laws of your country.

## Privacy

See [PRIVACY.md](PRIVACY.md).

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md).

## License

BitMellis is free software, licensed under the
**GNU General Public License v3.0 or later (GPL-3.0-or-later)** — see [LICENSE.md](LICENSE.md).

    Copyright (C) 2016-2026 Yaroslav Pronin <proninyaroslav@mail.ru> (LibreTorrent)
    Copyright (C) 2026 BitMellis contributors

    This program is free software: you can redistribute it and/or modify
    it under the terms of the GNU General Public License as published by
    the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version.

    This program is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU General Public License for more details.

Third-party components keep their own licences (MPL-2.0, LGPL-2.1+, MIT, BSD-3-Clause,
Apache-2.0, GPL-3.0); see [NOTICE](NOTICE).
