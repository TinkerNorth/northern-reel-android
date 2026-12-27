# Contributing to Trivia Android

Thanks for contributing to Trivia. This document captures the conventions
that are not obvious from reading the code: the style gates, the shape of
the code, how tests are written, and what CI enforces.

## Code of conduct

This project follows the [Contributor Covenant](CODE_OF_CONDUCT.md). By
participating, you agree to uphold it. Report unacceptable behaviour to
`security@tinkernorth.com`.

## Getting set up

```bash
# 1) Install an Android Studio that supports the AGP version pinned in
#    gradle/libs.versions.toml, and any JDK 17 or newer to start Gradle
#    (Gradle provisions the JDK 21 it builds with, as
#    gradle/gradle-daemon-jvm.properties says)
# 2) Open the project in Android Studio (Gradle sync downloads deps)
# 3) Point git at the in-tree pre-commit hook
scripts/setup-hooks.sh
```

The pre-commit hook needs only git and Python 3. It checks that every
staged Kotlin file starts with the licence header, and it runs
`scripts/check-translations.py` when a `strings*.xml` file, the language
list (`app/src/main/res/xml/locales_config.xml`) or a Play listing text is
staged. The script fails on a string or plural missing from the same
strings file of any language the list offers, in `src/main` and in each
flavor, on a translation that lost a placeholder, and on an em dash or a
spaced en dash in any string or in the listing. It skips formatting to
stay fast: CI runs `ktlintCheck`, `detekt` and lint, so anything that
slips locally fails the pull request.

`scripts/check_trivia_server.py`, `scripts/serve_sample_api.py` and
`scripts/check-translations.py` need Python 3.10 or newer and nothing
else. For local work, you can leave out `app/google-services.json`. The
Firebase SDK then stays unconfigured and sends no crash reports or session
diagnostics. See `app/google-services.json.template` to configure it.

To try the app against a server on your computer, serve the sample with
`scripts/serve_sample_api.py` and follow [`api/README.md`](api/README.md):
debug builds reach `http://127.0.0.1:8787` through
`adb reverse tcp:8787 tcp:8787`, and they can start a pack straight from
`adb`.

## Licence headers

Every Kotlin file, in every source set (main, flavors and tests), starts
with these two lines, then a blank line, then its `package` line:

```
// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.
```

`LicenseHeaderTest` fails the build on a file without them, and the
pre-commit hook stops a commit that would add one. XML, Gradle scripts and
Markdown carry no header.

Don't introduce code under a different licence: the app is
LGPL-3.0-or-later end to end (`LICENSE`, `COPYING.GPL3`, source headers).
The content API is the one exception, on purpose: `docs/api.md` and the
documents under `api/` are dedicated to the public domain under CC0 1.0
(see [`api/README.md`](api/README.md)), so anyone can build a server.

## Style

`ktlint` and `detekt` are authoritative for layout; `./gradlew
ktlintFormat` fixes what ktlint can. This section is about what a
formatter cannot check.

### Zero warnings

Every Kotlin compiler warning and every lint warning fails the build
(`allWarningsAsErrors`, lint `warningsAsErrors` in `app/build.gradle.kts`),
and a ktlint or detekt finding fails CI. A warning is fixed at its cause,
never suppressed: no new `@Suppress`, `@SuppressLint`, lint baseline or
detekt baseline. The three lint checks that only report a newer release
of a dependency are informational, because Dependabot owns upgrades.

The one exception is a warning whose right fix is out of this code's
reach: a deprecated framework call that is the only one on the older
Android versions the app still supports (the fix is a minSdk bump), the
one place the HTTP client catches every exception so that no request
throws, a lint layout check whose suggested form cannot do what the
layout does (`UseCompoundDrawables` where the icon is drawn larger than
its artwork), or `DiscouragedApi` on each activity's landscape
orientation, whose suggested form, a screen that adapts to portrait, is a
redesign of every TV layout. There the suppression sits on the one
function, class, view or activity that needs it, under a comment that
says why: a `Marker:` comment in Kotlin, a `tools:ignore reason:` comment
in a layout or the manifest. The suppressed call is made nowhere else.

### Shape of the code

