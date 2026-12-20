# Data safety form: answers for Google Play

These map to the Data safety form in Play Console (*App content*, *Data
safety*). The facts behind them are in [`PRIVACY.md`](../PRIVACY.md),
sections 2 and 3, and both documents change together: an answer here
that `PRIVACY.md` does not support is a bug in one of them.

The form describes the build Google Play distributes. The GitHub build's
update check (`PRIVACY.md` section 2.6) is not part of that build and is
left out.

## Top-level summary

| Question | Answer |
|---|---|
| Does your app collect or share any of the required user data types? | **Yes.** Crash reports and session records, through Firebase Crashlytics, while *Share crash reports* is on. Nothing else leaves the device as collected data. |
| Is all of the user data collected by your app encrypted in transit? | **Yes.** Firebase sends crash reports and session records over HTTPS. The app's own requests to trivia servers are HTTPS only in release builds and carry no collected data. |
| Does your app provide a way for users to request deletion of their data? | **Yes.** There are no accounts. Anyone can write to `privacy@tinkernorth.com`. Crashlytics deletes crash reports and their identifiers after 90 days. On the device, *End session* deletes the trivia in progress, *Disconnect* deletes a movie source connection immediately, and uninstalling deletes everything. |

## Data types collected

All four types below come from Firebase Crashlytics and the Firebase
SDKs it brings (installations and sessions), and nothing else in the app
sends user data to TinkerNorth or to analytics providers. For each of them:

- **Collected:** yes.
- **Shared:** no. Google processes the data on TinkerNorth's behalf, as
  a service provider, which the form does not count as sharing
  (`PRIVACY.md` section 4).
- **Processed ephemerally:** no. Crashlytics keeps it for 90 days.
- **Required or optional:** optional. *Share crash reports* in Settings
  is on by default, and turning it off stops collection; the form counts
  a way to opt out as optional.
- **Purpose:** Analytics. Play describes Analytics as "Used to collect
  data about how users use the app or how it performs", and App
  functionality as "Used for features that are available in the app".
  Crash reports and session records measure how the app performs and
  power no feature.

### App info and performance: Crash logs

The stack trace of a crash, with the exception's class and message, and
the app's state at the time that is relevant to the crash.

### App info and performance: Diagnostics

The facts sent with a crash report: the device's model, the Android
version, the CPU architecture, free memory and disk space, whether the
device is rooted, the app's package name and version, and the time of
the crash. And the session records: when a session began, the app's
package name and version, the Android version, the device's maker and
model, and the type of network connection.

### App activity: App interactions

Firebase records session starts on launch or return to the foreground,
including crash-free sessions. The timestamp and installation ID help
measure the proportion of sessions affected by crashes. The same optional
collection and Analytics purpose apply. Northern Reel does not record which
packs or movies the host selects or plays.

### Device or other IDs

The Firebase installation ID, which Play names as an example of this
type; the Crashlytics installation UUID; and the Firebase session ID. No
advertising ID, no Android ID, no IMEI and no MAC address.

## Not collected and not shared

Every other category:

- Location, approximate and precise. The app has no location permission,
  and TinkerNorth does not use IP addresses to locate anyone.
- Personal info: name, email address, user IDs, address, phone number and
  the rest. There are no accounts.
