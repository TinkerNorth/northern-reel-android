# Architecture

A map of the codebase aimed at people working in it. The content contract
the app reads is [`api.md`](api.md), and [`contract.md`](contract.md) maps
it onto the code; the design-system tokens are in
[`design-system.md`](design-system.md).

The structure is Dish's, TinkerNorth's other Android app: the same base
classes, the same role names and the same per-Activity navigation. This
page maps the packages, names the roles Trivia adds, follows a session
from its preparation to its end, sets out the timing, threading and
storage rules, and lists the places where Trivia departs from Dish.

## From the server to the screen

```
trivia server: catalog.json, packs, pictures, fonts, music
        │  GET over HTTPS (core/net: TriviaHttpClient, DocumentGateway)
        ▼
  CatalogSource ─── the pack list ───►  PackListActivity
        │  the host picks a pack
        ▼
  PreparationCoordinator ─── one folder per session, in no-backup storage
        │  PreparedSession
        ▼
  SessionCoordinator ─── reduce(state, event) in core/slideshow
        │  SessionUiModel
        ▼
  PlayerViewModel  ───►  PlayerActivity: the slide, the overlays, the music
```

A timed show starts when its questions and initial asset index are on disk.
Optional media can arrive while it plays. The session coordinator runs
the show for the whole process and publishes each updated session to the
player screen.

## Top-level packages

```
com.tinkernorth.trivia/
  TriviaApplication     Hilt entry point: process-wide defaults, StrictMode
                        on debug builds, the startup sweep of session folders,
                        the crash reporting controller and the update notices
  architecture/         base classes (abstracts/)
  composer/             composers and controllers over the sources
  core/                 pure code: models, content parsing, the HTTP client,
                        the slideshow machine, portrait and session rules
  di/                   Hilt modules
  source/               stateful wrappers and boundaries: stores, the catalog,
                        sessions, music, decoded images
  ui/                   Activities, adapters, custom views
```

`core/` imports nothing from `source/` or `ui/`, so everything in it runs
in a plain JVM test. Shared constants live in `core/`, never in `ui/`.

### Inside the packages

The source sets add to the same packages: `src/github` and `src/play` hold
each flavor's own classes, and `src/debug` the debug builds' launcher.

```
architecture/abstracts/  AbstractStateSource, AbstractComposer, AbstractController
composer/                MainMenuComposer, CrashReportingController
core/content/            the strict JSON reader, catalog and pack parsing with
                         their skip and repair rules, theme merging, colours
core/media/              recognising pictures, fonts and audio by their first
                         bytes; pixel limits and decode sizes
core/model/              the wire DTOs and the domain models (Catalog, Pack,
                         Question, SlideTheme, AudioTrack, Portrait), with the
                         reject and skip reasons
core/net/                TriviaHttpClient, DocumentGateway, the URL rules
                         (Urls.kt, UriParts.kt) and every limit (Limits.kt)
core/portrait/           which portrait a mystery star gets, and the mask and
                         cut-out arithmetic
core/session/            a session's files and assets.json, the media a pack
                         uses, the theme and music choice, the Ready line
core/slideshow/          the slideshow machine, the timeline, the countdown
                         arithmetic, mixed-up titles, the session snapshot
core/update/             (github) the update manifest, versions and machine
di/                      AppModule, CatalogModule, SessionModule; UpdateModule
                         in both flavors, SupportModule (github), BillingModule
                         (play)
source/billing/          (play) the Google Play tip jar
source/catalog/          CatalogGateway, HttpCatalogGateway, CatalogCache,
                         CatalogSource
source/media/            BitmapLoader, CoverLoader, TypefaceLoader
source/music/            MusicGateway, ExoMusicGateway
source/portrait/         PortraitMaker and its mask and segmentation gateways
source/session/          PreparationCoordinator, SessionCoordinator,
                         SessionFilesGateway, GlyphChecker
source/store/            the SharedPreferences stores
source/support/          SupporterStatus: whether the host supports Trivia
                         monthly
source/system/           local network access; (github) NetworkReachability
source/theme/            the app's own slide themes, read from res/raw
source/update/           UpdateNotices; (github) UpdateCoordinator and the
                         GitHub gateway; (play) NoUpdateNotices
ui/common/               the base activities, TriviaNavigator, links and QR
                         codes, the slide canvas, shared views and helpers
ui/menu/ ui/packs/ ui/player/ ui/end/ ui/settings/ ui/licenses/ ui/donate/
ui/update/               one package per screen, or per part of one
debug/                   (debug builds) DebugLaunchActivity, which sets a
                         server and starts a pack from adb
```

## Base classes and patterns

