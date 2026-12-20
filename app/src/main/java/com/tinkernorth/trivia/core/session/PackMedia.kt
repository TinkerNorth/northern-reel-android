// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.session

import com.tinkernorth.trivia.core.media.AudioFormat
import com.tinkernorth.trivia.core.media.FontFormat
import com.tinkernorth.trivia.core.media.ImageFormat
import com.tinkernorth.trivia.core.model.AudioTrack
import com.tinkernorth.trivia.core.model.Pack
import com.tinkernorth.trivia.core.model.Question
import com.tinkernorth.trivia.core.model.SlideTheme
import com.tinkernorth.trivia.core.net.MAX_AUDIO_BYTES
import com.tinkernorth.trivia.core.net.MAX_FONT_BYTES
import com.tinkernorth.trivia.core.net.MAX_IMAGE_BYTES
import com.tinkernorth.trivia.core.net.MAX_PACK_DOWNLOAD_BYTES
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update

/** What a downloaded file must be, and the most it may weigh (docs/api.md, Sizes). */
enum class MediaKind(
    val maxBytes: Long,
    private val extensions: List<String>,
) {
    Image(MAX_IMAGE_BYTES.toLong(), ImageFormat.entries.map(ImageFormat::extension)),
    Font(MAX_FONT_BYTES.toLong(), FontFormat.entries.map(FontFormat::extension)),
    Audio(MAX_AUDIO_BYTES.toLong(), AudioFormat.entries.map(AudioFormat::extension)),
    ;

    fun accepts(fileName: String): Boolean = fileName.substringAfterLast('.') in extensions
}

/**
 * One use of a downloaded URL. Its bytes must match the requested kind.
 * [needsAlpha] says some use is a portrait's silhouette or cutout, which count as
 * missing without transparency.
 */
data class MediaFile(
    val url: String,
    val kind: MediaKind,
    val needsAlpha: Boolean = false,
)

/**
 * Every file a session of [pack] downloads, each once, in a fixed order: each question's pictogram,
 * emoji pictures and portrait pictures in pack order, then [theme]'s fonts, backgrounds and
 * decorations, then [music]'s track (null for the bundled one, which needs no download). Every portrait
 * picture is fetched, the original too, so the order of portrait modes can fall back without a second
 * trip to the server.
 */
fun mediaOf(
    pack: Pack,
    theme: SlideTheme,
    music: AudioTrack?,
): List<MediaFile> = mediaOf(pack, theme, listOfNotNull(music))

/** Every file a session of [pack] downloads, including all tracks in [musicTracks]. */
fun mediaOf(
    pack: Pack,
    theme: SlideTheme,
    musicTracks: List<AudioTrack>,
): List<MediaFile> {
    val tracks = musicTracks.map { MediaFile(it.url, MediaKind.Audio) }
    val uses = pack.questions.flatMap(::mediaUsesOf) + themeMediaOf(theme) + tracks
    return uses
        .groupBy { it.url to it.kind }
        .map { (_, sameUrl) -> sameUrl.first().copy(needsAlpha = sameUrl.any(MediaFile::needsAlpha)) }
}

/**
 * The most a session of [packBytes] of pack document and [media] can write: every file at its limit, but
 * never more than the 250 MB a pack may download. A preparation needs this much space and 50 MB more.
 */
fun preparationEstimateBytes(
    packBytes: Long,
    media: List<MediaFile>,
): Long =
    (
        packBytes +
            media.groupBy(MediaFile::url).values.sumOf { uses ->
                uses.maxOf { it.kind.maxBytes }
            }
    ).coerceAtMost(MAX_PACK_DOWNLOAD_BYTES)

/** The emoji questions that show their emoji as text: those without `images`, or with a picture that failed. */
fun emojiWithoutPictures(
    pack: Pack,
    keptUrls: Set<String>,
): List<Question.Emoji> =
    pack.questions
        .filterIsInstance<Question.Emoji>()
        .filter { it.images.isEmpty() || !keptUrls.containsAll(it.images) }

/**
 * What is left of the 250 MB one pack may download, shared by downloads that run at the same time. Each
 * download reserves the most it may take before it starts and gives back what it did not use when it
 * ends, so together they never pass the limit; a file that would is cut off and counts as missing.
 * Safe from any thread.
 */
class DownloadBudget(
    limitBytes: Long,
) {
    private data class Balance(
        val available: Long,
        val reserved: Long,
    )

    private val balance = MutableStateFlow(Balance(limitBytes.coerceAtLeast(0), 0))

    // A short grant is final only after other downloads have returned their unused reservations.
    suspend fun reserve(maxBytes: Long): Long {
        require(maxBytes >= 0)
        while (true) {
            val current = balance.first { it.available >= maxBytes || it.reserved == 0L }
            val grant = minOf(maxBytes, current.available)
            val next = Balance(current.available - grant, current.reserved + grant)
            if (balance.compareAndSet(current, next)) return grant
        }
    }

    fun settle(
        reservedBytes: Long,
        writtenBytes: Long,
    ) {
        balance.update {
            val refund = reservedBytes - writtenBytes.coerceIn(0, reservedBytes)
            Balance(it.available + refund, it.reserved - reservedBytes)
        }
    }

    val leftBytes: Long get() = balance.value.available
}

private fun mediaUsesOf(question: Question): List<MediaFile> {
    val pictogram = listOfNotNull(question.common.image?.let { MediaFile(it, MediaKind.Image) })
    val pictures =
        when (question) {
            is Question.Emoji -> question.images.map { MediaFile(it, MediaKind.Image) }
            is Question.MysteryStar ->
                listOfNotNull(
                    question.portrait.silhouette?.let { MediaFile(it, MediaKind.Image, needsAlpha = true) },
                    question.portrait.cutout?.let { MediaFile(it, MediaKind.Image, needsAlpha = true) },
                    question.portrait.original?.let { MediaFile(it, MediaKind.Image) },
                )
            is Question.MultipleChoice, is Question.TrueFalse, is Question.FinishTheLine, is Question.MixedUpTitle -> emptyList()
        }
    return pictogram + pictures
}

private fun themeMediaOf(theme: SlideTheme): List<MediaFile> {
    val fonts = listOfNotNull(theme.fonts.display, theme.fonts.body).map { MediaFile(it, MediaKind.Font) }
    val backgrounds = theme.backgrounds
    val backgroundUrls = listOfNotNull(backgrounds.default, backgrounds.question, backgrounds.answer) + backgrounds.rounds.values
    return fonts + (backgroundUrls + theme.decorations).map { MediaFile(it, MediaKind.Image) }
}
