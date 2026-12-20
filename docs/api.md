# Trivia content API, version 1

Trivia plays trivia packs that it downloads from a server. This document is
the contract between the app and any server: what the app asks for, what it
expects back, which limits it enforces, and what it does with documents
that break the rules. It is written for people who run a server or write
packs.

The default server is `https://northern-reel.tinkernorth.com`. Anyone can run
another one, and the host of a movie night can point the app at it in
Settings.

The machine-readable side of this contract lives in `api/`:

- `api/schema/`: JSON Schemas (draft 2020-12) for every document.
- `api/openapi.yaml`: the endpoints, as OpenAPI 3.1.
- `api/fixtures/`: small example documents, each with the outcome the app
  must produce for it.
- `api/sample/v1/`: a complete sample server to copy from.

`api/README.md` explains how to host the sample and how to check a server
with `scripts/check_trivia_server.py`. The contract, the schemas, the
fixtures and the sample are free to reuse under CC0 1.0.

## The short version

A server is a folder of static files: two kinds of JSON document, plus the
pictures, fonts and music they point to.

- The **catalog**, at `/v1/catalog.json`, lists the packs and the themes
  and music they use.
- Each **pack** holds the questions for one trivia night.

There are no logins, no cookies, no query parameters and no server code, so
any static host works: an S3 bucket behind a CDN, GitHub Pages, nginx. This
is a complete, working server.

`/v1/catalog.json`:

```json
{
  "schemaVersion": 1,
  "packs": [
    {
      "id": "family-night",
      "title": "Family movie night",
      "url": "packs/family-night.json"
    }
  ]
}
```

`/v1/packs/family-night.json`:

```json
{
  "schemaVersion": 1,
  "questions": [
    {
      "id": "q1",
      "type": "true_false",
      "statement": "In Finding Nemo, Nemo is a clownfish.",
      "answer": true
    }
  ]
}
```

The app shows each question for 30 seconds, then its answer for 30
seconds, with music looping underneath.

Everything else here is optional detail: more question types, pictures,
themes, music, limits, and what happens when something is wrong. The app is
forgiving. A broken question is skipped, a broken colour falls back to the
default, a missing picture becomes a placeholder. Only a document the app
cannot read at all stops a pack from playing.

## Contents

