# Screenshot strategy

How the store screenshots under `metadata/android/<locale>/images/` are
made, what they show and how to make them again, so the set stays
reproducible across app changes, emulator images and new listing
languages.

Each of the five listing languages has eight TV and four phone-slot
captures. The `publish-play` job in `release.yml` uploads the committed
PNGs with the bundle on a version tag. Refresh the captures whenever the
screens they show change.

## Rules

- **TV first.** Northern Reel is made for Android TV and Google TV first,
  though phones and tablets install the same build
  (`android.software.leanback required="false"`). All captures come from a
  real Android TV 1080p system image (`1920x1080`, xhdpi, 960x540 dp).
- **The Google Play build.** Captures run the `play` flavor, the build
  Google Play distributes, which has no GitHub update notices.
- **Clean first-frame state.** Before capture, `onboarding_welcome_completed`
  and `onboarding_connections_notice_dismissed` are marked done and
  `donate_pill_dismissed_at` is set to the current time, so neither the
  support reminder nor onboarding nags obscure Home. The listing shows no
  tip screen.
- **Publicity-safe open-source artwork only.** Store screenshots use
  verified CC0 / Public domain / CC BY Wikimedia Commons nature and object
  photography from `northern-reel.tinkernorth.com`, Lucide corner emblems, SIL
  OFL fonts, and Orbit (the original fictional projector vector in
  `api/sample/v1/packs/space.json`) for the Mystery Star reveal. No real
  celebrity faces appear in store marketing screenshots.
- **Dark.** `scripts/check_capture_clean.py` refuses a capture with more
  than 10 percent near-white pixels, which catches stray Android system
  error dialogs.
- **No alpha.** Play accepts screenshots as 24-bit opaque PNG without
  alpha, and `check_play_metadata.py` refuses an alpha channel.

## Output layout

```
play/metadata/android/<locale>/images/
  tvScreenshots/       1920x1080, 8 per locale (24-bit opaque PNG)
  phoneScreenshots/    1920x1080, 4 per locale (16:9 24-bit opaque PNG for Play's required default slot)
```

Files are named `NN_snake_name.png`, and their sorted order is the order
Play shows. Tablet screenshots are optional and not captured.

## Screen catalogue

TV, `1920x1080`:

| # | File | Screen | State | What it sells |
|---|---|---|---|---|
| 1 | `01_home.png` | Home | *Start trivia* focused, 3 live photographic pack covers from `northern-reel.tinkernorth.com` | Calm Northern Reel TV home with real movie-night packs |
| 2 | `02_show_setup.png` | Show Setup | Duration chips, pack shelf, pre-show & theme toggles | One-screen session planning before movie night |
| 3 | `03_halloween_question.png` | Player | *Halloween movie night* multiple-choice question with photo medallion, Lucide emblems, Cinzel typography, countdown bar | Full themed movie-night presentation |
| 4 | `04_christmas_answer.png` | Player | *Christmas movie night* answer reveal with warm bokeh photo backdrop, green highlight, and Fun Fact card | Answer reveal, custom typography, and Fun Fact |
| 5 | `05_mystery_star_reveal.png` | Player | *Sample: space explorers* Mystery Star reveal featuring Orbit (original vector mascot) | Mystery Star round in a third pack theme, publicity-safe |
| 6 | `06_mixed_up_title.png` | Player | *Halloween movie night* Mixed-Up Title letter tiles on moonlit spotlight backdrop | Round variety beyond multiple choice |
| 7 | `07_connections.png` | Connections | Jellyfin, Plex, Emby, Kodi, Stremio, Local/USB & NAS, and `northern-reel.tinkernorth.com` | Optional automatic movie-night handoff |
| 8 | `08_settings.png` | Settings | Two-pane TV Settings with `https://northern-reel.tinkernorth.com (default)` | Server, playback, pre-show, 4K/HDR, and privacy controls |

Phone listing slot (`phoneScreenshots/`, which Play Console requires),
`1920x1080` 16:9, for now the TV captures:

| # | File | Source shot |
|---|---|---|
| 1 | `01_home.png` | Same as TV `01_home.png` |
| 2 | `02_halloween_question.png` | Same as TV `03_halloween_question.png` |
| 3 | `03_christmas_answer.png` | Same as TV `04_christmas_answer.png` |
| 4 | `04_connections.png` | Same as TV `07_connections.png` |

## Icon, feature graphic and TV banner

`scripts/render_brand_assets.py` draws them from the canonical
TinkerNorth wavy film-strip + compass Northern Reel master mark, alongside the
launcher icon and in-app 320x180 TV banner:

| File | Size | Notes |
|---|---|---|
| `images/icon/trivia-icon-512.png` | 512x512 | Alpha allowed |
| `images/featureGraphic/trivia-feature-graphic.png` | 1024x500 | No alpha |
| `images/tvBanner/trivia-tv-banner.png` | 1280x720 | No alpha; required for TV |

Their only words are "Northern Reel" and "TinkerNorth", so every locale
uses byte-identical copies.
