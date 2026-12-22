# Google Play Console Setup Prompt: Northern Reel (`com.tinkernorth.northernreel`)

Copy and paste everything below the horizontal rule into another agent (or use it as an operator checklist) to create, configure, and launch **Northern Reel: Movie Trivia** in Google Play Console, Firebase, Google Cloud, and GitHub Actions.

---

```markdown
You are setting up and configuring the Android TV app **Northern Reel: Movie Trivia** (`com.tinkernorth.northernreel`), published by **TinkerNorth**, across **Google Play Console**, **Firebase**, **Google Cloud**, and **GitHub Actions** (`TinkerNorth/northern-reel-android`) for its initial `1.0.0` (`versionCode = 10000`) release.

## Hard Rules & Safety Checkpoints

1. **NEVER guess legal, tax, merchant, or organization contact fields.** Before filling out developer profile, merchant/payout, Play App Signing, or contact details, inspect TinkerNorth's existing **Dish** app in the same Google Play Console account and match its organization conventions (contact email, website, Play App Signing strategy, 15% service fee tier).
2. **STOP AND ASK THE USER FOR EXPLICIT CONFIRMATION** before:
   - Choosing or locking **Play App Signing** (irreversible once the first open-testing or production release ships).
   - Submitting the **Target Audience** declaration (requires publisher sign-off on countries and age groups).
   - Pushing the first `1.0.0` git tag or clicking **Send changes for review** / **Start rollout to Production**.
   - Generating or downloading any keystore, service account JSON key, or `google-services.json` (store private keys in the user's personal/TinkerNorth vault only; NEVER commit secrets to git and NEVER touch any work vault).
3. **Follow the exact sequence below.** Google Play Developer API endpoints (`fastlane supply`, `scripts/play_products.py`) fail until (a) the app exists in Play Console AND (b) at least one signed AAB declaring `com.android.vending.BILLING` has been uploaded manually to a track (e.g., Internal testing).
4. **All store graphics, localized metadata, compliance sheets, and screenshots are ALREADY prepared and verified** in two places:
   - Repository (fastlane `supply` layout): `/Users/emir/movie/trivia-android/play/metadata/android/`
   - Flat manual-upload kit (including the updated wavy film-strip + compass Northern Reel icon): `/Users/emir/movie/play-release-kit/`
   - Detailed compliance docs: `/Users/emir/movie/trivia-android/play/` (`DATA_SAFETY.md`, `PERMISSIONS_JUSTIFICATION.md`, `CONTENT_RATING.md`, `TARGET_AUDIENCE.md`, `REVIEWER_NOTES.md`, `BILLING.md`, `products.json`, `README.md`)

---

## 1. App Identity & Technical Facts

| Field | Exact Value |
|---|---|
| **Application ID / Package Name** | `com.tinkernorth.northernreel` (internal Kotlin namespace remains `com.tinkernorth.trivia`) |
| **App Name (en-US, ≤30 chars)** | `Northern Reel: Movie Trivia` (27 chars) |
| **Default Listing Language** | `English (United States)` (`en-US`) |
| **All Listing Locales (5 Play + 1 parked)** | `en-US`, `de-DE`, `es-ES`, `fr-FR`, `pt-BR` (`bs` is parked in `play/metadata/unsupported/bs/`, Play has no Bosnian listing) |
| **App or Game** | **Game** (`android:appCategory="game"` in manifest) |
| **Store Category** | **Games → Trivia** |
| **Free or Paid** | **Free** (optional Play Billing tip jar that unlocks nothing) |
| **Contains Ads** | **No** (`com.google.android.gms.permission.AD_ID` is absent; Firebase Analytics is intentionally omitted) |
| **Form Factor** | **Android TV / Google TV first, phones and tablets too** (`android.software.leanback required="false"`, `touchscreen required="false"`, `faketouch required="false"`) |
| **Min / Target / Compile SDK** | `minSdk = 24` (Android 7.0) / `targetSdk = 37` / `compileSdk = 37` |
| **Supported Native ABIs** | `armeabi-v7a`, `arm64-v8a`, `x86_64` (16 KB page-size aligned, `useLegacyPackaging = false`) |
| **Initial Version Tag / Name / Code** | Bare tag `1.0.0` (NO `v` prefix) → `versionName = 1.0.0`, `versionCode = 10000` (formula: `major*10000 + minor*100 + patch`) |
| **Play Build Task & Flavor** | `./gradlew :app:bundlePlayRelease` → `trivia-1.0.0.aab` + R8 mapping `trivia-1.0.0-play-mapping.txt` (`play` flavor: Play Billing enabled, NO external donation links, NO GitHub update checker) |
| **GitHub Sideload Build Task & Flavor** | `./gradlew :app:assembleGithubRelease` → `trivia-1.0.0.apk` + `trivia.apk` (`github` flavor: external tip links, GitHub update check, NO Play Billing) |
| **Default Content Server (Live)** | `https://northern-reel.tinkernorth.com` (static files on GitHub Pages, repo `TinkerNorth/northern-reel-content`) |
| **Privacy Policy URL (Live)** | `https://northern-reel.tinkernorth.com/privacy/` (mirrors `PRIVACY.md`) |
| **Source Code Repository** | `https://github.com/TinkerNorth/northern-reel-android` (`LGPL-3.0-or-later`) |
| **Privacy Email** | `privacy@tinkernorth.com` |
| **Security Contact Email** | `security@tinkernorth.com` |