These rules are enforced in review, not by a gate. They come from the
Parchment library by way of Dish, TinkerNorth's other Android app, and
are adapted where Kotlin or Android make the literal form worse than the
thing it is meant to achieve. They apply to app and test code alike.

- **As immutable and as static as possible.** `val` over `var`; `const
  val` for a compile-time literal; `private` unless something outside
  needs it. A value that never changes is a named constant, never a
  literal in the middle of a function: the content limits, for one, all
  live in `core/net/Limits.kt`. A type that holds no state is a set of
  functions, not a class. Where a caller needs it as a value of an
  interface, it is a class constructed where it is needed (the Google
  Play build's `NoUpdateNotices`, the GitHub build's `NoSupporterStatus`).

- **Split values into simple, named steps.** One operation per line, with
  the result in a named `val` that says what it is, even when that reads
  longer (`needsLocalNetworkPermission`):

  ```kotlin
  val host = hostOf(splitUriReference(url).authority.orEmpty()) ?: return false
  val name = host.lowercase().removeSuffix(".")
  val isThisDevice = isLoopbackName(name) || addressScopeOf(name) == AddressScope.Loopback
  return isLocalNetworkHost(name) && !isThisDevice
  ```

  The names are the documentation, the debugger can show each value, and
  a test can pin each step.

- **One function, one flow.** When a function would hold two algorithms
  chosen by a condition, the condition dispatches to two named things that
  each do one thing, and the dispatcher does nothing else. In Kotlin that
  is usually a sealed type and an exhaustive `when`: `reduce` in
  `core/slideshow/SlideshowMachine.kt` hands each `SlideshowEvent` to a
  named transition, so the compiler checks that every event is handled. A
  guard clause is not an algorithm: do not invent indirection where there
  is only one flow.

- **A callback with a body gets a name.** A lambda is fine as a
  one-expression forward, and fine as an argument to an `inline` stdlib or
  coroutines function (`map`, `filter`, `let`, `update`), where the
  compiler inlines the body and there is no object to name. A lambda that
  carries an algorithm becomes a named function, so it can be found, read
  and tested on its own. A callback that is *stored* rather than called
  at once prefers a function reference:

  ```kotlin
  music.setFocusLossListener(::onFocusLost)
  ```

  `launch`, `async`, `withContext`, `apply`, `run` and `flow` take
  *receiver* function types, which the language does not allow as a
  supertype, so for those there is no named form to prefer.

