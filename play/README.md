# Google Play: listing and operator notes

This folder holds Northern Reel's Google Play store listing and the notes
for running it in Play Console: the text, graphics and release notes that
the release workflow uploads, the answers to Play Console's forms, and the
product catalog of the tip jar.

> **No Play upload until `northern-reel.tinkernorth.com` serves real packs and
> the privacy page.** Everything Northern Reel shows comes from its default
> server. Play's pre-launch report and the TV review both open the app,
> and an app whose pack list can only say that the server cannot be
> reached fails Play's minimum functionality policy. The privacy policy
> URL Play Console asks for, `https://northern-reel.tinkernorth.com/privacy/`,
> has to answer too, and what `PRIVACY.md` says about that server (static
> files, access logging off) has to be true. Check the server first:
> `python3 scripts/check_trivia_server.py https://northern-reel.tinkernorth.com`.

## Structure

```
play/
  README.md                     this file
  REVIEWER_NOTES.md             how the Play reviewer tests the app
  DATA_SAFETY.md                answers for the Data safety form
  PERMISSIONS_JUSTIFICATION.md  why each permission is declared
  CONTENT_RATING.md             answers for the content rating questionnaire
  TARGET_AUDIENCE.md            the target audience and what would change it
  SCREENSHOT-STRATEGY.md        how the store screenshots are made
  BILLING.md                    the tip jar: products, setup and tests
  CONSOLE_SETUP_PROMPT.md       Play Console, Firebase and CI setup runbook
  products.json                 the catalog scripts/play_products.py applies
  metadata/
    android/
      en-US/                    English (United States), the canonical listing
        title.txt               at most 30 characters
        short_description.txt   at most 80
        full_description.txt    at most 4000
        video.txt               empty: no promo video
        changelogs/
          10000.txt             release notes by version code, at most 500
        images/
          icon/                 512x512 store icon
          featureGraphic/       1024x500
          tvBanner/             1280x720, required for Android TV
          tvScreenshots/        8 per locale, 1920x1080
          phoneScreenshots/     4 per locale, 1920x1080 16:9 captures (required listing slot)
      de-DE/                    German, the same files as en-US
      es-ES/                    Spanish
      fr-FR/                    French
      ko-KR/                    Korean
      pt-BR/                    Brazilian Portuguese
    unsupported/
      bs/                       Bosnian, parked: Play has no Bosnian listing
```

`title.txt`, `short_description.txt` and `full_description.txt` end
without a newline, because supply uploads a file exactly as it is.

## Tooling

