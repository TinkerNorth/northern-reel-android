# Reviewer notes for Northern Reel (Google Play review)

## What Northern Reel does

Northern Reel turns an Android TV or Google TV into a movie-night trivia
show. The host picks a pack from the built-in pack or a trivia server,
chooses a duration (or full pack), and Northern Reel downloads everything
the pack uses and starts automatically like a video: each question stays on
screen with a draining countdown bar and looping background music, followed
by its answer and fun fact. Optionally, hosts can connect their own movie
library (Jellyfin, Plex, Emby, Kodi, Stremio, WebDAV NAS, or local TV
and USB storage) to run trivia right up until showtime, play a calm
pre-show reminder, and automatically hand off to the chosen movie.

Northern Reel is made for Android TV and Google TV first, designed for
1080p and 4K wide-colour-gamut TVs and operated entirely with a TV remote
D-pad. The same build also installs on phones and tablets
(`android.software.leanback` `required="false"`), where every screen works
by touch; see [On a phone or tablet](#on-a-phone-or-tablet).

## No login required

Northern Reel has no accounts and no sign-in, so there are no credentials
to provide. Every feature works without paying and without connecting a
media server.

## Network access

Northern Reel fetches curated open-source movie trivia packs from its
default server, `https://northern-reel.tinkernorth.com`, and also includes an
offline built-in pack (`Movie night mix`) so first launch works even without
a network connection. Nothing else needs to be set up.

## Fastest test path, with a TV remote

1. Open Northern Reel from the TV's home screen (Games / Apps row).
2. On first launch, the **Welcome to Northern Reel** screen explains how
   the app works. *Get started* has initial focus. Press Select (centre of
   the D-pad) to open Home. (Or select *Connect a movie source* to inspect
   Connections immediately.)
3. On **Home**, *Start trivia* has initial focus, with the **Trivia
   packs** shelf below it (*All movie trivia*, *Halloween movie night*,
   *Christmas movie night* from `northern-reel.tinkernorth.com`, plus the
   included offline pack). Top-bar navigation offers *Connections*,
   *Settings*, and *Support*.
4. Press Select on *Start trivia* (or on any pack card) to open **Show
   Setup**. Pick a duration (*In 15 min*, *In 30 min*, *No timer*) and
   one or more trivia packs, then select *Start trivia*.
5. "Getting the show ready..." downloads the pack's artwork, fonts, and
   music tracks and **starts the slideshow automatically** once ready.
6. The slides advance on their own: question, then answer and fun fact.
   Multi-song background playlists play sequentially and repeat seamlessly.
7. During the show:
   - Select, Play/Pause, Up, Down, Menu, or Info pauses and opens the
     pause overlay: *Resume trivia* (focused), *Previous*, *Next*,
     *Pause for later*, and *End session*.
   - Right and Left (and remote next/previous/FF/RW keys) advance or go
     back a slide while keeping playback running.
   - Play or Play/Pause resumes playback.
   - Back opens the leave prompt (*Pause for later*, *Stay*, *End session*).
8. Press Home mid-show: playback and music pause cleanly. Reopen Northern
   Reel and Home offers *Resume trivia* right where you stopped.
9. Back on Home returns to the TV's home screen.

## On a phone or tablet

The same steps work by touch, with every screen in landscape: tap where
the steps above say to press Select. During the show, a tap on the slide
pauses it and opens the pause overlay, a swipe left or right moves to the
next or the previous slide while playback keeps running, and the system
Back gesture opens the leave prompt.

## Testing optional movie connections and pre-show preview

No external media server is required to test the movie-night flow:

- Open *Connections* from Home (or *Settings -> Connections -> Manage
  movie connections*) to view all supported sources: **Jellyfin**,
  **Plex**, **Emby**, **Kodi**, **Stremio**, **Local, USB & NAS**, and
  the **Trivia server** setting.
- Select **Sample library** in Connections (or preview the pre-show
  directly under *Settings -> Pre-show -> Preview pre-show transition*)
  to test the full movie-night planning flow and the silence-your-phones
  / up-next transition without needing your own media server.

## Settings

*Settings* uses a two-pane TV layout with seven categories:

- **Connections**: *Manage movie connections* (and current status)
- **Trivia server**: *Change server*, *Use the default server*, *Check connection*
- **Playback**: Music level, seconds per slide, slide theme, auto-play on this TV, local video player
- **Pre-show**: Showtime corner badge, pre-show announcement, pre-show chimes, spoken announcement, *Preview pre-show transition*
- **Display and 4K**: Prefer highest resolution (4K UHD), wide colour gamut and HDR, active display readout
- **Setup and help**: *Welcome guide*
- **About**: *Share crash reports* toggle, *Support Northern Reel*, *Privacy policy*, *Source code*, *Open source licences*, version readout

On Android TV, external web links always open as a scannable QR code
dialog (never launching a web browser).

## Tips (Google Play build)

*Support* in Home's top bar, or *Support Northern Reel* in
*Settings -> About*, opens the tip screen: one-time tips and a monthly
supporter plan through Google Play Billing (products in
[`BILLING.md`](BILLING.md)). Nothing is unlocked by a tip: every feature
works without one, and the only effect of a monthly plan is hiding the
occasional support reminder. The Google Play build never mentions or links
to any external payment method.

## Permissions

Northern Reel runs with **zero runtime permission prompts** during normal
trivia play:

- `ACCESS_LOCAL_NETWORK` (Android 17+): requested at runtime only if the
  host configures a trivia server or media server on their local LAN.
- `READ_MEDIA_VIDEO` / `READ_MEDIA_VISUAL_USER_SELECTED` (or
  `READ_EXTERNAL_STORAGE` on API 32 and below): strictly optional,
  requested at runtime only if the host explicitly navigates to
  *Connections -> Local, USB & NAS* and selects *Scan TV & USB movies*
  to browse local/USB video files. Video files never leave the device.
- Details in [`PERMISSIONS_JUSTIFICATION.md`](PERMISSIONS_JUSTIFICATION.md).

## Content

Default packs on `https://northern-reel.tinkernorth.com` contain family-friendly
movie trivia with verified Wikimedia Commons open-source photography,
SIL OFL typography, Lucide icons, and CC BY 4.0 music. The host can also
enter a custom HTTPS trivia server in Settings ([`CONTENT_RATING.md`](CONTENT_RATING.md)).

## Privacy summary

Detailed in `PRIVACY.md`
(https://github.com/TinkerNorth/northern-reel-android/blob/main/PRIVACY.md) and
hosted at `https://northern-reel.tinkernorth.com/privacy/`.

- No ads, no accounts, no advertising ID. Firebase Analytics is not in
  the build.
- Requests to `northern-reel.tinkernorth.com` (hosted as static files on GitHub
  Pages) carry no user identifiers.
- Optional movie-source credentials stay on-device in private storage
  excluded from cloud backup and are never sent to TinkerNorth.
- Firebase Crashlytics sends crash reports and session starts while
  *Share crash reports* is on (opt-out in *Settings -> About*).
- Tips use Google Play Billing; payment details never reach the app.

## Recommended test devices

- **An Android TV or Google TV device (1080p or 4K) with its remote**,
  Android 7.0 (API 24) or newer. An Android TV 1080p emulator also works.
- **A Google Play-enabled TV device** for testing the *Support* tip
  screen. Without Play Billing, *Support* cleanly reports billing
  unavailable while all trivia features work normally.
