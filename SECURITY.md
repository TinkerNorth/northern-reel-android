# Security policy: Northern Reel

Northern Reel downloads trivia packs from a server the host of a movie
night chooses, and plays them. Its security posture is two things: what it
accepts from a server, which is nothing it has not checked against the
contract in [`docs/api.md`](docs/api.md), and the integrity of what
ships, which is built by CI from a public commit, scanned, signed and
traceable to the workflow that built it.

---

## Reporting a vulnerability

**Do not file a public issue for a suspected vulnerability.**

Use one of:

1. **GitHub private vulnerability reporting**: open the repository, click
   *Security → Report a vulnerability*. This is preferred because it
   creates a tracked advisory and a private discussion thread.
2. **Email**: `security@tinkernorth.com` (PGP key on request). Include the
   version (a release tag, or the version at the foot of the app's
   Settings, or a commit SHA), reproduction steps, and impact.

Please do not test exploits against servers you do not run. A server is a
folder of static files, so the sample server
(`python3 scripts/serve_sample_api.py`, see [`api/README.md`](api/README.md))
serves any document you want to try on your own machine, and debug builds
reach it at `http://127.0.0.1:8787`.

### Response SLA

| Severity | Triage acknowledgement | Initial assessment | Fix target |
|---|---|---|---|
| Critical (CVSS >= 9.0) | 1 business day | 3 business days | 14 days, coordinated disclosure |
| High (CVSS 7.0-8.9)    | 2 business days | 5 business days | 30 days |
| Medium / Low           | 5 business days | 10 business days | next minor release |

If we miss the SLA, you may publish 90 days after the original report
date regardless. We'd rather know than not know.

### Scope

In scope:

- The app in `app/`, both the GitHub build and the Google Play build,
  and above all what it does with what a server sends: documents,
  pictures, fonts and music. A server that can crash the app, make it use
  more memory or storage than the limits in `docs/api.md` allow, write
  outside a session's folder, or make it fetch a URL the contract does not
  allow is a vulnerability, whoever runs the server.
- The GitHub build's update check: the `latest.json` it reads and what it
  does with the answer.
- Release artifacts attached to GitHub Releases.
- The build and CI configuration in this repository: a compromised build
  is a compromised artifact.
- The default server, `https://northern-reel.tinkernorth.com`, as TinkerNorth
  runs it.

Out of scope:

- What a server you chose shows. The app plays the questions, pictures
  and music a server sends, within the contract's limits; a pack's content
  is its server's responsibility.
- Anything that needs the attacker to control the device already: root,
  `adb` access, or another app signed with the same key.
- Debug builds reaching `localhost` and `127.0.0.1` over plain `http`.
  That is how a development server on your computer is reached; release
  builds allow `https` only.
- `scripts/serve_sample_api.py` serving anything but your own machine. It
  is a development server for the sample, not a web server for the
  internet.
- Google Play's billing, Firebase Crashlytics, GitHub, and the pages the
  GitHub build links to for leaving a tip: report those to the service.

---

## Supported versions

| Version | Supported |
|---|---|
| The latest minor release | Yes |
| The minor release before it | High and critical fixes, for 90 days after the latest minor's release |
| Anything older | No: update |

Patch releases (`X.Y.Z+1`) are issued on demand for the latest minor.
Google Play updates the build it distributes. The GitHub build checks
GitHub for a newer release and says so on the main menu, and a release can
name the oldest version that may keep running without being told to
update (`packaging/update-policy.json`), which makes the notice one that
cannot be skipped.

---

## What the app defends against

The rules are in [`docs/api.md`](docs/api.md); this is the summary for a
reviewer.

- **Transport.** Release builds speak HTTPS only, checked against the
  system's certificate store
  (`app/src/main/res/xml/network_security_config.xml` denies cleartext).
  Debug builds add plain `http` to `localhost` and `127.0.0.1` and
  nothing else.