- `AbstractStateSource<S>` owns one piece of state and exposes it read-only
  as a `StateFlow<S>`. A `*Store` is one backed by `SharedPreferences`.
- `AbstractComposer<S>` derives one `StateFlow<S>` from upstream flows and
  nothing else.
- `AbstractController<S>` turns each value of one upstream flow into a side
  effect while its lifecycle owner is started.
- A coordinator orchestrates sources, stores and gateways. It may read
  flows and call commands, but it never becomes the source of truth for
  state another class already owns.
- A gateway (or client) is the boundary to something outside the process,
  behind a narrow Kotlin surface. It holds no domain state, so a test
  swaps in a fake.
- A reducer is a pure `(state, event) -> (next, effects)` function. Its
  caller runs the effects; `SlideshowMachine.kt` is the one in the app.
- A mapper is a pure function from domain state to a UI shape, with no
  Android view types.

## Roles Trivia adds

### Content

- `DocumentGateway` fetches a server's JSON documents, the catalog and the
  packs, with the one automatic retry the contract promises; media go
  straight through `TriviaHttpClient`, because a missing file only
  degrades a slide.
- `CatalogCache` is not a role but a helper of `HttpCatalogGateway`: the
  last readable catalog for each server. The picker displays it while
  refreshing. Its presence alone says nothing about which packs can play.
- `SavedPackStore` retains recently played questions and validated media
  per catalog and pack. The picker reports the saved content separately
  from the connection status. A small pack ships in the app.

### Sessions

A session is one pack prepared for offline playback: its own folder of
files, and one snapshot in the `session_store` preferences file that says
where the show stands. Neither leaves the device: the folder is under the
no-backup files folder, and the preferences file is excluded from cloud
backup and device transfer.

- `SessionFilesGateway` is the boundary to the session folders: it writes
  each file whole or not at all, names media by the SHA-256 of their URL,
  and sweeps away every folder no session needs.
- `SessionStore` keeps that snapshot, one session at a time; a snapshot
  it cannot read counts as no session.
- `SessionCoordinator` runs the session for the whole process, on the
  app's coroutine scope, so turning the screen or a TV switching display
  modes never stops or doubles the clock. It owns the slideshow machine's
  state, runs its effects (the slide on screen, the snapshot, the music,
  one delayed tick per slide end on the monotonic clock, decoding pictures
  ahead), adopts what preparation makes, and reads a kept session back,
  paused where it stood. A new session's snapshot reaches the disk before
  the session it replaces is deleted. `SessionEnvironment` is not a role
  but the clock, dispatcher and content rules it is given as one.
- `PreparationCoordinator` turns a pack the host picked into a session
  folder: it fetches and reads the pack, chooses its theme and music,
  checks for room and writes `assets.json`. A timed show can start with
  questions and a basic manifest while optional media are prepared. Its
  progress lives in
  the coordinator, so a recreated screen shows it at once, and a
  preparation that is cancelled or fails deletes its own folder.
