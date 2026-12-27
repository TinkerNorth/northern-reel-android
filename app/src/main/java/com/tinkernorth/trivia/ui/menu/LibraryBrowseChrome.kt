// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.menu

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.core.sources.MediaFilter
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.SourceMovie
import com.tinkernorth.trivia.ui.common.animationsDisabled
import com.tinkernorth.trivia.ui.kit.TvChoiceChip
import com.tinkernorth.trivia.ui.kit.TvGhostButton
import com.tinkernorth.trivia.ui.kit.TvLeadingIconTile
import com.tinkernorth.trivia.ui.kit.TvPrimaryButton
import com.tinkernorth.trivia.ui.kit.TvSecondaryButton
import com.tinkernorth.trivia.ui.kit.tvFocusableSurface
import com.tinkernorth.trivia.ui.theme.CinemaTheme

/** Callbacks surfaced by [LibraryControlRow] for search, voice, and filter switching. */
internal data class LibraryControlActions(
    val onOpenSearch: () -> Unit,
    val onLaunchVoiceSearch: () -> Unit,
    val onSelectFilter: (MediaFilter) -> Unit,
)

/** Callbacks surfaced by [CinemaHero] for staging, direct playback, and trivia-only launches. */
internal data class CinemaHeroActions(
    val onPlanMovieNight: (SourceMovie) -> Unit,
    val onPlayNow: (SourceMovie) -> Unit,
    val onTriviaOnly: () -> Unit,
)

/**
 * Non-interactive top-bar status pill summarizing connected movie libraries: displays
 * `Provider · Server` for a single source or a tabular-numeral count + trouble summary for 2+.
 */
@Composable
internal fun LibrarySummaryPill(
    summary: TopBarLibrarySummary,
    modifier: Modifier = Modifier,
) {
    if (summary is TopBarLibrarySummary.Empty) return

    val colors = CinemaTheme.colors
    val shape = RoundedCornerShape(CinemaTheme.radii.control)
    val dotColor = summaryDotColor(summary)
    val text = summaryPillLabel(summary)

    Row(
        modifier =
            modifier
                .clip(shape)
                .background(colors.surfaceDim, shape)
                .border(HAIRLINE_WIDTH, colors.cardStroke, shape)
                .defaultMinSize(minHeight = TOP_BAR_PILL_HEIGHT)
                .padding(horizontal = CinemaTheme.space.md, vertical = TOP_BAR_PILL_PAD_V),
        horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
                Modifier
                    .size(STATUS_DOT_SIZE)
                    .clip(CircleShape)
                    .background(dotColor, CircleShape),
        )
        Text(
            text = text,
            style = CinemaTheme.type.detail.copy(fontFeatureSettings = TABULAR_NUMS),
            color = colors.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun summaryDotColor(summary: TopBarLibrarySummary): Color {
    val colors = CinemaTheme.colors
    val tone =
        when (summary) {
            is TopBarLibrarySummary.Single -> summary.tone
            is TopBarLibrarySummary.Multiple -> summary.tone
            TopBarLibrarySummary.Empty -> SummaryTone.Success
        }
    return when (tone) {
        SummaryTone.Success -> colors.success
        SummaryTone.Warning -> colors.warning
        SummaryTone.Error -> colors.error
    }
}

@Composable
private fun summaryPillLabel(summary: TopBarLibrarySummary): String =
    when (summary) {
        is TopBarLibrarySummary.Single -> {
            val label = stringResource(HomeChrome.sourceLabelRes(summary.source.kind))
            val detail =
                summary.source.serverName
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() && !it.equals(label, ignoreCase = true) }
                    ?: summary.source.subtitle
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() && !it.equals(label, ignoreCase = true) }
            if (detail != null) stringResource(R.string.dot_join, label, detail) else label
        }
        is TopBarLibrarySummary.Multiple -> {
            val pluralRes =
                when (summary.trouble) {
                    LibraryTroubleKind.None -> R.plurals.home_libraries_count
                    LibraryTroubleKind.AccessNeeded -> R.plurals.home_libraries_access_needed
                    LibraryTroubleKind.Offline -> R.plurals.home_libraries_offline
                    LibraryTroubleKind.SignInNeeded -> R.plurals.home_libraries_signin_needed
                    LibraryTroubleKind.ConnectionIssues -> R.plurals.home_libraries_issues
                }
            pluralStringResource(pluralRes, summary.count, summary.count)
        }
        TopBarLibrarySummary.Empty -> ""
    }