- [Addresses and URLs](#addresses-and-urls)
- [Limits](#limits)
- [Documents](#documents): catalog, pack, questions, portrait, theme,
  audio track
- [Validation](#validation): what the app rejects, skips, repairs and
  reports
- [Versioning](#versioning)
- [Checking a server](#checking-a-server)

## Addresses and URLs

### The server address

The host types a server address. The app turns it into the catalog URL in
four steps:

1. Trim spaces and line breaks from both ends.
2. If the text has no `://`, put `https://` in front of it.
3. Check that the result is an absolute `https` URL with a host and no user
   name, password, query or fragment. Debug builds also accept `http`, and
   they can only reach `localhost` and `127.0.0.1` with it.
4. If the path ends in `.json` (in any case), that is the catalog URL.
   Otherwise add a `/` to the end of the path if it has none, and resolve
   `v1/catalog.json` against the result.

| The host types | Catalog URL |
|---|---|
| `northern-reel.tinkernorth.com` | `https://northern-reel.tinkernorth.com/v1/catalog.json` |
| `https://example.com/trivia` | `https://example.com/trivia/v1/catalog.json` |
| `https://example.com/trivia/` | `https://example.com/trivia/v1/catalog.json` |
| `example.com:8443` | `https://example.com:8443/v1/catalog.json` |
| `https://example.com/night/catalog.json` | `https://example.com/night/catalog.json` |
| `http://127.0.0.1:8787` | `http://127.0.0.1:8787/v1/catalog.json` (debug builds) |
| `https://me@example.com` | not accepted: user name |
| `https://example.com/?pack=1` | not accepted: query |
| `ftp://example.com` | not accepted: scheme |

The default server, `https://northern-reel.tinkernorth.com`, gives
`https://northern-reel.tinkernorth.com/v1/catalog.json`.

### Relative URLs

Every URL field in a document may be absolute or relative. A relative URL
resolves against the final URL of the document that contains it, after any
redirects, as RFC 3986 section 5 describes. URLs in the catalog's themes
and audio tracks resolve against the catalog. Queries are kept; fragments
(from `#` on) are dropped.

For a document whose final URL is `https://example.com/a/b/catalog.json`:

| URL field | Resolves to |
|---|---|
| `packs/x.json` | `https://example.com/a/b/packs/x.json` |
| `../x.json` | `https://example.com/a/x.json` |
| `../../../x.json` | `https://example.com/x.json` |
| `/x.json` | `https://example.com/x.json` |
| `//cdn.example.com/x.json` | `https://cdn.example.com/x.json` |
| `x.json?v=2` | `https://example.com/a/b/x.json?v=2` |
| `x.json#top` | `https://example.com/a/b/x.json` |
| `https://cdn.example.com/x.json` | `https://cdn.example.com/x.json` |
| `https://cdn.example.com/c/../x.json` | `https://cdn.example.com/x.json` |
| `c//d/x.json` | `https://example.com/a/b/c//d/x.json` |

The app follows RFC 3986 to the letter, which some URL libraries do not:
it removes `.` and `..` segments from absolute and `//host` URLs too, and
it keeps empty segments such as the one in `c//d`.

Relative URLs keep a server easy to move. The sample in `api/sample/v1/`
uses nothing else, so it works from any address.

### Usable URLs

The app uses a URL field only when all of these hold, and otherwise treats
the field as missing (see [Validation](#validation)):

- It is a string of 1 to 2048 characters.
- It is plain ASCII: letters, digits, the characters
  `` -._~:/?#[]@!$&'()*+,;= `` and `%` followed by two hex digits. Encode
  everything else, spaces included, as `%XX` UTF-8 bytes.
- It is relative (it has no scheme), or it starts with `//` and a host, or
  it starts with `https://` (in any case) and a host. A host never comes
  with a user name or password: `https://me@example.com/x.png` is not
  usable.
- The resolved absolute URL also fits within 2048 characters. A bracketed
  host is an IPv6 literal. A port is empty or a number from 0 through 65535.
- Resolved, it is an `https` URL. Debug builds recognise `http` URLs
  in documents, but can fetch them only on `localhost` and `127.0.0.1`.
  A pack at another HTTP host can appear on the list and fail to load.
  This debug limit applies at each redirect, including on Android versions
  that grant broader loopback access. Use `--debug` with the checker to
  model a debug build reading an HTTPS catalog.

So `file:`, `ftp:`, `data:`, `content:` and `javascript:` URLs never work,
and neither do `http` URLs in the release app. The `url` definition in
`api/schema/common.schema.json` checks the written form. The app and
checker also validate the resulting absolute URL before using it.

### Redirects

The app follows at most 5 redirects (301, 302, 303, 307 and 308) per
request, and never one from `https` to `http`. Size limits apply to the
final response, and its URL is the base for relative URLs.

### Requests

Every request is a plain `GET` with these headers:

| Header | Value |
|---|---|
| `User-Agent` | `NorthernReel/<version> (Android; +https://github.com/TinkerNorth/northern-reel-android)` |
| `Accept-Encoding` | `identity` |
| `If-None-Match` | the document's last `ETag`, only at the URL that issued it |

For example `NorthernReel/1.0.0 (Android; +https://github.com/TinkerNorth/northern-reel-android)`.
The app adds no cookies, query parameters, `Accept-Language` or device
identifiers. A document or redirect can name another host. Each host
receives the requested URL, including its server-supplied query, and the
device's IP address. In a timed show, optional media can download after playback starts.

### Responses

When a request fails, the app can show a saved catalog or play the last
readable copy of the pack. The failure messages below apply when there is
no usable copy.

| Response to a document request | What the app does |
|---|---|
| `200` | Reads the body. |
| `304` to a document request with `If-None-Match` | Uses its saved copy. |
| `404` or `410` for the catalog | Shows "No trivia found at this address". |
| `401` or `403` | Shows "The server refused access". |
| `408`, `429`, any `5xx`, a timeout or a dropped connection | Tries once more after 2 seconds, then offers a Retry button. |
| A TLS failure | Shows "Couldn't make a secure connection". |
| Any other status | Shows an error. |

The server checker verifies media signatures, image dimensions and byte
limits. Android also decodes a small picture, loads the font, or checks
for a supported audio stream and decoder before marking the file ready.
A checker pass cannot establish playback support on every device.

For media, any response other than `200`, or a file that breaks a limit or
does not decode, counts as a missing file.

The app ignores `Content-Type` and `Cache-Control`. It recognises every
format from the bytes themselves, so a static host needs no configuration.
It keeps a saved document's `ETag` exactly as sent, weak or strong, and sends it
back in `If-None-Match`. An `ETag` that is not printable ASCII, or is
longer than 1024 characters, cannot travel back in a request header, so
the app does not keep it and fetches that document in full when refreshing it.

The app also keeps the last catalog it could read from each server. When
the server fails, or sends something that is not a catalog, the pack list
shows that copy with a note that it is the last list the app could load.

## Limits

The app enforces these limits so that no server can fill a TV's memory or
storage. Here 1 MB is 1,048,576 bytes.

### Sizes

| What | Limit | Over the limit |
|---|---|---|
| A JSON document | 2 MB | The document is rejected (`TooLarge`). |
| Nesting in a JSON document | 1000 arrays and objects deep | The document is rejected (`NotJson`). |
| An image | 8 MB, at most 4096 pixels on either side and 16 million pixels in all | Counts as missing. |
| A font | 2 MB | Counts as missing. |
| An audio track | 25 MB | Counts as missing. |
| Everything one pack downloads | 250 MB | Media past the limit count as missing. |

Before preparing all media, the app also makes sure the device has room
for the pack plus 50 MB. A file's size is known only once it arrives, so
the app counts every file the pack uses at its limit (8 MB for an image,
2 MB for a font, 25 MB for the music), up to the 250 MB a pack may
download. Questions with identical portrait sources and focus share their
generated files. After downloading, the app checks the remaining room
before making each new pair of portrait PNGs and before saving the asset
index. If a write could consume the reserve, preparation stops and
removes its temporary session. A timed show with saved questions can
continue with built-in media.

Images are PNG, JPEG or WebP; anything else counts as missing. Fonts are
TrueType or OpenType. Audio is Ogg Vorbis, Ogg Opus, MP3 or AAC in M4A.

### Counts

| What | Allowed | Outside the range |
|---|---|---|
| Pack entries in a catalog | up to 200 | Entries after the 200th are skipped (`TooManyItems`). |
| Themes and audio tracks in a catalog | up to 32 of each | Later ones are skipped (`TooManyItems`). |
| Questions in a pack | 1 to 500 | Questions after the 500th are skipped (`TooManyItems`). |
| Answer options | 2 to 4 | The question is skipped (`OptionCount`). |
| Mystery star clues | 1 to 3 | The question is skipped (`TooFewItems`, `TooManyItems`). |
| Emoji images | 1 to 8 | The images are ignored and the emoji show as text. |
| Theme decorations | up to 4 | Only the first 4 are drawn. |
| Pack credits | up to 50 | Only the first 50 are shown. |

### Text

Lengths count Unicode code points, the way JSON Schema's `maxLength` does:
`é` counts as one, `🎈` as one, and the flag `🇨🇦` as two.

Required text over its limit skips the question (`TooLong`), or hides the
catalog entry:

| Required text | Maximum |
|---|---|
| `prompt`, `statement`, `line` | 200 |
| `options` items, `answer` text, `name` | 60 |
| `clues` items | 120 |
| `emoji` | 64 |
| Mixed-up `title` | 32 characters other than spaces, in at most 5 words |
| Catalog entry `title` | 60 |

Optional text over its limit is shortened to fit: the app keeps the first
(limit minus one) code points and adds `…`.

| Optional text | Maximum |
|---|---|
| `funFact` | 240 |
| `reveal`, `hint` | 120 |
| `fullLine` | 260 |
| `speaker`, `movie` | 60 |
| Pack `title`, theme `name`, audio `title`, `artist` and `license` | 60 |
| `description` | 200 |
| `audience` | 40 |
| `credits` items, portrait `credit` | 200 |
| Audio `attribution` | 240 |

## Documents

Every document is a JSON object in UTF-8, with camelCase field names. A few
rules hold everywhere:

- Unknown fields are ignored, so a server can add its own.
- `null` means the same as leaving the field out. Servers should leave it
  out.
- Numbers compare by value, as in JSON Schema: `30.0` is the integer `30`.
- For required text and ids, an empty string counts as missing.
- Every version 1 document has `"schemaVersion": 1`.

### Catalog

`GET {server}/v1/catalog.json`

```json
{
  "schemaVersion": 1,
  "defaults": { "theme": "tinkernorth", "audio": "sneaky-snitch" },
  "packs": [
    {
      "id": "halloween-2026",
      "title": "Halloween movie night",
      "description": "Spooky, silly questions for the whole family.",
      "url": "packs/halloween-2026.json",
      "questionCount": 60,
      "language": "en",
      "audience": "Ages 6 to 12",
      "cover": "packs/halloween-2026/cover.webp",
      "theme": "pumpkin",
      "audio": "sneaky-snitch",
      "updated": "2026-10-16",
      "minAppVersion": "1.0.0"
    }
  ],
  "themes": [
    { "id": "pumpkin", "colors": { "accent": "#F28C28" } }
  ],
  "audio": [
    { "id": "spooky-loop", "url": "audio/spooky-loop.ogg" }
  ]
}
```

| Field | Type | Required | Meaning |
|---|---|---|---|
| `schemaVersion` | integer | yes | Always `1`. |
| `packs` | array of pack entries | yes | The packs, in the order to list them. It may be empty. |
| `defaults` | object | no | `theme` and `audio`: the ids to use when neither the pack nor its entry names one. |
| `themes` | array of [themes](#theme) | no | Themes the packs can use. |
| `audio` | array of [audio tracks](#audio-track) | no | Music the packs can use. |

A pack entry:

| Field | Type | Required | Meaning |
|---|---|---|---|
| `id` | string matching `[a-z0-9-]{1,64}` | yes | Unique in the catalog, and stable: it identifies the pack across updates. |
| `title` | text, up to 60 | yes | The name in the pack list. |
| `url` | URL | yes | Where the pack document is. |
| `description` | text, up to 200 | no | A sentence or two for the pack list. |
| `questionCount` | integer, 0 to 500 | no | For display only; the app counts the questions itself. |
| `language` | language tag such as `en`, `fr-CA`, `pt-BR` | no, recommended | The pack list shows packs in the device's language first. |
| `audience` | text, up to 40 | no | For display, such as `Ages 6 to 12`. |
| `cover` | URL | no | A 16:9 image for the pack list. |
| `theme` | theme id | no | The pack's look, unless the pack itself names one. |
| `audio` | audio track id | no | The pack's primary music track, unless the pack itself names one. |
| `audioPlaylist` | array of up to 16 audio track ids | no | Ordered tracks to play one after another, repeating from the first once all finish. |
| `updated` | date, `YYYY-MM-DD` | no | When the pack last changed. |
| `minAppVersion` | version, `X.Y.Z` | no | The oldest app that can play the pack. Older apps show the entry disabled, with "Needs a newer version of Trivia". |

Versions compare number by number, so `1.10.0` is newer than `1.9.0`. A
language tag is two or three letters, then optional `-` parts of 1 to 8
letters or digits, 35 characters at most.

### Pack

`GET` the `url` of its catalog entry.

```json
{
  "schemaVersion": 1,
  "id": "halloween-2026",
  "title": "Halloween movie night",
  "questionSeconds": 30,
  "answerSeconds": 30,
  "theme": "pumpkin",
  "audio": "spooky-loop",
  "credits": [
    "Photos via Wikimedia Commons; see each answer slide.",
    "Emoji art: Twemoji, CC BY 4.0."
  ],
  "questions": [
    {
      "id": "q1",
      "type": "true_false",
      "statement": "In Coco, Miguel dreams of becoming a musician.",
      "answer": true
    }
  ]
}
```

| Field | Type | Required | Meaning |
|---|---|---|---|
| `schemaVersion` | integer | yes | Always `1`. |
| `questions` | array of [questions](#questions) | yes | 1 to 500 questions. The array gives the authored order for a full pack. At least one must be of a type this version knows. |
| `id` | pack id | no | For reference only: when it differs from the catalog entry's `id`, the entry wins. |
| `title` | text, up to 60 | no | The pack's name; the catalog entry's `title` is used when it is absent. |
| `questionSeconds` | integer, 5 to 300 | no | How long each question shows. Default 30. |
| `answerSeconds` | integer, 5 to 300 | no | How long each answer shows. Default 30. |
| `theme` | theme id | no | The look of the slides. |
| `audio` | audio track id | no | The primary music track (also used by older app versions that ignore `audioPlaylist`). |
| `audioPlaylist` | array of up to 16 audio track ids | no | Ordered playlist of tracks to play sequentially and loop once all finish. |
| `credits` | array of text, up to 50 items of up to 200 | no | Shown under "About this pack" on the pause screen and on the end screen. Credit everything that asks for it here. |

A timed show draws question-and-answer pairs as it plays, using every
question before another round. Its movie start time is a local playback
choice and adds no field to the pack or URL.

The host can override every duration with "Seconds per slide" in Settings.

**Choosing the theme and the music.** The app takes the pack's `theme`,
else its catalog entry's, else the catalog's `defaults.theme`, else the
built-in `tinkernorth`. It looks each id up in the catalog's `themes`
first, then among the [built-in ids](#built-in-ids), and moves on to the
next choice when it finds neither. Music works the same way with `audio`
and the built-in `sneaky-snitch`. The host can also pick a built-in theme
in Settings, which wins over all of these.

### Questions

Questions are read one by one. A question the app cannot use is skipped
and counted; it never stops the rest of the pack from playing. Every
question has these fields:

| Field | Type | Required | Meaning |
|---|---|---|---|
| `id` | string matching `[A-Za-z0-9_-]{1,64}` | yes | Unique in the pack. When two usable questions share an `id`, the app keeps the first. |
| `type` | string | yes | One of the six types below. Other types are skipped, so a newer pack still plays in an older app. |
| `funFact` | text, up to 240 | no | Shown on the answer slide. |
| `movie` | text, up to 60 | no | The film the question is about. Reserved for a later "skip questions about tonight's film" option. |
| `image` | URL | no | A square pictogram for the question slide. PNG or WebP with transparency looks best. |
| `questionSeconds` | integer, 5 to 300 | no | Overrides the pack's value for this question, for example to give a hard question more time. |
| `answerSeconds` | integer, 5 to 300 | no | Overrides the pack's value for this answer. |

The six types are `multiple_choice`, `true_false`, `finish_the_line`,
`mixed_up_title`, `emoji` and `mystery_star`. Each section below lists
the type's own fields, then the rules the app checks, in the order it
checks them.

#### `multiple_choice`

```json
{
  "id": "nemo-fish",
  "type": "multiple_choice",
  "round": "standard",
  "prompt": "In Finding Nemo, what kind of fish is Nemo?",
  "options": ["A clownfish", "A blue tang", "A pufferfish", "A goldfish"],
  "answer": 0,
  "funFact": "Real clownfish make their homes in stinging sea anemones."
}
```

| Field | Type | Required | Meaning |
|---|---|---|---|
| `prompt` | text | yes | The question. |
| `options` | array of text | yes | The choices, labelled A to D in this order. The app never shuffles them. |
| `answer` | integer | yes | The index of the right option, from 0. |
| `round` | string | no | The round, which sets the chip and its colour. Default `standard`. |

| `round` | Chip | Use it for |
|---|---|---|
| `standard` | Movie trivia | Any question. |
| `odd_one_out` | Odd one out | "Which of these does not belong?" |
| `where_in_the_world` | Where in the world? | Places. |
| `who_said_it` | Who said it? | Quotes. The `prompt` is the quote itself, without quote marks. |

An unknown `round` plays as `standard`.

Rules, in order: `prompt` is at most 200 characters (`TooLong`); there
are 2 to 4 options (`OptionCount`); each option is at most 60 characters
(`TooLong`); no two options are the same string (`DuplicateOptions`);
`answer` is at least 0 and less than the number of options
(`AnswerOutOfRange`).

#### `true_false`

```json
{
  "id": "lion-king-father",
  "type": "true_false",
  "statement": "In The Lion King, Simba's father is named Mufasa.",
  "answer": true
}
```

| Field | Type | Required | Meaning |
|---|---|---|---|
| `statement` | text | yes | The claim to judge. |
| `answer` | boolean | yes | `true` or `false`, not a string. |

Rule: `statement` is at most 200 characters (`TooLong`).

#### `finish_the_line`

```json
{
  "id": "frozen-snowman",
  "type": "finish_the_line",
  "line": "Do you want to build a ____?",
  "answer": "snowman",
  "fullLine": "Do you want to build a snowman?",
  "speaker": "Anna"
}
```

| Field | Type | Required | Meaning |
|---|---|---|---|
| `line` | text | yes | The line, with the missing words replaced by a blank: four underscores, `____`. |
| `answer` | text | yes | The missing words. |
| `fullLine` | text | no | The complete line for the answer slide. Default: `line` with the blank replaced by `answer`. |
| `speaker` | text | no | Who says or sings it. |

Rules, in order: `line` is at most 200 characters and `answer` at most 60
(`TooLong`); `line` has exactly one blank (`BlankCount`). The blank is
exactly four underscores in a row, and the line has no other underscores:
`____` works, while `___`, `_____` and two blanks do not.

#### `mixed_up_title`

```json
{
  "id": "moana-title",
  "type": "mixed_up_title",
  "title": "MOANA",
  "scrambled": "NAMOA",
  "hint": "She sails across the ocean with Maui"
}
```

| Field | Type | Required | Meaning |
|---|---|---|---|
| `title` | text | yes | The film title, shown on the answer slide exactly as sent. Send the case you want, normally uppercase. |
| `scrambled` | text | no | The tiles to show on the question slide. |
| `hint` | text | no | A hint for the question slide. |

Rule: `title` has at most 32 characters other than spaces, in at most 5
words (`TooLong`). A word is a run of characters without a space, and a
`title` of nothing but spaces counts as missing (`MissingField`).

The tiles are the letters of each word, mixed up within their word.
Digits and punctuation keep their places, and a word with fewer than 2
different letters is left alone. The app uses `scrambled` only when it has
the same words as `title`, each word keeps its other characters in place
and has the same letters in the same case in another order, and at least
one word differs from `title`. Otherwise it mixes the letters itself, so
that every device, and every resumed session, shows the same tiles:

1. Word `n` (counting from 0) is seeded with the 64-bit FNV-1a hash of the
   UTF-8 text `<id>:<n>`, where `<id>` is the question `id`.
2. A SplitMix64 generator starts from that seed.
3. Only letters move (Unicode letters, counted by code point). The word's
   letters, in order, form a list. A Fisher-Yates shuffle swaps entry `i`,
   for `i` from the last index down to 1, with entry `next() mod (i + 1)`
   in unsigned 64-bit arithmetic. The shuffled letters go back into the
   word's letter positions in order.
4. The shuffle repeats with the same generator until the word changes, at
   most 16 times. If all 16 give the word back, the letters move one place
   towards the start instead, the first letter going last.

#### `emoji`

```json
{
  "id": "cars-emoji",
  "type": "emoji",
  "emoji": "🏎️⚡",
  "images": ["emoji/1f3ce.png", "emoji/26a1.png"],
  "answer": "Cars"
}
```

| Field | Type | Required | Meaning |
|---|---|---|---|
| `emoji` | text | yes | The emoji that spell out the film. |
| `answer` | text | yes | The film's title. |
| `images` | array of URLs | no | 1 to 8 pictures that replace the emoji text, in order. |

Rules, in order: `emoji` is at most 64 characters and `answer` at most 60
(`TooLong`).

When `images` is present and every picture downloads, the row shows
exactly those pictures, in order. Otherwise the app draws the `emoji` text
with the device's emoji font. Older TVs lack recent emoji, so servers
should send `images` and credit their source in the pack's `credits`.
`images` is ignored as a whole when it is empty, has more than 8 items or
holds a URL that is not usable.

#### `mystery_star`

```json
{
  "id": "star-armstrong",
  "type": "mystery_star",
  "clues": [
    "I was a test pilot and flew the X-15 rocket plane.",
    "I commanded the Apollo 11 mission.",
    "In 1969 I became the first person to walk on the Moon."
  ],
  "name": "Neil Armstrong",
  "reveal": "He stepped onto the Moon in July 1969.",
  "portrait": {
    "silhouette": "stars/armstrong-silhouette.png",
    "cutout": "stars/armstrong-cutout.png",
    "credit": "Photo: NASA, public domain, via Wikimedia Commons"
  }
}
```

| Field | Type | Required | Meaning |
|---|---|---|---|
| `name` | text | yes | The answer. |
| `clues` | array of text | yes | 1 to 3 clues, hardest first. |
| `reveal` | text | no | One more line for the answer slide. |
| `portrait` | [portrait](#portrait) | no | The pictures for the silhouette and the reveal. |

Rules, in order: `name` is at most 60 characters (`TooLong`); there are 1
to 3 clues (`TooFewItems`, `TooManyItems`); each clue is at most 120
characters (`TooLong`).

### Portrait

```json
{
  "silhouette": "stars/armstrong-silhouette.png",
  "cutout": "stars/armstrong-cutout.png",
  "original": "stars/armstrong.jpg",
  "credit": "Photo: NASA, public domain, via Wikimedia Commons",
  "focus": { "x": 0.5, "y": 0.4 }
}
```

| Field | Type | Meaning |
|---|---|---|
| `silhouette` | URL | PNG or WebP. Only its transparency is used: the app fills the shape with the theme's `silhouette` colour. |
| `cutout` | URL | PNG or WebP: the person on a transparent background, for the reveal. |
| `original` | URL | An ordinary photo of the person. |
| `credit` | text, up to 200 | Shown on the answer slide, under the medallion. |
| `focus` | object with `x` and `y`, each 0 to 1 | The centre of the face, as fractions of the width and height. Default `{ "x": 0.5, "y": 0.4 }`. |

Every field is optional. The app picks the first of these that applies:

1. **Prepared**: `silhouette` and `cutout` are both present.
2. **Derived**: `cutout` is present. The app makes the silhouette from the
   cutout's transparency.
3. **On-device**: `original` is present. The app cuts the person out
   itself while it prepares the pack, with on-device image segmentation.
4. **Placeholder**: none of the above, or any step fails. The question
   slide shows a "?" medallion, and the answer slide shows the original
   photo if there is one, or the star's initials beside the name.

`silhouette` and `cutout` must have transparency and the same pixel size;
an image without transparency counts as missing. While it prepares the
pack, the app also reads the transparency itself: a silhouette or cutout
that is less than 5% or more than 95% solid (at least half opaque)
outlines no shape, so the app takes the next step down the order. Such a
picture is not counted as missing, because `check_trivia_server.py`
judges a picture by its first bytes and cannot see this. A cut-out made
on the device is judged the same way, and its largest piece must also
hold at least 30% of what the device found; when it falls short, or the
device cannot run the segmentation at all, the portrait is the
placeholder, and the Ready line does not count that either.

The medallion shows the largest square of a picture, centred on `focus`
as far as the picture's edges allow, cut to a circle; a square picture
shows whole. `focus` also centres the square crop for on-device cutting.
It is used only when `x` and `y` are both numbers from 0 to 1.

### Theme

A theme sets the look of the slides. Themes live in the catalog's `themes`
array. Every field except `id` is optional, and each one the theme leaves
out keeps the value of the built-in `tinkernorth` theme.

```json
{
  "id": "pumpkin",
  "name": "Pumpkin patch",
  "colors": {
    "background": "#1F1A24",
    "accent": "#F28C28",
    "options": ["#F28C28", "#7E57C2", "#43A047", "#FDD835"],
    "rounds": { "mystery_star": "#7E57C2" }
  },
  "glowAlpha": 0.3,
  "fonts": { "display": "fonts/pumpkin-display.ttf" },
  "backgrounds": {
    "default": "themes/pumpkin/night.webp",
    "mystery_star": "themes/pumpkin/moon.webp"
  },
  "decorations": ["themes/pumpkin/bat.png"]
}
```

| Field | Type | Meaning |
|---|---|---|
| `id` | string matching `[a-z0-9-]{1,64}` | Required. Unique among the catalog's themes. |
| `name` | text, up to 60 | A name for people. |
| `colors` | object | The colours below. |
| `glowAlpha` | number, 0 to 1 | How strong the soft glow behind the slide's picture is: the round's colour on questions, `correct` on answers. 0 turns it off. Default 0.22; values outside 0 to 1 are clamped. |
| `fonts` | object | `display` and `body`: font URLs. |
| `backgrounds` | object | Background image URLs, by slide. |
| `decorations` | array of URLs | Up to 4 small images drawn in the top right corner of every slide. |

Colours are `#RRGGBB` in hex, in any case. Other forms (`#RGB`,
`#AARRGGBB`, `#RRGGBBAA`, names such as `red`) are not accepted, and an
invalid colour falls back to its default. Transparency comes only from
number fields such as `glowAlpha`.

| `colors` key | Default | What it paints |
|---|---|---|
| `background` | `#2E3440` | The slide background. |
| `backgroundGradientEnd` | `#3B4252` | The far end of the background gradient, which runs from top left to bottom right. |
| `surface` | `#3B4252` | Cards: answer options, statements, fun facts. |
| `surfaceStroke` | `#434C5E` | The outline of cards. |
| `onBackground` | `#ECEFF4` | Text on the background. |
| `onSurface` | `#ECEFF4` | Text on cards. |
| `muted` | `#AAB4C4` | Quieter text: labels, hints, credits. |
| `accent` | `#88C0D0` | Highlights and headings. |
| `onAccent` | `#2E3440` | Text on `accent`. |
| `correct` | `#A3BE8C` | The right answer, the true card and the answer chip. |
| `onCorrect` | `#2E3440` | Text on `correct`. |
| `incorrect` | `#BF616A` | The false card. |
| `onIncorrect` | `#ECEFF4` | Text on `incorrect`. |
| `options` | `["#D08770", "#5E81AC", "#8FBCBB", "#EBCB8B"]` | The A to D badges. Used only when it holds exactly 4 valid colours. |
| `timerQuestion` | `#EBCB8B` | The countdown bar on question slides. |
| `timerAnswer` | `#A3BE8C` | The countdown bar on answer slides. |
| `timerTrack` | `#3B4252` | The groove behind the countdown bar. The player outlines the whole interval when this colour has less than 3:1 contrast against either gradient endpoint. |
| `silhouette` | `#2E3440` | The mystery star's silhouette. |
| `silhouetteBackdrop` | `#EBCB8B` | The disc behind the silhouette. |
| `rounds` | see below | Each round's chip and glow. |

`rounds` takes a colour per round key: `standard` `#88C0D0`, `odd_one_out`
`#B48EAD`, `where_in_the_world` `#8FBCBB`, `who_said_it` `#81A1C1`,
`true_false` `#D08770`, `finish_the_line` `#D8DEE9`, `mixed_up_title`
`#5E81AC`, `emoji` `#EBCB8B` and `mystery_star` `#BF616A`. A round key is
the `round` of a multiple choice question, or the `type` of any other.

The app merges a theme over `tinkernorth` key by key: inside `colors`,
inside `rounds`, inside `fonts` and inside `backgrounds`. `options` is the
exception: it replaces the default list only as a whole. Round chips and option letters start with whichever of the
theme's darkest and lightest neutrals has higher contrast against the fill.
If that ink falls below 4.5:1, the app uses black or white, whichever is
easier to read. The answer chip and multiple-choice card text use the same
threshold with their theme ink. On an answer slide the other options keep
opaque text while their badges and borders fade. When making a theme,
check ordinary slide text such as recaps and fun facts against the supplied
backgrounds and pictures at normal TV viewing distance.

**Backgrounds.** The keys of `backgrounds` are `default`, `question`,
`answer` and any round key. For each slide the app uses the round key's
image, else `question` or `answer`, else `default`, else the gradient. It
draws the `background` colour at 55% over the image to keep text
readable.

**Fonts.** `fonts.display` sets chips, badges, letter tiles and labels;
`fonts.body` sets everything else. Each is a TrueType or OpenType file of
at most 2 MB whose first four bytes are `00 01 00 00`, `OTTO` or `true`.
The app loads fonts while it prepares a pack, and falls back to its own
(Inter and Roboto Mono) on any problem.

### Audio track

```json
{
  "id": "sneaky-snitch",
  "title": "Sneaky Snitch",
  "artist": "Kevin MacLeod",
  "url": "audio/sneaky-snitch.ogg",
  "license": "CC BY 4.0",
  "attribution": "\"Sneaky Snitch\" Kevin MacLeod (incompetech.com). Licensed under Creative Commons: By Attribution 4.0.",
  "gainDb": -3.0
}
```

| Field | Type | Required | Meaning |
|---|---|---|---|
| `id` | string matching `[a-z0-9-]{1,64}` | yes | Unique among the catalog's tracks. |
| `url` | URL | yes | Ogg Vorbis, Ogg Opus, MP3 or AAC in M4A. |
| `title` | text, up to 60 | no | Used as the display credit when `attribution` is absent. |
| `artist`, `license` | text, up to 60 | no | Descriptive catalog metadata. Include any required artist and licence wording in `attribution`. |
| `attribution` | text, up to 240 | no | Shown on the pause screen and the end screen. Put the credit the licence asks for here. |
| `gainDb` | number, -20 to 0 | no | Lowers the track's volume, in decibels. Default 0; values outside -20 to 0 are clamped. |

The track loops for the whole session, so send a seamless loop.

### Built-in ids

Catalogs and packs can name these without defining them:

| Id | What it is |
|---|---|
| theme `tinkernorth` | TinkerNorth's dark theme, the default. |
| theme `tinkernorth-light` | TinkerNorth's light theme. |
| audio `sneaky-snitch` | "Sneaky Snitch" by Kevin MacLeod (incompetech.com), CC BY 4.0, the default track. |

A catalog theme or track with one of these ids takes their place.

## Validation

The app trusts no document. It checks everything in this contract and
recovers from as much as it can, at the smallest level that works:

| Level | When | What the host sees |
|---|---|---|
| Catalog rejected | The catalog is over 2 MB or not JSON, its `schemaVersion` is missing or not 1, or `packs` is not an array. | The picker explains the server error and shows its last readable list when available. The included pack and saved choices remain available. A `schemaVersion` above 1 shows "This server needs a newer version of Trivia". |
| Catalog entry skipped | An entry's `id`, `title` or `url` is missing or invalid. | The entry is hidden. If all entries are skipped, the picker still offers the included pack and saved choices. |
| Catalog entry disabled | `minAppVersion` is newer than the app. | The entry shows, disabled, with "Needs a newer version of Trivia". |
| Pack rejected | The pack is over 2 MB or not JSON, its `schemaVersion` is missing or not 1, `questions` is missing, or no question is left after skipping. | A saved copy plays if available. Otherwise the player offers Retry. |
| Question skipped | An unknown `type`, a required field missing or of the wrong type, an answer out of range, a broken length or count limit, or a repeated `id`. | The question is left out and counted. |
| Field defaulted | An optional field is invalid: a colour, a URL, an unknown `round`, a number out of range. | That field takes its default. |
| Media degraded | A download, size, dimension or decoding failure. | A placeholder, the theme's colours alone, the built-in fonts or the built-in track. |
| Reported | Anything skipped or degraded. | [One line on the Ready card](#the-ready-line). |

### Rejected documents

A rejected document carries one of these reasons. The app checks them in
this order and stops at the first that applies.

| `RejectReason` | Document | When |
|---|---|---|
| `TooLarge` | catalog, pack | The body is over 2 MB. |
| `NotJson` | catalog, pack | The body is not JSON in UTF-8, nests arrays and objects more than 1000 deep, or its top level is not an object. |
| `MissingSchemaVersion` | catalog, pack | `schemaVersion` is missing, `null` or not a number. |
| `UnsupportedSchemaVersion` | catalog, pack | `schemaVersion` is a number other than 1. Above 1, the app asks for a newer version of itself. |
| `PacksNotArray` | catalog | `packs` is missing or not an array. |
| `MissingQuestions` | pack | `questions` is missing or not an array. |
| `NoValidQuestions` | pack | No question is left after skipping, including when `questions` is empty. |

### Skipped items

Questions, catalog entries, themes and audio tracks are skipped one at a
time, each with one of these reasons:

| `SkipReason` | When |
|---|---|
| `UnknownType` | `type` is not one of the six question types. Such questions come from a newer pack format. |
| `MissingField` | A required field is missing, `null` or an empty string; a required list holds an empty string; or a required URL is not [usable](#usable-urls). |
| `WrongFieldType` | The item is not a JSON object, or a required field has the wrong JSON type: a string where a number belongs, `"true"` for `true`, `1.5` for an index, a list holding a number where text belongs. |
| `InvalidId` | `id` does not match its pattern. |
| `DuplicateId` | An earlier item of the same list was kept with the same `id`. |
| `AnswerOutOfRange` | A multiple choice `answer` is negative, or not less than the number of options. |
| `OptionCount` | A multiple choice question has fewer than 2 or more than 4 options. |
| `DuplicateOptions` | Two options of a multiple choice question are the same string. |
| `BlankCount` | A `finish_the_line` line does not have exactly one blank. |
| `TooLong` | Required text is over its limit. |
| `TooManyItems` | A mystery star has more than 3 clues, or the item comes after the 500th question, the 200th catalog entry, or the 32nd theme or audio track. |
| `TooFewItems` | A mystery star has no clues. |

Each item is checked in this order, and the first failure is its reason:

1. Its position: past the list's limit, `TooManyItems`.
2. It is a JSON object, else `WrongFieldType`.
3. `id`: present (`MissingField`), a string (`WrongFieldType`), matching
   its pattern (`InvalidId`).
4. For a question, `type`: present (`MissingField`), a string
   (`WrongFieldType`), one of the six types (`UnknownType`).
5. The other required fields, in the order of their table: present
   (`MissingField`) and of the right JSON type (`WrongFieldType`). For a
   catalog entry these are `title` then `url`; for an audio track, `url`.
6. The rules of the type, in the order its section lists them. A catalog
   entry's only rule is that `title` is at most 60 characters (`TooLong`).
7. `id` is not taken by an earlier kept item of the same list
   (`DuplicateId`).

So a question that is skipped for any other reason does not claim its
`id`: a later question with the same `id` can still be kept.

### Optional fields

An optional field that is present but invalid is treated as absent, so it
takes its default. The host never sees this; `check_trivia_server.py`
lists such fields as defaulted. In detail:

- A URL that is not [usable](#usable-urls) is missing: no cover, no
  pictogram, or the next step down the [portrait order](#portrait).
- A `round` that is not one of the four plays as `standard`.
- `questionSeconds` and `answerSeconds` that are not integers from 5 to
  300 give 30 in a pack, and the pack's value in a question.
- `gainDb` and `glowAlpha` that are numbers out of range are clamped to the
  nearest end of the range. Of any other type, they take their default.
- A `focus` that is not an object with `x` and `y` from 0 to 1 gives
  `{ "x": 0.5, "y": 0.4 }`.
- Each invalid colour gives its default, and `options` without exactly 4
  valid colours gives the default list.
- A `scrambled` that is not a valid mix of `title` is ignored, and the app
  mixes the letters itself.
- `images` follows the [emoji](#emoji) rules.
- An invalid `minAppVersion`, `language`, `updated`, `questionCount`, pack
  `id`, or `theme` or `audio` id is ignored.
- Optional text of the wrong type is ignored. Optional text over its limit
  is shortened.
- `credits` items after the 50th and `decorations` after the 4th are
  dropped, and so is any item among them that is invalid. A `null` item
  counts as no item.
- An optional object or list of the wrong type, such as a `colors` that is
  a string, is ignored as a whole.

### The Ready line

For an untimed session, the Ready card says "Ready." and lists anything
that was skipped or degraded. Timed shows start as soon as their questions
are ready and the player is visible.

| Part | What it counts |
|---|---|
| "1 question needs a newer version of Trivia", "3 questions need a newer version of Trivia" | Questions skipped as `UnknownType`. |
| "1 question could not be read", "3 questions could not be read" | Questions skipped for any other reason. |
| "1 picture could not be downloaded", "3 pictures could not be downloaded" | Images the pack uses that failed to download or decode, once per URL: pictograms, emoji images, portraits, theme backgrounds and decorations. |
| "the music could not be downloaded" | The pack's own track; the built-in track plays instead. |
| "the theme's fonts could not be loaded" | A theme font; the built-in fonts are used instead. |

The parts that apply are joined as a list: "Ready. 3 questions need a newer
version of Trivia and 2 pictures could not be downloaded." With three or
more, commas separate them and the last follows ", and". Defaulted and
shortened fields are not mentioned. The app shows the line in the device's
language; `check_trivia_server.py` prints it in English.

### Schema and app agree

`api/schema` describes what a server should send; the app accepts more,
because it repairs and skips. One rule ties the two together, and the
app's tests check it against every file in `api/fixtures/` and
`api/sample/`: the app never rejects a document that is valid against the
schemas, within the [size limits](#sizes) and with [usable resolved
URLs](#usable-urls), and skips none of its
questions or entries, except questions of a type it does not know and
later copies of a repeated `id` (JSON Schema cannot require unique ids).
A document that the app has to repair, such as one with an invalid colour
or an over-long fun fact, usually fails schema validation. Two semantic
checks also apply to schema-valid data. The app ignores an `updated` date
that does not exist, such as `2026-02-30`. It also replaces a supplied
`scrambled` that fails the mixed-up title's letter and position rules.
Run the server checker to catch both before publishing.

## Versioning

The `/v1/` path and `"schemaVersion": 1` always go together. Within
version 1, servers may add optional fields, question types and `round`
values at any time: older apps ignore the fields, skip the questions
(counting them as needing a newer version) and play unknown rounds as
`standard`.

Anything else is a breaking change: removing or renaming a field, changing
a field's type or meaning, or making an optional field required. Breaking
changes ship as a new `/v2/` tree, and servers keep serving `/v1/` for at
least 12 months after the first app release that reads `/v2/`.

`minAppVersion` covers the time in between. A pack that only plays well in
a newer app, say because most of its questions use a new type, can say so,
and older apps show it disabled instead of preparing it.

## Checking a server

`scripts/check_trivia_server.py` (Python 3, standard library only) reads a
server the way the app does and prints what the app would make of it: the
Ready line for each pack, then every rejected document, skipped item,
defaulted field and unusable file.

```sh
python3 scripts/check_trivia_server.py https://trivia.example.com
```

It exits with 0 when the catalog and every pack load, and with 1 when one
does not; with `--strict` it also fails when anything is skipped or
degraded. `api/README.md` explains how to host the sample server, how the
fixtures work and how to run the checker against them.