- `PortraitMaker` makes each mystery star's portrait during preparation,
  the first way down the contract's order that the pictures allow: it
  turns the pack's silhouette, or else the cutout itself, into a mask (a
  PNG whose transparency is the silhouette, coloured only when a slide
  draws it, so a theme change needs no new file), or has the person cut
  out on the device. A way that fails on the pictures themselves (a mask
  with no shape, a silhouette that is not the cutout's size) hands over
  to the next, down to the placeholder. `MaskGateway` is its boundary to
  the platform's decoder (`BitmapMaskGateway`); the arithmetic is in
  `core/portrait/MaskMath.kt`.
- `SegmentationGateway` is the boundary to on-device image segmentation,
  which cuts a mystery star out of an ordinary photo during preparation.
  `LiteRtSegmentationGateway` runs the bundled selfie segmentation model
  with LiteRT on the CPU: one interpreter per preparation, on a thread of
  its own, closed when the preparation ends. It cuts out the square around
  the face, keeps the largest piece of what the model finds with its holes
  filled, feathers the edge and holds the result to a quality gate; any
  failure, the runtime's own included, leaves that portrait to the
  placeholder. The arithmetic is in `core/portrait/CutOutMath.kt` and
  `MaskMath.kt`.
- `GlyphChecker` says whether the device's fonts can draw a piece of text,
  so preparation can flag emoji that an older TV would show as boxes.

### Pictures and music

- `BitmapLoader` decodes every picture a slide draws, within what a TV
  with little memory can afford: it reads the size first, refuses a
  picture over the pixel limits before decoding any of it, decodes the
  rest into a cache sized in bytes, and prefetches only the current
  slide and the next. The renderer and prefetcher use the same slot
  dimensions for backgrounds, portraits, pictograms and individual emoji.
  Those dimensions form part of the cache key.
- `TypefaceLoader` loads the fonts a slide theme brings from the
  session's folder, off the main thread, and keeps them; a font that does
  not load leaves the app's own in its place.
- `CoverLoader` reads its memory cache when a pack card binds. Its worker
  checks the disk cache and refreshes artwork older than an hour.
  A replacement must fit the picture limits and decode at the card's
  size before it replaces the last usable file and bitmap.
- `MusicGateway` is the boundary to the music: the session coordinator
  says what the music should be doing and the gateway remembers it, so
  `ExoMusicGateway`'s one player, which exists only while a player
  screen is started, picks up from there. It loops the session's own
  track or the bundled one. A pack track that fails during playback
  switches the session to the bundled music and its attribution.
  Losing audio focus to another app pauses the trivia. A new player screen can start before the
  old one stops, so the gateway counts started screens (`PlayerScreens`)
  rather than pairing a player with a screen.

### The player

- `PlayerActivity` is a pure view of the session coordinator, drawn from
  `PlayerViewModel`'s state, which `playerUiStateOf` maps from the
  coordinator's: the slide, the overlay with its words, whether the leave
  dialog is up and whether the screen stays on. The remote's keys go
  through one pure function, `playerActionFor`, so the key table is
  tested without a device. On a touchscreen, `SlideSwipeTracker` reads a
  sideways swipe from the touches the player receives, and
  `playerActionForSwipe` maps it as the left and right keys are mapped.
- When the show ends, the player hands over to `EndActivity` (`ui/end`),
  a screen of its own rather than an overlay, so the support reminder it
  shows never stands in the player: "That's the end of <pack>", Play
  again (the focus; the coordinator starts over and the player opens
  again) and Main menu (the coordinator stops, and the session goes), then
  every credit of the pack and the music's in full (`endUiStateOf`), and
  the reminder. Back keeps the finished trivia for the main menu, as Pause
  for later keeps a paused one.
- `SlideCanvasLayout` lays the slide artboard out at 960 by 540 dp, a
  1080p TV's own size, and scales it to fit the screen, centred, with bars
  in the slide theme's background colour. Slides are designed once, on
  that artboard, at the default text size whatever the device is set to
  (`artboardContextOf`); the overlays over it are app chrome on the
  screen's own scale and text size.
- `SlideRenderer` draws the artboard: the background (`SlideBackgroundView`:
  gradient, theme picture, glow), the chips and the countdown bar
  (`CountdownBarView`), and the slide's own content through a
  `SlideBinder`, one per kind of slide, inflated once. Binders paint
  their views from the slide theme in code; `inkOn` picks the readable
  ink for a theme colour that comes without one, and `standsOutOn` tells
  when a theme colour would all but vanish into what it is drawn on (under
  2:1), so an answer badge gains a hairline and a round's outline on a
  card gives way to the theme's muted colour.
- Every decision about what a slide shows is made by a pure mapper, one
  file per kind of question (`ChoiceContent`, `LineContent`,
  `TitleContent`, `EmojiContent`, `StarContent`), tested on the JVM: the
  words and their quote marks, which files arrived, each answer card's
  letter, colours and fading, where the missing words sit in a finished
  line, the mixed-up tiles, whether an emoji row is pictures or text, and
  what a mystery star's medallion shows (its silhouette or a question mark,
  then its cutout, the original photo or its initials). Binders only apply
  the result. Four custom views draw what a layout file cannot:
  `OptionGridLayout` (two to four equal answer cards, a third one
  centred), `LetterTilesView` (letter tiles on one row or two),
  `EmojiRowView` (pictures in a row, or the emoji as text) and
  `MedallionView` (a mystery star's ring and disc, with the mask filled in
  the theme's silhouette colour as it is drawn, the cutout, a photo, or the
  initials), each with its geometry in a pure function (`optionCellsOf`,
  `tileLayoutOf`, `emojiSlotsOf`, `portraitCropOf`).

### The menus

- `MainActivity` is the main menu and the launcher screen. Its state comes
  from `MainMenuComposer`, which reads the session store alone: every
  session on the go keeps a snapshot there from the moment it is ready,
  so the menu shows the trivia kept for later, and where it stands,
  without reading the session back from its folder. Resume, Start over
  and Stop go to the session coordinator, which reads a kept session back
  first when the app was closed since.
- `PackListActivity` lists the current server's packs; `packListContentOf`
  maps the catalog source's state to the list, its failures and its empty
  state, and orders packs in the language the app is shown in first.
- `TriviaNavigator.toMainMenu` is the one way back to the main menu from
  the player: it clears every screen above the menu and makes it again, so
  leaving a trivia never lands on the pack list or stacks a second menu.

