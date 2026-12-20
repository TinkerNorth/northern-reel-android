#!/usr/bin/env python3
"""Check a Trivia server the way the app reads it.

Fetches the catalog and every pack from a server, applies the rules in docs/api.md
(the same ones the app applies), checks every picture, font and audio track the packs
use, and prints what the app would make of it: the Ready line for each pack, then
every rejected document, skipped item, defaulted field and unusable file.

Usage:
  python3 scripts/check_trivia_server.py https://trivia.example.com
  python3 scripts/check_trivia_server.py http://127.0.0.1:8787    the local sample server
  python3 scripts/check_trivia_server.py --strict URL              also fail on anything
                                                                   skipped or degraded
  python3 scripts/check_trivia_server.py --no-media URL            documents only
  python3 scripts/check_trivia_server.py --fixtures                replay the contract
                                                                   fixtures (api/fixtures)

Exit status: 0 when the catalog and every pack load; 1 when one does not, or with
--strict when anything is skipped, defaulted, shortened or degraded; 2 for bad usage.
--fixtures exits with 1 when any fixture's outcome differs from api/fixtures/expected.json.

The server address is read the way the app reads it (docs/api.md, "The server
address"). Like the release app, the checker wants https; plain http works only for
localhost and 127.0.0.1, the hosts debug builds of the app can reach without TLS.

Needs Python 3.10 or newer, standard library only.
"""

import argparse
import datetime
import http.client
import ipaddress
import json
import re
import socket
import ssl
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from decimal import Decimal
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
EXPECTED_FILE = REPO_ROOT / "api" / "fixtures" / "expected.json"
USER_AGENT = "NorthernReel/check (Python; +https://github.com/TinkerNorth/northern-reel-android)"
TIMEOUT_SECONDS = 15

# docs/api.md, "Limits". 1 MB is 1,048,576 bytes.
MB = 1024 * 1024
DOCUMENT_MAX_BYTES = 2 * MB
IMAGE_MAX_BYTES = 8 * MB
FONT_MAX_BYTES = 2 * MB
AUDIO_MAX_BYTES = 25 * MB
PACK_MAX_BYTES = 250 * MB
IMAGE_MAX_SIDE = 4096
IMAGE_MAX_PIXELS = 16_000_000
MAX_REDIRECTS = 5
MAX_PACKS = 200
MAX_THEMES = 32
MAX_AUDIO = 32
MAX_AUDIO_PLAYLIST = 16
MAX_QUESTIONS = 500
MAX_CREDITS = 50
MAX_DECORATIONS = 4
MAX_URL_LENGTH = 2048
MAX_JSON_DEPTH = 1000
MAX_LANGUAGE_TAG_LENGTH = 35

KNOWN_TYPES = ("multiple_choice", "true_false", "finish_the_line", "mixed_up_title", "emoji", "mystery_star")
ROUNDS = ("standard", "odd_one_out", "where_in_the_world", "who_said_it")
ROUND_KEYS = ROUNDS + KNOWN_TYPES[1:]
COLOR_KEYS = (
    "background", "backgroundGradientEnd", "surface", "surfaceStroke", "onBackground", "onSurface", "muted",
    "accent", "onAccent", "correct", "onCorrect", "incorrect", "onIncorrect", "timerQuestion", "timerAnswer",
    "timerTrack", "silhouette", "silhouetteBackdrop",
)
BACKGROUND_KEYS = ("default", "question", "answer") + ROUND_KEYS

SLUG = re.compile(r"[a-z0-9-]{1,64}")
QUESTION_ID = re.compile(r"[A-Za-z0-9_-]{1,64}")
COLOR = re.compile(r"#[0-9A-Fa-f]{6}")
APP_VERSION = re.compile(r"[0-9]{1,9}\.[0-9]{1,9}\.[0-9]{1,9}")
DATE = re.compile(r"[0-9]{4}-(?:0[1-9]|1[0-2])-(?:0[1-9]|[12][0-9]|3[01])")
LANGUAGE = re.compile(r"[A-Za-z]{2,3}(?:-[A-Za-z0-9]{1,8})*")

# The same rule as the url definition in api/schema/common.schema.json, without the
# anchors (fullmatch anchors it) and with http allowed when the caller allows it.
_URL_CHARS = r"[A-Za-z0-9\-._~:/?#\[\]@!$&'()*+,;=%]"
_AUTHORITY = r"(?:[A-Za-z0-9\-._~!$&'()*+,;=%]+|\[[A-Za-z0-9\-._~!$&'()*+,;=:%]+\])(?::[0-9]*)?"
_URL_TAIL = (
    r"(?!.*%(?![0-9A-Fa-f]{2}))"
    rf"(?:(?:SCHEME:)?//{_AUTHORITY}(?:[/?#]{_URL_CHARS}*)?"
    rf"|(?![A-Za-z][A-Za-z0-9+.\-]*:)(?!//){_URL_CHARS}+)"
)
URL_HTTPS = re.compile(_URL_TAIL.replace("SCHEME", "[Hh][Tt][Tt][Pp][Ss]"), re.S)
URL_HTTP_TOO = re.compile(_URL_TAIL.replace("SCHEME", "[Hh][Tt][Tt][Pp][Ss]?"), re.S)
LOOPBACK_HOSTS = ("localhost", "127.0.0.1")

# Required text: over the limit skips the item (TooLong). Optional text: shortened.
REQUIRED_TEXT_LIMITS = {"prompt": 200, "statement": 200, "line": 200, "option": 60, "answer": 60, "name": 60,
                        "clue": 120, "emoji": 64, "entryTitle": 60}
MIXED_UP_MAX_CHARACTERS = 32
MIXED_UP_MAX_WORDS = 5
DEFAULT_FOCUS = {"x": 0.5, "y": 0.4}


class UrlPolicy:
    """Which URLs may be fetched. The release app: https only. A debug build: also http,
    which its network configuration lets reach only localhost and 127.0.0.1."""

    def __init__(self, http_hosts=()):
        self.http_hosts = frozenset(host.lower() for host in http_hosts)

    def parts(self, url):
        """Return the parsed, requestable absolute URL, regardless of platform transport policy."""
        syntax = URL_HTTP_TOO if self.http_hosts else URL_HTTPS
        if len(url) > MAX_URL_LENGTH or not syntax.fullmatch(url):
            return None
        try:
            parts = urllib.parse.urlsplit(url)
            parts.port  # validates a port, including its range
            if parts.netloc.startswith("["):
                ipaddress.IPv6Address(parts.hostname)
        except ValueError:
            return None
        return parts if parts.hostname and parts.scheme.lower() in ("http", "https") else None

    def allows(self, url):
        parts = self.parts(url)
        return parts is not None and (parts.scheme.lower() == "https" or parts.hostname.lower() in self.http_hosts)


RELEASE = UrlPolicy()


def resolve_url(value, base, policy):
    """Resolve a URL field against its document's final URL, or None when it is not usable."""
    if not isinstance(value, str) or not value or len(value) > MAX_URL_LENGTH:
        return None
    if not (URL_HTTP_TOO if policy.http_hosts else URL_HTTPS).fullmatch(value):
        return None
    resolved = rfc3986_join(base, value)
    return resolved if policy.parts(resolved) is not None else None


