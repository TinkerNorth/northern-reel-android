# Permission justifications for Play Console

The explanations for Play Console's permission questions, one per
permission in the release manifests that Gradle merges for the two
builds. Every permission is here, including those Play does not ask
about, so the whole posture is in one place. `PRIVACY.md` section 3
gives the same facts to users.

| Permission | GitHub build | Google Play build | Declared by |
|---|---|---|---|
| `INTERNET` | Yes | Yes | The app |
| `ACCESS_NETWORK_STATE` | Yes | Yes | The app |
| `ACCESS_LOCAL_NETWORK` | Yes | Yes | The app |
| `READ_MEDIA_VIDEO` | Yes | Yes | The app |
| `READ_MEDIA_VISUAL_USER_SELECTED` | Yes | Yes | The app |
| `READ_EXTERNAL_STORAGE` (`maxSdkVersion="32"`) | Yes | Yes | The app |
| `com.tinkernorth.northernreel.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` | Yes | Yes | AndroidX Core |
| `com.android.vending.BILLING` | No | Yes | Google Play Billing Library |

To check the list after a dependency update, build the release variants
and read `app/build/intermediates/merged_manifests/<variant>/` or the
manifest merger reports in `app/build/outputs/logs/`, which name the
library behind every line.

## INTERNET

**Why we declare it:** Northern Reel plays packs from a trivia server. It
downloads the list of packs, then the pack the host picks with every
picture, font and music track it uses, from `northern-reel.tinkernorth.com` or
the server set in Settings. It also talks to an optional movie server
(Jellyfin, Plex, Emby, Kodi, Stremio, WebDAV NAS) when the host sets one
up in Connections. The same permission carries crash reports and session
records while they are on (`DATA_SAFETY.md`) and the GitHub build's
check for a newer release.

**When it is used:** the trivia server is queried when Home or Show
Setup loads packs, when Settings checks the connection, and while a pack
is prepared; optional movie servers are queried only when configured and
opened by the host. A normal permission, granted at install.

## ACCESS_NETWORK_STATE

**Why we declare it:** to know whether the device is online. The GitHub
build asks GitHub for a newer release only when it is. In both builds
the Firebase SDKs read the network state too: a session record names the
type of network connection (`DATA_SAFETY.md`). A normal permission,
granted at install.

## ACCESS_LOCAL_NETWORK

**Why we declare it:** a trivia server or self-hosted movie server
(Jellyfin, Plex, Emby, Kodi, WebDAV NAS) can run on the host's own home
network, on a private or link-local address or under a `.local` name.
Android 17 and newer allow an app to reach such an address only with
this permission; older versions need only `INTERNET`.

**When it is requested:** at run time, on Android 17 and newer, and only
when the host configures a trivia server or movie server on the local
network. The default server (`northern-reel.tinkernorth.com`) never triggers
it, and neither does a server on the device itself. Declining leaves
internet trivia servers working.

## READ_MEDIA_VIDEO, READ_MEDIA_VISUAL_USER_SELECTED, and READ_EXTERNAL_STORAGE (maxSdkVersion 32)

**Play Console Photo and Video Permissions Policy declaration:**

- **Core functionality requiring broad video access:** Northern Reel is a
  movie-night host app for Android TV and Google TV that runs pre-movie
  trivia right up until showtime and then automatically launches the
  host's chosen feature film. Alongside network media servers, Northern Reel
  includes an optional *Local, USB & NAS* movie source so hosts can
  browse their local movie collection stored on internal TV storage or
  mounted USB drives, pick a film to schedule, and play it at showtime
  in Northern Reel's built-in 4K Media3 ExoPlayer or an installed TV video
  player.
- **Why the Android Photo Picker is not sufficient:**
  1. Android TV and Google TV devices frequently omit or do not support
     the touch-oriented system Photo Picker UI with D-pad navigation.
  2. Movie-night hosts browse a persistent library of local/USB movie
     files (titles, runtimes, durations) across repeated sessions and
     launch playback directly via `MediaStore.Video.Media` URIs without
     re-picking a file through a system picker every night.
