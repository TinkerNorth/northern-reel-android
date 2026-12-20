// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.localmedia

/** Metadata extracted from a local, USB, or WebDAV movie filename. */
data class ParsedMovieFilename(
    val title: String,
    val year: Int?,
    val videoBadge: String?,
    val audioBadge: String?,
)

/**
 * Pure Kotlin filename metadata parser for local, USB, and NAS movie files.
 *
 * Extracts a clean display title, 4-digit release year, video resolution/HDR badge, and audio
 * format badge from release-style filenames such as
 * `"Back.to.the.Future.1985.2160p.UHD.BluRay.HDR.TrueHD.Atmos.x265.mkv"`.
 */
object FilenameMovieParser {
    val SUPPORTED_VIDEO_EXTENSIONS: Set<String> =
        setOf("mkv", "mp4", "m4v", "mov", "webm", "avi", "ts")

    /** True when [name] is a non-hidden file ending with a supported movie video extension. */
    fun isSupportedVideoFile(name: String): Boolean {
        val baseName = baseNameOf(name)
        if (baseName.isEmpty() || baseName.startsWith('.')) return false
        val dot = baseName.lastIndexOf('.')
        if (dot <= 0 || dot == baseName.lastIndex) return false
        val ext = baseName.substring(dot + 1).lowercase()
        return ext in SUPPORTED_VIDEO_EXTENSIONS
    }

    /** Strips any directory prefix and supported video extension from [fileName]. */
    fun stripVideoExtension(fileName: String): String {
        val baseName = baseNameOf(fileName)
        val dot = baseName.lastIndexOf('.')
        if (dot <= 0 || dot == baseName.lastIndex) return baseName
        val ext = baseName.substring(dot + 1).lowercase()
        return if (ext in SUPPORTED_VIDEO_EXTENSIONS) baseName.substring(0, dot) else baseName
    }

    /** Parses [fileName] into a clean title, optional year, video badge, and audio badge. */
    fun parseFilename(fileName: String): ParsedMovieFilename {
        val stem = stripVideoExtension(fileName).trim()
        if (stem.isEmpty()) {
            return ParsedMovieFilename(title = "", year = null, videoBadge = null, audioBadge = null)
        }

        val workingStem = stripLeadingReleaseGroup(stem)
        val videoBadge = extractVideoBadge(workingStem)
        val audioBadge = extractAudioBadge(workingStem)
        val firstTagIndex = findFirstReleaseTagIndex(workingStem)
        val searchSlice =
            if (firstTagIndex != null && firstTagIndex > 0) {
                workingStem.substring(0, firstTagIndex)
            } else {
                workingStem
            }
        val yearMatch = findReleaseYear(searchSlice)
        val rawTitle =
            when {
                yearMatch != null -> searchSlice.substring(0, yearMatch.cutIndex)
                firstTagIndex != null && firstTagIndex > 0 -> searchSlice
                else -> workingStem
            }
        val cleanedTitle = cleanDisplayTitle(rawTitle).ifEmpty { cleanDisplayTitle(workingStem) }
        return ParsedMovieFilename(
            title = cleanedTitle,
            year = yearMatch?.year,
            videoBadge = videoBadge,
            audioBadge = audioBadge,
        )
    }

    /**
     * Merges container dimensions from Android `MediaStore` ([width] x [height]) with any
     * resolution or dynamic-range badge parsed from the filename ([parsedBadge]).
     */
    fun mergeVideoBadge(
        parsedBadge: String?,
        width: Int,
        height: Int,
    ): String? {
        val storeResolution =
            when {
                width >= MIN_4K_WIDTH || height >= MIN_4K_HEIGHT -> BADGE_4K
                width >= MIN_1080P_WIDTH || height >= MIN_1080P_HEIGHT -> BADGE_1080P
                width >= MIN_720P_WIDTH || height >= MIN_720P_HEIGHT -> BADGE_720P
                else -> null
            }
        val parsed = parsedBadge?.trim().orEmpty()
        val parsedResolution =
            when {
                parsed.startsWith(BADGE_4K, ignoreCase = true) -> BADGE_4K
                parsed.startsWith(BADGE_1080P, ignoreCase = true) -> BADGE_1080P
                parsed.startsWith(BADGE_720P, ignoreCase = true) -> BADGE_720P
                else -> null
            }
        val dynamicRange =
            when {
                parsed.contains(BADGE_DOLBY_VISION, ignoreCase = true) -> BADGE_DOLBY_VISION
                parsed.contains(BADGE_HDR, ignoreCase = true) -> BADGE_HDR
                else -> null
            }
        val finalResolution = storeResolution ?: parsedResolution
        return combineVideoBadge(finalResolution, dynamicRange)
    }

    private fun baseNameOf(name: String): String =
        name
            .trim()
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .trim()