# RFC 3986 section 5, which docs/api.md names. urllib.parse.urljoin differs from it: it drops empty
# path segments ("a//b") when it merges paths, and keeps "." and ".." in absolute and //host
# references, so it would resolve some URLs differently from the app.
_URI_REFERENCE = re.compile(r"(?:([^:/?#]+):)?(?://([^/?#]*))?([^?#]*)(?:\?([^#]*))?(?:#(.*))?", re.S)


def rfc3986_join(base, reference):
    """reference resolved against base (RFC 3986 section 5.2.2, strict), without its fragment."""
    b_scheme, b_authority, b_path, b_query, _ = _URI_REFERENCE.fullmatch(base).groups()
    scheme, authority, path, query, _ = _URI_REFERENCE.fullmatch(reference).groups()
    if scheme is not None:
        path = _remove_dot_segments(path)
    elif authority is not None:
        scheme, path = b_scheme, _remove_dot_segments(path)
    elif not path:
        scheme, authority, path = b_scheme, b_authority, b_path
        query = b_query if query is None else query
    else:
        merged = path if path.startswith("/") else _merge_paths(b_authority, b_path, path)
        scheme, authority, path = b_scheme, b_authority, _remove_dot_segments(merged)
    return (
        (f"{scheme.lower()}:" if scheme is not None else "")
        + (f"//{authority}" if authority is not None else "")
        + path
        + (f"?{query}" if query is not None else "")
    )


def _merge_paths(base_authority, base_path, path):
    if base_authority is not None and not base_path:
        return "/" + path
    return base_path[: base_path.rfind("/") + 1] + path


def _remove_dot_segments(path):
    output = ""
    while path:
        if path.startswith("../"):
            path = path[3:]
        elif path.startswith("./") or path.startswith("/./"):
            path = path[2:]
        elif path == "/.":
            path = "/"
        elif path.startswith("/../") or path == "/..":
            path = "/" + path[4:]
            output = output[: max(output.rfind("/"), 0)]
        elif path in (".", ".."):
            path = ""
        else:
            end = path.find("/", 1)
            end = len(path) if end < 0 else end
            output, path = output + path[:end], path[end:]
    return output


class Skip(Exception):
    """An item is skipped; reason is a SkipReason from docs/api.md."""

    def __init__(self, reason):
        super().__init__(reason)
        self.reason = reason


class Report:
    """What the app would note while reading one document (docs/api.md, Validation)."""

    def __init__(self, base, policy):
        self.base = base
        self.policy = policy
        self.skipped = []
        self.defaulted = []
        self.clamped = []
        self.truncated = []
        self.resolved = {}
        self.media = []

    def skip(self, at, item, reason):
        entry = {"at": at, "reason": reason}
        if isinstance(item, dict) and isinstance(item.get("id"), str):
            entry["id"] = item["id"]
        self.skipped.append(entry)

    def url(self, obj, key, at, kind=None, role=None):
        """An optional URL field or list item: the resolved URL, or None (defaulted when invalid)."""
        value = obj[key] if isinstance(obj, list) else obj.get(key)
        if value is None:
            return None
        resolved = resolve_url(value, self.base, self.policy)
        if resolved is None:
            self.defaulted.append(f"{at}/{key}")
            return None
        self.resolved[f"{at}/{key}"] = resolved
        if kind:
            self.media.append({"at": f"{at}/{key}", "url": resolved, "kind": kind, "role": role or key})
        return resolved

    def text(self, obj, key, limit, at):
        """Optional text: None, the text, or the text shortened to the limit with an ellipsis."""
        value = obj.get(key)
        if value is None:
            return None
        if not isinstance(value, str):
            self.defaulted.append(f"{at}/{key}")
            return None
        if len(value) > limit:
            self.truncated.append(f"{at}/{key}")
            return value[: limit - 1] + "…"
        return value

    def matching(self, obj, key, pattern, at):
        """An optional string that must match a pattern, else defaulted."""
        value = obj.get(key)
        if value is None:
            return None
        if not isinstance(value, str) or not pattern.fullmatch(value):
            self.defaulted.append(f"{at}/{key}")
            return None
        return value


def decimal_number(literal):
    """Read JSON digits exactly and bound exponents outside every representable app value."""
    mantissa, separator, exponent = literal.lower().partition("e")
    if not separator:
        return Decimal(mantissa)
    bound = len(mantissa) + 400
    digits = exponent.lstrip("+-").lstrip("0")
    magnitude = bound if len(digits) > len(str(bound)) else min(int(digits or "0"), bound)
    power = -magnitude if exponent.startswith("-") else magnitude
    return Decimal(f"{mantissa}e{power}")


def is_number(value):
    return isinstance(value, (int, float, Decimal)) and not isinstance(value, bool)


def is_integer(value):
    if isinstance(value, Decimal):
        return value == value.to_integral_value()
    return isinstance(value, int) and not isinstance(value, bool) or isinstance(value, float) and value.is_integer()


def required_text(obj, key):
    """A required text field, or Skip(MissingField / WrongFieldType)."""
    value = obj.get(key)
    if value is None or value == "":
        raise Skip("MissingField")
    if not isinstance(value, str):
        raise Skip("WrongFieldType")
    return value


def required_text_list(obj, key):
    """A required list of text, or Skip. Empty or null items count as missing."""
    value = obj.get(key)
    if value is None:
        raise Skip("MissingField")
    if not isinstance(value, list):
        raise Skip("WrongFieldType")
    for item in value:
        if item is None or item == "":
            raise Skip("MissingField")
        if not isinstance(item, str):
            raise Skip("WrongFieldType")
    return value


def required_id(obj, pattern):
    value = obj.get("id")
    if value is None or value == "":
        raise Skip("MissingField")
    if not isinstance(value, str):
        raise Skip("WrongFieldType")
    if not pattern.fullmatch(value):
        raise Skip("InvalidId")
    return value


def too_long(text, limit):
    if len(text) > limit:
        raise Skip("TooLong")


class Rejected(Exception):
    """A whole document is rejected; reason is a RejectReason from docs/api.md."""

    def __init__(self, reason):
        super().__init__(reason)
        self.reason = reason


def _no_constants(name):
    raise ValueError(f"{name} is not JSON")


_JSON_STRING = re.compile(r'"(?:[^"\\]|\\.)*"', re.S)


def _nests_deeper_than(text, limit):
    """Whether arrays and objects nest deeper than limit, outside strings. The app refuses such a
    document as NotJson whatever this Python's json module would make of it."""
    depth = 0
    for character in _JSON_STRING.sub("", text):
        if character in "[{":
            depth += 1
            if depth > limit:
                return True
        elif character in "]}":
            depth -= 1
    return False


