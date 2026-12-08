# Changelog

All notable changes to BitMellis are documented in this file. The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and releases use semantic version names.

## [1.0.1] - 2026-12-08

### Fixed

- uBlock Origin did not load in release builds because its `_locales` folder was dropped from the APK; ads were not blocked and the app said "still starting" forever.
- The app now shows the real uBlock Origin state: Starting, Active with version, or Failed with retry.

### Added

- Settings as a fourth navigation tab on phones and tablets.
- Settings gear buttons on Site, Library and Downloads, and a Settings item in the Site menu.
- CI asset check for the bundled extension and a short smoke mode.

### Changed

- Every settings page highlights the Settings tab.

## [1.0.0] - 2026-12-08

First public BitMellis release.

### Added

- BitMellis name and honeycomb launcher icon.
- Adaptive Site / Downloads / Library shell with bottom navigation on phones and a navigation rail on tablets.
- GeckoView site browser with tabs and built-in uBlock Origin; magnet and `.torrent` links open directly in the add-torrent screen.
- Site profiles: add, edit and delete custom sites; automatic title, icon and theme-colour discovery; legal presets; per-site accent reskin; home-screen shortcut pinning; JSON pack import/export.
- Redesigned, grouped Settings with icons and chevrons, while Advanced retains the stock screens.
- Built-in Tor for the site browser only: enable switch, live status, new identity, obfs4/Snowflake/custom bridges and a toolbar onion indicator. Libtorrent never uses Tor.
- LibVLC player with play-while-downloading, a mini-player and fullscreen controls.
- Library of downloaded media with a per-torrent seeding switch.
- BitTorrent v2 and hybrid magnet support.
- CI builds, phone/tablet emulator smoke tests with screenshots, and tagged releases.
- APKs for arm64-v8a and x86_64 on Android 15 and newer.

### Changed

- Very dark honey interface with Dark honey and AMOLED black themes; the light theme was removed.
- Torrents are explicitly Downloading or Stopped and never auto-start, with per-torrent and global Start/Stop controls and a start-after-add setting.
- Release versioning starts at 1.0.0; per-ABI version codes are 100002 and 100004.

### Fixed

- Bundled JNA native dispatch for in-app streaming.
- Landscape, rotation, display-cutout and system-inset handling across the shell, player and lists.
- Settings navigation now highlights Site for site-related pages and Downloads for other pages, including after Back and rotation.
- Distinct Bridges, New identity and Status icons, plus a shorter uBlock Origin settings summary.
- Compact 52 dp phone-landscape navigation and extra torrent-list end spacing so navigation and floating buttons do not cover content.

### Known limitations

- arm64-v8a APKs are built in CI but not run there; emulator tests use x86_64.
- Tor bridge transports are included but not exercised in CI.
- Once enabled, Tor runs until it is switched off or the app process is killed.

Base: LibreTorrent 4.1.1, GPL-3.0.
