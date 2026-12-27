# Changelog

What's new in each version of Northern Reel, in plain language. Newest
first.

The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and each version's section is also the release notes of its GitHub
release.

---

## [Unreleased]

## [1.3.1] - 2026-12-27

The pre-show transition now gives everyone time to settle in before the
movie starts, with a fuller cinema courtesy reminder and unclipped chimes
and announcements.

### Changed

- **Longer, fuller pre-show transition.** The courtesy reminder screen now
  holds for 30 seconds with a complete cinema etiquette message, spoken
  announcement, and countdown timer before advancing, and the Up Next
  title card now holds for 15 seconds so the full fanfare and feature
  announcement play cleanly.

## [1.3.0] - 2026-12-26

Browse every connected movie library at once in its own row, scroll
through your full collection without fixed caps, and search across all
sources by keyboard or voice.

### Added

- **One row per movie library.** Connect Jellyfin, Plex, Emby, Kodi,
  Stremio, and local/USB or WebDAV folders together and browse them side
  by side across All, Recently added, Unwatched, Favourites, and Search
  without switching between servers.
- **Keyboard and voice search across all libraries.** Search every
  connected library at once using the on-screen keyboard, a physical
  keyboard, the remote Search button, or your TV microphone when speech
  recognition is available on the device.
- **Full library pagination and caching.** Jellyfin, Emby, Plex (including
  multi-section libraries), Kodi, Stremio, and local/WebDAV libraries now
  load additional pages smoothly as you browse and show true library
  totals, while local and WebDAV scans are cached in memory and support
  folder-per-movie WebDAV layouts.

### Changed

- **Cleaner multi-source navigation and recovery.** The top bar shows one
  connected library by name or counts multiple libraries with a concise
  status summary, individual rows recover independently from offline or
  expired-session states, and returning from Show Setup or external
  players preserves your search, filter, and focused movie.

## [1.2.1] - 2026-12-26

Movie libraries no longer get stuck loading after connecting Jellyfin or
other media sources, and all media and trivia server connections are more
reliable.

### Fixed

- **Movie libraries no longer get stuck loading after connecting.** Connecting
  or switching Jellyfin, Plex, Emby, Kodi, local/USB/WebDAV, or Stremio now
  runs the library fetch independently of the Connections screen, eliminates
  startup races when activating a source, and refreshes cleanly on reconnect.
- **More reliable media server and trivia server connections.** Fixed
  reverse-proxy redirect handling, Jellyfin and Emby movie payload limits and
  null metadata fields, Jellyfin API-key admin selection and expired Quick
  Connect codes, Plex LAN fallback and library section refresh, Kodi and
  WebDAV local DNS handling and WebDAV redirects, Stremio custom addon
  catalog filtering, Trivia server typed-address checks, and concurrent
  artwork loading.

## [1.2.0] - 2026-12-22

Northern Reel now installs from Google Play on phones and tablets too,
held in landscape like a TV, and on a touchscreen a swipe moves between
slides.

### Added

- **Phones and tablets on Google Play.** The Google Play build now
  installs on Android phones and tablets as well as on Android TV and
  Google TV, as the GitHub build already did. Every screen works by
  touch and turns to landscape, the shape it is made for.
- **Swipe between slides.** On a touchscreen, swipe left during the show
  to move on to the next slide, or right to go back to the previous one,
  as the remote's right and left buttons do.

## [1.1.0] - 2026-12-22

Northern Reel now speaks Korean: every screen is translated, and the
default trivia server has Korean versions of its three packs.

### Added

- **Korean translation.** Northern Reel now speaks Korean (한국어) on every
  screen, in both the Google Play and GitHub builds. It follows the
  language of the TV, and on Android 13 and newer you can also pick it in
  the system's per-app language settings.
- **Korean trivia packs.** The default trivia server now has Korean
  versions of All movie trivia, Halloween movie night and Christmas movie
  night, with the same pictures, themes and music. A Korean TV lists them
  first; every other TV lists them after the English packs.

## [1.0.0]

The first release of Northern Reel: a dedicated 4K movie-night trivia
slideshow for Android TV and Google TV, with optional automatic handoff to
your chosen movie.

### Added

- **A trivia night that plays like a video.** Pick one or more packs, set
  how long until movie time (or run a full pack), and Northern Reel
  downloads artwork, fonts, and music and starts automatically: each
  question runs with a draining countdown bar and looping soundtrack, then
  reveals its answer and fun fact.
- **Built for Android TV and Google TV.** Starts from the TV home screen,
  renders at up to 4K UHD with Display P3 / wide colour gamut support,
  and every screen works cleanly with a TV remote D-pad alone.
- **Play offline or connect a server.** Start immediately with the
  included offline *Movie night mix* pack, or browse curated open-source
  packs from `northern-reel.tinkernorth.com` (All movie trivia, Halloween movie
  night, Christmas movie night) or any custom HTTPS trivia server.
- **Nine kinds of round.** Movie trivia, odd one out, where in the world,
  and who said it (multiple choice), true or false, finish the line,
  mixed-up titles, emoji movies, and mystery star (silhouette to guess,
  then photo reveal with on-device subject cut-out).
- **Rich custom pack themes and looping playlists.** Packs can bring
  their own palette, open-source photography backdrops, circular question
  medallions, corner emblems, custom fonts, and multi-song music
  playlists that advance sequentially and loop seamlessly.
- **Optional automatic movie-night handoff.** Connect Jellyfin, Plex,
  Emby, Kodi, Stremio, WebDAV NAS folders, or local TV and USB movie
  files in *Connections*. Schedule trivia up until showtime, play a calm
  pre-show silence-your-phones announcement and chime, and launch the
  feature film automatically in your preferred TV player or built-in 4K
  player.
- **Pause, skip, and pick up later.** Pause, resume, skip slides, or
  pause for later with the remote or media keys. Leaving Northern Reel
  mid-show pauses cleanly and waits on Home to resume right where you
  stopped.
- **QR codes on the TV.** External links (privacy policy, source code,
  licences, support management) open as scannable QR codes so Northern Reel
  never launches a TV web browser.
- **Updates for the GitHub build.** The APK from GitHub checks for newer
  releases while on screen (opt-out in Settings); the Google Play build
  is updated directly by Google Play.
- **Optional tip jar.** Leave a one-time or monthly thank-you through
  Google Play Billing in the Google Play build (or external links in the
  GitHub build). Tips unlock nothing: Northern Reel stays identical for
  everyone.
- **Free and open source (LGPL-3.0-or-later).** Full licence texts are
  bundled offline in Settings. No accounts, no ads, and no gameplay
  tracking. Crash reports can be turned off in Settings.

[Unreleased]: https://github.com/TinkerNorth/northern-reel-android/compare/1.2.1...main
[1.2.1]: https://github.com/TinkerNorth/northern-reel-android/compare/1.2.0...1.2.1
[1.2.0]: https://github.com/TinkerNorth/northern-reel-android/compare/1.1.0...1.2.0
[1.1.0]: https://github.com/TinkerNorth/northern-reel-android/compare/1.0.0...1.1.0
[1.0.0]: https://github.com/TinkerNorth/northern-reel-android/releases/tag/1.0.0
