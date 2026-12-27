// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.core.slideshow.FeaturedMovieInfo
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.SourceMovie
import com.tinkernorth.trivia.core.sources.resolvedSourceKind
import com.tinkernorth.trivia.source.media.RemoteArtworkLoader
import com.tinkernorth.trivia.source.session.MovieNightAudioPlayer
import com.tinkernorth.trivia.ui.common.HandoffMovieRef
import com.tinkernorth.trivia.ui.common.animationsDisabled
import com.tinkernorth.trivia.ui.kit.TvCinematicBackdrop
import com.tinkernorth.trivia.ui.kit.TvGhostButton
import com.tinkernorth.trivia.ui.kit.TvPrimaryButton
import com.tinkernorth.trivia.ui.kit.TvSecondaryButton
import com.tinkernorth.trivia.ui.kit.TvSectionEyebrow
import com.tinkernorth.trivia.ui.kit.TvStatusBadge
import com.tinkernorth.trivia.ui.theme.CinemaTheme
import com.tinkernorth.trivia.ui.theme.TriviaEmphasizedEasing
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.ceil

/** The beats of the pre-show movie transition. */
enum class TransitionAct {
    PhonesBumper,
    FeaturePresentation,
    Launching,
}

/** Movie details presented during the pre-show transition and handed off to its source. */
data class PreShowMovieSpec(
    val id: String? = null,
    val title: String? = null,
    val subtitle: String? = null,
    val backdropUrl: String? = null,
    val posterUrl: String? = null,
    val isDemo: Boolean = false,
    val sourceKind: MediaSourceKind = MediaSourceKind.JELLYFIN,
    val externalPlaybackUri: String? = null,
    val serverIdentifier: String? = null,
    val imdbId: String? = null,
) {
    /** Builds a minimal [SourceMovie] handle for source playback launch, or null for trivia-only shows. */
    fun toLaunchMovie(fallbackTitle: String): SourceMovie? {
        val movieId = id?.takeIf { it.isNotBlank() } ?: return null
        val effectiveKind = if (isDemo) MediaSourceKind.DEMO else sourceKind
        return SourceMovie(
            id = movieId,
            sourceKind = effectiveKind,
            name = title?.takeIf { it.isNotBlank() } ?: fallbackTitle,
            year = null,
            runtimeTicks = null,
            officialRating = null,
            communityRating = null,
            overview = null,
            genres = emptyList(),
            primaryImageUrl = posterUrl,
            backdropImageUrl = backdropUrl,
            videoBadge = null,
            audioBadge = null,
            played = false,
            isDemo = isDemo || effectiveKind == MediaSourceKind.DEMO,
            externalPlaybackUri = externalPlaybackUri,
            serverIdentifier = serverIdentifier,
            imdbId = imdbId,
        )
    }

    /** Converts this movie specification into navigation handoff metadata. */
    fun toHandoffMovieRef(): HandoffMovieRef =
        HandoffMovieRef(
            id = id,
            title = title,
            backdropUrl = backdropUrl,
            sourceKind = if (isDemo) MediaSourceKind.DEMO else sourceKind,
            externalPlaybackUri = externalPlaybackUri,
            serverIdentifier = serverIdentifier,
            imdbId = imdbId,
        )
}

/** Configuration for running [PreShowTransitionScreen]. */
data class PreShowTransitionConfig(
    val movie: PreShowMovieSpec,
    val chimesEnabled: Boolean,
    val voiceAnnouncementEnabled: Boolean,
    val isPreview: Boolean = false,
    val playerLabel: String? = null,
    val pinnedDebugAct: TransitionAct? = null,
)

