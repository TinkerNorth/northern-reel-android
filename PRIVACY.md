# Trivia Android: privacy policy

**Effective date:** 2026-12-19.
**Hosted copy:** [`https://trivia.tinkernorth.com/privacy/`](https://trivia.tinkernorth.com/privacy/).
The hosted copy at that URL is the canonical version; this file mirrors it
in the repository so the code and the policy ship together. Google Play
points at the hosted URL, and so does *Privacy policy* in the app's
Settings.

This document describes what data the Trivia app for Android (on TVs,
phones and tablets) processes, why, how long it is kept, and the choices
you have over it. "We" means TinkerNorth, which makes Trivia.

---

## 1. Short version

- Trivia includes a pack that plays offline. It also checks a server for
  additional packs when you open the list. The default is
  `trivia.tinkernorth.com`, and you can choose another in Settings.
  Choosing a server pack can fetch its questions and media. The list,
  each pack and redirects can point to other hosts. Each host receives
  your IP address and the requested URL, including any supplied query.
- Trivia saves your settings, the show in progress and recently played
  packs on your device. Android can back up your preferences. When a mystery star has to be
  cut out of a photo, the app does it on the device, and the result never
  leaves it.
- We do not sell, share, or rent your data. We do not show ads, track which
  packs you play or profile you for marketing.
- We collect **crash reports** through Google Firebase Crashlytics so we
  can fix bugs, with a short record of each session of the app so that
  Crashlytics can tell how often it crashes. A session start carries a
  Firebase installation ID, even on a crash-free visit. They are on until you turn
  them off: on the main menu, open *Settings* and turn *Share crash
  reports* off. Firebase deletes reports after 90 days.
- The **GitHub build** (the APK from our releases page) asks GitHub
  whether a newer release exists, at most once an hour and only while the
  app is on screen, and sends nothing about you. You can turn that off in
  Settings. The Google Play build never does this: Google Play updates it.
- The **Google Play build** lets you leave a tip through Google Play.
  Google takes the payment, and Trivia never sees your payment details.

---

## 2. What data is processed

### 2.1 What Trivia stores on your device

The table lists the data Trivia saves locally and which preferences
Android can back up. Google Play also receives purchase tokens to finish
transactions, as described in section 2.4.

| Data | Stored where | Used for |
|---|---|---|
| The server address you set | App-private SharedPreferences (`user_preferences.xml`) | Knowing where to load trivia from. Included in cloud backup and device transfer, so a restored device keeps it. |
| Your slideshow settings: music level, seconds per slide, what happens when the trivia ends, slide theme | Same file | Playing the trivia the way you set it. Included in backup. |
| Your *Share crash reports* choice | Same file | Telling Crashlytics whether it may collect (section 2.3). Included in backup, so a restored device keeps your choice. |
| When you last picked *Not now* on the support reminder | Same file | Keeping the reminder away for a day. Included in backup. |
| Update settings (GitHub build only): the *Check for updates automatically* switch, a version you skipped, and when the last check ran | Same file | Deciding whether and when to ask GitHub for a newer release (section 2.5). Included in backup. |
| Your monthly plan (Google Play build only): whether a monthly plan is active, the purchase token Google Play gave it, the amount you picked, and a change of plan under way | Same file | Keeping the support reminder away while you support Trivia monthly, and showing your plan (section 2.4). Included in backup. |
| The trivia in progress: the pack's id and title, the selected movie time and information needed to reconstruct the question order, where the show stands, whether it is paused, the seconds per slide in effect, the slide theme, and when it was prepared | App-private SharedPreferences (`session_store.xml`) | Picking up where you left off. Excluded from cloud backup and device transfer, because the files it points at are never backed up. |
| The pack you play: the pack as downloaded, its pictures, fonts and music, and the mystery star cut-outs made on the device | The app's no-backup files folder (`sessions/`) | Playing it without the network. Deleted when you stop the trivia, start another one, or leave the end screen through *Main menu*; anything left behind is deleted the next time the app starts. Never backed up. |
| The last list of packs each server sent, for up to four servers, the ones heard from last | The app's no-backup files folder (`catalog_cache/`) | Showing the pack list when the server cannot be reached, and asking the server only whether its list changed. Never backed up. |
| Recently played packs and their available media, indexed by catalog and pack address | The app's no-backup files folder (`saved_packs/`) | Replaying packs offline. The cache keeps up to six packs and 256 MiB of pack data, removing the least recently used copies first. Never backed up. |
| Pack covers | The app's cache folder (`covers/`) | Showing the pack list. Android may clear it at any time. Never backed up. |

### 2.2 Sent to trivia and media hosts

The trivia server is the address in Settings:
`https://trivia.tinkernorth.com`, which TinkerNorth runs, unless you enter
another.

**What the app asks for.** Only `GET` requests: the catalog, which lists
the packs, when the pack list opens or you check the connection in
Settings; the covers of the packs on the list; and, once you pick a pack,
the pack itself and its pictures, fonts and music as needed. Optional
media can finish downloading while a timed show plays. The chosen movie
time and question order stay on the device.

**What the requests carry.** Each host sees your IP address and the
requested path and query. A catalog, pack or redirect can supply a URL
on another host. The app preserves any query in that URL. It sends a
`User-Agent` header of the form
`Trivia/<version> (Android; +https://github.com/TinkerNorth/trivia-android)`,
and `Accept-Encoding: identity`. When revalidating a saved catalog or
pack, the app can send the `ETag` received at that document URL to ask
whether the saved copy is current. The app adds no query parameters, device
identifiers, cookies, language, settings or usage data.

**Nothing is uploaded.** The app never sends a trivia server anything but
these requests. A pack may bring only an ordinary photo of a mystery star;
the app then cuts the person out on the device, with on-device image
segmentation, and keeps the result on the device.

**The default server.** TinkerNorth serves `trivia.tinkernorth.com` as
static files from GitHub Pages. TinkerNorth keeps no record of these
requests. GitHub processes your IP address to deliver the files and
protect its service, under the
[GitHub General Privacy Statement](https://docs.github.com/site-policy/privacy-policies/github-general-privacy-statement).

**Another server.** The address in Settings determines where the app first
asks for the list. The operator of each host named in the list, a pack or
a redirect decides what that host logs. Its privacy policy applies.
TinkerNorth receives a request if its servers host or redirect the content.

**Encrypted in transit.** Release builds connect to trivia servers over
HTTPS only.

### 2.3 Sent to Google (Firebase Crashlytics)

The builds TinkerNorth releases, on Google Play and on GitHub, include
Firebase Crashlytics. A build made from the source code without a Firebase
configuration includes the SDK, but leaves Firebase unconfigured.
It sends no crash or session diagnostics to Google.

When the app crashes while *Share crash reports* is on, Crashlytics sends
a crash report to Google over HTTPS. Following Firebase's own
[data disclosure](https://firebase.google.com/docs/android/play-data-disclosure),
a report contains:

- the stack trace of the crash, with the exception's class and message;
- the app's state at the time that is relevant to the crash, such as
  whether it was in the background;
- point-in-time facts about the device: its model, the Android version,
  the CPU architecture, free memory and disk space, and whether it is
  rooted;
- the app's package name and version, and the time of the crash;
- a Crashlytics installation UUID, which lets us count how many installs
  a crash affects, and a Firebase session ID;
- the Firebase installation ID (FID) of the Firebase Installations SDK,
  which Crashlytics depends on: a per-installation identifier that, in
  Firebase's words, "does not uniquely identify a user or physical
  device". Crashlytics uses it only to rotate its installation UUID.

**Session records.** So that Crashlytics can tell how often the app
crashes, the Firebase Sessions SDK that comes with it also sends Google a
short record when a session of the app begins, crash or not: when the app
starts, and when it comes back after a while in the background. A record
carries the session's ID and when it began, the Firebase installation ID,
the app's package name and version, the Android version, the device's
maker and model, and the type of network connection. Like crash reports,
session records are sent only while *Share crash reports* is on.

Trivia adds nothing of its own to a report or a record: no custom keys,
no logs, no user identifiers and no errors it caught. They hold none of
your settings, none of the packs you play and none of their questions,
answers or photos. Like any connection, an upload shows Google the IP
address it comes from.

Firebase uses this data to provide crash reporting, and Crashlytics keeps
crash reports and the identifiers that come with them for 90 days before
it starts deleting them from its live and backup systems. Firebase's
installations service, which issues the Firebase installation ID, keeps
that ID until we ask Firebase to delete it, and then removes it within 180
days. See Google's
[Firebase privacy and security](https://firebase.google.com/support/privacy)
page.

**Turning it off.** On the main menu, open *Settings* and turn *Share
crash reports* off (under DIAGNOSTICS). The switch is on by default.
Turning it off tells Crashlytics to stop collecting, and the app repeats
your choice at every start. Crashlytics applies a switch-off from the next
time the app starts; from then on it sends no reports and no session
records. It keeps any crash on the device instead, and only if you turn
the switch back on may those reports be sent. Android backup and device
transfer include only host preferences. Queued reports and Firebase
installation files stay on that device. Reports already sent are
deleted after 90 days, as above.

---

### 2.4 Sent to Google (tips through Google Play, Google Play build only)

The Google Play build of Trivia lets you leave a tip, once or as a monthly
supporter, through Google Play's billing system. Google, not Trivia, takes
the payment: your payment method, billing address and receipt are handled
by Google Play under
[Google's Privacy Policy](https://policies.google.com/privacy) and the
Google Play Terms of Service. Trivia never sees them.

**When the app talks to Google Play.** Opening *Support* loads prices and
checks purchases. The app can also check a previously active plan or an
unfinished transaction after a restart. Google Play can report a payment
finishing after you have left *Support*. Trivia sends the purchase token
back to Google Play to consume a one-time tip or acknowledge a monthly
plan and can retry an unfinished transaction.

**What the app receives.** From Google Play, on your device: the tips and
plans on offer with their prices, and the purchases you own, with a
purchase token for each. The app uses them to complete a tip, so Google
Play can close it out, to confirm a monthly plan, and to show you that a
plan is active.

**What the app keeps.** Whether a monthly plan is active, its purchase
token, which amount it was bought at (Google Play reports that a plan
exists, not its amount), and a change of plan under way. They are kept in
the app's preferences on your device and, like your other settings, in
Android's backup of them, so the support reminder stays away while you
support Trivia monthly and the *Support* screen can show your plan.
Nothing about a purchase is sent to TinkerNorth or included in crash
reports.

The build on GitHub contains none of this. It lists other ways to leave a
tip instead (GitHub Sponsors, Ko-fi and Buy Me a Coffee, and the page that
lists them all, `https://tinkernorth.com/donate`). Their own privacy
policies apply once you open one, on a TV by scanning its QR code with
your phone.

---

### 2.5 Sent to GitHub (update check, GitHub build only)

The build you download from our GitHub releases page has no store to
update it, so it checks for a newer release itself. When *Check for
updates automatically* is on, which is the default, the app sends an
HTTPS `GET` to `github.com` for the file `latest.json` attached to the
newest release of this project, and GitHub answers with a redirect to its
own download servers. The file is a small JSON document: a version number,
the oldest version still supported, a download link, a size and a SHA-256
checksum.

**When it happens.** About 15 seconds after the app comes on screen, if
the last check was more than an hour before; every four hours while the
app stays on screen; 30 seconds after the network comes back, when a check
was put off because the device was offline; and whenever you select
*Check for updates* in Settings. After a failed check it waits longer each
time, from 10 minutes up to 6 hours. Nothing runs while the app is in the
background or closed: there is no service and no scheduled job.

**What the request carries.** Your IP address, as GitHub sees it, which is
unavoidable for any connection. A `User-Agent` header of the form
`Trivia/<version> (Android)`, and `Accept: application/json`. Nothing
else: no device identifier, no account data, no settings, no usage data,
no cookies, no query parameters, and no conditional-request identifiers.
GitHub's own
[privacy statement](https://docs.github.com/site-policy/privacy-policies/github-general-privacy-statement)
governs what GitHub logs about the request.

**What the app does with the answer.** It compares the version number with
its own. If a newer release exists, a notice appears on the main menu and
in Settings; *Download* opens the release page, on a TV as a QR code to
scan with your phone. The app never downloads or installs anything itself.
*Skip this version* on the notice mutes that one version until a newer one
is published. A release can declare the oldest version still supported;
below it the notice cannot be skipped, so a build with a security fix
behind it keeps saying so.

**Turning it off.** *Check for updates automatically* in Settings, under
UPDATES, is the master switch. Off means the app makes no update-related
request of any kind, including from the *Check for updates* card.

**The Google Play build** never contacts GitHub for this. Google Play
updates it, as Google's policy requires, and the update code is not part of
that build at all.

---

## 3. Permissions and why we ask for them

| Permission | Why | When asked |
|---|---|---|
| `INTERNET` | Downloading the list of packs, the packs and their pictures, fonts and music from the trivia server; sending crash reports and session records while they are on; the GitHub build's update check. | Install time (a normal permission). |
| `ACCESS_NETWORK_STATE` | Knowing whether the device is online: the GitHub build's update check asks GitHub only then. The Firebase SDKs read it too, for the type of network connection in a session record (section 2.3). | Install time. |
| `ACCESS_LOCAL_NETWORK` | Reaching a trivia server on your local network (a private or link-local address, or a `.local` name), which Android 17 and newer allow only with this permission. | At run time, on Android 17 and newer, and only when the server you set is on your local network: when its pack list loads or you check the connection. Declining leaves servers on the internet working. |
| `com.tinkernorth.trivia.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` | Added by the AndroidX Core library: a permission only apps signed like Trivia can hold, which keeps the app's internal broadcasts to itself. It is not something the app asks you for. | Install time. |
| `com.android.vending.BILLING` (Google Play build only) | Leaving a tip through Google Play (section 2.4). | Install time. |

We do **not** request: location, contacts, camera, microphone, calendar,
SMS, call log, photos or files, the advertising ID, device admin, or
`WAKE_LOCK`. Media3, the library that plays the music, declares
`WAKE_LOCK`, and the app removes it: the screen stays on during a trivia
through a window flag, which needs no permission.

---

## 4. Data sharing and processors

- **Google LLC**, through Firebase Crashlytics, processes crash reports
  and session records on our behalf. We are the data controller; Google
  is the processor. See Google's
  [Data Processing and Security Terms](https://firebase.google.com/terms/data-processing-terms).
- **Google Play** handles tips in the Google Play build under Google's own
  policies (section 2.4).
- **GitHub, Inc.** hosts the default trivia server on GitHub Pages
  (section 2.2) and, in the GitHub build, receives the update check
  described in **section 2.5**: plain HTTPS requests carrying your IP
  address and a `User-Agent` header, nothing else. GitHub processes those
  requests under its own privacy statement; you can choose another trivia
  server and turn the update check off in Settings.
- **Another trivia server** that you enter in Settings receives the
  requests described in section 2.2. Its operator is not our processor,
  and its own privacy policy applies.
- We do **not** share data with advertising networks or analytics vendors.
  We have not enabled Firebase Analytics.

We do not sell personal information as defined under California's CCPA
or comparable laws in other jurisdictions.

---

## 5. Your choices

- **Crash reporting opt-out:** on the main menu, open *Settings* and turn
  *Share crash reports* off. The switch is on by default. Your choice is
  kept in the app's preferences, included in Android's backup, so it
  survives a move to a new device (section 2.3).
- **Update check opt-out (GitHub build):** in *Settings*, turn *Check for
  updates automatically* off. Off means no update-related request at all,
  including from the *Check for updates* card. *Skip this version* on the
  update notice mutes that one version instead. The Google Play build has
  neither, because Google Play updates it.
- **Choose the server:** in *Settings*, *Change server* points the app at
  another trivia server, and *Use the default server* brings back
  `trivia.tinkernorth.com`.
- **Delete the trivia in progress:** *Stop trivia* on the main menu
  deletes its session record and working files. The saved pack remains
  available for another night until evicted.
- **Wipe everything:** uninstall the app. Android removes all of its
  private storage: your settings, the trivia in progress and its files,
  and the saved packs and lists. Android's backup of the app's preferences
  is managed in your device's backup settings.

---

## 6. Children's privacy

Trivia is made for the host of a movie night, who runs it for everyone in
the room. It has no accounts and asks no one for personal information. We
do not knowingly collect any data from children under 13 (or the
equivalent minimum age in your jurisdiction). If you believe we have
collected such data, please contact `privacy@tinkernorth.com` and we will
delete it.

---

## 7. International transfers

Crash reports may be processed in Google data centres outside your
country of residence, and the default trivia server may answer from a
GitHub Pages edge server outside it. Both companies publish the transfer
mechanisms they rely on (Standard Contractual Clauses and the like) in
the terms linked above.

---

## 8. Changes to this policy

We will update the *Effective date* at the top whenever this policy
changes. Material changes (new data collection, new processors) will also
be flagged in the app's next release notes. Earlier versions of this
policy remain in the git history of this file.

---

## 9. Contact

- Privacy questions: `privacy@tinkernorth.com`
- Security disclosures: see [`SECURITY.md`](SECURITY.md)
- General contact and bug reports: open an issue in this repository