- **URLs.** A URL is used only if it is `https` (or `http` in a debug
  build), carries no user name or password and is at most 2048
  characters. The app follows at most 5 redirects, by hand, checking each
  target like the first and never going from `https` to `http`.
- **Sizes.** A document may be 2 MB, a picture 8 MB, a font 2 MB, a
  music track 25 MB, and everything one pack downloads 250 MB. A larger
  `Content-Length` is refused before a byte is read, and the cap holds as
  the body streams in. A picture over 4096 pixels on a side or 16 million
  pixels in all is refused before any of it is decoded, and JSON nested
  more than 1000 deep is not read.
- **Formats.** Pictures, fonts and music are recognised from their first
  bytes, never from `Content-Type`, and anything unrecognised counts as
  missing.
- **Files.** A pack's files live in a folder of their own under the app's
  no-backup storage, named by a random session id and by the SHA-256 of
  each file's URL, so no name a server sends reaches the file system.
  Every file is written whole or not at all, and leftovers are swept away
  at every start.
- **Components.** Of the app's own components, only the launcher activity
  is exported. There is no WebView. The launcher that sets a server and
  starts a pack from `adb` exists in debug builds only.
- **Updates and purchases.** The GitHub build never downloads or installs
  anything: its update notice opens the release page. A tip in the Google
  Play build unlocks nothing.

---

## How CI prevents vulnerable code from shipping

**On every pull request** (blocking):

- Action-pin lint requires external actions to use a 40-character commit
  SHA. The SLSA provenance generator requires a release tag for its
  reusable builder workflow. Its reference records the reviewed commit
  in a comment. When updating it, resolve the upstream tag to its commit
  and compare it with that recorded SHA before accepting the change.
- Allowlist expiry: `.security/allowlist.yaml` entries must be unexpired.
- Dependency review: GitHub's advisory database (pull requests only).
- OSV-Scanner: every library either build ships, by exact Maven
  coordinates, read from each flavor's licences list (which CI keeps in
  step with the dependencies).
- Gitleaks: secret scanning over the full history.
- CodeQL: `java-kotlin`, with the security-extended and
  security-and-quality query packs.
- The build itself: zero compiler and lint warnings, ktlint and detekt,
  the unit tests (the contract suites among them), and minified release
  builds of both flavors.

Dependabot opens weekly pull requests for the Gradle dependencies and the
GitHub Actions.

**On every tagged release** (also blocking):

- A rerun of the pull request gates against the tagged commit: the
  action-pin lint, the allowlist expiry check, OSV-Scanner, gitleaks and
  every check of the build. Dependency review compares a pull request
  with its base, and CodeQL analysed the same commit on its way to `main`.
- Changelog gate: a tag whose version has no section in `CHANGELOG.md`
  is refused, because that section is the release's notes.
- Required-secrets gate: a tag is refused when the Android signing
  keystore is missing. Manual runs of the workflow from a branch are dry
  runs: without the keystore they produce `-unsigned` artifacts for
  testing the pipeline, and they publish nothing.
- Artifact vulnerability scan: Anchore Grype over the APK, the AAB and
  every library they ship, failing on high and critical findings.
- SBOM generation: Syft, both SPDX-JSON and CycloneDX-JSON, listing every
  library the APK and the AAB ship.
- `SHA256SUMS` over every artifact, its signatures and the SBOMs.
- Cosign keyless signing: every artifact and `SHA256SUMS` get a `.sig`
  and a `.crt`, anchored in the Sigstore transparency log.
- SLSA L3 build provenance: `slsa-framework/slsa-github-generator` emits
  `northern-reel-android.intoto.jsonl`.
- The release is published as a draft and made public only once every
  file is attached, so the GitHub build's update check never sees a
  release that is half there.

The result: a known-vulnerable dependency, a missing signature, or a
tampered binary fails the release before any artifact lands on the GitHub
Release page.

---

## Verifying a release artifact (consumer recipe)

### 0) Prerequisites