The layout follows [fastlane supply](https://docs.fastlane.tools/actions/supply/),
which the workflows run:

| Workflow | What it does |
|---|---|
| `release.yml`, job `publish-play` | On a version tag, after the GitHub Release is out: uploads the signed AAB with its R8 mapping, the release notes of every locale and the listing (text, graphics and the committed screenshots) to the track `PLAY_TRACK` names. |
| `play-listing.yml` | Syncs the listing text, and the images on request, without a release. Validates only, unless told otherwise. |
| `play-promote.yml` | Moves a tested release from one track to another without rebuilding. |
| `play-products.yml` | Creates and updates the tips from `products.json` ([`BILLING.md`](BILLING.md)). A dry run unless told otherwise. |
| `play-reviews.yml` | Every Monday, a digest of recent reviews and of crash and ANR rates in the job summary. |
| `store-screenshots.yml` | Captures the screenshot set on emulators ([`SCREENSHOT-STRATEGY.md`](SCREENSHOT-STRATEGY.md)). |

All but the last need the `PLAY_SERVICE_ACCOUNT_JSON` secret, and none of
them can write to an app that has no build in Play Console yet (see
"Before the first upload").

`scripts/check_play_metadata.py` holds the tree to Play's limits: the
lengths of the texts and release notes, the size of every image and the
absence of an alpha channel, the TV banner and the TV and phone
screenshots of every locale and, when `EXPECTED_VERSION_CODE` is set, the
release notes of that version in every locale. Android CI, the local build checks
and every listing upload run it. You can also run it directly.

```sh
python3 scripts/check_play_metadata.py
```

Without the workflows, the same tree goes up with one supply command
once the images are flattened (see "Listing assets"), or by hand through
the store listing pages of Play Console.

## Release notes

Play keys release notes by version code: a tag `X.Y.Z` becomes
`X * 10000 + Y * 100 + Z`, so 1.0.0 is 10000 and 1.2.3 is 10203. Each
listing locale has one `changelogs/<versionCode>.txt` per release, at
most 500 characters, starting "Northern Reel X.Y.Z: " and one sentence. Writing
them belongs to staging a release, as
[`CONTRIBUTING.md`](../CONTRIBUTING.md#releasing) describes, and the
upload of a tag fails when a locale lacks them. A released version's
notes are never edited.

## Tracks and promotion

A tag uploads to the track named by the `PLAY_TRACK` repository variable:
`internal` while a release is tested, and production once the variable is
deleted. `play-promote.yml` then moves the tested release on, from
`internal` to `production` by default, as Play Console's "Promote
release" does, because Play refuses a second upload of a version code.
Its `rollout` input takes a fraction for a staged rollout, and
`version_code` picks a release when the source track holds several.

Running `release.yml` by hand on a tag repeats the upload and can pick
another track, or the draft status that Play requires while the app
itself is still a draft.

## Listing assets

| Asset | Play's rule | Status |
|---|---|---|
| Title, short and full description | 30, 80 and 4000 characters | Written (en-US) |
| Store icon | 512x512, 32-bit PNG with alpha, at most 1 MB | Present |
| Feature graphic | 1024x500, JPEG or 24-bit PNG, no alpha | Present |
| TV banner | 1280x720, JPEG or 24-bit PNG, no alpha; required for Android TV | Present |
| TV screenshots | At least 1, up to 8; 16:9; 1920x1080 here | 8 per locale |
| Phone screenshots | 2 to 8; 16:9 or 9:16; 320 to 3840 px a side (required listing slot) | 4 per locale (1920x1080) |
| Tablet screenshots | Optional | Not planned |
| Promo video | A YouTube address, optional | None (`video.txt` is empty) |

`scripts/render_brand_assets.py` draws the icon, the feature graphic and
the TV banner, so change the script and run it again rather than edit a
PNG. The repository keeps each of the three as a named PNG inside
`images/icon/`, `images/featureGraphic/` and `images/tvBanner/` (the
first file in alphabetical order is the active one), and the workflows
copy it to supply's flat `images/icon.png`, `images/featureGraphic.png`
and `images/tvBanner.png` before an upload. The flat files are never
committed. Screenshot folders upload as they are.

## Locales

English (United States) is the canonical listing. The app also ships in
Bosnian, German, Spanish, French, Korean and Brazilian Portuguese
(`app/src/main/res/xml/locales_config.xml`), and the listing follows it
under Play's codes: `de-DE`, `es-ES`, `fr-FR`, `ko-KR`, and `pt-BR` for
Android's `pt-rBR`. Each listing locale has a title and both
descriptions, the release notes of every version from 1.0.0 on, its own
copy of the icon, the feature graphic and the TV banner (their only words
are the names "Northern Reel" and "TinkerNorth"), and its own TV and phone
screenshots; `check_play_metadata.py` fails a locale without them, and
`store-screenshots.yml` captures every locale folder it finds. Play
offers no Bosnian listing language, so the Bosnian listing waits under
`play/metadata/unsupported/bs/`, outside what supply uploads, until it
does; it keeps its texts and release notes in step with the others but
has no images. A change to the English listing, and every release's
notes, lands in all seven languages in the same pull request.

## Android TV

Northern Reel is made for the TV first, and Google Play treats the TV as a
form factor of its own, with its own opt-in, its own listing assets and its
own review.

### What the manifest declares

Play treats an app as a TV app only when its manifest says so, and does
not review it for TV otherwise. Every build of Northern Reel declares:

- the `MAIN` action on `MainActivity` with both the `LAUNCHER` and the
  `LEANBACK_LAUNCHER` categories, so the app starts from the TV's home
  screen;
- `android:banner="@drawable/banner"` on `<application>`:
  `drawable-xhdpi/banner.png`, 320x180 and opaque, with the app's name,
  which is the app's tile on the TV's home screen (the store's 1280x720
  TV banner is a separate image);
- TV first, phones and tablets too: `android.software.leanback` is
  declared with `required="false"`, so the one bundle reaches phones and
  tablets as well as TVs, and `android.hardware.touchscreen` and
  `android.hardware.faketouch` are `required="false"`, so TVs can install
  it (LiteRT's `android.hardware.npu` stays `required="false"` too), as
  documented in [`PERMISSIONS_JUSTIFICATION.md`](PERMISSIONS_JUSTIFICATION.md)
  and pinned by `InstallableDevicesTest`;
- `android:screenOrientation="sensorLandscape"` on every activity: the
  screens are TV layouts, so phones and tablets show them in landscape
  too (pinned by `ScreenOrientationTest`);
- `android:appCategory="game"`, matching the listing's Games category;
- a minimum of Android 7.0 (API 24), and native code for `armeabi-v7a`,
  `arm64-v8a` and `x86_64`: since 1 August 2026 a TV app must support
  both 32 and 64-bit devices and 16 KB memory pages.

### Opting in

1. Upload a bundle. Every release of Northern Reel is a TV build, since the
   manifest above is in every build.
2. Give the listing its TV assets: the TV banner and at least one TV
   screenshot, in every listing language. Play also asks for the words
   "Android TV" in the description, and the full description has them.
3. In Play Console, open *Setup*, *Advanced settings*, the *Form factors*
   tab, select *Add release type* and pick *Android TV*. Confirm the
   opt-in and agree to the review policy.
4. Roll out. Play also offers a dedicated Android TV track, for TV
   releases that must differ from the phone ones; Northern Reel's single
   bundle does not need it.

The rule at the top applies here first: the TV review plays a trivia, so
the default server must serve real packs before any upload.

### The TV review

After the opt-in and a rollout, Google reviews the app against the
[TV app quality guidelines](https://developer.android.com/docs/quality-guidelines/tv-app-quality),
on top of the review every app gets. Play Console shows the result under
Android TV as *Pending*, *Approved* or *Not approved*; a refusal comes by
email with what to fix, and an approved app shows in Google Play on TVs
at once. Play publishes store listing changes only once every change is
approved, so a TV refusal can hold back listing updates for phones too;
Google suggests replacing the TV artifact with an empty submission until
the fix is ready.

Walk through the guidelines' first tier, "TV ready", on a TV before
opting in. The criteria that concern Northern Reel most:

- **TV-LB, TV-BN:** the 320x180 banner, with the app's name, and the
  icon on the TV's home screen.
- **TV-DP, TV-DM, TV-DB:** every screen works with the D-pad alone,
  nothing needs a Menu button, and Back on the main menu returns to the
  TV's home screen.
- **TV-OV:** no text or control cut off at the screen's edges.
- **TV-PC, TV-PP:** Select pauses and resumes, Left and Right move
  between slides, and Play/Pause toggles.
- **TV-NP:** no music after Home: the trivia pauses when the app leaves
  the screen.
- **TV-BU, TV-BY:** the screen stays on only while a trivia prepares,
  with its progress moving, or plays. On the ready card, paused or at
  the end, the TV may start its screensaver.
- **TV-WB:** never launch a web browser on a TV. Northern Reel shows a link
  as a QR code to scan with a phone, in a dialog whose only button is Close,
  and nothing on a TV starts a browser.
- **TV-LG:** a game appears in the launcher's Games row, which Android's
  TV games guide ties to `android:isGame="true"` on `<application>`. The
  manifest declares `android:appCategory="game"`; check the row on a TV.
- **TV-ME:** memory on low-RAM devices stays within Google's limits. Try
  a TV emulator with 1 GB of RAM.
- **TV-G4:** each listing language has eight unaltered 1920x1080 captures
  from the Android TV build. The [screen catalogue](SCREENSHOT-STRATEGY.md#screen-catalogue)
  lists their names and states.

### Play App Signing: decide before the first release

Google Play signs every copy it delivers with the app signing key it
holds. The release workflow signs both the Google Play bundle and the
GitHub APK with the same keystore (the `KEYSTORE_*` secrets), and Android
installs an update only when its signing certificate matches the one of
the installed app. So the key Play signs with decides whether the two
builds can replace each other:

| Choice on the *Play app signing* page | The Google Play build is signed with | Moving between the GitHub APK and Google Play |
|---|---|---|
| *Change key*, then provide a copy of the release keystore's key | The same key as the GitHub APK | Install one over the other, with a version that is not older, and the settings and a paused trivia stay. |
| Keep the key Google generates (the default for a new app) | A key only Google holds | Uninstall first, which deletes the paused trivia and, unless Android's backup brings them back, the settings. The GitHub build's update notice cannot update a copy from Google Play either. |

The choice is for good: Play lets an app change its signing key only
before its first release to open testing or production, and after that
offers only a key upgrade, which newer Android versions enforce. Before
that first release:

- **Choose as Dish did.** TinkerNorth's apps should behave alike, and
  Dish ships the same way, as a GitHub APK and on Google Play with one
  application ID. Dish's *Play app signing* page in Play Console shows
  which key it uses.
- **Providing the key** keeps one app across both channels, and it is
  what this repository's documents assume: the README tells nobody to
  uninstall when switching. Play recommends an upload key distinct from
  the app signing key; registering one would mean signing the bundle with
  a second keystore, which `release.yml` does not do.
- **A key Google generates** comes with Play's quantum-ready hybrid
  signing. With it, add a line to the README's install section saying
  that switching between Google Play and the GitHub APK means
  uninstalling first. Play can also hand out APKs signed with its key
  for other channels, which would replace the GitHub build's own signing
  and change the release workflow.

## Before the first upload

In this order:

1. **The default server is live**, with real packs and the privacy page
   (the rule at the top).
2. **Firebase:** a project with an Android app for
   `com.tinkernorth.northernreel`. Its `google-services.json`,
   base64-encoded, becomes the `GOOGLE_SERVICES_JSON_BASE64` secret, which
   gives released builds crash reporting; set it before the first tag.
3. **Create the app** in Play Console: package
   `com.tinkernorth.northernreel`, title `Northern Reel: Movie Trivia`,
   default language English (United States), a game, free.
4. **Play App Signing**: decide as above, before any release to open
   testing or production.
5. **The first bundle goes up by hand.** Play's API, and so every
   workflow here, can only work on an app that already has a build, and
   the tips need a build that declares `com.android.vending.BILLING`. Tag
   the first release while `PLAY_SERVICE_ACCOUNT_JSON` is still unset, so
   `publish-play` skips the upload, and upload the `trivia-X.Y.Z.aab` of
   its GitHub Release to *Internal testing* by hand.
6. **Google Cloud:** enable the Google Play Android Developer API, and
   the Google Play Developer Reporting API for the vitals in
   `play-reviews.yml`. Create a service account with a JSON key, store
   the key as the `PLAY_SERVICE_ACCOUNT_JSON` secret, and invite the
   account in Play Console (*Users and permissions*) with access to this
   app: releases to testing tracks and production, the store presence,
   the in-app products, and the app's information.
7. **Monetisation:** the prerequisites in [`BILLING.md`](BILLING.md),
   then `play-products.yml`, first as a dry run.
8. **Android TV:** the opt-in above.
9. **App content:** the privacy policy URL
   (`https://northern-reel.tinkernorth.com/privacy/`); ads: none; app access:
   everything works without an account; target audience
   ([`TARGET_AUDIENCE.md`](TARGET_AUDIENCE.md)); content rating
   ([`CONTENT_RATING.md`](CONTENT_RATING.md)); Data safety
   ([`DATA_SAFETY.md`](DATA_SAFETY.md)); and the remaining declarations
   as Play Console asks for them.
10. **Store listing:** `play-listing.yml` with `upload_images` on, or the
    texts and images by hand; the category is Trivia, under Games.
11. **Release:** test the internal build, then promote it to production
    with `play-promote.yml`. From then on a tag uploads by itself to the
    track `PLAY_TRACK` names, with its release notes in
    `changelogs/<versionCode>.txt`. While the app itself is still a
    draft, Play takes only draft releases: run `release.yml` by hand on
    the tag with `play_release_status` set to `draft`.

## Privacy policy

The hosted copy at `https://northern-reel.tinkernorth.com/privacy/` is the
canonical policy; [`PRIVACY.md`](../PRIVACY.md) at the repository root
mirrors it. Paste the hosted URL into Play Console's privacy policy field
on the *App content* page.