/** Converts live session [FeaturedMovieInfo] into a [PreShowMovieSpec]. */
fun FeaturedMovieInfo.toPreShowMovieSpec(): PreShowMovieSpec {
    val subtitle =
        listOfNotNull(
            year?.toString(),
            officialRating?.takeIf { it.isNotBlank() },
            runtimeLabel?.takeIf { it.isNotBlank() },
        ).joinToString(separator = " · ").ifEmpty { null }
    return PreShowMovieSpec(
        id = id,
        title = title,
        subtitle = subtitle,
        backdropUrl = backdropUrl,
        posterUrl = posterUrl,
        isDemo = isDemo,
        sourceKind = resolvedSourceKind(),
        externalPlaybackUri = externalPlaybackUri,
        serverIdentifier = serverIdentifier,
        imdbId = imdbId,
    )
}

/**
 * Full-screen calm pre-show transition:
 * - Beat 1 (`PhonesBumper`, 30s): flat `colors.background` canvas with a quiet phone-off tile,
 *   complete cinema courtesy message, chime + natural TV speech, thin linear progress bar, and
 *   remaining-seconds countdown.
 * - Beat 2 (`FeaturePresentation`, 15s): clean 2-column up-next title card over 4K fanart with
 *   2:3 poster, calm linear countdown bar, and target player status (or preview note).
 * - Beat 3 (`Launching`, 350ms): skipped completely in preview mode; otherwise a crisp fade to
 *   `colors.background` before invoking [onComplete].
 */