- Financial info, including purchase history (see "Tips through Google
  Play" below).
- Health and fitness.
- Messages.
- Photos and videos. The pictures in a pack are downloaded from the
  trivia server, and the mystery star cut-outs made from them stay on the
  device. If the user optionally scans local TV or USB movie files, all
  scanning and playback stays on the device and nothing is uploaded.
- Audio. The music is downloaded or bundled, and the app never records.
- Files and docs.
- Calendar.
- Contacts.
- Other app activity: in-app search history, installed apps,
  other user-generated content and other actions.
- Web browsing.
- App info and performance: other app performance data. Everything the
  app sends is declared above.

## What does not count as collection

- **Requests to the trivia server.** The app fetches the list of packs,
  the packs and their pictures, fonts and music with plain `GET` requests
  (`PRIVACY.md` section 2.2). They carry the IP address that any
  connection carries, a `User-Agent` naming the app and its version and,
  for revalidation, the saved `ETag` at its original document URL.
  Catalogs, packs and redirects may point to other hosts. Each host sees
  the IP address and the requested URL, including any supplied query.
  The app adds no identifier or query parameter. TinkerNorth publishes
  `northern-reel.tinkernorth.com` as static files on GitHub Pages, receives no
  server access logs from GitHub, and keeps no record of these requests.
  A custom trivia server the user enters is one they chose.
- **Optional movie library connections.** Movie connections (Jellyfin,
  Plex, Emby, Kodi, Stremio, WebDAV NAS, and local TV or USB drives) are
  inactive unless the user sets one up in *Connections*. Server addresses
  and access tokens are saved locally in app-private storage (excluded
  from cloud backup and device transfer) and are sent only to the user's
  own media server or explicitly chosen service (such as `plex.tv` during
  user-initiated Plex TV code pairing, or Cinemeta / a custom addon for
  Stremio). TinkerNorth never receives credentials, movie lists, or local
  files, and nothing about local videos or installed players leaves the
  device (`PRIVACY.md` section 2.3).
- **Tips through Google Play.** Google Play's billing system collects the
  payment details directly from the user, under Google's terms, and the
  app never sees them; the form does not ask developers to declare data
  that a payment service collects that way. The app receives the tips and
  plans on offer and the purchases the user owns, with a purchase token
  for each, on the device. It keeps only whether a monthly plan is
  active, its token, its amount and a plan change under way, in its own
  preferences (`PRIVACY.md` section 2.5). It sends the token back to
  Google Play to settle the transaction, including after Support closes
  or when retrying. TinkerNorth receives no record of the purchase.
  So *Financial info* and *Purchase history* stay not collected. See
  [`BILLING.md`](BILLING.md).
- **Android's backup.** Only the app's general preferences file
  (`user_preferences.xml`) is included in Android's own backup and device
  transfer, which go to the user's Google account and never to
  TinkerNorth. Movie-source credentials are explicitly excluded.
- **On-device work.** Cutting a mystery star out of a photo runs on the
  device with on-device image segmentation, and scanning local TV or USB
  videos runs locally via Android's `MediaStore`; neither leaves the
  device.

## Worth flagging in the justification text

- **No advertising ID.** Firebase Analytics is not in the build, so the
  `com.google.android.gms.permission.AD_ID` permission is not in the
  manifest.
- **No ads and no accounts.**
- **Minimal runtime permissions.** Northern Reel works out of the box with
  zero runtime permission prompts. `ACCESS_LOCAL_NETWORK` (Android 17+) is
  requested only if the user enters a LAN trivia or media server.
  `READ_MEDIA_VIDEO` / `READ_MEDIA_VISUAL_USER_SELECTED` (or
  `READ_EXTERNAL_STORAGE` on API 32 and below) is strictly optional and
  requested only if the user opens *Connections -> Local, USB & NAS* and
  taps *Scan TV & USB movies*; video files remain entirely on the device.
  See [`PERMISSIONS_JUSTIFICATION.md`](PERMISSIONS_JUSTIFICATION.md).
- **Crash reporting can be turned off** in Settings, and the switch
  covers the session records too.

## When to answer again

Update the form, and `PRIVACY.md` with it, whenever:

- a Firebase product or any other SDK that sends data joins the build, or
  the Firebase SDKs start sending something new;
- the app starts sending anything else off the device to TinkerNorth;
- the default trivia server moves to a host where TinkerNorth keeps
  request logs;
- the target audience changes to include children (see
  [`TARGET_AUDIENCE.md`](TARGET_AUDIENCE.md)), which brings the Families
  policy's own rules on data.

## Privacy policy

The hosted copy at `https://northern-reel.tinkernorth.com/privacy/` is the
canonical version and the URL Play Console points at; `PRIVACY.md` at
the repository root mirrors it.
