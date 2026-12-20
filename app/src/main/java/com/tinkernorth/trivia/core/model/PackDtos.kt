// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

// A pack and its questions as sent (api/schema/pack.schema.json, question.schema.json and
// portrait.schema.json). Each question type has its own DTO holding the shared fields too, so one
// decode reads a whole question once its `type` is known. Required fields default to empty values
// that are never used: a question missing one is skipped before it is decoded.

@Serializable
data class PackDto(
    val schemaVersion: Int = 0,
    val id: String? = null,
    val title: String? = null,
    val questionSeconds: Int? = null,
    val answerSeconds: Int? = null,
    val theme: String? = null,
    val audio: String? = null,
    val audioPlaylist: List<JsonElement>? = null,
    val credits: List<JsonElement> = emptyList(),
    val questions: List<JsonElement> = emptyList(),
)

/** The fields every question type shares (question.schema.json `$defs/common`). */
sealed interface QuestionDto {
    val id: String
    val type: String
    val funFact: String?
    val movie: String?
    val image: String?
    val questionSeconds: Int?
    val answerSeconds: Int?
}

@Serializable
data class MultipleChoiceDto(
    override val id: String = "",
    override val type: String = "",
    override val funFact: String? = null,
    override val movie: String? = null,
    override val image: String? = null,
    override val questionSeconds: Int? = null,
    override val answerSeconds: Int? = null,
    val round: String? = null,
    val prompt: String = "",
    val options: List<String> = emptyList(),
    val answer: Int = 0,
) : QuestionDto

@Serializable
data class TrueFalseDto(
    override val id: String = "",
    override val type: String = "",
    override val funFact: String? = null,
    override val movie: String? = null,
    override val image: String? = null,
    override val questionSeconds: Int? = null,
    override val answerSeconds: Int? = null,
    val statement: String = "",
    val answer: Boolean = false,
) : QuestionDto

@Serializable
data class FinishTheLineDto(
    override val id: String = "",
    override val type: String = "",
    override val funFact: String? = null,
    override val movie: String? = null,
    override val image: String? = null,
    override val questionSeconds: Int? = null,
    override val answerSeconds: Int? = null,
    val line: String = "",
    val answer: String = "",
    val fullLine: String? = null,
    val speaker: String? = null,
) : QuestionDto

@Serializable
data class MixedUpTitleDto(
    override val id: String = "",
    override val type: String = "",
    override val funFact: String? = null,
    override val movie: String? = null,
    override val image: String? = null,
    override val questionSeconds: Int? = null,
    override val answerSeconds: Int? = null,
    val title: String = "",
    val scrambled: String? = null,
    val hint: String? = null,
) : QuestionDto

@Serializable
data class EmojiDto(
    override val id: String = "",
    override val type: String = "",
    override val funFact: String? = null,
    override val movie: String? = null,
    override val image: String? = null,
    override val questionSeconds: Int? = null,
    override val answerSeconds: Int? = null,
    val emoji: String = "",
    // Raw JSON: the list is used whole or not at all, so its items are judged together.
    val images: List<JsonElement>? = null,
    val answer: String = "",
) : QuestionDto

@Serializable
data class MysteryStarDto(
    override val id: String = "",
    override val type: String = "",
    override val funFact: String? = null,
    override val movie: String? = null,
    override val image: String? = null,
    override val questionSeconds: Int? = null,
    override val answerSeconds: Int? = null,
    val name: String = "",
    val clues: List<String> = emptyList(),
    val reveal: String? = null,
    val portrait: PortraitDto? = null,
) : QuestionDto

@Serializable
data class PortraitDto(
    val silhouette: String? = null,
    val cutout: String? = null,
    val original: String? = null,
    val credit: String? = null,
    // Raw JSON: `focus` counts only when both `x` and `y` are numbers in 0..1, so it is judged whole.
    val focus: JsonElement? = null,
)