- **No singletons.** A stateless helper is a top-level `internal fun` in
  the file that owns it, and a function that belongs with a class is a
  top-level function beside it (`parseAppVersion`, not
  `AppVersion.parse`). An `object` is justified only where something
  genuinely requires one:

  - a framework that demands it: a Hilt `@Module` of `@Provides`
    functions (`AppModule`), which Dagger reaches through its instance,
  - a sealed-hierarchy case with no payload (the `data object`s of
    `PreparationFailure`, `SlideshowEffect` and the like),
  - a namespace of named constants that the call site reads better for
    (`LicenseAssets`, a class's `companion object` of `const val`s),
  - a list's `DiffUtil.ItemCallback`, which holds no state and is private
    to the file of the one list that compares its rows (`SamePack`,
    `SameRow`, `SameBlock`).

  Hilt `@Singleton` bindings are a different thing and are fine: they are
  graph-scoped, injected, and replaceable in a test.

- **Member naming.** Kotlin properties carry no prefix. A private mutable
  flow and the read-only view it backs take two plain names (`uiState`
  behind `state` in `SessionCoordinator`).

- **Prefer a test to a comment.** Behaviour that needs explaining gets a
  test named for the behaviour. A comment is the last resort for a
  constraint that genuinely cannot be tested (a platform quirk, a
  build-tool limitation, a lock order), states why in one or two lines,
  and never narrates what the next line does. Before writing a comment,
  ask whether a test could pin the behaviour instead; then write the test.

  Exempt, because the constraint is untestable by construction: the usage
  headers in `scripts/`, and `app/proguard-rules.pro`, where a keep rule's
  comment explains what would otherwise be shrunk away.

### Kotlin

- Four-space indent and lines of at most 140 columns (detekt's
  `MaxLineLength`).
- Screens with reactive state or a multi-step flow get a ViewModel that
  exposes one immutable UI state as a `StateFlow` (`MainMenuViewModel`,
  `PlayerViewModel`); a static screen may render directly. Derivation
  lives in composers, ViewModels and pure mappers, never in an Activity.
- Coroutines for asynchronous work, `kotlinx.serialization` for JSON, Hilt
  for dependency injection. Blocking work runs on the `@IoDispatcher`;
  on-device segmentation has a thread of its own
  (`@SegmentationDispatcher`).
- All in-app navigation goes through `TriviaNavigator`; a raw `Intent` is
  for external targets only, and only `ui/common/ExternalLinks.kt` builds
  a browser intent (`ExternalLinkGuardTest`). Most TVs have no browser,
  and Android TV's app quality guidelines forbid starting one, so a web
  page opens through `openLink` (`ui/common/QrDialog.kt`), which on a TV
  only shows its QR code.
- Views are defined in layout XML and inflated; no programmatic View
  construction. Every screen extends `BaseScreenActivity` (the scaffold,
  its insets and the TV safe margins) or, for the player,
  `BaseImmersiveActivity`; `ActivityBaseClassTest` checks every activity
  in every manifest.
- Pure decision and mapping logic belongs in a reducer or a mapper, not
  in a coordinator. [`docs/architecture.md`](docs/architecture.md) defines
  both and says where the line is.

### Resources (XML)

- No magic dimensions. A size is a `@dimen`, a colour a `@color`, a
  string a `@string`. A literal `16dp` in a layout is the same defect as
  a literal in the middle of a function.
- Tokens come in two tiers: primitives (`colors_primitives.xml`,
  `dimens_primitives.xml`) and the semantic tokens layouts use, and text
  takes one of the closed set of `TextAppearance.Trivia.*` styles.
  [`docs/design-system.md`](docs/design-system.md) has every token and
  the rules for adding one.
- Resource invariants that matter are checked, not commented:
  `LayoutResourceRulesTest` fails on a layout that carries a raw size, a
  literal word, an inline font or colour, or a primitive token;
  `DesignTokenRulesTest` holds the 14sp type floor, the closed
  `TextAppearance` set and the two colour tiers; and lint fails the build
  on a string missing from any shipped locale (`MissingTranslation` is an
  error; the pre-commit hook and CI run the same check through
  `scripts/check-translations.py`).
- Strings follow the writing rules in
  [`docs/design-system.md`](docs/design-system.md#writing-rules-tinkernorth):
  sentence case, "…" rather than three full stops, no em dashes and no
  spaced en dashes, and "TinkerNorth" as one word in a string marked
  `translatable="false"`. Copy about supporting the project speaks of
  support and tips: "Support", "Leave a tip", "monthly supporter".
- The launcher icon, the TV banner and the Play graphics come from
  `scripts/render_brand_assets.py`. Don't edit them by hand: change the
  script and run it again.

### Server content

Everything a server sends is untrusted, and the app reads it in one way
only:

- bytes come in through `TriviaHttpClient`, which checks every URL and
  redirect and caps each body as it streams;
- documents are read by the parser in `core/content` (`parseCatalog`,
  `parsePack`), which rejects, skips and repairs as
  [`docs/api.md`](docs/api.md) says;
- pictures are decoded through `BitmapLoader`, which refuses a picture
  over the pixel limits before decoding any of it, and fonts and music are
  recognised by their first bytes (`core/media/MediaSniffing.kt`) before
  anything opens them.

A new limit goes into `core/net/Limits.kt` and `docs/api.md` in the same
change.

## Tests

- `app/src/test`: JVM unit tests. No Robolectric and no Hilt in this
  source set. If a test seems to need either, the logic under test is in
  the wrong place: lift it into a reducer, a mapper or a top-level
  function first. `app/src/testGithub` and `app/src/testPlay` hold the
  tests of each flavor's own code, under the same rules.
- `app/src/androidTest`: instrumented tests for what genuinely needs a
  device: the `integration` package (the HTTP client, a session's media
  and on-device segmentation, run on Android itself) and a focus walk per
  screen, which presses the D-pad from the first focus and checks that
  the focus never gets lost. `app/src/androidTestPlay` holds the Google
  Play build's own (its Support screen); `scripts/ci_local.sh` runs them
  after the shared ones.

### Test-driven, every flow

- **Write the test first and watch it fail.** A fix starts with a test
  that reproduces the bug on the current code; a feature starts with a
  test that describes the behaviour. Red, then green. Say in the pull
  request which tests failed before the change; a test that never failed
  has not proven anything.

- **Cover every flow, not every line.** Line coverage is not the target.
  Each branch of each new condition, each early return, each end of a
  clamp or a loop, and each state a machine can be in when the new code
  runs gets its own case, named for the behaviour
  (`` `a late tick moves on from the scheduled end, not from when it woke` ``).
  If a branch has no test, either it is dead and goes, or it needs one.

- **Assume nothing; validate with a test.** A claim about how the
  framework behaves (what Android's `HttpURLConnection` does with a
  refused cleartext request, what a TV's launcher does with a second
  launch intent) is confirmed by a test or a throwaway probe, never by
  reading a comment or a doc. Keep the test if it pins a dependency;
  delete it if it was only a probe.

- **Test at the level where the behaviour lives.** Decisions in the
  reducer's test, derivation in the mapper's test, transport rules in the
  HTTP client's tests against an in-process server, and anything that
  genuinely needs the framework in `androidTest`. A test that reaches two
  layers down is testing the wrong thing.

- **Tests follow the same shape rules as the code.** Named functions
  instead of lambdas carrying algorithms, `val` locals, one asserted step
  at a time, and a named constant wherever a magic literal would need
  explaining.

## Changing the API contract

The contract between the app and any server is
[`docs/api.md`](docs/api.md). Four more things state it: the JSON Schemas
in `api/schema/` (and `api/openapi.yaml`, which refers to them), the
fixtures in `api/fixtures/` with the outcome
`api/fixtures/expected.json` records for each, the app's parser in
`core/content`, and the checker's own copy of the rules in
`scripts/check_trivia_server.py`. A change to one is a change to all of
them, in the same pull request, and four suites hold them together:

- **A, the schemas** (`ApiSchemaFixturesTest`): every fixture and every
  document of the sample server in `api/sample/` is validated against
  `api/schema/`, and the verdict must be the one `expected.json` records.
- **B, the parser** (`ApiFixtureParityTest`): the same files go through
  the app's parser and must come out exactly as `expected.json` says.
  `python3 scripts/check_trivia_server.py --fixtures` replays them through
  the checker, so the app and the checker cannot drift apart.
- **C, the field names** (`DtoSchemaDescriptorTest`): each DTO in
  `core/model` declares the same fields as its schema object, in both
  directions.
- **D, the transport** (the `TriviaHttpClient*Test` suites,
  `DocumentGatewayTest` and `HttpCatalogGatewayTest`): the HTTP client
  against an in-process server, for statuses, redirects, size caps,
  `304`s and timeouts.

Within version 1 a change may only add: an optional field, a question
type, a `round` value. Anything else is a breaking change, which ships as
a new `/v2/` tree ([`docs/api.md`](docs/api.md#versioning)).
[`api/README.md`](api/README.md#fixtures) says how to add a fixture, and
[`docs/contract.md`](docs/contract.md) maps every concept of the contract
to the Kotlin file that implements it.

## Branching and pull requests

- All changes land on `main` through a pull request: no direct pushes.
- Use the pull request template (`.github/pull_request_template.md`) to
  describe the change and the manual checks you ran: an Android TV device
  or emulator driven with the D-pad only, and a phone.
- Pull requests are squash-merged, so the title becomes the commit
  subject: one plain English sentence in sentence case that says what
  users or callers now get, without a trailing full stop or a prefix such
  as `feat:` ("Load the trivia catalog from the configured server").
- Keep commits focused; squash noisy fixup commits before review.
- A change users will notice adds a bullet under `## [Unreleased]` in
  [`CHANGELOG.md`](CHANGELOG.md), written for them.

## What CI runs

`scripts/ci_local.sh` runs the gates of CI's build job against your tree,
in the same order, so run it before you push. `--no-instrumented` skips
the device tests, which otherwise run when a device or an emulator is
attached. Each device must report individual test cases. If Android
stops the runner under memory pressure, Gradle can produce an empty
report and still exit successfully.

1. `python3 scripts/check_trivia_server.py --fixtures`
2. `python3 scripts/check-translations.py`: the pre-commit hook's
   translation and dash check, run on every change, since a commit made
   without the hook skips it
3. `python3 scripts/check_play_metadata.py` checks the text, graphics and
   screenshots in every Play listing language
4. `./gradlew :app:ktlintCheck :app:detekt`
5. `./gradlew :app:checkLicenseManifests`
6. `./gradlew :app:lintGithubDebug :app:lintPlayDebug`
7. `./gradlew :app:testGithubDebugUnitTest :app:testPlayDebugUnitTest`
8. `./gradlew :app:assembleGithubDebug :app:assemblePlayDebug`
9. `./gradlew :app:assembleGithubRelease :app:assemblePlayRelease`:
   both release builds, minified exactly as shipped but unsigned, because
   R8 breaks code that is reached by name only when it runs
10. `python3 scripts/check_packaged_licenses.py` compares each release APK's
    offline notices with their canonical texts

On GitHub:

- `android-ci.yml`, `build` gate: runs the steps above in parallel across
  dedicated runners (`fast-checks`, per-flavor `lint` and `unit-tests`,
  `build-debug`, and per-flavor `build-release`) and aggregates them under
  the required `build` check, keeping the debug APKs and the lint and test
  reports as artifacts.
- `android-ci.yml`, `instrumented` job: the instrumented tests of the
  `integration` package on a phone emulator (caching the API 35 system
  image and AVD snapshot).
- `security.yml` (blocking): action-pin lint, vulnerability allowlist
  expiry, OSV-Scanner and a gitleaks secret scan over the full history;
  on a pull request also GitHub's dependency review.
- `codeql.yml`: CodeQL for `java-kotlin` (the security-extended and
  security-and-quality query packs) over a fresh, uncached Kotlin/Java
  compile of both flavors.
- `release.yml`, on a version tag: see [Releasing](#releasing).

If any blocking step fails, the pull request is blocked.

## Security

Report a vulnerability as [`SECURITY.md`](SECURITY.md) says, not in a
public issue.

### Adding a vulnerability allowlist entry

Open a pull request that adds an entry to `.security/allowlist.yaml` (the
schema is in the file). Required fields: `cve`, `reason`, `owner`,
`expires`. CI rejects the pull request if any field is missing or
`expires` is in the past.

### Running security checks locally

```bash
# Action-pin lint (CI allows local reusable workflows and the SLSA
# generator, which is referenced by its tag)
grep -REn '^\s*(- )?uses:' .github/workflows/ \
  | grep -vE '@[0-9a-f]{40}\b|uses: \./|slsa-github-generator/' \
  || echo "all pinned"

# Allowlist expiry
python3 - <<'PY'
import datetime, yaml, sys
data = yaml.safe_load(open('.security/allowlist.yaml').read()) or {}
for e in data.get('exceptions', []) or []:
    if datetime.date.fromisoformat(str(e['expires'])) < datetime.date.today():
        print('EXPIRED:', e); sys.exit(1)
PY

# OSV-Scanner 2, over the libraries both flavors ship (it reads Gradle
# lockfiles, not the version catalog)
python3 scripts/shipped_libraries_lockfile.py build/osv/gradle.lockfile
osv-scanner scan source --recursive --lockfile=build/osv/gradle.lockfile .

# Gitleaks
gitleaks detect --no-banner --redact --source .
```

`gradle/verification-metadata.xml` is not committed (it is in
`.gitignore`), and `scripts/ci_local.sh` builds with dependency
verification off. To review a dependency bump, generate the file on a
clean checkout before and after it and compare the two:

```bash
./gradlew --write-verification-metadata sha256 help
```

### Updating dependencies

- Each flavor's licences screen reads a committed list of the libraries
  it ships (`app/src/github/assets/licenses/licenses.json` and
  `app/src/play/assets/licenses/licenses.json`), and
  `checkLicenseManifests` fails while either no longer matches the
  dependencies. After any version bump, Dependabot's included, run
  `./gradlew :app:generateLicenseManifests` and commit both lists.
- A LiteRT bump needs more than the version: check that the
  `com.google.android.play:ai-delivery` exclusion still covers what the
  new release brings, that the merged manifest still has no
  `FOREGROUND_SERVICE` permission (`app/src/main/AndroidManifest.xml`
  removes the two that LiteRT asks for), that `liblitert_jni.so` is still
  left out of the APK, and that the R8 keep rule for `org.tensorflow.lite`
  in `app/proguard-rules.pro` still holds. Copy the new AAR's
  `THIRD_PARTY_NOTICE.txt` over
  `app/src/main/assets/licenses/litert/THIRD_PARTY_NOTICE.txt` (with LF
  line endings), and run the instrumented segmentation test on a device
  from a minified build.
- A Media3 bump: check that the merged manifest still has no `WAKE_LOCK`
  (`app/src/main/AndroidManifest.xml` removes the one ExoPlayer asks for)
  and that nothing gives the player a wake mode, which would need it; the
  player screen keeps the display on with a window flag instead.
- Firebase Analytics stays out of the app: it would add the advertising
  ID permission and analytics that [`PRIVACY.md`](PRIVACY.md) says the
  app does not have.

### Verifying a release artifact

Each GitHub Release ships the signed `trivia-X.Y.Z.apk` and
`trivia-X.Y.Z.aab`, a `.sig` and a `.crt` (cosign, keyless) for every
file, `SHA256SUMS`, the SPDX and CycloneDX SBOMs, and
`northern-reel-android.intoto.jsonl` (SLSA L3 provenance).

```bash
sha256sum -c SHA256SUMS

cosign verify-blob \
  --certificate SHA256SUMS.crt \
  --signature   SHA256SUMS.sig \
  --certificate-identity-regexp '^https://github\.com/TinkerNorth/northern-reel-android/\.github/workflows/release\.yml@refs/tags/v?[0-9].*$' \
  --certificate-oidc-issuer 'https://token.actions.githubusercontent.com' \
  SHA256SUMS

slsa-verifier verify-artifact \
  --provenance-path northern-reel-android.intoto.jsonl \
  --source-uri      github.com/TinkerNorth/northern-reel-android \
  --source-tag      X.Y.Z \
  trivia-X.Y.Z.apk
```

The full recipe is in [`SECURITY.md`](SECURITY.md).

## Releasing

A release is a version tag on `main`; `release.yml` does the rest.

1. Open a pull request titled "Stage the changelog as X.Y.Z and write the
   Play release notes". It changes only:
   - `CHANGELOG.md`: `## [Unreleased]` becomes `## [X.Y.Z] - YYYY-MM-DD`
     with a one-paragraph summary under it, and a link reference for
     `[X.Y.Z]` joins the others at the foot of the file;
   - the Google Play release notes, one
     `changelogs/<versionCode>.txt` per listing language under
     `play/metadata/`, at most 500 characters each, the first line
     "Trivia X.Y.Z: " and one sentence. The version code is
     `X * 10000 + Y * 100 + Z`, so 1.2.3 is 10203.
2. Once it is merged, tag the merge commit with the bare version and push
   the tag: `git tag X.Y.Z && git push origin X.Y.Z`. The tag is where the
   build reads its version from.
3. `release.yml` reruns the gates against the tag, builds and signs the
   GitHub APK and the Google Play AAB, scans them for known
   vulnerabilities, writes the SBOMs, signs every file with cosign, adds
   SLSA provenance and publishes the GitHub Release, with the version's
   section of `CHANGELOG.md` as its notes and the `latest.json` that the
   GitHub build's update check reads. When the Google Play credentials are
   set, it also uploads the AAB and the listing to the Google Play track
   that the `PLAY_TRACK` variable names. A tag whose version has no
   section in `CHANGELOG.md` fails before anything is built.

Running `release.yml` by hand on a tag repeats that release, and can pick
another Google Play track or the draft status Google Play requires while
the app itself is a draft. Running it on a branch is a dry run: it builds,
scans and signs as a tag would, keeps the results as workflow artifacts,
and publishes nothing.

`packaging/update-policy.json` names the oldest version the GitHub build
may keep running without being told to update. Raise it only for a
security fix or a contract break, in a reviewed commit of its own, and
never above the version being released.

## Reporting bugs

Use the issue templates under `.github/ISSUE_TEMPLATE/`. Include the
device (a TV box, a TV or a phone), its Android version, the app version
from the foot of Settings, whether you use the default server, and
`adb logcat` output covering the misbehaviour.