### Settings, links and licences

- `SettingsActivity` binds its stores directly, as Dish's does, apart from
  the SERVER section. `SettingsViewModel` holds the server in use and the
  answer to Check connection, which asks the catalog source for the
  catalog afresh and waits until the server has answered
  (`CatalogState.isSettled`: a catalog still being read again is no
  answer). Picking another server drops a check under way, whose answer
  would be about the server left. `connectionStatusOf` maps the answer to
  the card's line, in the pack list's words for a failure.
- `CrashReportingStore` and `composer/CrashReportingController` are
  Dish's: the host's choice, on until turned off, and the controller that
  hands it to Crashlytics for the life of the process. Without
  `google-services.json` the Firebase SDK stays unconfigured, so the
  controller keeps the choice locally.
- `UpdateNotices` is what the screens see of update notices, registered
  on the process lifecycle so checks run only while the app is on screen.
  The GitHub build binds Dish's `UpdateCoordinator`, which runs the pure
  `UpdateMachine` against `UpdatePreferenceStore`, `NetworkReachability`
  and `GitHubManifestGateway` (one GET of the latest release's
  `latest.json`, which `parseUpdateManifest` checks field by field); the
  Google Play build binds `NoUpdateNotices`, because Play updates what it
  distributes. A build of no release (0.0.0, built from a tree without a
  release tag) is never offered an update (`currentVersionOf`).
- Settings' UPDATES section and the main menu's update notice show only
  where `UpdateNotices.supported` says so, the GitHub build. UPDATES holds
  the switch for automatic checks, a card as crash reports' is, and a card
  whose words follow the check (`updateStatusLine`): it checks again, or
  opens the release on offer. The notice (`view_update_pill.xml`, drawn by
  `UpdatePill` from `updatePillCopy`) shows while a newer release is on
  offer, over the support reminder, with Skip this version (left out for
  a required update) and Download; `MainMenuComposer` joins the status
  with the menu's other inputs. Download opens the release through
  `openUpdate`: a TV shows the QR code of the newest release's page
  (github.com/TinkerNorth/northern-reel-android/releases/latest), a phone opens
  the release itself.
- `openLink` (`ui/common/QrDialog.kt`) opens a web page the way the device
  can: a TV shows the page's QR code (`QrCodeView`: black on white, a
  four-module quiet zone, the short address under it) and never starts a
  browser, which Android TV's app quality guidelines forbid, while a phone
  opens its browser and falls back to the code. `qrModulesOf` reads every
  code back with a scanner's decoder before it is drawn and moves to the
  next mask when the encoder's best-scoring one leaves the code
  unreadable.
- `ChoiceChipGroup` is a row of chips the D-pad enters on its chosen
  chip; `actAsSwitchFor` makes a card the control for the switch it
  shows.
- `LicensesActivity` lists the bundled fonts, music and model, then the
  build's libraries from `assets/licenses/licenses.json`, with licence
  names and addresses as plain text. `LicenseTextActivity` shows a
  bundled licence text in blocks the D-pad scrolls. Each flavor's list is
  written by the build's `generateLicenseManifests` from that flavor's
  release runtime classpath, walking up parent POMs for a licence a POM
  does not state itself, and `checkLicenseManifests`
  (`scripts/ci_local.sh`) fails while a committed list no longer matches
  the dependencies.

### Support

- Each build brings its own `ui/donate/DonateActivity`, under the one
  class name the shared navigation graph opens, because how a tip is left
  depends on where the app came from. Both start with why support matters
  (`donate_hero.xml`, `donate_why.xml` and the thanks, shared from
  `src/main`); on a TV that text sits beside the ways to leave a tip, in a
  card `scrollsTextWithDpad` lets the remote scroll.
- The Google Play build (`src/play`) is Dish's tip jar. `TipJarSource`
  talks to Play only once the Support screen opens: it lists the six
  tips and the monthly plans from `TipCatalog` through
  `PlayBillingGateway` (one product details query per product type, since
  Play refuses a query that mixes them), consumes every tip so it can be
  given again, acknowledges the monthly plan within Play's three days,
  and settles what an interrupted purchase left behind on every visit.
  `SupporterPlanStore` remembers which base plan a purchase token bought,
  since Play reports only the product, and publishes whether a plan is
  active. `DonateViewModel` keeps what Play last said about a purchase,
  and `donateStatusOf` says it on the screen's status line.
- The GitHub build (`src/github`) lists Dish's three ways to leave a tip,
  GitHub Sponsors (recommended, and the main button), Ko-fi and Buy Me a
  Coffee, each opened through `openLink`: a QR code on a TV, the browser
  on a phone. On a TV the page that lists them all,
  `tinkernorth.com/donate`, stands at the top as a QR code beside the main
  button, which has the focus.