---

## 2. Exact Ordered Setup Sequence

### Step 0: Pre-flight Live Infrastructure Check
Confirm the live default server and privacy page respond 200 OK before Play Console or Google's automated reviewers open the app:
```bash
python3 /Users/emir/movie/trivia-android/scripts/check_trivia_server.py --strict https://northern-reel.tinkernorth.com
curl -fsSI https://northern-reel.tinkernorth.com/privacy/
```
Expected: `PASS: 3 of 3 packs ready` (`all-movie-trivia`, `halloween-night`, `christmas-night`) and HTTP `200` on `/privacy/`.

---

### Step 1: Firebase Project Setup (Crashlytics Only, NO Analytics)
1. Open [Firebase Console](https://console.firebase.google.com/) under TinkerNorth's Google account.
2. Create a new project (e.g., `tinkernorth-northern-reel`) or add to TinkerNorth's shared Firebase project (check how **Dish** is organized).
3. **IMPORTANT:** Disable Google Analytics during project creation (Northern Reel deliberately omits `firebase-analytics` so `AD_ID` is never merged into the manifest).
4. Add an Android app with package name **`com.tinkernorth.northernreel`** (App nickname: `Northern Reel Android TV`).
5. Enable **Crashlytics** in the Firebase Console sidebar.
6. Download `google-services.json`. Do NOT commit it to git (it is in `.gitignore`).
7. Base64-encode it and save it as GitHub Actions repository secret **`GOOGLE_SERVICES_JSON_BASE64`** on `TinkerNorth/northern-reel-android`:
   ```bash
   base64 -i path/to/google-services.json | tr -d '\n' | gh secret set GOOGLE_SERVICES_JSON_BASE64 -R TinkerNorth/northern-reel-android
   ```
   *(When this secret is present, `release.yml` automatically wires Firebase Crashlytics into both release builds and uploads R8 mapping files.)*

---

### Step 2: Release Signing Keystore & GitHub Actions Secrets
1. Check whether TinkerNorth already has a release keystore for Northern Reel or generate a fresh RSA-4096 PKCS12 keystore (`validity 10000` days) and back it up securely (e.g., user's personal/TinkerNorth 1Password vault).
2. Add these **4 required GitHub Actions secrets** on `TinkerNorth/northern-reel-android` (`release.yml` hard-fails tagged builds if any are missing):
   - `KEYSTORE_BASE64`: `base64 -i release.keystore | tr -d '\n'`
   - `KEYSTORE_PASSWORD`
   - `KEY_ALIAS`
   - `KEY_PASSWORD`
3. Add this **GitHub Actions repository variable** while staging initial testing:
   - `PLAY_TRACK` = `internal`
   *(Remove `PLAY_TRACK` later when you want future version tags to upload directly to `production`.)*
4. **Do NOT set `PLAY_SERVICE_ACCOUNT_JSON` yet.** Leave it unset until after Step 5 so the first tag builds and publishes the GitHub Release cleanly without `publish-play` failing on an empty Play Console app.

---

### Step 3: Create the App in Google Play Console
1. Open [Google Play Console](https://play.google.com/console/) under TinkerNorth's developer account.
2. Click **Create app**:
   - **App name:** `Northern Reel: Movie Trivia`
   - **Default language:** `English (United States)`
   - **App or game:** `Game`
   - **Free or paid:** `Free`
   - Check the Developer Program Policies and US export laws declarations → **Create app**.

---

### Step 4: Play App Signing Decision (ASK USER FIRST, IRREVERSIBLE)
Navigate to **Test and release → Setup → App signing** BEFORE creating any Open Testing or Production release:
- Check **Dish** in Play Console to see which signing mode TinkerNorth uses.
- **Option A (Upload your own release key; recommended for seamless upgrades between GitHub APK and Play Store):** Choose *Change app signing key → Export and upload a key from Java keystore*, run Google's PEPK tool with the release keystore from Step 2, and upload the encrypted key. Then both the GitHub APK and Google Play AAB carry the exact same signing certificate so users can upgrade across channels without uninstalling.
- **Option B (Use Google-generated app signing key; Play default):** Keep Google's key (enables hybrid quantum-ready signing). If chosen, add a note to `README.md` that switching between GitHub APK and Google Play requires uninstalling first.
- **Ask the user to confirm Option A vs Option B before proceeding.**

---

### Step 5: Build `1.0.0` & Manually Upload the First AAB to Internal Testing
1. Ensure `main` on `TinkerNorth/northern-reel-android` is up to date and all CI checks are green (includes the Northern Reel rebrand, wavy film-strip + compass icon, and `northern-reel.tinkernorth.com` domain).
2. Confirm `PLAY_SERVICE_ACCOUNT_JSON` is still **unset** on GitHub, then push the bare tag `1.0.0` (ask user before tagging):
   ```bash
   git checkout main && git pull --ff-only
   git tag -a 1.0.0 -m "Northern Reel 1.0.0"
   git push origin 1.0.0
   ```
3. Wait for the `Release` workflow (`.github/workflows/release.yml`) to succeed and publish the `1.0.0` GitHub Release.
4. Download from the GitHub Release:
   - `trivia-1.0.0.aab`
   - `trivia-1.0.0-play-mapping.txt`
5. In Play Console, go to **Test and release → Testing → Internal testing**:
   - Create an internal testers email list (include TinkerNorth's test accounts).
   - Click **Create new release** → upload **`trivia-1.0.0.aab`**.
   - Upload the R8 deobfuscation file **`trivia-1.0.0-play-mapping.txt`** (three-dot menu on the uploaded bundle → *Upload retrace mapping file*).
   - Paste the `en-US` release notes from `play/metadata/android/en-US/changelogs/10000.txt`.
   - Save and roll out to **Internal testing** (this unlocks the Play Developer API and Play Billing product pages).

---

### Step 6: Google Cloud APIs & Service Account for GitHub Automation
1. In [Google Cloud Console](https://console.cloud.google.com/) (linked project for TinkerNorth Play automation; check if Dish already has a project/service account):
   - Enable **Google Play Android Developer API** (`androidpublisher.googleapis.com`).
   - Enable **Google Play Developer Reporting API** (`playdeveloperreporting.googleapis.com`), required by `play-reviews.yml`.
2. Create a Service Account (e.g., `northernreel-play-publisher`) and generate a JSON key.
3. In Play Console → **Users and permissions → Invite new users**:
   - Invite the service account email.
   - Under **App permissions**, add **`Northern Reel: Movie Trivia`** (`com.tinkernorth.northernreel`) and grant:
     - View app information and download bulk reports (read-only)
     - View financial data, orders, and cancellation survey responses (optional, helps billing sync)
     - Manage orders and subscriptions / Manage store presence
     - Release to production, exclude devices, and use Play App Signing
     - Release apps to testing tracks
     - Manage testing tracks and edit tester lists
     - Manage in-app products
   - Save invitation.
4. Store the raw JSON key in GitHub Actions secret **`PLAY_SERVICE_ACCOUNT_JSON`** on `TinkerNorth/northern-reel-android`:
   ```bash
   gh secret set PLAY_SERVICE_ACCOUNT_JSON -R TinkerNorth/northern-reel-android < path/to/play-key.json
   ```

---

### Step 7: Monetisation & Play Billing Tip Jar (`play/products.json`)
**Prerequisites in Play Console:**
1. Confirm TinkerNorth's merchant payments profile (Canadian bank + tax info) is active.
2. Confirm enrollment in the **15% service-fee tier** (*Associated developer accounts*).
3. Add test Gmail accounts under **Settings → License testing** (Response: `RESPOND_NORMALLY`) so purchases can be tested without real charges.
4. Confirm Step 5's AAB (which merges `com.android.vending.BILLING`) is uploaded.

**Automated sync (Recommended):**
1. Run GitHub Actions workflow **Play Products Sync** (`play-products.yml`) with `dry_run = true` and inspect the payloads.
2. Re-run `play-products.yml` with `dry_run = false` to create and activate all 6 one-time tips + 1 subscription (7 monthly base plans) across all regions with automatic currency rounding & ceiling clamping.

**Manual Fallback Catalog (if entering by hand; exact IDs from `play/products.json` & `TipCatalog.kt`, CAD base prices):**
- **One-time products** (consumable; **CRITICAL: mark every tip's purchase option as backwards compatible**, otherwise the app shows no tiers!):
  - `tip_5`: CAD `5.00` (`Small tip`)
  - `tip_10`: CAD `10.00` (`Medium tip`)
  - `tip_25`: CAD `25.00` (`Large tip`)
  - `tip_50`: CAD `50.00` (`Big tip`)
  - `tip_100`: CAD `100.00` (`Huge tip`)
  - `tip_max`: CAD `500.00` (`Legendary tip`)
  - Description (`en-US`): `A one-time thank-you to the Northern Reel developer. It unlocks nothing; Northern Reel stays the same for everyone.`
- **Subscription**: Product ID **`supporter_monthly`** (`Northern Reel supporter`), description: `A monthly thank-you to the Northern Reel developer. Renews monthly until cancelled in Google Play. It unlocks nothing.`
  - 7 auto-renewing **`P1M`** base plans (30-day grace period, plan-switch proration = charge on next billing date / `WITHOUT_PRORATION`):
    `monthly-1` (CAD `1.00`), `monthly-3` (CAD `3.00`), `monthly-5` (CAD `5.00`), `monthly-10` (CAD `10.00`), `monthly-25` (CAD `25.00`), `monthly-50` (CAD `50.00`), `monthly-100` (CAD `100.00`).
  - Localized product titles & descriptions for `de-DE`, `es-ES`, `fr-FR`, `pt-BR` are in `play/products.json`.

---

### Step 8: Android TV Form Factor Opt-In
1. Go to **Test and release → Setup → Advanced settings → Form factors** tab.
2. Click **+ Add form factor / Add release type** → select **Android TV**.
3. Confirm the opt-in and agree to the Android TV review policy.
4. Note: Northern Reel declares `<uses-feature android:name="android.software.leanback" android:required="false" />`, so Play offers the one bundle to phones and tablets as well as Android TV / Google TV devices. Ensure the 1280×720 TV banner and 1920×1080 TV screenshots are uploaded in every listing locale (Step 10) BEFORE submitting for review.

---

### Step 9: App Content & Policy Declarations (Exact Answers)

Go to **Monitor and improve → Policy and programmes → App content** and complete every declaration below:

#### 9.1 Privacy Policy
- **URL:** `https://northern-reel.tinkernorth.com/privacy/`

#### 9.2 Ads
- **Does your app contain ads?** → **No, my app does not contain ads.**

#### 9.3 App Access
- **Answer:** **All functionality in my app is available without any access restrictions.**
- *(If Play Console provides a reviewer notes / instructions field, paste the summary below:)*
  > Northern Reel is an Android TV / Google TV app that also runs on phones and tablets (`leanback required="false"`), with no accounts or login. First launch opens a Welcome screen (`Get started` focused). Home shows `Start trivia` and live packs from `https://northern-reel.tinkernorth.com` plus an offline built-in pack (`Movie night mix`). Pick any pack -> `Start trivia` -> artwork/music download and the slideshow starts automatically (Select/Play-Pause opens Pause overlay; Left/Right skips slides; Back opens leave prompt; on a touchscreen, a tap pauses and a swipe left or right skips slides). To test optional movie-night handoff and the pre-show announcement without a home media server, open `Connections -> Sample library` or `Settings -> Pre-show -> Preview pre-show transition`. Full guide in `play/REVIEWER_NOTES.md`.

#### 9.4 Content Rating (IARC Questionnaire)
- **Email address:** `privacy@tinkernorth.com` (or TinkerNorth's standard Play contact email matching Dish)
- **Category:** **Game** (All Other App Types -> Game / Trivia)
- **Answers:**
  - Violence: **No**
  - Fear or horror: **No** *(Halloween pack covers family films like Casper, Hocus Pocus, Hotel Transylvania with calm nature photography; zero gore or horror)*
  - Sexuality / nudity: **No**
  - Language / profanity / crude humour: **No**
  - Controlled substances (drugs, alcohol, tobacco): **No**
  - Gambling (real or simulated): **No**
  - Hate speech / discrimination: **No**
  - Users interact or exchange content: **No** *(no chat, accounts, or social posting; optional custom trivia server / personal movie server only shows what the host chooses on their own TV)*
  - Shares user's physical location: **No**
  - Shares personal information with third parties: **No**
  - Digital purchases: **Yes** *(optional Google Play Billing tips & monthly supporter plan; unlocks nothing)*
  - Random items / loot boxes: **No**
  - Unrestricted web browser / search engine: **No** *(links display as QR codes on TV; never launches a browser)*
  - Ads: **No**
- **Expected rating:** ESRB Everyone / PEGI 3 / USK 0 (with In-App Purchases interactive element).

#### 9.5 Target Audience and Content (**CONFIRM WITH USER BEFORE SUBMITTING**)
- **Proposed target age groups:** **13 to 15, 16 to 17, and 18 and over** (NOT under 13).
- **Could your store listing unintentionally appeal to children?** → **No** *(listing speaks to the adult/teen movie-night host running the TV remote, uses the TinkerNorth wavy film-strip + compass Northern Reel brand and dark photography UI; no cartoon mascots on Home/icon/banner)*.
- **Why not under 13:** Selecting any age group under 13 triggers Google Play's Families Policy (which prohibits Firebase Crashlytics's opt-out default identifier collection without a neutral age screen and restricts custom server URLs). See `play/TARGET_AUDIENCE.md`.

#### 9.6 Other App Content Declarations
- **News app:** **No**
- **COVID-19 contact tracing / status app:** **No** (if shown)
- **Health features:** **My app does not have any health features**
- **Government app:** **No**
- **Financial features:** **My app doesn't provide any financial features**
- **Advertising ID (`AD_ID`):** **No** (Firebase Analytics is not in the build; `AD_ID` is not declared)

#### 9.7 Data Safety Form (Exact Row-by-Row Mapping from `play/DATA_SAFETY.md`)
- **Does your app collect or share any of the required user data types?** → **Yes**
- **Is all of the user data collected by your app encrypted in transit?** → **Yes**
- **Do you provide a way for users to request that their data is deleted?** → **Yes** *(no accounts; privacy requests via `privacy@tinkernorth.com`; Crashlytics auto-deletes after 90 days; local reset/disconnect/uninstall deletes all local data)*
- **Select ONLY these 4 data types (all from Firebase Crashlytics / Installations / Sessions):**
  1. **App info and performance → Crash logs**
  2. **App info and performance → Diagnostics**
  3. **App activity → App interactions** *(Crashlytics session start events)*
  4. **Device or other IDs → Device or other IDs** *(Firebase installation ID, Crashlytics installation UUID, Firebase session ID)*
- **For ALL 4 selected types, set identically:**
  - Collected: **Yes**
  - Shared: **No** *(Google LLC acts as TinkerNorth's data processor)*
  - Processed ephemerally: **No** *(90-day retention)*
  - Required or optional: **Optional** *(user can opt out in `Settings -> About -> Share crash reports`)*
  - Purpose: **Analytics** *(only Analytics; NOT App functionality, NOT Advertising, NOT Personalization)*
- **Leave ALL other categories UNCHECKED (`No`):**
  - Location, Personal info, Financial info / Purchase history (handled directly by Google Play Billing), Health, Messages, Photos and videos (local/USB movie scanning stays strictly on-device; nothing uploaded), Audio, Files and docs, Calendar, Contacts, Installed apps (`<queries>` stays strictly on-device), Web browsing.

#### 9.8 Photo and Video Permissions Declaration (`READ_MEDIA_VIDEO`)
Because `AndroidManifest.xml` declares `READ_MEDIA_VIDEO` (and `READ_MEDIA_VISUAL_USER_SELECTED`, `READ_EXTERNAL_STORAGE` maxSdkVersion 32), Play Console will require completing the **Photo and video permissions** declaration under App Content. Select **`READ_MEDIA_VIDEO` only** (Northern Reel does NOT declare `READ_MEDIA_IMAGES`) and provide this justification:

> **Core functionality requiring persistent video library access:** Northern Reel is an Android TV / Google TV movie-night host app, which also runs on phones and tablets, that plays timed movie-night trivia until showtime and then automatically launches the host's chosen feature film. Alongside network media servers (Jellyfin, Plex, Emby, Kodi, Stremio, WebDAV), Northern Reel includes an optional *Local, USB & NAS* movie source so hosts can scan internal TV storage and mounted USB drives via `MediaStore.Video.Media` to browse their movie library and launch playback at showtime in Northern Reel's built-in 4K Media3 ExoPlayer or an installed TV video player.
>
> **Why Android Photo Picker is insufficient:** (1) Many Android TV and Google TV devices lack or do not support D-pad navigation in the touch-oriented system Photo Picker. (2) Hosts need persistent library browsing across movie nights (titles, runtimes, replay) rather than one-off file selection.
>
> **Strictly optional and on-device only:** Northern Reel does NOT request `READ_MEDIA_VIDEO` on launch or during trivia playback. It is requested at runtime only if the user explicitly navigates to `Connections -> Local, USB & NAS` and selects `Scan TV & USB movies`. Declining leaves all trivia gameplay and network movie sources fully usable. Zero video files or filenames are ever uploaded or shared off the device.

*(If Play Console asks for a short demo video of `READ_MEDIA_VIDEO` usage, record a 15-second clip on Android TV navigating `Home -> Connections -> Local, USB & NAS -> Scan TV & USB movies`, granting permission, seeing local movie files listed, and playing one in the built-in 4K player.)*

---

### Step 10: Store Listing, Graphics, Screenshots & Store Settings

#### 10.1 Store Settings (**Grow users → Store presence → Store settings**)
- **App or game:** `Game`
- **Category:** `Trivia`
- **Tags (choose up to 5 relevant tags):** `Trivia`, `Movies`, `Party`, `Family`, `Offline` (match exact tag labels available in Play Console)
- **Store listing contact details:**
  - Email address: Match Dish's TinkerNorth support email (or `privacy@tinkernorth.com` if TinkerNorth uses one shared address; ask user if unsure)
  - Website: `https://northern-reel.tinkernorth.com` (or `https://tinkernorth.com`, matching Dish)
  - Phone: Leave blank (optional)

#### 10.2 Upload Store Listing Texts, Graphics & Screenshots (All 5 Locales)

**Option A: Automated via GitHub Actions (Recommended after Step 6):**
1. Run workflow **Play Listing Sync** (`play-listing.yml`) with `validate_only = true`, `upload_images = true` to dry-run validate all 5 locales.
2. Re-run `play-listing.yml` with `validate_only = false`, `upload_images = true`.
   This automatically flattens and uploads every locale's `title.txt`, `short_description.txt`, `full_description.txt`, `icon` (512×512), `featureGraphic` (1024×500), `tvBanner` (1280×720), 8 `tvScreenshots` (1920×1080), and 4 `phoneScreenshots` (1920×1080 16:9).

**Option B: Manual Upload in Play Console (from `/Users/emir/movie/play-release-kit/`):**
Every file is pre-validated (0 errors, 0 warnings, 24-bit opaque PNG where required, zero alpha issues, zero foreign dialogs, zero celebrity faces), and `play-release-kit/` contains the updated wavy film-strip + compass Northern Reel icon, feature graphic, and TV banner:
- **App icon (512×512 PNG, updated wavy film-strip + compass Northern Reel icon):** `/Users/emir/movie/play-release-kit/brand/trivia-icon-512.png`
- **Feature graphic (1024×500, 24-bit opaque PNG):** `/Users/emir/movie/play-release-kit/brand/trivia-feature-graphic.png`
- **Android TV banner (1280×720, 24-bit opaque PNG):** `/Users/emir/movie/play-release-kit/brand/trivia-tv-banner.png`
- **Per-locale store texts & screenshots (`en-US`, `de-DE`, `es-ES`, `fr-FR`, `pt-BR`):**
  - Folder: `/Users/emir/movie/play-release-kit/locales/<locale>/`
  - Texts: `title.txt`, `short_description.txt`, `full_description.txt`, `changelog-10000.txt`
  - Android TV screenshots (8 × `1920×1080` opaque PNGs, upload in sorted order `01`..`08`):
    1. `tvScreenshots/01_home.png`: Northern Reel Home with 3 live photographic packs
    2. `tvScreenshots/02_show_setup.png`: Show Setup (duration, packs, pre-show & theme)
    3. `tvScreenshots/03_halloween_question.png`: Halloween Movie Night themed question + medallion + Lucide emblems + countdown bar
    4. `tvScreenshots/04_christmas_answer.png`: Christmas Movie Night answer reveal + Fun Fact card
    5. `tvScreenshots/05_mystery_star_reveal.png`: Mystery Star reveal featuring Orbit (original CC0 vector mascot, publicity-safe)
    6. `tvScreenshots/06_mixed_up_title.png`: Halloween Mixed-Up Title letter tiles on moonlit spotlight backdrop
    7. `tvScreenshots/07_connections.png`: Connections screen (Jellyfin, Plex, Emby, Kodi, Stremio, Local/USB)
    8. `tvScreenshots/08_settings.png`: Two-pane TV Settings screen
  - Phone screenshot slot (4 × `1920×1080` 16:9 opaque PNGs; Play Console requires ≥2 screenshots in the default Phone slot even for TV-only apps):
    - `phoneScreenshots/01_home.png`
    - `phoneScreenshots/02_halloween_question.png`
    - `phoneScreenshots/03_christmas_answer.png`
    - `phoneScreenshots/04_connections.png`

---

### Step 11: Internal Testing Verification & Android TV Quality Audit
Before promoting to Production, install `1.0.0` from the Play Console **Internal testing** opt-in link on a real Android TV / Google TV device (using a License Tester Google account) and verify:
1. App tile renders cleanly in the Android TV launcher with the 320×180 TinkerNorth Northern Reel banner.
2. Welcome → Home → Show Setup → Auto-start slideshow runs smoothly on D-pad alone, audio loops across tracks, and pressing Home pauses audio immediately (`TV-NP`).
3. Links in Settings open as scannable QR codes, never launching a TV browser (`TV-WB`).
4. **Support** screen loads all 6 one-time tips and 7 monthly base plans from Play Billing, test purchase succeeds & consumes (`tip_5`), monthly plan activates & hides reminder, and switching plan amounts uses next-billing-date proration cleanly.
5. Check Play Console's **Pre-launch report** for zero crashes, zero ANRs, and zero accessibility/layout errors.

---

### Step 12: Promote to Production (ASK USER BEFORE ROLLING OUT)
1. Confirm all App Content declarations show green checkmarks and the Android TV opt-in is active.
2. Promote the tested `1.0.0` (`versionCode = 10000`) release from `internal` to `production` either in Play Console or via GitHub Actions workflow **Play Promote** (`play-promote.yml`):
   - `from_track`: `internal`
   - `to_track`: `production`
   - `rollout`: leave blank for 100% or set `0.1` for a 10% staged rollout.
3. Submit for Google Play review (note: initial app review + Android TV review + `READ_MEDIA_VIDEO` review typically takes 3 to 7 days).
4. Once approved and live on Android TV, optionally delete the `PLAY_TRACK` GitHub Actions repository variable if you want future tags to ship directly to `production`, or keep `PLAY_TRACK=internal` and continue promoting via `play-promote.yml`.
```