def read_object(data):
    """Bounded strict JSON object shared by versioned documents and standalone fixtures."""
    if len(data) > DOCUMENT_MAX_BYTES:
        raise Rejected("TooLarge")
    try:
        text = data.decode("utf-8")
        if _nests_deeper_than(text, MAX_JSON_DEPTH):
            raise ValueError("nested too deep")
        doc = json.loads(text, parse_constant=_no_constants, parse_int=decimal_number, parse_float=decimal_number)
    except (UnicodeDecodeError, ValueError, RecursionError):
        raise Rejected("NotJson") from None
    if not isinstance(doc, dict):
        raise Rejected("NotJson")
    return doc


def read_document(data):
    doc = read_object(data)
    version = doc.get("schemaVersion")
    if not is_number(version):
        raise Rejected("MissingSchemaVersion")
    if version != 1:
        raise Rejected("UnsupportedSchemaVersion")
    return doc


def seconds(obj, key, at, report):
    value = obj.get(key)
    if value is None:
        return None
    if not is_integer(value) or not 5 <= value <= 300:
        report.defaulted.append(f"{at}/{key}")
        return None
    return int(value)


def clamped_number(obj, key, low, high, at, report):
    value = obj.get(key)
    if value is None:
        return None
    if not is_number(value):
        report.defaulted.append(f"{at}/{key}")
        return None
    if value < low or value > high:
        report.clamped.append(f"{at}/{key}")
        return min(max(value, low), high)
    return value


def optional_object(obj, key, at, report):
    value = obj.get(key)
    if value is None:
        return None
    if not isinstance(value, dict):
        report.defaulted.append(f"{at}/{key}")
        return None
    return value


def optional_list(obj, key, at, report):
    value = obj.get(key)
    if value is None:
        return None
    if not isinstance(value, list):
        report.defaulted.append(f"{at}/{key}")
        return None
    return value


def parse_theme(theme, at, report):
    """A theme's fields after its id: every field optional and defaulted on its own."""
    report.text(theme, "name", 60, at)
    colors = optional_object(theme, "colors", at, report)
    if colors is not None:
        for key in COLOR_KEYS:
            report.matching(colors, key, COLOR, f"{at}/colors")
        options = colors.get("options")
        if options is not None and not (
            isinstance(options, list)
            and len(options) == 4
            and all(isinstance(c, str) and COLOR.fullmatch(c) for c in options)
        ):
            report.defaulted.append(f"{at}/colors/options")
        rounds = optional_object(colors, "rounds", f"{at}/colors", report)
        if rounds is not None:
            for key in ROUND_KEYS:
                report.matching(rounds, key, COLOR, f"{at}/colors/rounds")
    clamped_number(theme, "glowAlpha", 0, 1, at, report)
    fonts = optional_object(theme, "fonts", at, report)
    if fonts is not None:
        for key in ("display", "body"):
            report.url(fonts, key, f"{at}/fonts", kind="font", role=f"font {key}")
    backgrounds = optional_object(theme, "backgrounds", at, report)
    if backgrounds is not None:
        for key in BACKGROUND_KEYS:
            report.url(backgrounds, key, f"{at}/backgrounds", kind="image", role=f"background {key}")
    decorations = optional_list(theme, "decorations", at, report)
    for index, _item in enumerate(decorations or []):
        if index >= MAX_DECORATIONS:
            report.truncated.append(f"{at}/decorations")
            break
        report.url(decorations, index, f"{at}/decorations", kind="image", role="decoration")


def parse_audio(track, at, report):
    """An audio track's fields after its id and url."""
    for key in ("title", "artist", "license"):
        report.text(track, key, 60, at)
    report.text(track, "attribution", 240, at)
    clamped_number(track, "gainDb", -20, 0, at, report)


def words(text):
    """Words of a mixed-up title: runs of characters without a space (U+0020)."""
    return [word for word in text.split(" ") if word]


def required_answer(question, valid):
    answer = question.get("answer")
    if answer is None:
        raise Skip("MissingField")
    if not valid(answer):
        raise Skip("WrongFieldType")
    return answer


def rules_multiple_choice(question):
    prompt = required_text(question, "prompt")
    options = required_text_list(question, "options")
    answer = required_answer(question, is_integer)
    too_long(prompt, REQUIRED_TEXT_LIMITS["prompt"])
    if not 2 <= len(options) <= 4:
        raise Skip("OptionCount")
    for option in options:
        too_long(option, REQUIRED_TEXT_LIMITS["option"])
    if len(set(options)) != len(options):
        raise Skip("DuplicateOptions")
    if not 0 <= answer < len(options):
        raise Skip("AnswerOutOfRange")


def rules_true_false(question):
    statement = required_text(question, "statement")
    required_answer(question, lambda value: isinstance(value, bool))
    too_long(statement, REQUIRED_TEXT_LIMITS["statement"])


def rules_finish_the_line(question):
    line = required_text(question, "line")
    answer = required_text(question, "answer")
    too_long(line, REQUIRED_TEXT_LIMITS["line"])
    too_long(answer, REQUIRED_TEXT_LIMITS["answer"])
    if line.count("_") != 4 or "____" not in line:
        raise Skip("BlankCount")


def rules_mixed_up_title(question):
    title = required_text(question, "title")
    if not words(title):
        raise Skip("MissingField")
    if len(words(title)) > MIXED_UP_MAX_WORDS or len(title.replace(" ", "")) > MIXED_UP_MAX_CHARACTERS:
        raise Skip("TooLong")


def rules_emoji(question):
    emoji = required_text(question, "emoji")
    answer = required_text(question, "answer")
    too_long(emoji, REQUIRED_TEXT_LIMITS["emoji"])
    too_long(answer, REQUIRED_TEXT_LIMITS["answer"])


def rules_mystery_star(question):
    name = required_text(question, "name")
    clues = required_text_list(question, "clues")
    too_long(name, REQUIRED_TEXT_LIMITS["name"])
    if not clues:
        raise Skip("TooFewItems")
    if len(clues) > 3:
        raise Skip("TooManyItems")
    for clue in clues:
        too_long(clue, REQUIRED_TEXT_LIMITS["clue"])


RULES = {
    "multiple_choice": rules_multiple_choice,
    "true_false": rules_true_false,
    "finish_the_line": rules_finish_the_line,
    "mixed_up_title": rules_mixed_up_title,
    "emoji": rules_emoji,
    "mystery_star": rules_mystery_star,
}


def check_question(question):
    """Steps 2 to 6 of the check order (docs/api.md, Skipped items). Returns the type."""
    if not isinstance(question, dict):
        raise Skip("WrongFieldType")
    required_id(question, QUESTION_ID)
    kind = question.get("type")
    if kind is None or kind == "":
        raise Skip("MissingField")
    if not isinstance(kind, str):
        raise Skip("WrongFieldType")
    if kind not in RULES:
        raise Skip("UnknownType")
    RULES[kind](question)
    return kind


def valid_scramble(title, scrambled):
    """Each word a mix of the same word of title, with non-letters in place, and one word changed."""
    title_words, scrambled_words = words(title), words(scrambled)
    if len(title_words) != len(scrambled_words):
        return False
    for plain, mixed in zip(title_words, scrambled_words):
        if len(plain) != len(mixed):
            return False
        for a, b in zip(plain, mixed):
            if a.isalpha() != b.isalpha() or (not a.isalpha() and a != b):
                return False
        if sorted(c for c in plain if c.isalpha()) != sorted(c for c in mixed if c.isalpha()):
            return False
    return title_words != scrambled_words