/**
 * Fixed-height Movie Night Hero so left/right D-pad scanning across posters never causes vertical
 * layout jitter. Displays a compact source provenance chip when 2+ libraries are connected.
 */
@Composable
internal fun CinemaHero(
    focusedMovie: SourceMovie?,
    sourceCount: Int,
    compact: Boolean,
    fallbackFocus: FocusRequester?,
    actions: CinemaHeroActions,
    modifier: Modifier = Modifier,
) {
    val colors = CinemaTheme.colors
    val context = LocalContext.current
    val density = LocalDensity.current
    val reduceMotion = remember(context) { context.animationsDisabled() }
    val titleStyle =
        if (compact) {
            CinemaTheme.type.headline
        } else {
            CinemaTheme.type.hero.copy(fontSize = HERO_TITLE_SP, lineHeight = HERO_TITLE_LINE_SP)
        }
    val synopsisStyle = CinemaTheme.type.detail.copy(lineHeight = HERO_SYNOPSIS_LINE_SP)
    val synopsisMaxLines = if (compact) 1 else 2
    val titleHeight = with(density) { titleStyle.lineHeight.toDp() }
    val eyebrowLineHeight = CinemaTheme.type.eyebrow.lineHeight
    val detailLineHeight = CinemaTheme.type.detail.lineHeight
    val metaRowHeight =
        maxOf(
            with(density) { eyebrowLineHeight.toDp() } + META_BADGE_CHROME_HEIGHT,
            with(density) { detailLineHeight.toDp() },
        )
    val synopsisHeight = with(density) { (synopsisStyle.lineHeight * synopsisMaxLines).toDp() }

    Column(
        modifier = modifier.widthIn(max = HERO_MAX_WIDTH),
        verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.xs),
    ) {
        AnimatedContent(
            targetState = focusedMovie,
            transitionSpec = {
                val ms = if (reduceMotion) 0 else HERO_CROSSFADE_MS
                fadeIn(tween(ms)) togetherWith fadeOut(tween(ms))
            },
            label = "cinemaHeroMovie",
        ) { current ->
            Column(verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.xs)) {
                Box(
                    modifier = Modifier.fillMaxWidth().height(titleHeight),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        text = current?.name ?: stringResource(R.string.cinema_lobby_title),
                        style = titleStyle,
                        color = colors.onSurfaceStrong,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth().height(metaRowHeight),
                    horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (current != null) {
                        if (sourceCount >= 2) {
                            SourceProvenanceBadge(kind = current.sourceKind)
                        }
                        HomeChrome.MovieMetadataRow(movie = current)
                    }
                }

                val synopsis =
                    current?.overview?.trim()?.takeIf { it.isNotEmpty() }
                        ?: stringResource(R.string.cinema_lobby_subtitle)
                Box(
                    modifier = Modifier.fillMaxWidth().height(synopsisHeight),
                    contentAlignment = Alignment.TopStart,
                ) {
                    Text(
                        text = synopsis,
                        style = synopsisStyle,
                        color = colors.muted,
                        maxLines = synopsisMaxLines,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        Row(
            modifier = Modifier.padding(top = HERO_ACTIONS_TOP_PAD),
            horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TvPrimaryButton(
                text = stringResource(R.string.home_plan_movie_night),
                onClick = { focusedMovie?.let(actions.onPlanMovieNight) },
                enabled = focusedMovie != null,
            )
            TvSecondaryButton(
                text = stringResource(R.string.home_play_now),
                iconRes = R.drawable.ic_play,
                onClick = { focusedMovie?.let(actions.onPlayNow) },
                enabled = focusedMovie != null,
            )
            TvGhostButton(
                text = stringResource(R.string.cinema_trivia_only),
                onClick = actions.onTriviaOnly,
                modifier = if (fallbackFocus != null) Modifier.focusRequester(fallbackFocus) else Modifier,
            )
        }
    }
}

@Composable
private fun SourceProvenanceBadge(kind: MediaSourceKind) {
    val colors = CinemaTheme.colors
    val shape = RoundedCornerShape(CinemaTheme.radii.chip)

    Row(
        modifier =
            Modifier
                .clip(shape)
                .background(colors.surfaceDim, shape)
                .padding(horizontal = PROVENANCE_PAD_H, vertical = PROVENANCE_PAD_V),
        horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painter = painterResource(HomeChrome.sourceIconRes(kind)),
            contentDescription = null,
            tint = colors.onSurface,
            modifier = Modifier.size(PROVENANCE_ICON_SIZE),
        )
        Text(
            text = stringResource(HomeChrome.sourceLabelRes(kind)),
            style = CinemaTheme.type.eyebrow,
            color = colors.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Unified browse toolbar pairing Search + optional Voice controls on the left with a quiet divider
 * and the 4 horizontal library filter chips (`All`, `Recently added`, `Unwatched`, `Favourites`).
 */
@Composable
internal fun LibraryControlRow(
    activeFilter: MediaFilter,
    voiceSearchAvailable: Boolean,
    voiceSearchError: VoiceSearchFeedback?,
    searchButtonFocus: FocusRequester,
    actions: LibraryControlActions,
    modifier: Modifier = Modifier,
) {
    val colors = CinemaTheme.colors

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.xs),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.padding(vertical = CONTROL_ROW_PAD_V),
                horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ControlActionChip(
                    label = stringResource(R.string.cinema_search_action),
                    iconRes = R.drawable.ic_search,
                    onClick = actions.onOpenSearch,
                    modifier = Modifier.focusRequester(searchButtonFocus),
                )
                if (voiceSearchAvailable) {
                    ControlActionChip(
                        label = stringResource(R.string.cinema_search_voice),
                        iconRes = R.drawable.ic_mic,
                        contentDescription = stringResource(R.string.cinema_search_voice_cd),
                        onClick = actions.onLaunchVoiceSearch,
                    )
                }
                Box(
                    modifier =
                        Modifier
                            .size(width = DIVIDER_WIDTH, height = DIVIDER_HEIGHT)
                            .background(colors.outlineVariant),
                )
            }

            LazyRow(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = CONTROL_ROW_PAD_H, vertical = CONTROL_ROW_PAD_V),
                horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm),
            ) {
                items(LIBRARY_FILTER_ITEMS, key = { it.first.name }) { (filter, labelRes) ->
                    TvChoiceChip(
                        label = stringResource(labelRes),
                        selected = activeFilter == filter,
                        onClick = { actions.onSelectFilter(filter) },
                    )
                }
            }
        }

        if (voiceSearchError != null) {
            Text(
                text = stringResource(voiceFeedbackTextRes(voiceSearchError)),
                style = CinemaTheme.type.detail,
                color = colors.warning,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ControlActionChip(
    label: String,
    @DrawableRes iconRes: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
) {
    val colors = CinemaTheme.colors
    val shape = RoundedCornerShape(CinemaTheme.radii.control)
    var isFocused by remember { mutableStateOf(false) }

    val container = if (isFocused) colors.surfaceDim else colors.surface
    val ink = if (isFocused) colors.onSurfaceStrong else colors.onSurface
    val iconTint = if (isFocused) colors.primary else colors.onSurface
    val borderColor = if (isFocused) Color.Transparent else colors.outline

    val semanticsModifier =
        if (contentDescription != null) {
            Modifier.clearAndSetSemantics {
                role = Role.Button
                this.contentDescription = contentDescription
            }
        } else {
            Modifier.semantics { role = Role.Button }
        }

    Row(
        modifier =
            modifier
                .then(semanticsModifier)
                .tvFocusableSurface(
                    shape = shape,
                    onClick = onClick,
                    focusedScale = CinemaTheme.focus.buttonScale,
                    onFocusChanged = { isFocused = it },
                ).clip(shape)
                .background(container, shape)
                .then(
                    if (borderColor != Color.Transparent) {
                        Modifier.border(HAIRLINE_WIDTH, borderColor, shape)
                    } else {
                        Modifier
                    },
                ).defaultMinSize(minHeight = CONTROL_CHIP_HEIGHT)
                .padding(horizontal = CONTROL_CHIP_PAD_H, vertical = CONTROL_CHIP_PAD_V),
        horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(CONTROL_CHIP_ICON_SIZE),
        )
        Text(
            text = label,
            style = CinemaTheme.type.chip,
            color = ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Single hoisted Android 17+ local network permission banner displayed once above all source lanes
 * whenever one or more LAN libraries are blocked on local network access.
 */
@Composable
internal fun LocalNetworkAccessBanner(
    permanentlyDenied: Boolean,
    onAllow: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    ctaFocus: FocusRequester? = null,
) {
    val colors = CinemaTheme.colors
    val shape = RoundedCornerShape(CinemaTheme.radii.card)

    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .clip(shape)
                .background(colors.surface, shape)
                .background(colors.warningFill, shape)
                .border(HAIRLINE_WIDTH, colors.warning, shape)
                .padding(horizontal = CinemaTheme.space.xl, vertical = CinemaTheme.space.md),
        horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.lg),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TvLeadingIconTile(
            iconRes = R.drawable.ic_connections,
            tint = colors.warning,
            containerColor = colors.warningFill,
        )
        Text(
            text =
                stringResource(
                    if (permanentlyDenied) {
                        R.string.cinema_banner_local_net_denied
                    } else {
                        R.string.cinema_banner_local_net_body
                    },
                ),
            style = CinemaTheme.type.body,
            color = colors.onSurfaceStrong,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        TvPrimaryButton(
            text =
                stringResource(
                    if (permanentlyDenied) {
                        R.string.cinema_action_open_settings
                    } else {
                        R.string.sources_allow_local_net
                    },
                ),
            onClick = if (permanentlyDenied) onOpenSettings else onAllow,
            modifier = if (ctaFocus != null) Modifier.focusRequester(ctaFocus) else Modifier,
        )
    }
}

@StringRes
internal fun voiceFeedbackTextRes(feedback: VoiceSearchFeedback): Int =
    when (feedback) {
        VoiceSearchFeedback.NoMatch -> R.string.cinema_search_voice_no_match
        VoiceSearchFeedback.Offline -> R.string.cinema_search_voice_offline
        VoiceSearchFeedback.Error -> R.string.cinema_search_voice_error
        VoiceSearchFeedback.Unavailable -> R.string.cinema_search_voice_unavailable
    }

private val LIBRARY_FILTER_ITEMS: List<Pair<MediaFilter, Int>> =
    listOf(
        MediaFilter.ALL to R.string.cinema_filter_all,
        MediaFilter.RECENTLY_ADDED to R.string.cinema_filter_recent,
        MediaFilter.UNWATCHED to R.string.cinema_filter_unwatched,
        MediaFilter.FAVORITES to R.string.cinema_filter_favorites,
    )

private const val TABULAR_NUMS = "tnum"
private const val HERO_CROSSFADE_MS = 220
private val HERO_TITLE_SP = 30.sp
private val HERO_TITLE_LINE_SP = 36.sp
private val HERO_SYNOPSIS_LINE_SP = 20.sp
private val HERO_MAX_WIDTH = 660.dp
private val HERO_ACTIONS_TOP_PAD = 2.dp
private val META_BADGE_CHROME_HEIGHT = 8.dp
private val TOP_BAR_PILL_HEIGHT = 34.dp
private val TOP_BAR_PILL_PAD_V = 5.dp
private val STATUS_DOT_SIZE = 8.dp
private val HAIRLINE_WIDTH = 1.dp
private val PROVENANCE_PAD_H = 10.dp
private val PROVENANCE_PAD_V = 4.dp
private val PROVENANCE_ICON_SIZE = 14.dp
private val CONTROL_CHIP_HEIGHT = 46.dp
private val CONTROL_CHIP_PAD_H = 16.dp
private val CONTROL_CHIP_PAD_V = 10.dp
private val CONTROL_CHIP_ICON_SIZE = 18.dp
private val CONTROL_ROW_PAD_H = 6.dp
private val CONTROL_ROW_PAD_V = 6.dp
private val DIVIDER_WIDTH = 1.dp
private val DIVIDER_HEIGHT = 24.dp
