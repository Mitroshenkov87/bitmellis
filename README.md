<div align="center">

<h2><b>BitMellis</b></h2>
<h4>A tabbed web browser, a BitTorrent client and a media player in one free Android app.</h4>

[![License: GPL-3.0-or-later](https://img.shields.io/badge/license-GPL--3.0--or--later-blue.svg)](LICENSE.md)

</div>

BitMellis is a fork of [LibreTorrent](https://gitlab.com/proninyaroslav/libretorrent)
by Yaroslav Pronin. The name: "Bit" for BitTorrent, *mellis* is Latin for "of honey" —
peers are bees making honey together. It keeps LibreTorrent's full torrent engine and adds a real
browser (GeckoView), an in-app video player (libVLC) that can play files while they
are still downloading, and a Library of your downloaded media.

## Features

- **Browser** — tabbed browser built on Mozilla GeckoView, with persistent
  cookies/logins, back/forward/reload, and a built-in **uBlock Origin** content blocker.
  Optional built-in **Tor** for the site browser only (Settings > Site browser; obfs4 /
  Snowflake / custom bridges). Torrents never go through Tor.
- **Torrent hand-off** — `.torrent` downloads and `magnet:` links opened in the
  browser go straight to the app's own "Add torrent" screen; nothing is handed to
  other apps.
- **Torrent engine** — everything from LibreTorrent / libtorrent: Start/Stop (each
  torrent is either downloading or stopped; Stop keeps resume data),
  seeding, sequential download, file selection, DHT, PeX, LSD, UPnP/NAT-PMP, µTP,
  encryption, proxy, IP filtering, scheduling, RSS/Atom auto-download, torrent creation.
- **Play while downloading** — "Play in app" on a file in the torrent details
  streams it through the built-in stream server into the libVLC player
  (sequential download is enabled automatically).
- **Player** — full-screen immersive player that minimises to a mini-player strip,
  10-second seek, rotate button.
- **Library** — downloaded media in one place, one tap to play, seeding on/off per torrent.
- **Adaptive UI** — Material 3, a very dark theme with honey accents by default, bottom bar on phones and a
  navigation rail on tablets, free rotation.

## Screenshots

Screenshots are produced automatically by the [emulator test workflow](.github/workflows/emulator-test.yml)
on a phone (Pixel 7) and a tablet (Pixel Tablet) profile and stored in
[`docs/screenshots/`](docs/screenshots/).

<!-- screenshots:start -->
_Not generated yet._
<!-- screenshots:end -->

## Download

Signed APKs are attached to each [GitHub Release](../../releases):

| File | Devices |
| --- | --- |
| `BitMellis-<version>-arm64-v8a.apk` | Almost all modern phones and tablets |
| `BitMellis-<version>-x86_64.apk` | x86_64 emulators and Chromebooks |

Requirements: Android 15 (API 35) or newer. Each APK is about 140–150 MB, mostly
GeckoView and libVLC native code.

Development builds of every commit are available as artifacts of the
[Build workflow](../../actions/workflows/build.yml).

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

Release builds are signed with your own key when these environment variables are set,
otherwise with the Android debug key:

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
- **release.yml** — on a `v*` tag: builds both ABIs and publishes a GitHub Release
  with `BitMellis-<tag>-<abi>.apk`.

To sign CI builds, add these repository secrets: `BITMELLIS_KEYSTORE_BASE64`
(`base64 -w0 release.jks`), `BITMELLIS_KEYSTORE_PASSWORD`, `BITMELLIS_KEY_ALIAS`,
`BITMELLIS_KEY_PASSWORD`. Without them CI produces debug-signed APKs.

## Credits

- **[LibreTorrent](https://gitlab.com/proninyaroslav/libretorrent)** by
  [Yaroslav Pronin](https://gitlab.com/proninyaroslav) and contributors — the torrent
  client this app is built on. If you like the torrent part, please consider
  [supporting the original project](https://gitlab.com/proninyaroslav/libretorrent#-donations).
- [libtorrent4j](https://github.com/aldenml/libtorrent4j) and
  [libtorrent](https://github.com/arvidn/libtorrent) — BitTorrent engine.
- [GeckoView](https://mozilla.github.io/geckoview/) by Mozilla — browser engine.
- [libVLC](https://www.videolan.org/vlc/libvlc.html) by VideoLAN — media playback.
- [uBlock Origin](https://github.com/gorhill/uBlock) by Raymond Hill — content blocker.
- [tor-android](https://github.com/guardianproject/tor-android) (Guardian Project, Tor Project;
  BSD-3-Clause) and [IPtProxy](https://github.com/tladesignz/IPtProxy) (MIT; lyrebird GPL-3.0,
  Snowflake BSD-3-Clause) — optional Tor for the site browser only. Torrents never use Tor.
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