def read_portrait(question, at, report):
    """A mystery star's portrait mode before any download: Prepared, Derived, OnDevice or Placeholder."""
    portrait = optional_object(question, "portrait", at, report)
    if portrait is None:
        return "Placeholder"
    at = f"{at}/portrait"
    silhouette = report.url(portrait, "silhouette", at, kind="image", role="silhouette")
    cutout = report.url(portrait, "cutout", at, kind="image", role="cutout")
    original = report.url(portrait, "original", at, kind="image", role="original")
    report.text(portrait, "credit", 200, at)
    focus = portrait.get("focus")
    if focus is not None and not (
        isinstance(focus, dict) and all(is_number(focus.get(k)) and 0 <= focus.get(k) <= 1 for k in ("x", "y"))
    ):
        report.defaulted.append(f"{at}/focus")
    if silhouette and cutout:
        return "Prepared"
    if cutout:
        return "Derived"
    return "OnDevice" if original else "Placeholder"


def read_question(question, kind, at, report):
    """The optional fields of a kept question. Returns the portrait mode of a mystery star."""
    report.text(question, "funFact", 240, at)
    report.text(question, "movie", 60, at)
    report.url(question, "image", at, kind="image", role="pictogram")
    seconds(question, "questionSeconds", at, report)
    seconds(question, "answerSeconds", at, report)
    if kind == "multiple_choice" and question.get("round") is not None and question.get("round") not in ROUNDS:
        report.defaulted.append(f"{at}/round")
    elif kind == "finish_the_line":
        report.text(question, "fullLine", 260, at)
        report.text(question, "speaker", 60, at)
    elif kind == "mixed_up_title":
        report.text(question, "hint", 120, at)
        scrambled = question.get("scrambled")
        if scrambled is not None and not (isinstance(scrambled, str) and valid_scramble(question["title"], scrambled)):
            report.defaulted.append(f"{at}/scrambled")
    elif kind == "emoji":
        images = question.get("images")
        if images is not None:
            usable = isinstance(images, list) and 1 <= len(images) <= 8
            resolved = [resolve_url(image, report.base, report.policy) for image in images] if usable else []
            if not usable or None in resolved:
                report.defaulted.append(f"{at}/images")
            else:
                for index, url in enumerate(resolved):
                    report.resolved[f"{at}/images/{index}"] = url
                    report.media.append({"at": f"{at}/images/{index}", "url": url, "kind": "image", "role": "emoji"})
    elif kind == "mystery_star":
        report.text(question, "reveal", 120, at)
        return read_portrait(question, at, report)
    return None


def parse_pack(doc, report):
    questions = doc.get("questions")
    if not isinstance(questions, list):
        raise Rejected("MissingQuestions")
    kept_ids, kept, portraits = set(), [], {}
    for index, question in enumerate(questions):
        at = f"/questions/{index}"
        try:
            if index >= MAX_QUESTIONS:
                raise Skip("TooManyItems")
            kind = check_question(question)
            if question["id"] in kept_ids:
                raise Skip("DuplicateId")
        except Skip as skip:
            report.skip(at, question, skip.reason)
            continue
        kept_ids.add(question["id"])
        kept.append(question)
        mode = read_question(question, kind, at, report)
        if kind == "mystery_star":
            portraits[question["id"]] = mode
    if not kept:
        raise Rejected("NoValidQuestions")
    report.matching(doc, "id", SLUG, "")
    report.text(doc, "title", 60, "")
    seconds(doc, "questionSeconds", "", report)
    seconds(doc, "answerSeconds", "", report)
    report.matching(doc, "theme", SLUG, "")
    report.matching(doc, "audio", SLUG, "")
    read_audio_playlist(doc, "", report)
    credits = optional_list(doc, "credits", "", report)
    for index, credit in enumerate(credits or []):
        if index >= MAX_CREDITS:
            report.truncated.append("/credits")
            break
        if credit is None:
            continue
        if not isinstance(credit, str) or not credit:
            report.defaulted.append(f"/credits/{index}")
        elif len(credit) > 200:
            report.truncated.append(f"/credits/{index}")
    return {"doc": doc, "questions": kept, "portraits": portraits}


def version_tuple(text):
    return tuple(int(part) for part in text.split("."))


def required_url(item, report):
    """A required URL (catalog entry url, audio track url): unusable counts as missing."""
    value = item.get("url")
    if value is None or value == "":
        raise Skip("MissingField")
    if not isinstance(value, str):
        raise Skip("WrongFieldType")
    resolved = resolve_url(value, report.base, report.policy)
    if resolved is None:
        raise Skip("MissingField")
    return resolved


def check_entry(entry, report):
    title = required_text(entry, "title")
    url = required_url(entry, report)
    too_long(title, REQUIRED_TEXT_LIMITS["entryTitle"])
    return url


def read_entry(entry, at, url, report, app_version):
    """The optional fields of a kept pack entry. Returns True when the entry shows disabled."""
    report.resolved[f"{at}/url"] = url
    report.text(entry, "description", 200, at)
    count = entry.get("questionCount")
    if count is not None and not (is_integer(count) and 0 <= count <= MAX_QUESTIONS):
        report.defaulted.append(f"{at}/questionCount")
    language = entry.get("language")
    if language is not None and not (isinstance(language, str) and len(language) <= MAX_LANGUAGE_TAG_LENGTH and LANGUAGE.fullmatch(language)):
        report.defaulted.append(f"{at}/language")
    report.text(entry, "audience", 40, at)
    report.url(entry, "cover", at, kind="image", role="cover")
    report.matching(entry, "theme", SLUG, at)
    report.matching(entry, "audio", SLUG, at)
    read_audio_playlist(entry, at, report)
    updated = entry.get("updated")
    if updated is not None:
        try:
            if not (isinstance(updated, str) and DATE.fullmatch(updated) and datetime.date.fromisoformat(updated)):
                raise ValueError
        except ValueError:
            report.defaulted.append(f"{at}/updated")
    needed = report.matching(entry, "minAppVersion", APP_VERSION, at)
    return needed is not None and version_tuple(needed) > version_tuple(app_version)


def read_audio_playlist(obj, at, report):
    """Optional ordered audioPlaylist field on pack, entry, or catalog defaults."""
    items = optional_list(obj, "audioPlaylist", at, report)
    kept = []
    for index, slug in enumerate(items or []):
        if index >= MAX_AUDIO_PLAYLIST:
            report.truncated.append(f"{at}/audioPlaylist")
            break
        if slug is None:
            continue
        if isinstance(slug, str) and SLUG.fullmatch(slug):
            kept.append(slug)
        else:
            report.defaulted.append(f"{at}/audioPlaylist/{index}")
    return kept


def choose_audio_playlist(candidates, fallback_id, defined, built_in):
    for raw in candidates:
        if not isinstance(raw, list):
            continue
        valid = [s for s in raw[:MAX_AUDIO_PLAYLIST] if isinstance(s, str) and SLUG.fullmatch(s)]
        known = [s for s in valid if s in defined or s in built_in]
        if known:
            return [s for s in known if s in defined]
    return [fallback_id] if fallback_id in defined else []