    private fun stripLeadingReleaseGroup(stem: String): String {
        val match = LEADING_BRACKET_GROUP.find(stem) ?: return stem
        val rest = stem.substring(match.range.last + 1).trimStart(' ', '.', '_', '-')
        return rest.ifEmpty { stem }
    }

    private fun extractVideoBadge(stem: String): String? {
        val resolution =
            when {
                RESOLUTION_4K_REGEX.containsMatchIn(stem) -> BADGE_4K
                RESOLUTION_1080P_REGEX.containsMatchIn(stem) -> BADGE_1080P
                RESOLUTION_720P_REGEX.containsMatchIn(stem) -> BADGE_720P
                else -> null
            }
        val dynamicRange =
            when {
                DOLBY_VISION_REGEX.containsMatchIn(stem) -> BADGE_DOLBY_VISION
                HDR_REGEX.containsMatchIn(stem) -> BADGE_HDR
                else -> null
            }
        return combineVideoBadge(resolution, dynamicRange)
    }

    private fun combineVideoBadge(
        resolution: String?,
        dynamicRange: String?,
    ): String? =
        when {
            resolution != null && dynamicRange != null -> "$resolution $dynamicRange"
            resolution != null -> resolution
            else -> dynamicRange
        }

    private fun extractAudioBadge(stem: String): String? {
        val has71 = CHANNELS_7_1_REGEX.containsMatchIn(stem)
        val has51 = CHANNELS_5_1_REGEX.containsMatchIn(stem)
        return when {
            ATMOS_REGEX.containsMatchIn(stem) -> BADGE_DOLBY_ATMOS
            DTS_X_REGEX.containsMatchIn(stem) -> BADGE_DTS_X
            TRUEHD_REGEX.containsMatchIn(stem) ->
                when {
                    has71 -> BADGE_TRUEHD_7_1
                    has51 -> BADGE_TRUEHD_5_1
                    else -> BADGE_TRUEHD
                }
            DTS_HD_REGEX.containsMatchIn(stem) -> BADGE_DTS_HD
            has71 -> BADGE_7_1
            has51 -> BADGE_5_1
            else -> null
        }
    }

    private fun findFirstReleaseTagIndex(stem: String): Int? =
        RELEASE_TAG_REGEX
            .findAll(stem)
            .map { match ->
                val start = match.range.first
                if (start > 0 && stem[start - 1] in OPENING_BRACKETS) start - 1 else start
            }.firstOrNull { index -> index > 0 }

    private fun findReleaseYear(text: String): YearMatch? {
        val bracketed =
            BRACKETED_YEAR_REGEX
                .findAll(text)
                .mapNotNull { match ->
                    val year = match.groupValues[1].toIntOrNull() ?: return@mapNotNull null
                    if (year !in MIN_MOVIE_YEAR..MAX_MOVIE_YEAR) return@mapNotNull null
                    val cutIndex = match.range.first
                    if (cleanDisplayTitle(text.substring(0, cutIndex)).isEmpty()) return@mapNotNull null
                    YearMatch(year = year, cutIndex = cutIndex)
                }.lastOrNull()
        if (bracketed != null) return bracketed

        return STANDALONE_YEAR_REGEX
            .findAll(text)
            .mapNotNull { match ->
                val group = match.groups[1] ?: return@mapNotNull null
                val year = group.value.toIntOrNull() ?: return@mapNotNull null
                if (year !in MIN_MOVIE_YEAR..MAX_MOVIE_YEAR) return@mapNotNull null
                val cutIndex = group.range.first
                if (cleanDisplayTitle(text.substring(0, cutIndex)).isEmpty()) return@mapNotNull null
                YearMatch(year = year, cutIndex = cutIndex)
            }.lastOrNull()
    }

    private fun cleanDisplayTitle(raw: String): String {
        val withoutEmptyBrackets =
            raw
                .replace(EMPTY_BRACKETS_REGEX, " ")
                .trimEnd(' ', '.', '_', '-', '(', '[', '{')
                .trimStart(' ', '.', '_', '-')
        return withoutEmptyBrackets
            .replace(SEPARATOR_CHARS_REGEX, " ")
            .replace(MULTI_WHITESPACE_REGEX, " ")
            .trim()
    }

    private data class YearMatch(
        val year: Int,
        val cutIndex: Int,
    )

    private const val MIN_MOVIE_YEAR = 1900
    private const val MAX_MOVIE_YEAR = 2035

    private const val MIN_4K_WIDTH = 3800
    private const val MIN_4K_HEIGHT = 2100
    private const val MIN_1080P_WIDTH = 1900
    private const val MIN_1080P_HEIGHT = 1000
    private const val MIN_720P_WIDTH = 1200
    private const val MIN_720P_HEIGHT = 700

