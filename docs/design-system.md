# Trivia Android: design system

A rigid, two-tier token system plus a shared library of XML (`TextAppearance`,
`Widget`, theme and activity-extension) and Compose (`ui/theme/`, `ui/kit/`)
building blocks, tuned for a TV watched from across a room. Every UI attribute
that repeats in the app reaches its callsite through one of the names
enumerated below, with zero hardcoded colours in Compose and zero visual seam
between XML screens (Splash, Support, Licences) and Compose screens.

If a value is missing from this document, it is either deliberately one-off
(see "What's deliberately not in the design system") or new drift to clean up:
open the file it lives in, give it a name here, and route the callsite through
it.

The palette, geometry and component grammar follow TinkerNorth's unified Dish
and Satellite dark system: deep-space Midnight Navy grounds (`navy_900` to
`navy_650`), crisp paper-white inks (`paper_50`), calm signal cyan
(`signal_cyan_*`), Inter plus Roboto Mono typography, 1dp hairlines, graduated
corner radii, and a solid focus ring with zero ambient glows or decorative
bars.

---

## Token tiers

Two layers, every time:

1. **Primitives**: raw values (hex, dp, sp). They live in `*_primitives.xml`
   and are never referenced from layouts, drawables or Kotlin. The launcher
   icon's drawables (`ic_launcher_background.xml`, `ic_launcher_foreground.xml`)
   are the one exception, because an icon is artwork with its own palette.
2. **Semantic**: names by role (`colorPrimary`, `colorCardStroke`,
   `spacing_md`, `corner_card`, `text_title`, `focus_ring_width`,
   `motion_duration_short`). The only names callsites use. Compose resolves
   every colour from `values/colors.xml` via `rememberTriviaColors()` using
   `colorResource(R.color.*)`.

Why the indirection: a redesign that wants `spacing_md` to be 12dp instead of
8dp repoints the semantic name at a different primitive without renaming a
single callsite. Primitives are value-encoded (`size_8` is always 8dp,
`text_18` always 18sp), so a grep for the literal number still finds the token.

`LayoutResourceRulesTest` keeps primitives out of layouts, and
`DesignTokenRulesTest` keeps every semantic colour pointing at a primitive.

---

## Choosing a show

The home screen invites the host to choose a movie or trivia pack. The picker
keeps the included pack in reach while the catalog loads, and distinguishes a
saved list from a saved, playable pack. Use text as well as colour for source,
availability and retry. A background refresh keeps the host's selection and
D-pad focus.

After a pack is chosen, the time picker uses the device's clock format and
shows today or tomorrow alongside the start action. The player uses this same
local time on pause. The end screen gives focus to the primary action when it
is time for the movie.

## Tokens

### Colours

**Dark only.** The chrome has one palette, the dark one, in
`values/colors.xml`. There is no `values-night/` copy and no light chrome
palette. The system draws the starting window (the splash) from the device's
own configuration before any app code runs, and most TVs report "not night",
so a light palette in `values/` would flash a light splash into a dark room
before every movie night. `TriviaApplication` still pins
`AppCompatDelegate.MODE_NIGHT_YES`, which keeps the DayNight parent theme on
its dark base. There is no Appearance setting either: dark is TinkerNorth's
default, and Google's TV guidance is to build from dark themes.