def check_audio(track, report):
    return required_url(track, report)


def read_audio(track, at, url, report):
    report.resolved[f"{at}/url"] = url
    report.media.append({"at": f"{at}/url", "url": url, "kind": "audio", "role": "music"})
    parse_audio(track, at, report)


def parse_list(doc, key, limit, report, check, read):
    """Skip the items of a catalog list one by one (docs/api.md, Skipped items); read the kept ones."""
    items = doc[key] if key == "packs" else optional_list(doc, key, "", report)
    kept_ids, kept = set(), []
    for index, item in enumerate(items or []):
        at = f"/{key}/{index}"
        try:
            if index >= limit:
                raise Skip("TooManyItems")
            if not isinstance(item, dict):
                raise Skip("WrongFieldType")
            item_id = required_id(item, SLUG)
            checked = check(item, report)
            if item_id in kept_ids:
                raise Skip("DuplicateId")
        except Skip as skip:
            report.skip(at, item, skip.reason)
            continue
        kept_ids.add(item_id)
        kept.append({"id": item_id, "at": at, "item": item, "extra": read(item, at, checked)})
    return kept


def parse_catalog(doc, report, app_version):
    if not isinstance(doc.get("packs"), list):
        raise Rejected("PacksNotArray")
    defaults = optional_object(doc, "defaults", "", report)
    if defaults is not None:
        report.matching(defaults, "theme", SLUG, "/defaults")
        report.matching(defaults, "audio", SLUG, "/defaults")
        read_audio_playlist(defaults, "/defaults", report)
    themes = parse_list(doc, "themes", MAX_THEMES, report, lambda item, rep: None,
                        lambda item, at, _: parse_theme(item, at, report))
    audio = parse_list(doc, "audio", MAX_AUDIO, report, check_audio,
                       lambda item, at, url: read_audio(item, at, url, report))
    packs = parse_list(doc, "packs", MAX_PACKS, report, check_entry,
                       lambda item, at, url: read_entry(item, at, url, report, app_version))
    return {
        "defaults": defaults or {},
        "packs": packs,
        "themes": {theme["id"]: theme for theme in themes},
        "audio": {track["id"]: track for track in audio},
        "disabled": [entry["id"] for entry in packs if entry["extra"]],
    }


def parse_standalone(kind, data, report):
    """A theme or audio track on its own, as the theme and audio fixtures hold them."""
    try:
        doc = read_object(data)
        required_id(doc, SLUG)
        url = check_audio(doc, report) if kind == "audio" else None
    except (Rejected, Skip):
        # The standalone app reader returns null for every unusable theme or track.
        raise Rejected("an unusable id or url") from None
    if kind == "audio":
        read_audio(doc, "", url, report)
    else:
        parse_theme(doc, "", report)


def evaluate(kind, data, base, policy, app_version):
    """Read one document like the app. Returns (client block as in expected.json, report, result)."""
    report = Report(base, policy)
    try:
        if kind in ("catalog", "pack"):
            doc = read_document(data)
            result = parse_catalog(doc, report, app_version) if kind == "catalog" else parse_pack(doc, report)
        else:
            result = parse_standalone(kind, data, report)
    except Rejected as rejected:
        return {"outcome": "Rejected", "reason": rejected.reason}, report, None
    client = {"outcome": "Ok"}
    if kind == "catalog":
        client.update(packs=len(result["packs"]), themes=len(result["themes"]), audio=len(result["audio"]))
        if result["disabled"]:
            client["disabled"] = result["disabled"]
    elif kind == "pack":
        client["questions"] = len(result["questions"])
        if result["portraits"]:
            client["portraits"] = result["portraits"]
    for key in ("skipped", "defaulted", "clamped", "truncated"):
        if getattr(report, key):
            client[key] = getattr(report, key)
    return client, report, result


def compare(expected, actual, report):
    """The differences between an expected client block and what the rules produced."""
    problems = []
    for key in ("outcome", "reason", "packs", "themes", "audio", "questions"):
        if expected.get(key) != actual.get(key):
            problems.append(f"{key}: expected {expected.get(key)!r}, got {actual.get(key)!r}")
    for key in ("disabled", "defaulted", "clamped", "truncated"):
        if sorted(expected.get(key, [])) != sorted(actual.get(key, [])):
            problems.append(f"{key}: expected {sorted(expected.get(key, []))}, got {sorted(actual.get(key, []))}")

    def skips(block):
        return sorted((s["at"], s.get("id"), s["reason"]) for s in block.get("skipped", []))

    if skips(expected) != skips(actual):
        problems.append(f"skipped: expected {skips(expected)}, got {skips(actual)}")
    if expected.get("portraits", {}) != actual.get("portraits", {}):
        problems.append(f"portraits: expected {expected.get('portraits', {})}, got {actual.get('portraits', {})}")
    for pointer, url in expected.get("resolvedUrls", {}).items():
        if report.resolved.get(pointer) != url:
            problems.append(f"resolvedUrls {pointer}: expected {url}, got {report.resolved.get(pointer)}")
    return problems


def run_fixtures(expected_file):
    """Replay every fixture and sample document through the rules and compare with expected.json."""
    spec = json.loads(expected_file.read_text(encoding="utf-8"))
    policy = UrlPolicy(LOOPBACK_HOSTS) if spec.get("allowCleartext") else RELEASE
    roots = {"fixtures": expected_file.parent, "sample": expected_file.parent.parent / "sample"}
    failures, listed = 0, set()
    for section, root in roots.items():
        for entry in spec.get(section, []):
            path = root / entry["file"]
            listed.add(path.resolve())
            base = entry.get("baseUrl") or spec["baseUrls"][entry["kind"]]
            try:
                actual, report, _result = evaluate(entry["kind"], path.read_bytes(), base, policy, spec["appVersion"])
                problems = compare(entry["client"], actual, report)
            except (OSError, ValueError) as error:
                problems = [str(error)]
            failures += bool(problems)
            if problems:
                print(f"FAIL {section}/{entry['file']}")
            for problem in problems:
                print(f"       {problem}")
    for folder in ("valid", "invalid"):
        for path in sorted((expected_file.parent / folder).glob("*.json")):
            if path.resolve() not in listed:
                failures += 1
                print(f"FAIL fixtures/{folder}/{path.name}: not listed in {expected_file.name}")
    print(f"{failures} of {len(listed)} documents differ from {expected_file.name}" if failures else
          f"All {len(listed)} documents match {expected_file.name}.")
    return 1 if failures else 0


# ── Talking to a server ─────────────────────────────────────────────────────────────────