```bash
# cosign 2.x
brew install cosign            # macOS
go install github.com/sigstore/cosign/v2/cmd/cosign@latest

# slsa-verifier (for the SLSA provenance step)
go install github.com/slsa-framework/slsa-verifier/v2/cli/slsa-verifier@latest
```

### 1) Download every file from the release

For tag `X.Y.Z`:

```bash
gh release download X.Y.Z -R TinkerNorth/northern-reel-android -D ./release
cd release
ls
```

You should see:

```
trivia-X.Y.Z.apk                       # the GitHub build, to sideload
trivia.apk                             # the same APK under a name that never changes
trivia-X.Y.Z.aab                       # the Google Play build
trivia-X.Y.Z-github-mapping.txt        # R8 mapping files, for stack traces
trivia-X.Y.Z-play-mapping.txt
latest.json                            # what the GitHub build's update check reads
SHA256SUMS
northern-reel-android.sbom.spdx.json
northern-reel-android.sbom.cdx.json
northern-reel-android.intoto.jsonl     # SLSA L3 provenance
*.sig, *.crt                           # a cosign signature and certificate per file
```

### 2) Verify the checksum bundle

```bash
sha256sum -c SHA256SUMS         # Linux / Windows
shasum -a 256 -c SHA256SUMS     # macOS
```

Every line must say `OK`. A failure here means a file was modified after
the release.

### 3) Verify that cosign signed `SHA256SUMS` from the right workflow

```bash
cosign verify-blob \
  --certificate SHA256SUMS.crt \
  --signature   SHA256SUMS.sig \
  --certificate-identity-regexp '^https://github\.com/TinkerNorth/northern-reel-android/\.github/workflows/release\.yml@refs/tags/v?[0-9].*$' \
  --certificate-oidc-issuer 'https://token.actions.githubusercontent.com' \
  SHA256SUMS
```

The output ends with `Verified OK`. The `--certificate-identity-regexp`
binds the signature to `release.yml` in `TinkerNorth/northern-reel-android`, run
for a tag: a match means the signature came from a tagged release run on
the public commit that produced these files. The Sigstore transparency log
(`https://search.sigstore.dev/`) carries the same record.

To verify each artifact on its own, not just `SHA256SUMS`:

```bash
for f in *.apk *.aab; do
  [ -f "$f" ] || continue
  cosign verify-blob \
    --certificate "$f.crt" \
    --signature   "$f.sig" \
    --certificate-identity-regexp '^https://github\.com/TinkerNorth/northern-reel-android/\.github/workflows/release\.yml@refs/tags/v?[0-9].*$' \
    --certificate-oidc-issuer 'https://token.actions.githubusercontent.com' \
    "$f"
done
```

### 4) Verify the SLSA L3 provenance

```bash
slsa-verifier verify-artifact \
  --provenance-path northern-reel-android.intoto.jsonl \
  --source-uri      github.com/TinkerNorth/northern-reel-android \
  --source-tag      X.Y.Z \
  trivia-X.Y.Z.apk
```

This proves the artifact was produced by a tagged run of `release.yml` on
this repository. The output ends with `PASSED: SLSA verification passed`.

### 5) Compare the SBOM with the last release (optional)

```bash
diff <(jq -S . prev-release/northern-reel-android.sbom.spdx.json) \
     <(jq -S . release/northern-reel-android.sbom.spdx.json) \
  | less
```

---

## Known gaps

- **`gradle/verification-metadata.xml` is not committed.** Gradle checks
  dependency checksums only when a contributor generates the file locally
  (see [`CONTRIBUTING.md`](CONTRIBUTING.md#running-security-checks-locally)).
- **Prebuilt native code is scanned by its coordinates only.** The
  on-device segmentation runtime, LiteRT, ships native libraries built by
  Google. OSV-Scanner and Grype match it by its Maven coordinates, and
  CodeQL analyses this repository's Kotlin, not prebuilt libraries.
- **No certificate pinning.** The app talks to whichever server the host
  enters, so it trusts the system's certificate store rather than a pinned
  key, the default server included.