- The support reminder is Dish's pill as a row with two buttons, Not now
  and Support (`view_donate_pill.xml`, drawn by `DonatePill`). Dish's
  rule decides whether it shows (`donatePillShown`): always, unless the
  host said Not now within the last day (`DonatePillStore`, under Dish's
  backed-up key) or holds a monthly support plan (`SupporterStatus`: the
  Google Play build's `PlaySupporterStatus`, which asks Google Play again
  once per launch on a device that last saw a plan; the GitHub build's
  `NoSupporterStatus`). `MainMenuComposer` joins its inputs, and the menu
  weighs them against the wall clock as it is made, as Dish's screens do
  when they attach the pill; the end screen does the same. The player
  never shows it (`DonatePillPlacementTest`).
- Google Play's Payments policy forbids a Play-distributed app to point
  anywhere else to pay, so every external way to leave a tip lives in
  `src/github`; `PaymentRailGuardTest` fails the build if one reaches
  `src/main` or `src/play`. `play/products.json` is the catalog
  `scripts/play_products.py` creates in Play Console, and `TipCatalogTest`
  pins the app's product ids to it; `play/BILLING.md` is the operator's
  side.

## The session lifecycle

The slideshow is one pure reducer, `reduce` in `core/slideshow`
(`SlideshowMachine.kt` for the session's life, `SlideshowTiming.kt` for
the clock, `SlideshowMoves.kt` for the host stepping through slides), and
`SessionCoordinator` runs the effects it returns, in the order it returns
them: the music, the tick timer, the slide on screen, decoding ahead, the
snapshot on disk, deleting the session.

| Phase | Event | Next phase |
|---|---|---|
| Preparing | Prepared: a pack is ready | Ready |
| Preparing | Restore: a kept session is read back | Paused, or Ready or Finished if it stood there |
| Ready | Start, or a timed show becomes visible | Playing |
| Ready, Playing or Paused | The chosen movie time arrives | Finished |
| Playing | Pause, the screen going out of sight, the audio lost | Paused |
| Paused | Resume | Playing |
| Playing or Paused | The last slide runs out, or Next on it, with the end screen on | Finished |
| Ready, Playing, Paused or Finished | Start over | Playing, from the first slide |
| Any | Stop | Stopped |

- **Preparing**: nothing to show yet, while a pack is prepared or a kept
  session is read back. A pack prepared makes the session **Ready**: the
  ready card waits for Start for an untimed session. A timed show starts
  as soon as it is ready and visible.
- **Playing**: one tick timer per slide end moves the show on. Next and
  Previous start their slide from the top and keep playing. Pause, the
  player screen going out of sight (Home or another app, not a turned
  screen) and losing the audio to another app or the assistant all make
  it **Paused**, which banks the time spent in the slide; Resume plays on
  from there, and Next and Previous move a paused show without starting
  it.
- **Finished**: the last slide ran out, or Next was pressed on it, while
  Settings say "Show the end screen": the music stops and the end screen
  takes over. With "Start over" the show goes back to its first slide
  instead, with the music from the top. A movie start time takes
  precedence over both end settings, including while paused.