def catalog_url(address):
    """The catalog URL for a server address, derived like the app does (docs/api.md,
    "The server address"). Raises ValueError with the reason the app would refuse it."""
    text = address.strip()
    if "://" not in text:
        text = "https://" + text
    try:
        parts = urllib.parse.urlsplit(text)
        parts.port  # noqa: B018 - raises ValueError for a port that is not a number
    except ValueError:
        raise ValueError("this is not a web address") from None
    scheme, host = parts.scheme.lower(), (parts.hostname or "").lower()
    if scheme not in ("https", "http"):
        raise ValueError(f"{scheme}: addresses do not work; use https")
    if not host:
        raise ValueError("the address has no host")
    if "@" in parts.netloc:
        raise ValueError("the address holds a user name or password")
    if "?" in text or "#" in text:
        raise ValueError("the address holds a query or a fragment")
    if not URL_HTTP_TOO.fullmatch(text):
        raise ValueError("the address holds characters a URL cannot (encode them as %XX)")
    result = text
    if not parts.path.lower().endswith(".json"):
        path = parts.path if parts.path.endswith("/") else parts.path + "/"
        result = rfc3986_join(urllib.parse.urlunsplit((parts.scheme, parts.netloc, path, "", "")), "v1/catalog.json")
    if not UrlPolicy(LOOPBACK_HOSTS).parts(result):
        raise ValueError("the resolved catalog address exceeds the URL limit or has an invalid authority")
    return result


class _NoRedirects(urllib.request.HTTPRedirectHandler):
    """Redirects are followed by hand, to apply the app's rules to each hop."""

    def redirect_request(self, *args, **kwargs):
        return None


_OPENER = urllib.request.build_opener(_NoRedirects())
REDIRECTS = (301, 302, 303, 307, 308)


class Response:
    def __init__(self, url):
        self.url = url
        self.status = None
        self.error = None
        self.transient = False
        self.over_limit = False
        self.body = b""
        self.size = None

    @property
    def ok(self):
        return self.error is None


def status_message(status, document):
    """What the app makes of an HTTP status (docs/api.md, Responses). document is "catalog",
    "pack", or None for media, which simply count as missing."""
    if document is None:
        return f"HTTP {status}"
    if status in (404, 410) and document == "catalog":
        return f"{status}: the app shows \"No trivia found at this address\""
    if status in (401, 403):
        return f"{status}: the app shows \"The server refused access\""
    if status in (408, 429) or 500 <= status <= 599:
        return f"{status}: a temporary failure; the app tries again once, then offers Retry"
    return f"{status}: the app shows an error"


def fetch(url, policy, max_bytes, document=None):
    """Check the whole download. Only a temporary document failure gets a second request."""
    response = _fetch_once(url, policy, max_bytes, document)
    if document and response.transient:
        time.sleep(2)
        return _fetch_once(url, policy, max_bytes, document)
    return response


def _fetch_once(url, policy, max_bytes, document):
    response = Response(url)
    for _hop in range(MAX_REDIRECTS + 1):
        if not policy.allows(response.url):
            response.error = "the app does not fetch this URL (https only, http only for localhost in debug builds)"
            return response
        headers = {"User-Agent": USER_AGENT, "Accept-Encoding": "identity"}
        try:
            with _OPENER.open(urllib.request.Request(response.url, headers=headers), timeout=TIMEOUT_SECONDS) as reply:
                response.status = reply.status
                if reply.status != 200:
                    response.error = status_message(reply.status, document)
                    response.transient = reply.status in (408, 429) or 500 <= reply.status <= 599
                    return response
                return _read(reply, response, max_bytes, document)
        except urllib.error.HTTPError as error:
            response.status = error.code
            location = error.headers.get("Location")
            error.close()
            if error.code not in REDIRECTS:
                response.transient = error.code in (408, 429) or 500 <= error.code <= 599
                response.error = status_message(error.code, document)
                return response
            if not location:
                response.error = f"{error.code} redirect without a Location"
                return response
            target = rfc3986_join(response.url, location)
            if response.url.lower().startswith("https:") and target.lower().startswith("http:"):
                response.error = f"redirects from https to http ({target}), which the app never follows"
                return response
            response.url = target
        except (urllib.error.URLError, OSError, ValueError, http.client.HTTPException) as error:
            reason = getattr(error, "reason", error)
            response.transient = not isinstance(reason, (ssl.SSLError, ValueError))
            if isinstance(reason, ssl.SSLError):
                response.error = f"the app shows \"Couldn't make a secure connection\" ({reason})"
            elif isinstance(reason, (TimeoutError, socket.timeout)):
                response.error = "timed out: the app tries again once, then offers Retry"
            else:
                response.error = f"could not connect ({reason}): the app tries again once, then offers Retry"
            return response
    response.error = f"more than {MAX_REDIRECTS} redirects"
    return response


def _read(reply, response, max_bytes, document):
    length = reply.headers.get("Content-Length", "").strip()
    digits = length.lstrip("0") if length.isascii() and length.isdigit() else None
    declared = None
    if digits is not None:
        # A length too large to parse is also larger than this download's cap.
        declared = max_bytes + 1 if len(digits) > len(str(max_bytes)) else int(digits or "0")
    if declared is not None and declared > max_bytes:
        response.over_limit = True
        response.error = f"over the {max_bytes:,}-byte limit"
        return response
    kept = bytearray()
    keep_bytes = max_bytes if document else PROBE_BYTES
    size = 0
    while True:
        chunk = reply.read(min(65536, max_bytes + 1 - size))
        if not chunk:
            break
        size += len(chunk)
        if size > max_bytes:
            response.over_limit = True
            response.error = f"over the {max_bytes:,}-byte limit"
            return response
        if len(kept) < keep_bytes:
            kept.extend(chunk[:keep_bytes - len(kept)])
    if declared is not None and size != declared:
        response.error = f"incomplete response: received {size:,} of {declared:,} bytes"
        response.transient = True
        return response
    response.body, response.size = bytes(kept), size
    return response


# ── Recognising media from their first bytes, as the app does ──────────────────────────

PROBE_BYTES = 256 * 1024
_JPEG_FRAMES = {0xC0, 0xC1, 0xC2, 0xC3, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF}


def sniff_image(head):
    """(format, width, height, has transparency) from an image's first bytes, or None."""
    if head[:8] == b"\x89PNG\r\n\x1a\n" and len(head) >= 26:
        width, height = int.from_bytes(head[16:20], "big"), int.from_bytes(head[20:24], "big")
        alpha = head[25] in (4, 6)
        offset = 8
        while not alpha and offset + 8 <= len(head):
            length, kind = int.from_bytes(head[offset : offset + 4], "big"), head[offset + 4 : offset + 8]
            if kind == b"IDAT":
                break
            alpha = kind == b"tRNS"
            offset += 12 + length
        return "PNG", width, height, alpha
    if head[:3] == b"\xff\xd8\xff":
        offset = 2
        while offset + 9 <= len(head):
            if head[offset] != 0xFF:
                offset += 1
                continue
            marker = head[offset + 1]
            if marker == 0xFF or marker == 0x01 or 0xD0 <= marker <= 0xD9:
                offset += 1 if marker == 0xFF else 2
                continue
            if marker in _JPEG_FRAMES:
                height = int.from_bytes(head[offset + 5 : offset + 7], "big")
                return "JPEG", int.from_bytes(head[offset + 7 : offset + 9], "big"), height, False
            if marker == 0xDA:
                break
            offset += 2 + int.from_bytes(head[offset + 2 : offset + 4], "big")
        return None
    if head[:4] == b"RIFF" and head[8:12] == b"WEBP" and len(head) >= 30:
        chunk = head[12:16]
        if chunk == b"VP8 " and head[23:26] == b"\x9d\x01\x2a":
            return "WebP", int.from_bytes(head[26:28], "little") & 0x3FFF, int.from_bytes(head[28:30], "little") & 0x3FFF, False
        if chunk == b"VP8L" and head[20] == 0x2F:
            bits = int.from_bytes(head[21:25], "little")
            return "WebP", (bits & 0x3FFF) + 1, ((bits >> 14) & 0x3FFF) + 1, bool(bits >> 28 & 1)
        if chunk == b"VP8X":
            width = int.from_bytes(head[24:27], "little") + 1
            return "WebP", width, int.from_bytes(head[27:30], "little") + 1, bool(head[20] & 0x10)
    return None


