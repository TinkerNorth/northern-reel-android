# Northern Reel

[![Android CI](https://github.com/TinkerNorth/northern-reel-android/actions/workflows/android-ci.yml/badge.svg)](https://github.com/TinkerNorth/northern-reel-android/actions/workflows/android-ci.yml)
[![Security](https://github.com/TinkerNorth/northern-reel-android/actions/workflows/security.yml/badge.svg)](https://github.com/TinkerNorth/northern-reel-android/actions/workflows/security.yml)
[![CodeQL](https://github.com/TinkerNorth/northern-reel-android/actions/workflows/codeql.yml/badge.svg)](https://github.com/TinkerNorth/northern-reel-android/actions/workflows/codeql.yml)

Pick a trivia pack, set the time your movie starts, and let Northern Reel
host the room until then. Each question is followed by its answer. The app
draws a new question as the show goes along and stops the music at movie
time. Play with a remote on Android TV or Google TV, or use a phone or
tablet. A starter pack comes with the app. Browse more packs from
TinkerNorth or connect your own static server in Settings.

## Screenshots

![Movie night trivia Home screen on Android TV with open-source themed packs](play/metadata/android/en-US/images/tvScreenshots/01_home.png)

![Halloween movie night trivia question with photographic backdrop and countdown bar](play/metadata/android/en-US/images/tvScreenshots/03_halloween_question.png)

![Christmas movie night answer reveal with fun fact card](play/metadata/android/en-US/images/tvScreenshots/04_christmas_answer.png)

![Optional movie library Connections screen for Jellyfin, Plex, Emby, and Kodi](play/metadata/android/en-US/images/tvScreenshots/07_connections.png)

## Features

- Plays a pack like a video: a question slide, then an answer slide, 30
  seconds each unless the pack or the host says otherwise, with a draining
  countdown bar and looping music; the screen stays on while it plays
- TV first: a Leanback launcher entry and banner, every screen driven by
  the D-pad alone, margins inside a TV's overscan, and a QR code to scan
  with a phone wherever a link would need a browser
- Runs on phones and tablets too, in landscape like a TV: the slides fit
  the screen, a tap pauses them, and a swipe left or right moves to the
  next or the previous slide
- Nine kinds of round: movie trivia, odd one out, where in the world and
  who said it (multiple choice), true or false, finish the line, mixed-up
  titles, emoji movies, and the mystery star, a silhouette to guess and a
  photo to reveal
- Starts when the questions are ready. Pictures and other optional media
  can arrive during play. Recent packs stay available for another night,
  and the picker shows which ones can play offline
- Mystery stars from a silhouette and a cut-out, from a cut-out alone, or
  cut out of an ordinary photo on the device, with on-device image
  segmentation (LiteRT and the MediaPipe selfie segmentation model)
- Pause, resume, next, previous and start over from the remote, its media
  keys or a tap; a trivia left for later waits on the main menu, paused
  where it stood, even after the app was closed
- Settings for the music level, the seconds per slide, what happens when
  the trivia ends, and the slide theme (TinkerNorth dark or light, or the
  pack's own theme and fonts)
- Two builds from one codebase: the GitHub build, an APK that tells you
  when a newer release is out, and the Google Play build, updated by
  Google Play; each takes tips its own way, and a tip unlocks nothing
- No ads or gameplay tracking. Optional crash and session diagnostics

## How it works

1. **Choose a pack.** Open the pack picker. The included pack always
   works. The list shows when it is refreshing, which server supplied it,
   and which packs are saved on this device. A saved list can also
   contain packs that still need their first download.
2. **Set movie time.** Choose the local time the movie will start and
   confirm to begin trivia now. The picker shows whether the chosen time
   falls today or tomorrow. A timed show starts as soon as it has the
   questions. It uses the app's built-in media where needed.
3. **Play until then.** Each draw keeps the question with its answer and
   uses all the questions before repeating a round. Going back revisits
   slides you have seen. Pausing or leaving the app keeps your place and
   the movie's original start time.

The content API is [`docs/api.md`](docs/api.md), and
[`docs/contract.md`](docs/contract.md) maps it onto the code. The rest of
the internals are in [`docs/architecture.md`](docs/architecture.md), and
the design tokens and TV layout rules in
[`docs/design-system.md`](docs/design-system.md).

### Host your own server

Any static host will do: an S3 bucket behind a CDN, GitHub Pages, nginx.
[`api/README.md`](api/README.md) explains how to publish the sample
server in `api/sample/`, which holds two packs with every kind of round,
and how to serve it on your own machine with
`scripts/serve_sample_api.py`. `scripts/check_trivia_server.py` reads a
server the way the app does and reports what the app would make of every
pack, picture, font and track:

```sh
python3 scripts/check_trivia_server.py https://your.host
```

The contract documents, schemas, fixtures and original sample material
are dedicated to the public domain under CC0 1.0. Third-party pictures
and fonts retain their own terms. See the [sample media credits](api/README.md#sample-media)
when reusing files.

## Install

- **From Google Play**, once Northern Reel is listed there: Google Play
  installs and updates it on Google TV, Android TV, phones and tablets,
  and tips go through Google Play. Google Play signs its build with its
  own key, not the GitHub APK's, so to switch between the two, uninstall
  the one you have first. Uninstalling deletes a paused trivia and, unless
  Android's backup brings them back, your settings.
- **From GitHub Releases**: download
  [`trivia.apk`](https://github.com/TinkerNorth/northern-reel-android/releases/latest/download/trivia.apk)
  from the latest release. On a phone, open it and allow your browser to
  install unknown apps when Android asks. On a TV, sideload it: copy the
  APK to the TV with a file manager app (from a USB stick, a network
  share or a download), open it there, and allow that file manager to
  *Install unknown apps* when Android asks; or install it from a computer
  with `adb install trivia.apk`. This build tells you on the main menu
  when a newer release is out, and on a TV its *Download* button shows the
  release page as a QR code to scan with your phone.

Every release file is signed and comes with provenance; the recipe that
verifies a download is in
[`SECURITY.md`](SECURITY.md#verifying-a-release-artifact-consumer-recipe).

## Requirements

To run Northern Reel:

- Android 7.0 (API 24) or newer, on a TV, a phone or a tablet with an ARM
  (32 or 64-bit) or x86-64 processor
- A network connection to fetch additional packs. The included Movie night mix and saved packs play offline.

To build it:

- An Android Studio release that supports the Android Gradle Plugin
  version pinned in `gradle/libs.versions.toml` (AGP 9.4)
- Android SDK 37
- Any JDK 17 or newer to start Gradle, which provisions the JDK 21 it
  builds with (`gradle/gradle-daemon-jvm.properties`)
- Python 3.10 or newer for the scripts

## Build and run

```bash
git clone https://github.com/TinkerNorth/northern-reel-android.git
cd northern-reel-android
./gradlew assembleGithubDebug
```

Open the project in Android Studio and run the `app` configuration on an
Android TV device or emulator, or on a phone. The two
distribution flavors, `github` (the default) and `play`, share every
screen and differ only in how they take tips and who delivers updates.

| Task | Command |
|------|---------|
| GitHub build, debug APK | `./gradlew assembleGithubDebug` |
| Google Play build, debug APK | `./gradlew assemblePlayDebug` |
| Google Play release bundle (AAB) | `./gradlew bundlePlayRelease` |
| GitHub release APK | `./gradlew assembleGithubRelease` |
| Unit tests | `./gradlew testGithubDebugUnitTest testPlayDebugUnitTest` |
| Kotlin style and lint | `./gradlew ktlintCheck detekt lintGithubDebug lintPlayDebug` |
| Instrumented tests (device attached) | `./gradlew connectedGithubDebugAndroidTest` |
| Licence lists after a dependency change | `./gradlew :app:generateLicenseManifests` |
| Every CI gate, locally | `scripts/ci_local.sh` (`--no-instrumented` skips the device tests) |

Release builds are minified with R8 and come out unsigned unless the
`TRIVIA_KEYSTORE_FILE`, `TRIVIA_KEYSTORE_PASSWORD`, `TRIVIA_KEY_ALIAS` and
`TRIVIA_KEY_PASSWORD` environment variables name a keystore. The version
comes from the nearest `X.Y.Z` git tag (version code
`X * 10000 + Y * 100 + Z`), and `TRIVIA_VERSION_CODE` and
`TRIVIA_VERSION_NAME` override it;
a tree without a release tag builds as `0.0.0`. Builds include the Firebase
SDK. Without `app/google-services.json`, it stays unconfigured and sends
no crash reports or session diagnostics.

To play the sample packs in a debug build, serve them from your computer
and forward the port (more in [`api/README.md`](api/README.md)):

```sh
python3 scripts/serve_sample_api.py
adb reverse tcp:8787 tcp:8787
adb shell am start -n com.tinkernorth.northernreel/com.tinkernorth.trivia.debug.DebugLaunchActivity \
    --es server http://127.0.0.1:8787 --es pack sample-movie-night
```

## Project layout

```
app/
  src/main/
    java/com/tinkernorth/trivia/   Kotlin (UI, sources, coordinators, pure core)
    res/                           Layouts, drawables, fonts, themes, strings
    assets/                        The segmentation model, bundled licence texts
  src/github/  src/play/           Each distribution flavor's own code and resources
  src/debug/                       The debug launcher and network config
  src/test/                        JVM unit tests (testGithub/, testPlay/ per flavor)
  src/androidTest/                 Instrumented tests: integration and focus walks
                                   (androidTestPlay/ for the Google Play build's own)
api/                               The content API: schemas, OpenAPI, fixtures,
                                   the sample server
docs/
  api.md                           The content API, for server and pack authors
  architecture.md                  Packages, roles, the session, threading, storage
  contract.md                      The content API mapped onto the code
  design-system.md                 Tokens, styles, TV focus and layout rules
packaging/update-policy.json       The oldest version the GitHub build may keep
                                   running without being told to update
play/                              Google Play listing, Play Console notes, tip products
scripts/                           Local CI, sample server, server checker, brand assets
gradle/libs.versions.toml          Version catalog
.github/workflows/                 CI, security and release pipelines
```

## Contributing

See [`CONTRIBUTING.md`](CONTRIBUTING.md) and the
[`CODE_OF_CONDUCT.md`](CODE_OF_CONDUCT.md). CI runs build and style
(`android-ci.yml`: the gates of `scripts/ci_local.sh`, then the
instrumented tests on an emulator) and security gates (`security.yml`,
`codeql.yml`: OSV-Scanner, dependency review, gitleaks, action-pin lint,
and CodeQL for `java-kotlin`) on every pull request; release artifacts get
a Grype scan in `release.yml`.

## Privacy and security

Northern Reel fetches packs and media from your chosen server and the hosts
it names. Firebase receives crash reports and session starts with an
installation ID until you turn off *Share crash reports* in Settings.
The GitHub build can check for updates. The Play build uses Google Play
for tips. Northern Reel has no ads, accounts or gameplay tracking. See
[`PRIVACY.md`](PRIVACY.md).

Vulnerability disclosure: [`SECURITY.md`](SECURITY.md). Every release is
cosign-signed with SHA256SUMS, SBOMs (SPDX and CycloneDX) and SLSA L3
provenance; the verification recipe is in `SECURITY.md`.

## Known gaps

- On-device portrait cut-outs run on the 32-bit (`armeabi-v7a`) build of
  LiteRT, but that path is untested until a real 32-bit device runs it.
  Cut-outs have been checked on `arm64-v8a` on an Android TV emulator and
  a phone emulator with 16 KB pages. The Android CI phone emulator also
  runs them on `x86_64`. When the native runtime fails or the cut-out
  misses the quality gate, the mystery star uses the placeholder portrait.
- Slide text does not follow the system font size. A slide is a fixed
  960 by 540 dp artboard scaled to the screen as a whole, like a video, so
  a larger setting would only push the longest texts out of their boxes;
  the menus and the overlays over a slide follow the setting.

## Releases

Notable changes are in [`CHANGELOG.md`](CHANGELOG.md), and each version's
section is its GitHub release's notes. A release is a bare `X.Y.Z` tag on
`main`, which `release.yml` builds, signs and publishes
([`CONTRIBUTING.md`](CONTRIBUTING.md#releasing)); the GitHub build's
update check reads the newest release's `latest.json`.

## Licence

LGPL-3.0-or-later. See [`LICENSE`](LICENSE) and
[`COPYING.GPL3`](COPYING.GPL3). You can read both texts offline in
Settings → Open source licences → Northern Reel. The content API
(`docs/api.md` and
the original documents and media in `api/`) is dedicated to the public
domain under CC0 1.0. Third-party sample assets remain subject to the
terms in the [sample media credits](api/README.md#sample-media).
See [`THIRD_PARTY.md`](THIRD_PARTY.md) for the app's other notices.
