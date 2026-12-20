# Content rating: answers for the IARC questionnaire

A quick reference for Play's content rating questionnaire (*App content*,
*Content rating*), which the International Age Rating Coalition (IARC)
turns into a rating from every board. Play removes apps without a rating,
and asks for the questionnaire again whenever the content changes.

## What gets rated

Northern Reel ships with its menus, built-in slide themes, an offline
included family movie pack, and one bundled music track. Additional packs
come
from the default trivia server, `https://northern-reel.tinkernorth.com`:
family-friendly movie trivia (*All movie trivia*, *Halloween movie
night*, *Christmas movie night*) with verified Wikimedia Commons
open-source photography, portraits of movie actors for mystery star
rounds, Twemoji clues, Lucide corner emblems, and CC BY 4.0 instrumental
music playlists.

Answer the questionnaire again before a pack that changes an answer
below goes up on the default server.

Category: the questionnaire's category for games, matching the store
listing's Games -> Trivia category and the manifest's
`android:appCategory="game"`.

## Answers

| Question | Answer | Notes |
|---|---|---|
| Violence | No | The questions name family films, and nothing shown is violent. |
| Fear or horror | No | Halloween movie night covers family-friendly films (such as *Casper*, *Hocus Pocus*, *Hotel Transylvania*) with calm atmospheric nature photography; no gore, jump scares, or horror imagery. |
| Sexuality or nudity | No | |
| Language, profanity or crude humour | No | |
| Drugs, alcohol or tobacco | No | |
| Gambling, real or simulated | No | There are no bets and no prizes. A tip is not a bet. |
| Hate speech or discrimination | No | |
| Users interact or exchange content | No | See "Custom servers and movie libraries" below. |
| Shares the user's location | No | The app has no location permission. |
| Shares personal information | No | There are no accounts, and nothing about the user is shared (`DATA_SAFETY.md`). |
| Digital purchases | Yes | Optional tips through Google Play in the Google Play build: one-time tips and a monthly supporter plan. They unlock nothing. |
| Random items for purchase (loot boxes) | No | A tip buys nothing. |
| Unrestricted internet access (a browser or a search engine) | No | Northern Reel never launches a web browser on TV; external links show as a QR code to scan with a phone. |
| Ads | No | Northern Reel shows no ads. Play's separate Ads declaration is also No. |

Digital purchases is Yes even though the tips unlock nothing: they are
digital purchases through Google Play all the same.

## Custom servers and movie libraries

Settings lets the host enter a custom trivia server, and Connections lets
the host link their own personal movie library (Jellyfin, Plex, Emby,
Kodi, Stremio, WebDAV NAS, or local/USB storage). The questionnaire's
interaction questions cover users talking to or sharing content with
each other through the app, and Northern Reel has no social or UGC path: no
chat, no accounts, nothing posted, and nothing shared between users. A
host who points Northern Reel at their own server or local library chooses
what their own TV displays, just as with any local media player.

If IARC or Google asks whether user-configured external servers count as
interactive elements, answer transparently using the wording above; the
age rating itself comes from the content answers above.

Only the default server (`northern-reel.tinkernorth.com`) is part of the store
listing, the screenshots, and this rating. Release builds connect to
trivia servers over HTTPS only.

## Expected rating

The lowest age band on every board (for example ESRB Everyone, PEGI 3,
USK 0), with an in-app purchases notice.