    private const val BADGE_4K = "4K"
    private const val BADGE_1080P = "1080p"
    private const val BADGE_720P = "720p"
    private const val BADGE_DOLBY_VISION = "Dolby Vision"
    private const val BADGE_HDR = "HDR"
    private const val BADGE_DOLBY_ATMOS = "Dolby Atmos"
    private const val BADGE_DTS_X = "DTS:X"
    private const val BADGE_TRUEHD_7_1 = "TrueHD 7.1"
    private const val BADGE_TRUEHD_5_1 = "TrueHD 5.1"
    private const val BADGE_TRUEHD = "TrueHD"
    private const val BADGE_DTS_HD = "DTS-HD"
    private const val BADGE_7_1 = "7.1"
    private const val BADGE_5_1 = "5.1"

    private const val BOUNDARY_START = """(?:^|[\s._\-\(\[\{])"""
    private const val BOUNDARY_END = """(?=$|[\s._\-\)\]\}])"""

    private val OPENING_BRACKETS = setOf('(', '[', '{')
    private val LEADING_BRACKET_GROUP = Regex("""^\[[^\]]+\]\s*""")
    private val BRACKETED_YEAR_REGEX = Regex("""[\(\[](\d{4})[\)\]]""")
    private val STANDALONE_YEAR_REGEX = Regex("""$BOUNDARY_START(\d{4})$BOUNDARY_END""")

    private val RESOLUTION_4K_REGEX = Regex("""$BOUNDARY_START(?:2160p|4k|uhd)$BOUNDARY_END""", RegexOption.IGNORE_CASE)
    private val RESOLUTION_1080P_REGEX = Regex("""$BOUNDARY_START(?:1080[pi]|fhd)$BOUNDARY_END""", RegexOption.IGNORE_CASE)
    private val RESOLUTION_720P_REGEX = Regex("""${BOUNDARY_START}720p$BOUNDARY_END""", RegexOption.IGNORE_CASE)

    private val DOLBY_VISION_REGEX =
        Regex(
            """$BOUNDARY_START(?:dolby[\s._-]*vision|dovi|dv)$BOUNDARY_END""",
            RegexOption.IGNORE_CASE,
        )
    private val HDR_REGEX =
        Regex(
            """$BOUNDARY_START(?:hdr10\+|hdr10plus|hdr10|hdr|hlg)$BOUNDARY_END""",
            RegexOption.IGNORE_CASE,
        )

    private val ATMOS_REGEX = Regex("""${BOUNDARY_START}atmos$BOUNDARY_END""", RegexOption.IGNORE_CASE)
    private val DTS_X_REGEX = Regex("""${BOUNDARY_START}dts[:.\-_ ]?x$BOUNDARY_END""", RegexOption.IGNORE_CASE)
    private val TRUEHD_REGEX = Regex("""${BOUNDARY_START}true[\s._-]*hd$BOUNDARY_END""", RegexOption.IGNORE_CASE)
    private val DTS_HD_REGEX = Regex("""${BOUNDARY_START}dts[\s._-]*hd(?:[\s._-]*ma)?$BOUNDARY_END""", RegexOption.IGNORE_CASE)
    private val CHANNELS_7_1_REGEX = Regex("""${BOUNDARY_START}7\.1$BOUNDARY_END""")
    private val CHANNELS_5_1_REGEX = Regex("""${BOUNDARY_START}5\.1$BOUNDARY_END""")

    private val RELEASE_TAG_REGEX =
        Regex(
            """$BOUNDARY_START(?:""" +
                """2160p|1080[pi]|720p|480p|4k|uhd|fhd|""" +
                """blu[\s._-]*ray|bdrip|brrip|remux|""" +
                """web[\s._-]*dl|web[\s._-]*rip|hdrip|dvdrip|hdtv|""" +
                """x265|x264|h\.?265|h\.?264|hevc|avc|av1|xvid|divx|""" +
                """10[\s._-]*bit|8[\s._-]*bit|""" +
                """dolby[\s._-]*vision|dovi|dv|hdr10\+|hdr10plus|hdr10|hdr|hlg|""" +
                """atmos|true[\s._-]*hd|dts[\s._-]*hd|dts[:.\-_ ]?x|dts|ddp|dd\+|e[\s._-]*ac3|ac3|aac|flac|""" +
                """5\.1|7\.1|""" +
                """proper|repack|hybrid|imax|extended|unrated|theatrical|""" +
                """directors?[\s._-]*cut|remastered|criterion""" +
                """)$BOUNDARY_END""",
            RegexOption.IGNORE_CASE,
        )

    private val EMPTY_BRACKETS_REGEX = Regex("""\(\s*\)|\[\s*\]|\{\s*\}""")
    private val SEPARATOR_CHARS_REGEX = Regex("""[._\-]+""")
    private val MULTI_WHITESPACE_REGEX = Regex("""\s+""")
}