@Composable
fun PreShowTransitionScreen(
    config: PreShowTransitionConfig,
    audioPlayer: MovieNightAudioPlayer,
    artworkLoader: RemoteArtworkLoader,
    onComplete: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = CinemaTheme.colors
    val context = LocalContext.current
    val reduceMotion = remember(context) { context.animationsDisabled() }
    val isPinned = config.pinnedDebugAct != null
    val audioSink = remember(audioPlayer) { MovieNightAudioSink(audioPlayer) }

    var act by remember(config.pinnedDebugAct) {
        mutableStateOf(config.pinnedDebugAct ?: TransitionAct.PhonesBumper)
    }
    var completionDelivered by remember { mutableStateOf(false) }

    val phonesProgress = remember { Animatable(if (isPinned) PINNED_PHONES_PROGRESS else 0f) }
    val countdownProgress = remember { Animatable(if (isPinned) PINNED_COUNTDOWN_PROGRESS else 1f) }
    var phonesRemainingSeconds by remember {
        mutableIntStateOf(
            if (isPinned) {
                PreShowTimeline.remainingSeconds(1f - PINNED_PHONES_PROGRESS, PreShowTimeline.PHONES_TOTAL_SECONDS)
            } else {
                PreShowTimeline.PHONES_TOTAL_SECONDS
            },
        )
    }
    var countdownSeconds by remember { mutableIntStateOf(PreShowTimeline.FEATURE_TOTAL_SECONDS) }
    val primaryActionFocus = remember { FocusRequester() }

    var backdropBitmap by remember(config.movie.backdropUrl) {
        mutableStateOf(artworkLoader.peek(config.movie.backdropUrl, BACKDROP_MAX_W, BACKDROP_MAX_H)?.asImageBitmap())
    }
    var posterBitmap by remember(config.movie.posterUrl) {
        mutableStateOf(artworkLoader.peek(config.movie.posterUrl, POSTER_MAX_W, POSTER_MAX_H)?.asImageBitmap())
    }

    val genericTitle = stringResource(R.string.preshow_feature_generic_title)
    val displayTitle = config.movie.title?.takeIf { it.isNotBlank() } ?: genericTitle
    val phonesSpoken = stringResource(R.string.preshow_phones_spoken)
    val featureSpoken = stringResource(R.string.preshow_feature_spoken, displayTitle)

    val deliverComplete = {
        if (!completionDelivered) {
            completionDelivered = true
            audioPlayer.stopAll()
            onComplete()
        }
    }

    LaunchedEffect(config.movie.backdropUrl, config.movie.posterUrl) {
        PreShowTimeline.preloadArtwork(
            artworkLoader = artworkLoader,
            backdropUrl = config.movie.backdropUrl,
            posterUrl = config.movie.posterUrl,
            hasBackdrop = backdropBitmap != null,
            hasPoster = posterBitmap != null,
            onBackdrop = { backdropBitmap = it },
            onPoster = { posterBitmap = it },
        )
    }

    DisposableEffect(audioPlayer) {
        onDispose { audioPlayer.stopAll() }
    }

    LaunchedEffect(act) {
        if (act != TransitionAct.Launching) {
            runCatching { primaryActionFocus.requestFocus() }
        }
    }

    LaunchedEffect(act, isPinned) {
        PreShowTimeline.runAct(
            PreShowActContext(
                act = act,
                config = config,
                audio = audioSink,
                phonesSpoken = phonesSpoken,
                featureSpoken = featureSpoken,
                reduceMotion = reduceMotion,
                phonesProgress = phonesProgress,
                countdownProgress = countdownProgress,
                onPhonesSeconds = { phonesRemainingSeconds = it },
                onCountdownSeconds = { countdownSeconds = it },
                onAdvanceAct = { next -> act = next },
                onComplete = deliverComplete,
            ),
        )
    }

    val crossfadeMs = if (reduceMotion) 0 else ACT_CROSSFADE_MS

    Box(
        modifier =
            modifier
                .fillMaxSize()
                .background(colors.background),
    ) {
        AnimatedContent(
            targetState = act,
            transitionSpec = {
                fadeIn(animationSpec = tween(durationMillis = crossfadeMs, easing = TriviaEmphasizedEasing)) togetherWith
                    fadeOut(animationSpec = tween(durationMillis = crossfadeMs, easing = TriviaEmphasizedEasing))
            },
            label = "preShowTransitionAct",
        ) { currentAct ->
            when (currentAct) {
                TransitionAct.PhonesBumper ->
                    PhonesBumperStage(
                        progress = phonesProgress.value,
                        remainingSeconds = phonesRemainingSeconds,
                        reduceMotion = reduceMotion || isPinned,
                    )
                TransitionAct.FeaturePresentation ->
                    FeaturePresentationStage(
                        state =
                            FeatureStageState(
                                displayTitle = displayTitle,
                                subtitle = config.movie.subtitle,
                                backdropBitmap = backdropBitmap,
                                posterBitmap = posterBitmap,
                                countdownFraction = countdownProgress.value,
                                countdownSeconds = countdownSeconds,
                                isPreview = config.isPreview,
                                playerLabel = config.playerLabel,
                            ),
                    )
                TransitionAct.Launching ->
                    Box(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .background(colors.background),
                    )
            }
        }

        if (config.isPreview && act != TransitionAct.Launching) {
            TvStatusBadge(
                label = stringResource(R.string.preshow_preview_badge),
                color = colors.primary,
                fillColor = colors.primaryFill,
                modifier =
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(
                            top = CinemaTheme.space.safeVertical,
                            end = CinemaTheme.space.safeHorizontal,
                        ),
            )
        }

        if (act != TransitionAct.Launching) {
            PreShowControlBar(
                act = act,
                isPreview = config.isPreview,
                primaryFocus = primaryActionFocus,
                onAdvanceToFeature = {
                    audioPlayer.stopAll()
                    act = TransitionAct.FeaturePresentation
                },
                onCompleteNow = deliverComplete,
                onCancel = {
                    audioPlayer.stopAll()
                    onCancel()
                },
                modifier =
                    Modifier
                        .align(Alignment.BottomCenter)
                        .padding(
                            horizontal = CinemaTheme.space.safeHorizontal,
                            vertical = CinemaTheme.space.safeVertical,
                        ),
            )
        }
    }
}

private data class FeatureStageState(
    val displayTitle: String,
    val subtitle: String?,
    val backdropBitmap: ImageBitmap?,
    val posterBitmap: ImageBitmap?,
    val countdownFraction: Float,
    val countdownSeconds: Int,
    val isPreview: Boolean,
    val playerLabel: String?,
)

/** Minimal audio cue interface used by [PreShowTimeline] for deterministic unit testing. */
internal interface PreShowAudioSink {
    fun playPhonesChime()

    fun playFeatureFanfare()

    fun speak(text: String)

    fun stopAll()
}