def sniff_font(head):
    return {b"\x00\x01\x00\x00": "TrueType", b"true": "TrueType", b"OTTO": "OpenType"}.get(head[:4])


def sniff_audio(head):
    if head[:4] == b"OggS":
        if b"\x01vorbis" in head[:512]:
            return "Ogg Vorbis"
        return "Ogg Opus" if b"OpusHead" in head[:512] else None
    if head[:3] == b"ID3" or (len(head) > 1 and head[0] == 0xFF and head[1] & 0xE0 == 0xE0):
        return "MP3"
    return "AAC in M4A" if head[4:8] == b"ftyp" else None


def check_media(item, policy, cache, remaining=None):
    """Download one complete file and judge it like the app's preparation would.
    Returns a dict with ok (bool), detail (str) and size (bytes or None). Cached per URL."""
    key = (item["url"], item["kind"])
    limit = {"image": IMAGE_MAX_BYTES, "font": FONT_MAX_BYTES, "audio": AUDIO_MAX_BYTES}[item["kind"]]
    cap = limit if remaining is None else min(limit, remaining)
    budget_error = {"ok": False, "detail": "does not fit in the remaining pack budget", "size": None, "alpha": False, "dimensions": None}
    if cap <= 0:
        return budget_error
    if key in cache:
        cached = cache[key]
        return budget_error if cached["ok"] and cached["size"] > cap else cached
    response = fetch(item["url"], policy, cap)
    if cap < limit and response.over_limit:
        return budget_error
    result = {"ok": False, "detail": response.error, "size": response.size, "alpha": False, "dimensions": None}
    if response.ok:
        result["detail"], result["ok"] = _judge(item["kind"], response.body)
        if item["kind"] == "image" and result["ok"]:
            image = sniff_image(response.body)
            result["dimensions"], result["alpha"] = image[1:3], image[3]
    cache[key] = result
    return result


def _judge(kind, head):
    if kind == "font":
        found = sniff_font(head)
        return (found, True) if found else ("not a TrueType or OpenType font (the first bytes do not match)", False)
    if kind == "audio":
        found = sniff_audio(head)
        return (found, True) if found else ("not Ogg Vorbis, Ogg Opus, MP3 or AAC in M4A", False)
    image = sniff_image(head)
    if image is None:
        return "not a PNG, JPEG or WebP image the app can read", False
    name, width, height, _alpha = image
    if min(width, height) <= 0 or max(width, height) > IMAGE_MAX_SIDE or width * height > IMAGE_MAX_PIXELS:
        return f"{name} {width}x{height}, outside the supported image dimensions", False
    return f"{name} {width}x{height}", True


# ── Checking a whole server ─────────────────────────────────────────────────────────────

BUILT_IN_THEMES = ("tinkernorth", "tinkernorth-light")
BUILT_IN_AUDIO = ("sneaky-snitch",)
REJECTIONS = {
    "TooLarge": "the document is over 2 MB",
    "NotJson": "the document is not a JSON object",
    "MissingSchemaVersion": "schemaVersion is missing or not a number",
    "UnsupportedSchemaVersion": "schemaVersion is not 1 (the app asks for a newer version of itself when it is higher)",
    "PacksNotArray": "packs is missing or not an array",
    "MissingQuestions": "questions is missing or not an array",
    "NoValidQuestions": "no question is left after skipping",
}


def plural(count, one, many):
    return f"{count} {one if count == 1 else many}"


def ready_line(unknown, unreadable, pictures, music, fonts):
    """The line on the app's Ready card (docs/api.md, The Ready line), in English."""
    parts = []
    if unknown:
        parts.append(f"{plural(unknown, 'question needs', 'questions need')} a newer version of Trivia")
    if unreadable:
        parts.append(f"{plural(unreadable, 'question', 'questions')} could not be read")
    if pictures:
        parts.append(f"{plural(pictures, 'picture', 'pictures')} could not be downloaded")
    if music:
        parts.append("the music could not be downloaded")
    if fonts:
        parts.append("the theme's fonts could not be loaded")
    if not parts:
        return "Ready."
    body = parts[0] if len(parts) == 1 else ", ".join(parts[:-1]) + (", and " if len(parts) > 2 else " and ") + parts[-1]
    return f"Ready. {body[0].upper()}{body[1:]}."


def print_report(report):
    """List every skipped item and every defaulted, clamped and shortened field."""
    for skip in report.skipped:
        name = f" {skip['id']}" if "id" in skip else ""
        print(f"  skipped    {skip['at']}{name}: {skip['reason']}")
    for key, label in (("defaulted", "defaulted"), ("clamped", "clamped"), ("truncated", "shortened")):
        for pointer in getattr(report, key):
            print(f"  {label:10s} {pointer}")
    return len(report.skipped) + len(report.defaulted) + len(report.clamped) + len(report.truncated)


def choose(candidates, defined, built_in):
    """The first id that names a catalog definition or a built-in one (docs/api.md, Pack)."""
    for value in candidates:
        if isinstance(value, str) and SLUG.fullmatch(value) and (value in defined or value in built_in):
            return value, "from the catalog" if value in defined else "built in"
    fallback = built_in[0]
    return fallback, "from the catalog" if fallback in defined else "built in"