- **Strictly optional, runtime-gated, and on-device only:** Northern Reel
  does **not** request video permissions at launch or during normal trivia
  play. The permission is requested only if the host explicitly navigates
  to *Connections -> Local, USB & NAS* and selects *Scan TV & USB
  movies*. Declining the permission leaves all trivia gameplay and all
  network movie sources fully functional. Video files and filenames are
  read strictly locally via `MediaStore.Video.Media.EXTERNAL_CONTENT_URI`
  and are never uploaded or shared off the device.

## Package visibility (`<queries>`)

On Android 11+, the manifest declares a fixed, minimal `<queries>` block
(not `QUERY_ALL_PACKAGES`) covering only specific TV media player apps
(`org.jellyfin.androidtv`, `org.jellyfin.mobile`, `tv.emby.embyatv`,
`com.mb.android`, `com.plexapp.android`, `org.xbmc.kodi`,
`com.stremio.one`, `org.videolan.vlc`, `is.xyz.mpv`,
`org.courville.nova`, `com.brouken.player`,
`com.mxtech.videoplayer.ad`, `com.mxtech.videoplayer.pro`) and
`ACTION_VIEW` for `video/*`. This lets Northern Reel show whether a connected
player is installed and deep-link the chosen movie directly on the TV at
showtime. No list of installed apps is ever sent off the device.

## com.tinkernorth.northernreel.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION

**Why it is declared:** AndroidX Core adds it to every app that uses the
library. On Android versions before 13, which lack a flag for it,
`ContextCompat.registerReceiver` keeps a receiver registered as not
exported private with this permission. Its protection level is
`signature`, so only apps signed with Northern Reel's own certificate could
hold it. Nothing asks the user for it.

## com.android.vending.BILLING (Google Play build only)

**Why we declare it:** the Support screen of the Google Play build takes
tips, once or monthly, through Google Play's billing system. The Billing
Library adds the permission. Tips unlock nothing (`BILLING.md`). The
GitHub build has no billing code and does not declare it.

## Hardware features

Northern Reel is made for Android TV and Google TV first, and the same
build runs on phones and tablets:

| Feature | Required | Why it is listed |
|---|---|---|
| `android.software.leanback` | No | TV first, but phones and tablets install the same build |
| `android.hardware.touchscreen` | No | TVs have no touchscreen; every screen works with the D-pad |
| `android.hardware.faketouch` | No | Not even basic touch emulation is needed, and TVs lack it |
| `android.hardware.npu` | No | Declared by LiteRT, the on-device image segmentation runtime, which runs on the CPU here |

## Permissions Northern Reel does not request

- Location, at any Android version.
- The advertising ID (`com.google.android.gms.permission.AD_ID`).
  Firebase Analytics is not in the build.
- Camera, microphone, contacts, calendar, SMS, call log, or photos
  (`READ_MEDIA_IMAGES`).
- Notifications (`POST_NOTIFICATIONS`): the app shows none.
- `WAKE_LOCK`. Media3 ExoPlayer, the library that plays music and local
  movies, declares it for players that hold a wake lock while they play.
  Northern Reel never asks it to (no wake mode) and takes no wake lock of
  its own, so its manifest removes it (`tools:node="remove"`). While a pack
  is being prepared or played, the player screen keeps the display on
  with a window flag (`FLAG_KEEP_SCREEN_ON`), which needs no permission;
  when paused or finished, the screen may sleep.
- Foreground services. LiteRT's manifest asks for `FOREGROUND_SERVICE`
  and `FOREGROUND_SERVICE_DATA_SYNC` to download models through Google
  Play; Northern Reel's model ships inside the app, so its manifest removes
  both (`tools:node="remove"`).
- `REQUEST_INSTALL_PACKAGES` and `QUERY_ALL_PACKAGES`. The GitHub build
  never installs an update itself; it shows where to download one.