**Slides are not chrome.** Slides take their colours from a slide theme (the
server's theme JSON, or the bundled TinkerNorth themes), not from these
resources, so a downloaded theme can restyle the slides without touching
menus, settings or dialogs.

| File | Role |
|---|---|
| `values/colors_primitives.xml` | the raw Dish / Satellite / TinkerNorth palette (`navy_*`, `paper_*`, `slate_*`, `signal_cyan_*`, status and `tn_*`) |
| `values/colors.xml` | semantic roles mapped strictly to primitives (dark only) |
| `values/colors_state.xml` | index of the state-list selectors in `res/color/` |
| `ui/theme/CinemaTheme.kt` | `rememberTriviaColors()` reading every Compose slot from `R.color.*` |

**Primitives.**

| Primitive | Hex | Use |
|---|---|---|
| `navy_900` | `#FF060818` | ground, window background, splash, ink on cyan and status fills |
| `navy_850` | `#FF080C1E` | lowest raised surface container (`colorSurfaceContainerLow`) |
| `navy_800` | `#FF0C1027` | default card, row and panel surface (`colorSurface`) |
| `navy_750` | `#FF0F1530` | high surface container (`colorSurfaceContainerHigh`) |
| `navy_700` | `#FF131A3A` | focused card lift, elevated panels, text field fill (`colorSurfaceDim`) |
| `navy_650` | `#FF1B244B` | raised container, quiet structural dividers (`colorOutlineVariant`) |
| `paper_50` | `#FFE6ECFF` | primary text ink, inverse surface, text on dark containers and support fill |
| `paper_50_a12` | `#1FE6ECFF` | disabled button and track fills (`12%` `paper_50`) |
| `slate_300` | `#FF93A0C8` | secondary and muted body copy, eyebrows (`colorMuted`) |
| `slate_550` | `#FF6C7799` | disabled ink and strong `>= 3:1` control boundaries (`colorOutlineStrong`) |
| `signal_cyan_400` | `#FF8FCFE3` | muted brand glyph tint (`colorBrandGlyph`) |
| `signal_cyan_500` | `#FF4FE3FF` | primary signal accent, focused primary buttons, focus ring (`colorFocus`) |
| `signal_cyan_700` | `#FF2C93AD` | resting primary button fill (`colorPrimaryDark`), secondary accent |
| `signal_cyan_900` | `#FF0C3D48` | primary container (`colorPrimaryContainer`) |
| `signal_cyan_100` | `#0F4FE3FF` | `6%` cyan container for `40dp` `TvLeadingIconTile` (`colorIconContainerFill`) |
| `signal_cyan_200` | `#1F4FE3FF` | `12%` cyan `1dp` card and panel hairline (`colorCardStroke`, `colorSurfaceStroke`) |
| `signal_cyan_250` | `#244FE3FF` | `14%` cyan tonal button and selected fill (`colorPrimaryFill`) |
| `signal_cyan_300` | `#2E4FE3FF` | `18%` cyan control outline (`colorOutline`) |
| `teal_600` | `#FF0D748E` | inverse primary on light surfaces (`colorPrimaryInverse`) |
| `green_500` | `#FF22C55E` | success status ink and dots (`colorSuccess`) |
| `green_500_a16` | `#2922C55E` | `16%` success status chip fill (`colorSuccessFill`) |
| `amber_500` | `#FFF59E0B` | warning and tertiary accent (`colorWarning`, `colorTertiary`) |
| `amber_500_a16` | `#29F59E0B` | `16%` warning chip fill (`colorWarningFill`) |
| `amber_900` | `#FF3D2606` | tertiary container (`colorTertiaryContainer`) |
| `red_400` | `#FFFF6B5C` | error ink, error borders and destructive text (`colorError`, `colorErrorText`) |
| `red_400_a16` | `#29FF6B5C` | `16%` error and destructive fill (`colorErrorFill`) |
| `red_900` | `#FF491614` | error container (`colorErrorContainer`) |
| `tn_red_support` | `#FFBF616A` | TinkerNorth support badge, dots and notice stroke (`colorSupport`) |
| `tn_red_fill` | `#FFAA4B54` | solid support button fill (`colorSupportFill`, 4.63:1 with `paper_50`) |
| `tn_red_text_dark` | `#FFE89BA3` | TinkerNorth support text at body size (`colorSupportText`) |
| `tn_logo` | `#FF8FCFE3` | TinkerNorth / Dish / Satellite master mark primary colour |
| `tn_logo_highlight` | `#FFCCE9F2` | master mark ice highlight (`#FFFFFF` at 55% over `tn_logo`) |
| `navy_900_a72` | `#B8060818` | `72%` navy fanart backdrop scrim (`colorBackdropScrim`) |
| `navy_900_a80` | `#CC060818` | `80%` navy modal and overlay scrim (`colorOverlayScrim`) |
| `black`, `white` | `#FF000000`, `#FFFFFFFF` | outside the palette, for QR codes only |

**Semantic tokens** (what XML layouts, styles and Compose `CinemaColors` reference).

| XML Token | Compose `CinemaColors` | Primitive | Role |
|---|---|---|---|
| `colorBackground` | `background` | `navy_900` | page and window background, splash |
| `colorSurface` | `surface` | `navy_800` | flat opaque cards, list rows, resting chips and panels |
| `colorSurfaceDim` | `surfaceDim` | `navy_700` | focused card lift, elevated panels, text field containers |
| `colorSurfaceBright` | `surfaceRaised` | `navy_650` | raised surface tier, unchecked switch track |
| `colorOnBackground` | `onBackground` | `paper_50` | text on the page ground |
| `colorOnSurface` | `onSurface` | `paper_50` | body text, dialog body, outlined button and chip labels |
| `colorOnSurfaceStrong` | `onSurfaceStrong` | `paper_50` | screen headlines, card titles, dialog titles |
| `colorMuted` | `muted` | `slate_300` | supporting copy, eyebrows, resting chevrons and placeholders |
| `colorDisabled` | `disabled` | `slate_550` | disabled text and icons |
| `colorDisabledFill` | `disabledFill` | `paper_50_a12` | disabled button and switch track containers |
| `colorPrimary` | `primary` | `signal_cyan_500` | focused primary CTA fill, tonal ink, checked switch track, active marks |
| `colorPrimaryDark` | `primaryDark` | `signal_cyan_700` | calm resting primary button and selected chip fill |
| `colorPrimaryFill` | `primaryFill` | `signal_cyan_250` | tonal buttons, selected card tint, cyan status chips |
| `colorOnPrimary` | `onPrimary` | `navy_900` | ink on `primary` and `primaryDark` fills |
| `colorBrandGlyph` | `brandGlyph` | `signal_cyan_400` | quiet brand lockup marks |
| `colorIconContainerFill` | `iconContainerFill` | `signal_cyan_100` | `40dp` `TvLeadingIconTile` fill |
| `colorFocus` | `focus` | `signal_cyan_500` | crisp `3dp` outer focus ring (zero blur/glow) |
| `colorCardStroke` / `colorSurfaceStroke` | `cardStroke` | `signal_cyan_200` | `1dp` calm hairline border on cards, rows and panels |
| `colorOutline` | `outline` | `signal_cyan_300` | `1dp` outline on secondary buttons, resting chips, fields and notices |
| `colorOutlineStrong` | `outlineStrong` | `slate_550` | `>= 3:1` boundary on unchecked switch tracks and strong outlines |
| `colorOutlineVariant` | `outlineVariant` | `navy_650` | quiet structural dividers |
| `colorSuccess` / `colorSuccessFill` | `success` / `successFill` | `green_500` / `green_500_a16` | connected status dots, lines and chips |
| `colorWarning` / `colorWarningFill` | `warning` / `warningFill` | `amber_500` / `amber_500_a16` | warning status dots and chips |
| `colorError` / `colorErrorText` / `colorErrorFill` | `error` / `errorFill` | `red_400` / `red_400_a16` | error text, field error borders and destructive buttons |
| `colorSupport` / `colorSupportFill` | `support` / `supportFill` | `tn_red_support` / `tn_red_fill` | support badge, notice border and solid Support CTA button |
| `colorSupportText` / `colorOnSupport` | `supportText` / `onSupport` | `tn_red_text_dark` / `paper_50` | support copy and ink on support fills |
| `colorOverlayScrim` / `colorBackdropScrim` | `scrim` / `backdropScrim` | `navy_900_a80` / `navy_900_a72` | overlay dimmers and backdrop scrims |
| `colorQrDark` / `colorQrLight` | `qrDark` / `qrLight` | `black` / `white` | QR code modules and quiet zone (21:1 scanner contrast) |

**Material slots.** `Theme.Trivia` (XML) and `CinemaTheme` (Compose) pin all
Material 3 colour attributes to the same semantic tokens in `colors.xml`, and
`elevationOverlayEnabled` is `false` so surfaces stay strictly flat.

**Theme parent.** `Theme.Material3Expressive.DayNight.NoActionBar.FocusRings`.
FocusRings draws the `3dp` `colorFocus` ring with a `3dp` `colorBackground`
separator gap on every focusable Material widget, matching `tvFocusableSurface`
in Compose.

### State-list colours → `values/colors_state.xml` + `color/*.xml`

Android requires `<selector>` colours to live in `res/color/`, one per file;
`colors_state.xml` is their index.

| Selector (`res/color/`) | At rest → state |
|---|---|
| `button_trivia_background.xml` | `colorPrimaryDark` → focused `colorPrimary`, disabled `colorDisabledFill` |
| `button_trivia_text.xml` | `colorOnPrimary` → disabled `colorDisabled` |
| `card_trivia_stroke.xml` | `colorSurfaceStroke` (`1dp`) → focused `colorFocus` |
| `chip_trivia_background.xml` | `colorSurface` → focused `colorSurfaceContainerHighest`, checked `colorPrimaryDark`, checked + focused `colorPrimary` |
| `chip_trivia_text.xml` | `colorOnSurface` → focused `colorOnSurfaceStrong`, checked `colorOnPrimary` |
| `chip_trivia_stroke.xml` | `colorOutline` → focused `colorFocus`, checked `colorPrimaryDark`, checked + focused `colorPrimary` |

Every selector has a `state_focused` item: on a TV, focus is the state the
viewer is looking for.

### Spacing, strokes and graduated corner radii

**XML** (`values/dimens_primitives.xml`, `values/dimens.xml`,
`values-television/dimens.xml`):

| Group | Names |
|---|---|
| spacing | `spacing_xs` (4), `spacing_md` (8), `spacing_3xl` (16), `spacing_6xl` (24) |
| screen safe margins | `screen_safe_margin_horizontal` (0 [48]), `screen_safe_margin_vertical` (0 [27]), `screen_content_padding_horizontal` (24 [0]) |
| strokes and corners | `border_thin` (1), `border_card` (1), `corner_sm` (8), `corner_card` (12) |
| focus ring | `focus_ring_width` (3), `focus_ring_gap` (3) |
| card | `card_padding_horizontal` (24), `card_padding_vertical` (20) |
| licences | `licenses_section_gap` (24), `licenses_row_gap` (12) |
| support | `donate_hero_badge_size` (72), `donate_hero_heart_size` (40), `donate_why_dot_size` (8), `donate_section_gap` (24), `donate_card_gap` (12), `donate_column_gap` (24); Play flavor adds `donate_badge_size` (40), `donate_heart_size` (24), `donate_tier_gap` (12) in `src/play/res/values/dimens_donate.xml` |
| dialogs | `dialog_content_padding_horizontal` (24), `qr_code_size` (200) |
| button | `button_min_height` (48 [56]), `button_padding_horizontal` (24 [32]) |
| chip | `chip_min_height` (40 [48]), `chip_padding_horizontal` (16 [20]) |
| slide artboard | `slide_*`: 960x540dp artboard tokens, never overridden for TV |

**Compose** (`CinemaSpacing` and graduated `CinemaRadii` in `CinemaTokens.kt`):

- Overscan-exact safe margins: `safeHorizontal = 48.dp`, `safeVertical = 27.dp`
  (exact 5% of a 960x540dp TV canvas).
- Spacing scale: `xs = 4.dp`, `sm = 8.dp`, `md = 12.dp`, `lg = 16.dp`,
  `xl = 20.dp`, `xxl = 24.dp`, `xxxl = 32.dp`, `section = 40.dp`.
- Graduated Dish radii: `chip = 4.dp`, `control = 8.dp`, `tile = 8.dp`,
  `card = 10.dp`, `poster = 10.dp`, `panel = 12.dp`, `pill = 999.dp`.

### Elevation → `values/elevations.xml`

| Token | Value | Use |
|---|---|---|
| `elevation_none` | 0dp | every surface: all cards and panels are flat opaque Navy with `1dp` hairlines |

Depth comes from the surface ramp (`navy_900` → `navy_800` → `navy_700` →
`navy_650`), never from shadows, blurs or translucent glassmorphism.

### Motion → `values/motion.xml` + `interpolator/*.xml` + `CinemaFocus`

| Token | Value | Use |
|---|---|---|
| `motion_duration_short` / `CinemaFocus.durationMs` | 150 ms | calm focus lift (`1.03x` cards/rows, `1.04x` posters, `1.02x` buttons) and switch thumb travel |
| `motion_duration_medium` | 250 ms | screen transitions (`fade_through_enter`, `fade_through_exit`) |

All motion runs on `trivia_ease_emphasized` / `TriviaEmphasizedEasing`,
`cubic-bezier(0.2, 0, 0, 1)`: crisp start, long decelerating tail, zero bouncy
spring overshoot. Every animation checks `animationsDisabled()` and snaps
immediately when system animations are removed.

### Typography → `values/text_appearance.xml` + `ui/theme/CinemaTypography.kt`

**Fonts.** Static TTFs bundled in `res/font/`, subset to Latin-1 plus Latin
Extended-A, under SIL OFL 1.1 (`assets/licenses/fonts/`):

- `InterFamily`: `inter_regular` (400), `inter_medium` (500),
  `inter_semibold` (600), `inter_bold` (700).
- `RobotoMonoFamily`: `roboto_mono_regular` (400), `roboto_mono_semibold`
  (600), `roboto_mono_bold` (700).

**Compose 10-foot roles (`CinemaTypography`).**

| Role | Size / Line | Face | Weight | Tracking / Features | Use |
|---|---|---|---|---|---|
| `hero` | 40sp / 46sp | Inter | Bold | 0sp | featured hero movie titles |
| `display` | 34sp / 40sp | Roboto Mono | Bold | 0sp | brand lockups, PIN tiles, big numerals |
| `headline` | 28sp / 34sp | Inter | Bold | 0sp | screen titles (`TvHeaderBar`), dialog titles |
| `title` | 20sp / 26sp | Inter | SemiBold | 0sp | card, list row and toggle row titles |
| `body` | 18sp / 24sp | Inter | Regular | 0sp | primary descriptions and dialog body copy |
| `detail` | 16sp / 22sp | Inter | Regular | 0sp | secondary metadata, row subtitles, field labels |
| `button` | 18sp / 22sp | Inter | Medium | 0sp | button labels (sentence case) |
| `eyebrow` | 14sp / 18sp | Roboto Mono | SemiBold | `0.12em` | section headers, eyebrows, status tags |
| `mono` | 16sp / 22sp | Roboto Mono | Regular | `tnum` | server URLs, addresses, versions, status telemetry |
| `chip` | 15sp / 20sp | Roboto Mono | SemiBold | 0sp | selection chips |

**XML roles (`TextAppearance.Trivia.*`).** Every role uses `parent=""`, reads
a role-named `text_*` dimen (nothing under 14sp) and a semantic colour.
`Headline` uses Inter Bold in `colorOnSurfaceStrong` (matching `TvHeaderBar`),
and `Label` / `Label.Support` use `0.12` letterSpacing (matching
`CinemaTypography.eyebrow`). Strings supply their own capitals; code never
forces `.uppercase()`.

---

## Components

### Focus treatment

A viewer three metres away must find the focused item at a glance, on every
screen, without neon bloom or visual fatigue:

1. **Crisp concentric ring (zero glow).** Both XML (`FocusRings`) and Compose
   (`Modifier.tvFocusableSurface`) paint a `3dp` `colorBackground` separator
   gap plus a solid `3dp` `colorFocus` (`#4FE3FF`) ring. Zero diffuse halo,
   zero blur, zero Display P3 glow layers.
2. **Calm emphasized lift.** Focused surfaces lift smoothly over `150ms` with
   `TriviaEmphasizedEasing` (`1.03x` cards/rows in both XML `scaleOnFocus()`
   and Compose, `1.04x` posters, `1.02x` buttons). Snaps instantly when
   `animationsDisabled()` is true.
3. **No double borders on focus.** Outlined buttons, choice chips and list rows
   drop their resting `1dp` inner border while focused so only the crisp outer
   focus ring frames the control.
4. **No clipping where a card lifts.** Scrollable Compose rails and lists use
   `TvBringIntoViewSpec` plus expanded `BringIntoViewRequester` framing; XML
   containers keep `clipChildren="false"` and `clipToPadding="false"`.
5. **Initial focus** is declared on every screen and dialog (QR dialogs pin
   initial focus to Close).
6. **Zero corner back arrows on TV.** `setupTriviaToolbar(toolbar)` hides
   `navigationIcon` and zeroes start insets on television so XML TV screens
   match Compose `TvHeaderBar` flush to the `48dp` overscan grid.
7. **Unavailable rows stay focusable.** Both XML cards and Compose `TvCard` /
   `TvListRow` accept `onClick = null` while staying D-pad focusable so a
   remote can reach them to read why they cannot be picked.
8. **Switch rows focus as one card.** `TvToggleRow` merges semantics as
   `Role.Switch` + `ToggleableState` and animates a crisp sofa-legible track
   and thumb.

### Compose TV Component Kit (`ui/kit/`)

| File | Composables | Role |
|---|---|---|
| `TvBackdrop.kt` | `TvCinematicBackdrop` | flat `navy_900` ground when null; fanart crossfade with clean dark readability scrim when present (zero ambient blobs) |
| `TvFocusModifier.kt` | `tvFocusableSurface`, `TvBringIntoViewSpec` | crisp `3dp` gap + `3dp` focus ring + `150ms` emphasized lift + cushion scrolling |
| `TvTopBar.kt` | `TvHeaderBar` | plain tracked eyebrow, Inter Bold headline, muted subtitle, trailing actions |
| `TvCards.kt` | `TvSectionEyebrow`, `TvPanel`, `TvCard`, `TvPosterCard` | plain tracked eyebrows (zero `|` bar, optional `18dp` vector icon), flat opaque panels and cards (`1dp` hairline), clean 2:3 posters with `ic_film` placeholder and proportional bottom scrim |
| `TvButtons.kt` | `TvPrimaryButton`, `TvSecondaryButton`, `TvTonalButton`, `TvGhostButton`, `TvSupportButton`, `TvDestructiveButton` | two-tier Dish button kit (`8dp` radius, `52dp` minHeight, optional `@DrawableRes iconRes`) |
| `TvChips.kt` | `TvChoiceChip`, `TvStatusBadge` | `8dp` selection chips and quiet borderless `4dp` status tags |
| `TvListRow.kt` | `TvLeadingIconTile`, `TvListRow`, `TvToggleRow` | Dish `40dp` leading icon tiles (`6%` cyan, `8dp` radius), grouped rows with optional status dot + mono text + chevron, and unified switch rows |
| `TvInlineNotice.kt` | `TvInlineNotice` | non-focusable inline notice row (`Modifier.weight(1f)` text column, canonical dismiss + positive buttons) |
| `TvTextField.kt` | `TvOutlinedField` | `8dp` outlined text field with distinct `label` and `placeholder` |
| `TvQrCode.kt` | `TvQrCodeCard` | black-on-white QR card with >= 4-module quiet zone |
| `TvQrDialog.kt` | `TvQrDialog` | unified Compose QR dialog (links, privacy, source, updates) with initial focus on Close |

### XML `Widget.Trivia.*` styles

| Style | Where | Parent | Role |
|---|---|---|---|
| `Widget.Trivia.Button` | `themes.xml` | `Widget.Material3.Button` | `8dp` corners, `button_trivia_background` (`colorPrimaryDark` → `colorPrimary` focused), `button_trivia_text` (`colorOnPrimary`) |
| `Widget.Trivia.Button.Outlined` | `themes.xml` | `Widget.Material3.Button.OutlinedButton` | `8dp` corners, transparent fill, `1dp` `colorOutline` stroke, `colorOnSurface` text |
| `Widget.Trivia.Button.Support` | `src/github/res/values/styles_donate.xml` | `Widget.Trivia.Button` | `colorSupportFill` (`#AA4B54`) with `colorOnSupport` (`#E6ECFF`, 4.63:1 AA) |
| `Widget.Trivia.Button.Dialog`, `Widget.Trivia.Button.Outlined.Dialog` | `themes.xml` | the two above | start and top spacing inside AlertDialog button bars |
| `Widget.Trivia.Card` | `styles_widgets.xml` | `Widget.Material3.CardView.Outlined` | `colorSurface`, `1dp` `card_trivia_stroke`, `12dp` corners, zero elevation |
| `Widget.Trivia.Card.Padded` / `.Focusable` | `styles_widgets.xml` | `Widget.Trivia.Card` | card content padding; focusable cards call `scaleOnFocus()` (`1.03x`) |
| `Widget.Trivia.Chip` | `styles_widgets.xml` | `Widget.Material3.Chip.Filter` | `8dp` corners, `chip_trivia_*` selectors, `1dp` stroke |
| `Widget.Trivia.TextInputLayout` | `styles_widgets.xml` | `Widget.Material3.TextInputLayout.OutlinedBox` | `colorErrorText` error ink and stroke, no error icon |
| `Widget.Trivia.Toolbar` | `styles_widgets.xml` | `Widget.Material3.Toolbar` | `colorBackground`, Inter Bold `Headline`, back arrow hidden on TV by `setupTriviaToolbar` |

---

## Screen scaffold and TV safe margins

Standard XML screens extend `BaseScreenActivity` and call `setScaffoldContent`,
which inflates into `layout/screen_scaffold.xml` (`applyTriviaSystemBars` for
edge-to-edge transparent dark system bars + `48dp` x `27dp` overscan margins
on TV). Compose screens extend `BaseScreenActivity` and call
`setTvComposeContent`, which invokes `applyTriviaEdgeToEdge()` and
`applyTriviaActivityTransitions()` before `setContent`, keeping their content
inside `CinemaTheme.space.safeHorizontal` (`48dp`) and `safeVertical` (`27dp`).

Full-screen screens (slides and movie playback) extend `BaseImmersiveActivity`.

---

## Accessibility (WCAG 2.1 AA contrast)

Every foreground and background pair in the chrome is verified against the
WCAG 2.1 relative-luminance formula. Targets: **4.5:1** for normal text (TV
body sizes 16sp to 20sp are held to 4.5:1), **3:1** for large graphics and
essential UI boundaries.

### Text on dark surfaces

| Foreground | `navy_900` (`#060818`) | `navy_800` (`#0C1027`) | `navy_700` (`#131A3A`) | `navy_650` (`#1B244B`) | Grade |
|---|---|---|---|---|---|
| `paper_50` (`#E6ECFF`) | 16.87:1 | 15.91:1 | 14.40:1 | 12.71:1 | AAA |
| `slate_300` (`#93A0C8`) | 7.68:1 | 7.24:1 | 6.55:1 | 5.79:1 | AA / AAA |
| `signal_cyan_500` (`#4FE3FF`) | 13.04:1 | 12.30:1 | 11.13:1 | 9.83:1 | AAA |
| `signal_cyan_400` (`#8FCFE3`) | 11.56:1 | 10.90:1 | 9.87:1 | 8.71:1 | AAA |
| `green_500` (`#22C55E`) | 8.73:1 | 8.24:1 | 7.45:1 | 6.58:1 | AA / AAA |
| `amber_500` (`#F59E0B`) | 9.26:1 | 8.74:1 | 7.91:1 | 6.98:1 | AA / AAA |
| `red_400` (`#FF6B5C`) | 7.11:1 | 6.71:1 | 6.07:1 | 5.36:1 | AA |
| `tn_red_text_dark` (`#E89BA3`) | 9.14:1 | 8.62:1 | 7.80:1 | 6.89:1 | AA / AAA |

### Fills, tonal chips and UI components

| Pair | Ratio | Grade |
|---|---|---|
| `onPrimary` (`navy_900`) on `primaryDark` (`signal_cyan_700`) | 5.57:1 | AA (resting primary button) |
| `onPrimary` (`navy_900`) on `primary` (`signal_cyan_500`) | 13.04:1 | AAA (focused primary button) |
| `primary` over `primaryFill` (`14%` cyan) on `navy_900` / `navy_800` / `navy_700` | 10.04 / 9.12 / 8.06:1 | AAA |
| `success` over `successFill` (`16%` green) on `navy_900` / `navy_800` / `navy_700` | 7.00 / 6.40 / 5.71:1 | AA / AAA |
| `warning` over `warningFill` (`16%` amber) on `navy_900` / `navy_800` / `navy_700` | 7.38 / 6.77 / 6.05:1 | AA / AAA |
| `error` over `errorFill` (`16%` red) on `navy_900` / `navy_800` / `navy_700` | 5.91 / 5.44 / 4.89:1 | AA |
| `onSupport` (`paper_50`) on `supportFill` (`tn_red_fill` `#AA4B54`) | 4.63:1 | AA (Support CTA button) |
| `onSupport` (`paper_50`) on `support` (`tn_red_support` `#BF616A`) | 3.47:1 | passes 3:1 (heart graphic on badge) |
| `onPrimaryContainer` (`paper_50`) on `primaryContainer` (`signal_cyan_900`) | 10.02:1 | AAA |
| `primaryInverse` (`teal_600`) on `surfaceInverse` (`paper_50`) | 4.56:1 | AA |
| `focus` (`signal_cyan_500`) on `navy_900` / `navy_800` / `navy_700` | 13.04 / 12.30 / 11.13:1 | passes 3:1 |
| `outlineStrong` (`slate_550`) on `navy_900` / `navy_800` / `navy_700` / `navy_650` | 4.49 / 4.23 / 3.83 / 3.38:1 | passes 3:1 |
| `qrDark` (`#000000`) on `qrLight` (`#FFFFFF`) | 21.00:1 | AAA |

**Decorative hairlines.** `colorCardStroke` (`12%` cyan), `colorOutline` (`18%`
cyan) and `colorOutlineVariant` (`navy_650`) are structural separators only;
surfaces are already differentiated by fill and content, and focus always
draws the high-contrast `colorFocus` ring (`13.04:1`).

---

## Writing rules (TinkerNorth)

- **Sentence case** for titles, buttons, cards and menu items ("Start new
  trivia"). Capitals appear only on eyebrows and section labels, written in
  capitals in the string resource so translations control their own case.
- **"TinkerNorth"** is one word with two capitals (`translatable="false"`).
  The lockup is "TINKERNORTH · TRIVIA", with a middle dot.
- **No em dashes and no spaced en dashes**, in any string or locale
  (`scripts/check-translations.py` fails on both).
- "…" rather than three full stops, and "→" on a forward call to action.
- **No exclamation marks**, except the two Play thank-you strings.
- A plain, warm maker's voice in the chrome; the playfulness belongs in the
  questions.
- Prose in strings and docs uses Canadian and British spelling ("colour",
  "licence"); identifiers keep US spelling (`colorPrimary`).

---

## What's deliberately not in the design system

- **Slide colours.** Slides take every colour from the slide theme at run
  time; the chrome's colours never reach a slide.
- **Vector drawable canvas sizes.** Every `res/drawable/ic_*.xml` icon is drawn
  on the `24dp` grid using `@color/colorOnSurface` and tinted at callsites.
- **Custom-view paint.** Views that draw with `Paint` read their colours from
  the slide theme or from semantic resources.
- **`0dp`.** Android's sentinel for "let the weight or constraint decide" (and
  TV zeroed horizontal padding where `screen_scaffold.xml` already provides the
  `48dp` overscan margin).
- **Ambient glows, radial backdrop blobs, gold hype accents, glassmorphism and
  vertical eyebrow bars.** Deliberately absent across the entire system.