def check_pack(entry, catalog, catalog_report, policy, args, cache):
    """Fetch, read and prepare one pack like the app would. Returns (failed, notes)."""
    item, at = entry["item"], entry["at"]
    disabled = f" (shown disabled: needs Trivia {item['minAppVersion']})" if entry["extra"] else ""
    print(f"\nPack {entry['id']}: {item['title']}{disabled}")
    response = fetch(catalog_report.resolved[f"{at}/url"], policy, DOCUMENT_MAX_BYTES, document="pack")
    if not response.ok:
        print(f"  FAILED     {response.url}: {response.error}")
        return True, 0
    client, report, pack = evaluate("pack", response.body, response.url, policy, args.app_version)
    if client["outcome"] == "Rejected":
        print(f"  REJECTED   {client['reason']}: {REJECTIONS[client['reason']]}")
        return True, 0
    doc, defaults = pack["doc"], catalog["defaults"]
    theme_id, theme_from = choose([doc.get("theme"), item.get("theme"), defaults.get("theme")], catalog["themes"], BUILT_IN_THEMES)
    audio_id, audio_from = choose([doc.get("audio"), item.get("audio"), defaults.get("audio")], catalog["audio"], BUILT_IN_AUDIO)
    playlist_ids = choose_audio_playlist(
        [doc.get("audioPlaylist"), item.get("audioPlaylist"), defaults.get("audioPlaylist")],
        audio_id,
        catalog["audio"],
        BUILT_IN_AUDIO,
    )
    media = list(report.media)
    if theme_id in catalog["themes"]:
        prefix = catalog["themes"][theme_id]["at"] + "/"
        media += [m for m in catalog_report.media if m["at"].startswith(prefix)]
    seen_audio = set()
    for track_id in playlist_ids:
        if track_id in catalog["audio"] and track_id not in seen_audio:
            seen_audio.add(track_id)
            prefix = catalog["audio"][track_id]["at"] + "/"
            media += [m for m in catalog_report.media if m["at"].startswith(prefix)]
    failed_pictures, problems, music_failed, fonts_failed, sizes = set(), [], False, False, {}
    if not args.no_media:
        remaining = PACK_MAX_BYTES - len(response.body)
        results = {}
        for m in media:
            allowance = None if m["url"] in sizes else remaining
            result = check_media(m, policy, cache, allowance)
            # The app keeps a recognised image even when an individual portrait role requires alpha.
            retained = result["ok"]
            if result["ok"] and m["role"] in ("silhouette", "cutout") and not result["alpha"]:
                result = dict(result, ok=False, detail=result["detail"] + " without transparency")
            results[m["at"]] = result
            if retained and m["url"] not in sizes:
                sizes[m["url"]] = result["size"]
                remaining -= result["size"]
            if not result["ok"]:
                problems.append(f"  {m['kind']:10s} {m['at']} {m['url']}: {result['detail']}")
                failed_pictures |= {m["url"]} if m["kind"] == "image" else set()
                music_failed |= m["kind"] == "audio"
                fonts_failed |= m["kind"] == "font"
        for pair in _mismatched_portraits(media, results):
            problems.append(f"  image      {pair}: silhouette and cutout differ in size, so the app derives the silhouette")
    skipped = [s["reason"] for s in report.skipped]
    unknown = skipped.count("UnknownType")
    print(f"  {ready_line(unknown, len(skipped) - unknown, len(failed_pictures), music_failed, fonts_failed)}")
    print(f"  document   {response.url} ({len(response.body):,} bytes, {plural(client['questions'], 'question', 'questions')})")
    notes = print_report(report) + len(problems)
    for line in problems:
        print(line)
    music_label = ", ".join(playlist_ids) + " (playlist from the catalog)" if len(playlist_ids) > 1 else f"{audio_id} ({audio_from})"
    print(f"  theme      {theme_id} ({theme_from}); music {music_label}")
    total = len(response.body) + sum(sizes.values())
    if not args.no_media:
        print(f"  download   {plural(len(sizes), 'file', 'files')}, {total / MB:.1f} MB with the pack")
    return False, notes


def _mismatched_portraits(media, results):
    portraits = {}
    for m in media:
        if m["role"] in ("silhouette", "cutout") and results[m["at"]]["ok"]:
            portraits.setdefault(m["at"].rsplit("/", 1)[0], {})[m["role"]] = results[m["at"]]["dimensions"]
    return [at for at, found in portraits.items() if len(found) == 2 and found["silhouette"] != found["cutout"]]


def check_server(address, args):
    """Check a whole server; returns the exit status."""
    try:
        url = catalog_url(address)
    except ValueError as error:
        print(f"The app would not accept {address!r} as a server address: {error}.")
        return 1
    policy = UrlPolicy(LOOPBACK_HOSTS) if args.debug or url.lower().startswith("http:") else RELEASE
    print(f"Server     {address.strip()}")
    print(f"Catalog    {url}")
    if policy is not RELEASE:
        print("           (debug build: only localhost and 127.0.0.1 can be fetched over plain HTTP)")
    response = fetch(url, policy, DOCUMENT_MAX_BYTES, document="catalog")
    if not response.ok:
        print(f"\nCatalog FAILED: {response.error}")
        return 1
    client, report, catalog = evaluate("catalog", response.body, response.url, policy, args.app_version)
    if client["outcome"] == "Rejected":
        print(f"\nCatalog REJECTED ({client['reason']}): {REJECTIONS[client['reason']]}")
        return 1
    counts = (
        f"{plural(client['packs'], 'pack', 'packs')}, {plural(client['themes'], 'theme', 'themes')}, "
        f"{plural(client['audio'], 'audio track', 'audio tracks')}"
    )
    print(f"\nCatalog OK: {counts} ({len(response.body):,} bytes)")
    notes = print_report(report)
    cache = {}
    if not args.no_media:
        for cover in (m for m in report.media if m["role"] == "cover"):
            result = check_media(cover, policy, cache)
            if not result["ok"]:
                notes += 1
                print(f"  cover      {cover['at']} {cover['url']}: {result['detail']}")
    if not catalog["packs"]:
        print("  The catalog lists no usable pack: the app shows an empty pack list.")
    failures = 0
    for entry in catalog["packs"]:
        failed, pack_notes = check_pack(entry, catalog, report, policy, args, cache)
        failures += failed
        notes += pack_notes
    passed = failures == 0 and not (args.strict and notes)
    verdict = "PASS" if passed else "FAIL"
    detail = f"{len(catalog['packs']) - failures} of {plural(len(catalog['packs']), 'pack', 'packs')} ready"
    print(f"\n{verdict}: {detail}, {plural(notes, 'note', 'notes')}{' (--strict fails on notes)' if args.strict and notes else ''}.")
    return 0 if passed else 1


def main():
    parser = argparse.ArgumentParser(
        description="Check a Trivia server the way the app reads it.",
        epilog="See docs/api.md for the rules and api/README.md for the sample server.",
    )
    parser.add_argument("server", nargs="?", help="the server address, as typed into the app")
    parser.add_argument("--debug", action="store_true", help="check debug-build URL rules (automatic for an HTTP server)")
    parser.add_argument("--strict", action="store_true", help="also fail when anything is skipped, repaired or missing")
    parser.add_argument("--no-media", action="store_true", help="check the documents only, not the files they point to")
    parser.add_argument("--app-version", default="1.0.0", metavar="X.Y.Z", help="the app version minAppVersion is compared with")
    parser.add_argument(
        "--fixtures",
        nargs="?",
        const=EXPECTED_FILE,
        type=Path,
        metavar="EXPECTED_JSON",
        help="replay the contract fixtures and the sample against expected.json instead of checking a server",
    )
    args = parser.parse_args()
    if not APP_VERSION.fullmatch(args.app_version):
        parser.error("--app-version must look like 1.0.0")
    if args.fixtures:
        return run_fixtures(args.fixtures)
    if not args.server:
        parser.error("give a server address, or --fixtures")
    return check_server(args.server, args)


if __name__ == "__main__":
    sys.exit(main())
