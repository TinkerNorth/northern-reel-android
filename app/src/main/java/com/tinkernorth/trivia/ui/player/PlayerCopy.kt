// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.player

import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.core.model.AudioTrack
import com.tinkernorth.trivia.core.session.DegradeReport
import com.tinkernorth.trivia.core.session.ReadyLinePart
import com.tinkernorth.trivia.core.session.readyLineParts
import com.tinkernorth.trivia.core.slideshow.SlideKind
import com.tinkernorth.trivia.core.slideshow.aboutMinutes
import com.tinkernorth.trivia.source.session.PreparationProgress
import com.tinkernorth.trivia.source.session.PreparationStage
import com.tinkernorth.trivia.ui.common.UiText
import com.tinkernorth.trivia.ui.common.dotJoined

/**
 * Where a paused show stands: "Question 12 of 60 · Answer · About 38 minutes left". The question is
 * [questionNumber] (from 1) of [questionCount]; "Answer" shows on answer slides; the time left is left
 * out once none is.
 */
fun pauseStatusOf(
    questionNumber: Int,
    questionCount: Int,
    kind: SlideKind,
    remainingMs: Long,
): UiText {
    val minutesLeft = aboutMinutes(remainingMs)
    return dotJoined(
        listOfNotNull(
            UiText.Res(R.string.player_position, listOf(questionNumber, questionCount)),
            UiText.Res(R.string.player_position_answer).takeIf { kind == SlideKind.Answer },
            UiText.Plural(R.plurals.player_minutes_left, minutesLeft).takeIf { minutesLeft > 0 },
        ),
    )
}

/** The ready card's first line: "<pack> · 60 questions · About 60 minutes". */
fun readySummaryOf(
    packTitle: String,
    questionCount: Int,
    totalMs: Long,
): UiText =
    dotJoined(
        listOf(
            UiText.Verbatim(packTitle),
            UiText.Plural(R.plurals.player_ready_questions, questionCount),
            UiText.Plural(R.plurals.player_ready_minutes, aboutMinutes(totalMs)),
        ),
    )

/**
 * The ready line (docs/api.md, "The Ready line"): "Ready." alone for a whole pack, otherwise followed
 * by what was skipped or missing as one sentence, its parts joined "A and B" or "A, B, and C".
 */
fun readyLineOf(report: DegradeReport): UiText {
    val parts = readyLineParts(report).map(::readyPartText)
    if (parts.isEmpty()) return UiText.Res(R.string.player_ready)
    return UiText.Res(R.string.player_ready_with_notes, listOf(UiText.SentenceStart(spokenList(parts))))
}

/** What the prepare overlay says the preparation is doing. */
fun preparingStepOf(progress: PreparationProgress): UiText =
    UiText.Res(
        when (progress.stage) {
            PreparationStage.Idle, PreparationStage.FetchingPack -> R.string.player_preparing_reading
            PreparationStage.Downloading -> R.string.player_preparing_downloading
            PreparationStage.CuttingOut -> R.string.player_preparing_cutting_out
            PreparationStage.Finishing, PreparationStage.Done -> R.string.player_preparing_finishing
        },
    )

/** "12 of 40" while a step counts its files; null while it has nothing to count. */
fun preparingCountOf(progress: PreparationProgress): UiText? =
    UiText.Res(R.string.player_preparing_count, listOf(progress.done, progress.total)).takeIf { progress.total > 0 }

/**
 * The credit line of the music playing: the session's own track's credit, or the credit of the track
 * the app brings when the bundled one plays. A track of the pack's with no attribution shows its title,
 * and one with neither has no line.
 */
fun musicCreditOf(music: AudioTrack?): UiText? = musicCreditOf(listOfNotNull(music))

/** Credits every track in a session's playlist (or the bundled track when empty). */
fun musicCreditOf(tracks: List<AudioTrack>): UiText? {
    if (tracks.isEmpty()) return UiText.Res(R.string.player_music_credit, listOf(UiText.Res(R.string.player_bundled_music_credit)))
    val credits = tracks.mapNotNull { it.attribution ?: it.title }.distinct()
    if (credits.isEmpty()) return null
    return UiText.Res(R.string.player_music_credit, listOf(credits.joinToString(separator = " · ")))
}

private fun readyPartText(part: ReadyLinePart): UiText =
    when (part) {
        is ReadyLinePart.NeedNewerApp -> UiText.Plural(R.plurals.player_ready_needs_newer_app, part.questions)
        is ReadyLinePart.Unreadable -> UiText.Plural(R.plurals.player_ready_unreadable, part.questions)
        is ReadyLinePart.PicturesMissing -> UiText.Plural(R.plurals.player_ready_pictures_missing, part.pictures)
        ReadyLinePart.MusicMissing -> UiText.Res(R.string.player_ready_music_missing)
        ReadyLinePart.FontsMissing -> UiText.Res(R.string.player_ready_fonts_missing)
    }

// "A", "A and B", "A, B, and C": the first parts gather with list_more and the last joins with list_last.
private fun spokenList(parts: List<UiText>): UiText =
    when (parts.size) {
        1 -> parts.single()
        2 -> UiText.Res(R.string.player_list_pair, parts)
        else -> {
            val head = parts.dropLast(1).reduce { list, part -> UiText.Res(R.string.player_list_more, listOf(list, part)) }
            UiText.Res(R.string.player_list_last, listOf(head, parts.last()))
        }
    }