- **Stopped**: Stop (on the main menu, in the leave dialog, or the end
  screen's Main menu) deletes the session's folder and its snapshot, and
  every later event is ignored.

Every change of where the show stands writes the snapshot: a slide
starting, a pause, a resume, the end. A session read back after the
process was gone (`restoreIfNeeded`, or Resume and Start over on the main
menu) comes back paused at the slide and the time its snapshot holds; one
that was still on the ready card comes back there, and a finished one on
its end screen. A snapshot that cannot be read back is dropped with its
folder.

Starting another pack pauses the session on the go and prepares the new
one into a new folder. Only when the new session's snapshot is on the
disk is the old one's folder deleted, so a crash in between leaves one
session or the other, never neither. A preparation cancelled or failed
leaves the old session as it was.

## The preparation pipeline

For a timed show, saved questions or the included pack can start the
session immediately. On a first download, preparation saves the validated
questions and a basic asset index before handing the session to the
player. The active session can then gain optional media in the
background. Cancelling that work leaves the questions playable. The full
preparation pipeline also serves untimed sessions:

1. **Fetch the pack** through `DocumentGateway` (one retry after 2
   seconds for a failure that may pass). A server on the local network is
   asked nothing until the app holds the local network permission where
   Android enforces it.
2. **Read it** with `parsePack`: questions skipped, fields defaulted, text
   shortened, as `docs/api.md` says. If the response fails, a readable saved
   copy of that pack can play. Without one, the player gives the reason
   and offers Retry. Too little room to save the questions also stops
   preparation.
3. **Choose the theme and the music**: the pack's, else its catalog
   entry's, else the catalog's default, each looked up among the
   catalog's definitions and then the built-in ids (`ThemeAndMusic.kt`);
   the bundled theme and track when none is known. An app theme picked in
   Settings wins over the pack's when the slides are drawn.
4. **Check for room**: every file the pack uses (`mediaOf`) counted at its
   size limit, up to the pack's 250 MB, plus 50 MB to spare.
5. **Make the session folder**, named by a random id, and write
   `pack.json` exactly as downloaded.
6. **Download every file**, three at a time, each capped at its kind's
   limit and at what is left of the pack's 250 MB (`DownloadBudget`). A
   file is kept only when its first bytes are a format its use takes, and
   is named by the SHA-256 of its URL with the extension the bytes show; a
   file that fails counts as missing and degrades its slide.
7. **Make the portraits**: `PortraitMaker` gives each mystery star the
   first way down the contract's order that its pictures allow, cutting
   the person out on the device (`LiteRtSegmentationGateway`) when only an
   ordinary photo arrived, and the placeholder when nothing works.
8. **Check the emoji** that will show as text against the device's fonts
   (`GlyphChecker`), and note the questions whose emoji an older TV would
   draw as boxes.
9. **Write `assets.json`**: the pack's final URL, the theme and the music
   chosen, the files kept, the portraits, the emoji without glyphs and the
   degrade report the Ready line is made from.

The coordinator then adopts the session (the section above). The stages
(`FetchingPack`, `Downloading`, `CuttingOut`, `Finishing`, `Done`) and
their counts live in `PreparationCoordinator.progress`, so a screen made
again shows them at once. A preparation can be cancelled between any two
steps. A download in progress is interrupted and a cut-out finishes its
current model run. An unadopted working folder is deleted. An adopted
timed show keeps its last complete manifest.

## Timing rules

- **Slide timing and movie time.** The monotonic clock measures time spent
  on each slide. A timed show also stores the chosen movie time as an
  instant. It stops at that time while running and checks for expiry
  when restored. A pause preserves both the place and the original end
  time.
- **Question order.** A timed show draws pairs as needed. Within a round
  each question appears once. The selection survives previous/next and a
  process restart. When the last pair would overrun the movie, the
  player shortens the question and answer in proportion to their normal
  durations. Untimed sessions follow the pack's authored order.
- **Two slides per question.** Each question shows a question slide, then
  an answer slide. Each lasts the host's *Seconds per slide* when one is
  chosen (15, 20, 30, 45 or 60), else the question's own `questionSeconds`
  or `answerSeconds`, else the pack's, else 30 seconds, always within 5 to
  300 seconds (`timelineFor`).
- **Slides start on schedule.** Each slide starts at the previous slide's
  scheduled end, never at the moment the timer woke, so the lateness of
  a hundred ticks never adds up: a show of 120 slides of 30 seconds ends
  exactly an hour after it started, however late its ticks.
- **One timer.** A single delayed job waits for the current slide's end
  and is replaced by the next. A tick that wakes early only arms the timer
  again for the same end; one that wakes late walks on from the scheduled
  end to the slide that holds the present moment, at most once round the
  show.
- **Pauses bank time.** Pausing keeps the time spent in the slide, and
  resuming schedules only what is left of it. A change of *Seconds per
  slide* reaches a live show: it stays on its slide and keeps the time
  spent, up to the new length.
- **The countdown bar is arithmetic.** `progressAt(state, nowMs)` says how
  much of the slide has run, so `CountdownBarView` redraws only while the
  show plays, once a frame, or once a second when the device has
  animations turned off.
- **The music follows the show, not the clock.** It pauses and resumes
  with the show and plays from the top when the show starts over or loops.
  The player exists only while a player screen is started; leaving and
  coming back picks up where the music stood, while a session read back
  after the process was gone starts the track from the top.

## Threading

- **The main thread** draws every screen, and each screen collects its
  state only while it is started (`observeWhileStarted`). Media3's player
  lives on it too: `ExoMusicGateway` takes commands from any thread and
  applies them there.
- **The application scope** (`SupervisorJob`, `Dispatchers.Default`, an
  exception handler that logs) runs the long-lived work: the session
  coordinator's tick timer and its preparations, the catalog source, the
  composers and the update check.
- **The IO dispatcher** (`@IoDispatcher`) takes everything that blocks:
  every HTTP request, every session file and saved catalog, waiting for
  the session snapshot to reach the disk (`SessionStore.flush`), and
  decoding pictures and fonts. Classes that block say so (BLOCKS in their
  documentation) and are only called from it.
- **The segmentation thread** (`@SegmentationDispatcher`, one thread
  named `TriviaSegmentation`) runs the on-device segmentation model: the
  interpreter is not safe to share between threads, and one run at a time
  keeps memory bounded on a TV with little of it.
- **Locks, not threads, guard state.** `SessionCoordinator` takes every
  command under one lock, from any thread, and publishes its state as a
  `StateFlow`; `SessionStore` writes and publishes a snapshot together;
  `SessionFilesGateway` keeps a folder being prepared out of the startup
  sweep's reach.
- **At start**, `TriviaApplication` makes the crash reporting controller
  and the update notices on the IO dispatcher, since both read the
  preferences, and registers them with the process lifecycle on the main
  thread; the sweep of session folders runs on the IO dispatcher too.
  Debug builds turn on StrictMode, which logs disk and network access on
  the main thread.

## Storage

| What | Where | In backups |
|---|---|---|
| `user_preferences.xml`: the server address, the slideshow settings, the crash reports choice, when the support reminder was last put off, the GitHub build's update settings and the Google Play build's monthly plan | SharedPreferences | Yes, in cloud backup and device transfer |
| `session_store.xml`: the snapshot of the session on the go | SharedPreferences | No: the backup rules exclude it |
| `sessions/<session id>/`: `pack.json` as downloaded, `assets.json`, the media named by the SHA-256 of their URL, and the masks and cut-outs made for mystery stars (`<question id>.mask.png`, `<question id>.cutout.png`) | The no-backup files folder | Never |
| `catalog_cache/`: the last catalog each server sent that the app could read, for up to four servers | The no-backup files folder | Never |
| `saved_packs/`: recent questions and validated media, keyed by catalog and pack | The no-backup files folder | Never |
| `covers/`: the covers on the pack list | The cache folder, which Android may clear | Never |

- **Keys are a schema.** The preferences travel through backups to other
  versions of the app, so a key is never renamed without a migration, and
  the snapshot's fields are added, never renamed.
- **Whole or not at all.** A session file or a saved catalog is written to
  a partial file, synced to the disk and renamed over the old one; a
  download streams into `<file>.tmp` and is renamed only when it is
  complete. A file that is not whole is never read.
- **Swept at start.** Every session folder but the kept session's goes at
  every start, and so does every partial file left in that one.
- Each store reads its preferences once, when it is made, and keeps them
  as state. Nothing is written to shared or external storage.

## Activities and navigation

Trivia uses per-Activity navigation, wired through one `androidx.navigation`
graph at `res/navigation/nav_graph.xml`, in which every destination is an
activity. `TriviaNavigator` (`ui/common/`) is the only way from one screen
to another: a typed method per destination (`toPackList`, `toPlayer`,
`toEnd`, `toSettings`, `toLicenses`, `toLicenseText`, `toDonate`) that
drives `ActivityNavigator` directly, since a `NavController` would stack a
main menu under every screen opened from another activity. `toMainMenu`
clears every screen above the menu, so leaving a trivia never lands on the
pack list or stacks a second menu.

- `MainActivity` is the launcher screen for both launchers (phones' and
  the TV's Leanback launcher), with the splash screen.
- `PlayerActivity` is immersive and handles a turned phone or a changed
  screen size itself, so the slide and its overlays are only laid out
  again; every other screen is made again on a configuration change, and
  takes its state back from its ViewModel or the sources.
- `DonateActivity` has one class name and a class of its own in each
  flavor, so the shared graph opens whichever the build carries.
- `DebugLaunchActivity` exists in debug builds only: it sets the server
  and starts a pack from `adb` (see [`api/README.md`](../api/README.md)).
- Back goes through `onBackPressedDispatcher` everywhere: in the player it
  cancels a preparation or opens the leave dialog (`playerActionFor`), and
  on the end screen it returns to the main menu.

## Where Trivia departs from Dish

- Trivia also keeps session folders, recently played packs and server
  catalogs in the app's no-backup files directory. These files survive
  Android's routine cache cleanup.
- Dish passes a class's seams (its clock, its dispatcher) one parameter
  each. `PreparationCoordinator` and `SessionCoordinator` need more of
  them than detekt allows a constructor, so each takes its small ones as
  one object, `PreparationEnvironment` and `SessionEnvironment`.
- Dish's `*Copy` mappers each return a data class of string resource ids
  and arguments. Trivia's return one shared type, `UiText`
  (`ui/common/UiText.kt`), because the player's lines nest: parts joined
  by middle dots, a list inside a sentence. The screen resolves it with
  its own resources, and the tests resolve it against the strings files
  themselves, so they read the words the host reads.
- Dish's screens all lay out on the device's own scale. The slides do
  not: they are a fixed 960 by 540 dp artboard scaled to fit, so a slide
  looks the same on any TV and is letterboxed on a phone.
- Dish shows a dialog where an event asks for it. The player's leave
  dialog and the pack list's "Replace the trivia in progress?" are part of
  their screens' state instead, so a screen made again (a TV switching
  display modes) asks again rather than leaving the show paused, or the
  pack picked, with nothing on screen.
- Dish's ViewModels send one-off events through a `SharedFlow`. The pack
  list's pick and replace commands return whether they started a pack
  instead, so the screen opens the player in the same click, with no
  event to lose while it is stopped.
- Dish takes the focus away from a row that cannot be used. A pack that
  needs a newer version of the app keeps its focus on the pack list,
  without a click, so the remote can reach its card, read why it cannot be
  played and scroll past it; so does Settings' update card while automatic
  checks are off, whose line says so.
- Dish's Settings has no ViewModel. Trivia's SERVER section has one,
  because a connection check outlives the click that starts it: it waits
  for the server, and its answer has to go when the host picks another
  server.
- Dish's Support screen reports Google Play's answers in its notification
  banners. Trivia has none, so `DonateViewModel` keeps Play's last word and
  the screen shows it on a status line over the tips until something newer
  replaces it; the tip jar still hands each notice over once.
- Dish's support reminder is a floating pill with a small cross to dismiss
  it, which a remote's focus would rarely find. Trivia's is a row with
  two real buttons, Not now and Support, at the foot of the main menu's
  brand column on a TV and under its cards on a phone; it never takes a
  screen's first focus. Dish's pill reads the supporter flag straight
  from the preferences on each screen's creation; Trivia's menu follows
  `SupporterStatus` and `DonatePillStore` as flows, so the row also goes
  the moment a plan is bought.
- Dish's update notice is a floating pill picked as a whole, with a small
  cross to skip the version. Trivia's is a row with two real buttons, Skip
  this version and Download, over the support reminder, and never takes a
  screen's first focus. On a TV Download shows the QR code of the newest
  release's page, a short address that never changes, rather than the
  release's own.
- Dish's GitHub build opens each way to leave a tip in the browser, and has
  no QR code. Most TVs have no browser, so on a TV Trivia's shows the page
  that lists every way as a QR code with its short address, and each way
  opens as its own QR code.
- Dish's Support screen is one scrolling column. On a TV Trivia's has two:
  the ways to leave a tip, focused on the first, beside why support
  matters in a card the remote scrolls, so no text sits where the remote
  cannot reach it.
- Dish opens a link in the browser and warns when there is none. On a TV,
  where there usually is none and Android TV's app quality guidelines
  forbid starting one, Trivia shows the page's QR code instead, and a
  phone falls back to it.
- Dish's licences screen lists its libraries and opens a licence in the
  browser. Trivia's also credits the bundled fonts, music and model, and
  shows every licence's name and address as text, with the bundled
  licence texts on a screen of their own.
- Dish generates one licences list into `src/main` from the release
  classpath while it builds a release, which stopped working when its
  flavors arrived. Trivia commits one list per flavor, generated from
  that flavor's classpath when the dependencies change, and the local CI
  check fails until a stale list is generated again.
- Dish's crash reports switch takes the focus itself. Trivia's card does,
  with the brand focus treatment, and speaks to a screen reader as the
  switch.
- Dish builds its own native library from C++ with CMake, for
  `arm64-v8a` and `x86_64`. Trivia has no native code of its own, but its
  on-device segmentation runtime, LiteRT, arrives as prebuilt native
  libraries, so the app is built for `armeabi-v7a` too (many TVs run a
  32-bit userspace), keeps the runtime's classes whole under R8 (its
  native layer and its interpreter factory are reached by name), and
  leaves out the runtime's Google Play model delivery library and the JNI
  library of its newer API, which the classic interpreter never uses.
- Dish builds its release variants only when it publishes a release.
  Trivia's local gate (`scripts/ci_local.sh`) builds both flavors'
  release APKs on every run, minified exactly as shipped but unsigned,
  because R8 breaks code that is reached by name only when it runs on a
  device: the on-device segmentation runtime's native layer and
  kotlinx.serialization's serializers.
- Dish's `scripts/check-translations.py` compares only `values/strings.xml`
  with each language's copy. Trivia's reads the languages from
  `locales_config.xml` and compares every English strings file of
  `src/main` and both flavors with the same file in each language,
  plurals and placeholders included, and holds the Play listing's texts
  to the dash rule the strings follow. Dish runs it only in the
  pre-commit hook; Trivia's CI and `scripts/ci_local.sh` run it as well,
  so a commit made without the hook cannot land a broken translation.