private class MovieNightAudioSink(
    private val player: MovieNightAudioPlayer,
) : PreShowAudioSink {
    override fun playPhonesChime() = player.playPhonesChime()

    override fun playFeatureFanfare() = player.playFeatureFanfare()

    override fun speak(text: String) = player.speak(text)

    override fun stopAll() = player.stopAll()
}

internal data class PreShowActContext(
    val act: TransitionAct,
    val config: PreShowTransitionConfig,
    val audio: PreShowAudioSink,
    val phonesSpoken: String,
    val featureSpoken: String,
    val reduceMotion: Boolean,
    val phonesProgress: Animatable<Float, AnimationVector1D>,
    val countdownProgress: Animatable<Float, AnimationVector1D>,
    val onPhonesSeconds: (Int) -> Unit,
    val onCountdownSeconds: (Int) -> Unit,
    val onAdvanceAct: (TransitionAct) -> Unit,
    val onComplete: () -> Unit,
)

@Composable
private fun PhonesBumperStage(
    progress: Float,
    remainingSeconds: Int,
    reduceMotion: Boolean,
) {
    val colors = CinemaTheme.colors
    val tileShape = RoundedCornerShape(CinemaTheme.radii.panel)
    val iconAlpha = remember { Animatable(if (reduceMotion) 1f else 0f) }

    LaunchedEffect(reduceMotion) {
        if (reduceMotion) {
            iconAlpha.snapTo(1f)
        } else {
            iconAlpha.snapTo(0f)
            iconAlpha.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = ICON_FADE_IN_MS, easing = TriviaEmphasizedEasing),
            )
        }
    }

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(colors.background),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier =
                Modifier
                    .padding(horizontal = CinemaTheme.space.safeHorizontal)
                    .padding(bottom = CONTROLS_CLEARANCE),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
        ) {
            Box(
                modifier =
                    Modifier
                        .size(PHONE_TILE_SIZE)
                        .graphicsLayer { alpha = iconAlpha.value }
                        .clip(tileShape)
                        .background(colors.surface, tileShape)
                        .border(HAIRLINE_BORDER, colors.cardStroke, tileShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_phone_off),
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(PHONE_ICON_SIZE),
                )
            }

            TvSectionEyebrow(
                text = stringResource(R.string.preshow_eyebrow),
                color = colors.muted,
            )

            Text(
                text = stringResource(R.string.preshow_phones_title),
                style = CinemaTheme.type.hero,
                color = colors.onSurfaceStrong,
                textAlign = TextAlign.Center,
            )

            Text(
                text = stringResource(R.string.preshow_phones_body),
                style = CinemaTheme.type.body,
                color = colors.muted,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(max = PHONES_BODY_MAX_WIDTH),
            )

            Column(
                modifier = Modifier.padding(top = CinemaTheme.space.sm),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm),
            ) {
                CalmProgressBar(
                    fraction = progress,
                    height = PHONES_PROGRESS_HEIGHT,
                    modifier = Modifier.width(PHONES_PROGRESS_WIDTH),
                )
                Text(
                    text = stringResource(R.string.preshow_phones_next_in, remainingSeconds),
                    style = CinemaTheme.type.mono,
                    color = colors.muted,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun FeaturePresentationStage(state: FeatureStageState) {
    val colors = CinemaTheme.colors

    Box(modifier = Modifier.fillMaxSize()) {
        TvCinematicBackdrop(
            bitmap = state.backdropBitmap,
            dimStrength = FEATURE_BACKDROP_DIM,
        )

        Row(
            modifier =
                Modifier
                    .align(Alignment.Center)
                    .fillMaxWidth()
                    .padding(
                        horizontal = CinemaTheme.space.safeHorizontal,
                        vertical = CinemaTheme.space.safeVertical,
                    ).padding(bottom = CONTROLS_CLEARANCE),
            horizontalArrangement = Arrangement.spacedBy(FEATURE_COLUMN_GAP, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FeaturePosterFrame(
                title = state.displayTitle,
                bitmap = state.posterBitmap,
            )

            Column(
                modifier = Modifier.widthIn(max = FEATURE_INFO_MAX_WIDTH),
                horizontalAlignment = Alignment.Start,
                verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
            ) {
                TvSectionEyebrow(
                    text = stringResource(R.string.preshow_feature_eyebrow),
                    color = colors.primary,
                )

                Text(
                    text = state.displayTitle,
                    style = CinemaTheme.type.hero,
                    color = colors.onSurfaceStrong,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )

                if (!state.subtitle.isNullOrBlank()) {
                    Text(
                        text = state.subtitle,
                        style = CinemaTheme.type.body,
                        color = colors.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Column(
                    modifier =
                        Modifier
                            .padding(top = CinemaTheme.space.sm)
                            .widthIn(max = COUNTDOWN_BAR_MAX_WIDTH)
                            .fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm),
                ) {
                    CalmProgressBar(
                        fraction = state.countdownFraction,
                        height = COUNTDOWN_PROGRESS_HEIGHT,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        text = stringResource(R.string.preshow_starting_in, state.countdownSeconds),
                        style = CinemaTheme.type.mono,
                        color = colors.onSurface,
                        maxLines = 1,
                    )
                }

                val statusNote =
                    when {
                        state.isPreview -> stringResource(R.string.preshow_preview_note)
                        !state.playerLabel.isNullOrBlank() ->
                            stringResource(R.string.preshow_opening_in, state.playerLabel)
                        else -> null
                    }
                if (statusNote != null) {
                    Text(
                        text = statusNote,
                        style = CinemaTheme.type.detail,
                        color = colors.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun FeaturePosterFrame(
    title: String,
    bitmap: ImageBitmap?,
) {
    val colors = CinemaTheme.colors
    val shape = RoundedCornerShape(CinemaTheme.radii.poster)

    Box(
        modifier =
            Modifier
                .size(width = FEATURE_POSTER_WIDTH, height = FEATURE_POSTER_HEIGHT)
                .clip(shape)
                .background(colors.surfaceDim, shape)
                .border(HAIRLINE_BORDER, colors.cardStroke, shape),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(
                painter = painterResource(R.drawable.ic_film),
                contentDescription = null,
                tint = colors.muted,
                modifier = Modifier.size(POSTER_PLACEHOLDER_ICON_SIZE),
            )
        }
    }
}

@Composable
private fun CalmProgressBar(
    fraction: Float,
    height: Dp,
    modifier: Modifier = Modifier,
) {
    val colors = CinemaTheme.colors
    val shape = RoundedCornerShape(CinemaTheme.radii.pill)
    val clamped = fraction.coerceIn(0f, 1f)

    Box(
        modifier =
            modifier
                .height(height)
                .clip(shape)
                .background(colors.surfaceDim, shape),
    ) {
        if (clamped > 0f) {
            Box(
                modifier =
                    Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(clamped)
                        .clip(shape)
                        .background(colors.primary, shape),
            )
        }
    }
}

@Composable
private fun PreShowControlBar(
    act: TransitionAct,
    isPreview: Boolean,
    primaryFocus: FocusRequester,
    onAdvanceToFeature: () -> Unit,
    onCompleteNow: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when (act) {
            TransitionAct.PhonesBumper ->
                TvSecondaryButton(
                    text = stringResource(R.string.preshow_action_next),
                    onClick = onAdvanceToFeature,
                    modifier = Modifier.focusRequester(primaryFocus),
                )
            TransitionAct.FeaturePresentation ->
                TvPrimaryButton(
                    text =
                        stringResource(
                            if (isPreview) R.string.preshow_action_done else R.string.preshow_action_start_now,
                        ),
                    onClick = onCompleteNow,
                    modifier = Modifier.focusRequester(primaryFocus),
                )
            TransitionAct.Launching -> Unit
        }

        TvGhostButton(
            text = stringResource(R.string.action_cancel),
            onClick = onCancel,
        )
    }
}

internal object PreShowTimeline {
    const val PHONES_TOTAL_SECONDS = 30
    const val FEATURE_TOTAL_SECONDS = 15
    const val PHONES_ACT_DURATION_MS = PHONES_TOTAL_SECONDS * MILLIS_PER_SECOND
    const val FEATURE_ACT_DURATION_MS = FEATURE_TOTAL_SECONDS * MILLIS_PER_SECOND

    fun remainingSeconds(
        fractionRemaining: Float,
        totalSeconds: Int,
    ): Int = ceil(fractionRemaining.coerceIn(0f, 1f) * totalSeconds).toInt().coerceIn(1, totalSeconds)

    fun voiceDelayMs(
        act: TransitionAct,
        chimesEnabled: Boolean,
    ): Long =
        when (act) {
            TransitionAct.PhonesBumper ->
                if (chimesEnabled) PHONES_VOICE_DELAY_WITH_CHIME_MS else PHONES_VOICE_DELAY_NO_CHIME_MS
            TransitionAct.FeaturePresentation ->
                if (chimesEnabled) FEATURE_VOICE_DELAY_WITH_CHIME_MS else FEATURE_VOICE_DELAY_NO_CHIME_MS
            TransitionAct.Launching -> 0L
        }

    suspend fun preloadArtwork(
        artworkLoader: RemoteArtworkLoader,
        backdropUrl: String?,
        posterUrl: String?,
        hasBackdrop: Boolean,
        hasPoster: Boolean,
        onBackdrop: (ImageBitmap?) -> Unit,
        onPoster: (ImageBitmap?) -> Unit,
    ) = coroutineScope {
        launch {
            if (!hasBackdrop && !backdropUrl.isNullOrBlank()) {
                onBackdrop(artworkLoader.load(backdropUrl, BACKDROP_MAX_W, BACKDROP_MAX_H)?.asImageBitmap())
            }
        }
        launch {
            if (!hasPoster && !posterUrl.isNullOrBlank()) {
                onPoster(artworkLoader.load(posterUrl, POSTER_MAX_W, POSTER_MAX_H)?.asImageBitmap())
            }
        }
    }

    suspend fun runAct(context: PreShowActContext) {
        val isPinned = context.config.pinnedDebugAct != null
        when (context.act) {
            TransitionAct.PhonesBumper -> runPhonesAct(context, isPinned)
            TransitionAct.FeaturePresentation -> runFeatureAct(context, isPinned)
            TransitionAct.Launching -> {
                context.audio.stopAll()
                delay(if (context.reduceMotion) 0L else LAUNCH_FADE_DURATION_MS)
                context.onComplete()
            }
        }
    }

    private suspend fun runPhonesAct(
        context: PreShowActContext,
        isPinned: Boolean,
    ) = coroutineScope {
        if (isPinned) {
            context.phonesProgress.snapTo(PINNED_PHONES_PROGRESS)
            context.onPhonesSeconds(remainingSeconds(1f - PINNED_PHONES_PROGRESS, PHONES_TOTAL_SECONDS))
            return@coroutineScope
        }
        if (context.config.chimesEnabled) context.audio.playPhonesChime()
        val voiceJob =
            launch {
                if (context.config.voiceAnnouncementEnabled) {
                    delay(voiceDelayMs(TransitionAct.PhonesBumper, context.config.chimesEnabled))
                    context.audio.speak(context.phonesSpoken)
                }
            }
        context.phonesProgress.snapTo(0f)
        context.onPhonesSeconds(PHONES_TOTAL_SECONDS)
        if (context.reduceMotion) {
            for (elapsed in 1..PHONES_TOTAL_SECONDS) {
                delay(MILLIS_PER_SECOND.toLong())
                val progress = elapsed.toFloat() / PHONES_TOTAL_SECONDS.toFloat()
                context.phonesProgress.snapTo(progress)
                val left = (PHONES_TOTAL_SECONDS - elapsed).coerceAtLeast(1)
                context.onPhonesSeconds(left)
            }
        } else {
            context.phonesProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = PHONES_ACT_DURATION_MS, easing = LinearEasing),
            ) {
                context.onPhonesSeconds(remainingSeconds(1f - value, PHONES_TOTAL_SECONDS))
            }
        }
        voiceJob.cancel()
        context.onAdvanceAct(TransitionAct.FeaturePresentation)
    }

    private suspend fun runFeatureAct(
        context: PreShowActContext,
        isPinned: Boolean,
    ) = coroutineScope {
        if (isPinned) {
            context.countdownProgress.snapTo(PINNED_COUNTDOWN_PROGRESS)
            context.onCountdownSeconds(remainingSeconds(PINNED_COUNTDOWN_PROGRESS, FEATURE_TOTAL_SECONDS))
            return@coroutineScope
        }
        if (context.config.chimesEnabled) context.audio.playFeatureFanfare()
        val voiceJob =
            launch {
                if (context.config.voiceAnnouncementEnabled) {
                    delay(voiceDelayMs(TransitionAct.FeaturePresentation, context.config.chimesEnabled))
                    context.audio.speak(context.featureSpoken)
                }
            }
        context.countdownProgress.snapTo(1f)
        context.onCountdownSeconds(FEATURE_TOTAL_SECONDS)
        if (context.reduceMotion) {
            for (elapsed in 1..FEATURE_TOTAL_SECONDS) {
                delay(MILLIS_PER_SECOND.toLong())
                val remaining = (FEATURE_TOTAL_SECONDS - elapsed).toFloat() / FEATURE_TOTAL_SECONDS.toFloat()
                context.countdownProgress.snapTo(remaining)
                val left = (FEATURE_TOTAL_SECONDS - elapsed).coerceAtLeast(1)
                context.onCountdownSeconds(left)
            }
        } else {
            context.countdownProgress.animateTo(
                targetValue = 0f,
                animationSpec = tween(durationMillis = FEATURE_ACT_DURATION_MS, easing = LinearEasing),
            ) {
                context.onCountdownSeconds(remainingSeconds(value, FEATURE_TOTAL_SECONDS))
            }
        }
        voiceJob.cancel()
        if (context.config.isPreview) {
            context.onComplete()
        } else {
            context.onAdvanceAct(TransitionAct.Launching)
        }
    }
}

private val PHONE_TILE_SIZE = 72.dp
private val PHONE_ICON_SIZE = 48.dp
private val HAIRLINE_BORDER = 1.dp
private val PHONES_BODY_MAX_WIDTH = 680.dp
private val PHONES_PROGRESS_WIDTH = 360.dp
private val PHONES_PROGRESS_HEIGHT = 3.dp
private val CONTROLS_CLEARANCE = 76.dp
private val FEATURE_COLUMN_GAP = 40.dp
private val FEATURE_INFO_MAX_WIDTH = 560.dp
private val FEATURE_POSTER_WIDTH = 180.dp
private val FEATURE_POSTER_HEIGHT = 270.dp
private val POSTER_PLACEHOLDER_ICON_SIZE = 40.dp
private val COUNTDOWN_BAR_MAX_WIDTH = 360.dp
private val COUNTDOWN_PROGRESS_HEIGHT = 4.dp

private const val MILLIS_PER_SECOND = 1_000
private const val PHONES_VOICE_DELAY_WITH_CHIME_MS = 1_800L
private const val PHONES_VOICE_DELAY_NO_CHIME_MS = 500L
private const val FEATURE_VOICE_DELAY_WITH_CHIME_MS = 1_500L
private const val FEATURE_VOICE_DELAY_NO_CHIME_MS = 400L
private const val LAUNCH_FADE_DURATION_MS = 350L
private const val ACT_CROSSFADE_MS = 350
private const val ICON_FADE_IN_MS = 300
private const val PINNED_PHONES_PROGRESS = 0.42f
private const val PINNED_COUNTDOWN_PROGRESS = 0.75f
private const val FEATURE_BACKDROP_DIM = 0.68f
private const val BACKDROP_MAX_W = 3840
private const val BACKDROP_MAX_H = 2160
private const val POSTER_MAX_W = 800
private const val POSTER_MAX_H = 1200
