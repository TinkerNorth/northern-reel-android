// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.menu

import android.text.format.DateFormat
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.core.model.PackEntry
import com.tinkernorth.trivia.core.slideshow.SlideThemeChoice
import com.tinkernorth.trivia.core.sources.SourceMovie
import com.tinkernorth.trivia.source.media.RemoteArtworkLoader
import com.tinkernorth.trivia.source.session.combinedPackTitle
import com.tinkernorth.trivia.source.store.SlideshowPreferences
import com.tinkernorth.trivia.ui.kit.TvChoiceChip
import com.tinkernorth.trivia.ui.kit.TvCinematicBackdrop
import com.tinkernorth.trivia.ui.kit.TvGhostButton
import com.tinkernorth.trivia.ui.kit.TvPackCard
import com.tinkernorth.trivia.ui.kit.TvPanel
import com.tinkernorth.trivia.ui.kit.TvPrimaryButton
import com.tinkernorth.trivia.ui.kit.TvSecondaryButton
import com.tinkernorth.trivia.ui.kit.TvSectionEyebrow
import com.tinkernorth.trivia.ui.kit.TvStatusBadge
import com.tinkernorth.trivia.ui.kit.tvFocusableSurface
import com.tinkernorth.trivia.ui.packs.isOnLocalDay
import com.tinkernorth.trivia.ui.packs.minuteStart
import com.tinkernorth.trivia.ui.packs.nextMovieStart
import com.tinkernorth.trivia.ui.theme.CinemaTheme
import kotlinx.coroutines.delay
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Callbacks surfaced from [ShowSetupScreen]. */
data class ShowSetupActions(
    val onRefreshPacks: () -> Unit,
    val onSelectTheme: (SlideThemeChoice) -> Unit,
    val onSetTransitionEnabled: (Boolean) -> Unit,
    val onChangeMovie: () -> Unit,
    val onStartMovieNight: (List<PackEntry>, Long?, SlideThemeChoice) -> Unit,
    val onPlayNow: (SourceMovie) -> Unit,
    val onPreviewTransition: (SourceMovie?) -> Unit,
)

/** Mutable D-pad staging state for [ShowSetupScreen] (timer/showtime, clock steppers, and packs). */
internal class ShowSetupState(
    val allowUntimed: Boolean,
    initialPackKey: String?,
    initialNowMs: Long = System.currentTimeMillis(),
) {
    var nowMs by mutableLongStateOf(initialNowMs)
        private set

    var timerEnabled by mutableStateOf(!allowUntimed)
        private set

    var activePresetMinutes by mutableStateOf<Int?>(if (allowUntimed) null else DEFAULT_PRESET_MINUTES)
        private set

    var hour24 by mutableIntStateOf(targetClockOf(initialNowMs, DEFAULT_PRESET_MINUTES).first)
        private set

    var minute by mutableIntStateOf(targetClockOf(initialNowMs, DEFAULT_PRESET_MINUTES).second)
        private set

    var selectedPackKeys by mutableStateOf(initialPackKey?.let(::setOf).orEmpty())
        private set

    private var userCustomizedPacks by mutableStateOf(initialPackKey != null)

    fun tickClock(currentNowMs: Long = System.currentTimeMillis()) {
        nowMs = currentNowMs
        val preset = activePresetMinutes
        if (timerEnabled && preset != null) {
            val (nextHour, nextMinute) = targetClockOf(currentNowMs, preset)
            hour24 = nextHour
            minute = nextMinute
        }
    }

    fun applyPreset(
        offsetMinutes: Int,
        currentNowMs: Long = System.currentTimeMillis(),
    ) {
        nowMs = currentNowMs
        timerEnabled = true
        activePresetMinutes = offsetMinutes
        val (nextHour, nextMinute) = targetClockOf(currentNowMs, offsetMinutes)
        hour24 = nextHour
        minute = nextMinute
    }

    fun selectNoTimer() {
        timerEnabled = false
        activePresetMinutes = null
    }

    fun stepHour(
        delta: Int,
        currentNowMs: Long = System.currentTimeMillis(),
    ) {
        nowMs = currentNowMs
        timerEnabled = true
        activePresetMinutes = null
        hour24 = (hour24 + delta + HOURS_IN_DAY) % HOURS_IN_DAY
    }

    fun stepMinute(
        delta: Int,
        currentNowMs: Long = System.currentTimeMillis(),
    ) {
        nowMs = currentNowMs
        timerEnabled = true
        activePresetMinutes = null
        val (nextMin, hourCarry) = nextSteppedMinute(minute, delta)
        minute = nextMin
        hour24 = (hour24 + hourCarry + HOURS_IN_DAY) % HOURS_IN_DAY
    }

    fun toggleAmPm(currentNowMs: Long = System.currentTimeMillis()) {
        nowMs = currentNowMs
        timerEnabled = true
        activePresetMinutes = null
        hour24 = (hour24 + HALF_DAY_HOURS) % HOURS_IN_DAY
    }

    fun togglePack(
        pack: SelectableTriviaPack,
        allPacks: List<SelectableTriviaPack> = emptyList(),
    ) {
        if (!pack.playable) return
        if (!userCustomizedPacks) {
            userCustomizedPacks = true
            selectedPackKeys = setOf(pack.key)
            return
        }
        val active = effectiveSelectedKeys(allPacks)
        selectedPackKeys =
            if (pack.key in active) {
                if (active.size > 1) active - pack.key else active
            } else {
                active + pack.key
            }
    }

    fun effectiveSelectedKeys(allPacks: List<SelectableTriviaPack>): Set<String> {
        val matching = allPacks.filter { it.playable && it.key in selectedPackKeys }.mapTo(linkedSetOf()) { it.key }
        if (matching.isNotEmpty()) return matching
        return allPacks.firstOrNull { it.playable }?.key?.let(::setOf) ?: selectedPackKeys
    }

    fun currentShowtimeMs(): Long? = if (timerEnabled) nextMovieStart(nowMs, hour24, minute) else null

    fun resolveLaunchDeadlineMs(): Long? = if (timerEnabled) nextMovieStart(System.currentTimeMillis(), hour24, minute) else null

    fun resolveSelectedPacks(allPacks: List<SelectableTriviaPack>): List<SelectableTriviaPack> {
        val active = effectiveSelectedKeys(allPacks)
        val matching = allPacks.filter { it.playable && it.key in active }
        return matching.ifEmpty { allPacks.filter { it.playable }.take(1) }
    }

    private fun targetClockOf(
        baseNowMs: Long,
        offsetMinutes: Int,
    ): Pair<Int, Int> {
        val cal = Calendar.getInstance()
        cal.timeInMillis = minuteStart(baseNowMs + TimeUnit.MINUTES.toMillis(offsetMinutes.toLong()))
        return cal.get(Calendar.HOUR_OF_DAY) to cal.get(Calendar.MINUTE)
    }

    private fun nextSteppedMinute(
        currentMinute: Int,
        delta: Int,
    ): Pair<Int, Int> {
        val raw =
            if (delta > 0) {
                ((currentMinute / MINUTE_STEP) + 1) * MINUTE_STEP
            } else {
                val remainder = currentMinute % MINUTE_STEP
                if (remainder == 0) currentMinute - MINUTE_STEP else currentMinute - remainder
            }
        return when {
            raw >= MINUTES_IN_HOUR -> (raw - MINUTES_IN_HOUR) to 1
            raw < 0 -> (raw + MINUTES_IN_HOUR) to -1
            else -> raw to 0
        }
    }
}

/**
 * 2-column 10-foot Plan Movie Night / Trivia Session screen sized for 960x540dp Android TV.
 * Left column shows the calm Dish summary panel and primary/secondary actions; right column
 * hosts showtime or duration selection, multi-select trivia packs, pre-show toggle, and slide
 * theme selection with generous padding so D-pad focus rings never clip.
 */
@Composable
fun ShowSetupScreen(
    movie: SourceMovie?,
    initialPackKey: String?,
    packsState: AvailablePacksState,
    slideshowPrefs: SlideshowPreferences,
    activeShowTitle: String?,
    artworkLoader: RemoteArtworkLoader,
    actions: ShowSetupActions,
    modifier: Modifier = Modifier,
    artworkRetryKey: Any = Unit,
) {
    val context = LocalContext.current
    val is24Hour = remember(context) { DateFormat.is24HourFormat(context) }
    val setupState =
        remember(movie?.id, initialPackKey) {
            ShowSetupState(allowUntimed = movie == null, initialPackKey = initialPackKey)
        }

    var showReplaceConfirm by remember { mutableStateOf(false) }
    val startCtaFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        actions.onRefreshPacks()
        runCatching { startCtaFocus.requestFocus() }
    }

    LaunchedEffect(setupState) {
        while (true) {
            delay(CLOCK_REFRESH_MS)
            setupState.tickClock()
        }
    }

    val activePackKeys =
        remember(packsState.packs, setupState.selectedPackKeys) {
            setupState.effectiveSelectedKeys(packsState.packs)
        }
    val selectedPacks =
        remember(packsState.packs, activePackKeys) {
            setupState.resolveSelectedPacks(packsState.packs)
        }
    val selectedPacksLabel =
        remember(selectedPacks) {
            combinedPackTitle(selectedPacks.map { it.entry.title })
        }
    val totalQuestions =
        remember(selectedPacks) {
            selectedPacks.sumOf { it.entry.questionCount ?: DEFAULT_PACK_QUESTIONS }
        }
    val backdropBitmap =
        rememberRemoteArtwork(
            loader = artworkLoader,
            url = movie?.backdropImageUrl,
            maxWidth = SETUP_BACKDROP_WIDTH_PX,
            maxHeight = SETUP_BACKDROP_HEIGHT_PX,
            keepPreviousWhileLoading = true,
            retryKey = artworkRetryKey,
        )

    fun launchShow() {
        actions.onStartMovieNight(
            selectedPacks.map { it.entry },
            setupState.resolveLaunchDeadlineMs(),
            slideshowPrefs.slideTheme,
        )
    }

    val summaryModel =
        SetupSummaryModel(
            movie = movie,
            showtimeMs = setupState.currentShowtimeMs(),
            nowMs = setupState.nowMs,
            secondsPerSlide = slideshowPrefs.secondsPerSlide,
            transitionEnabled = slideshowPrefs.transitionEnabled,
            selectedPackTitle = selectedPacksLabel,
            selectedPackCount = selectedPacks.size,
            totalQuestions = totalQuestions,
        )

    Box(modifier = modifier.fillMaxSize()) {
        TvCinematicBackdrop(
            bitmap = if (movie != null) backdropBitmap else null,
            dimStrength = SETUP_BACKDROP_DIM,
        )

        Row(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(
                        horizontal = CinemaTheme.space.safeHorizontal,
                        vertical = CinemaTheme.space.safeVertical,
                    ),
            horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.xxl),
        ) {
            SetupSummaryColumn(
                model = summaryModel,
                artworkLoader = artworkLoader,
                artworkRetryKey = artworkRetryKey,
                startCtaFocus = startCtaFocus,
                onChangeMovie = actions.onChangeMovie,
                onStartClick = {
                    if (activeShowTitle != null) {
                        showReplaceConfirm = true
                    } else {
                        launchShow()
                    }
                },
                onPlayNow = actions.onPlayNow,
                onPreviewClick = { actions.onPreviewTransition(movie) },
                modifier = Modifier.width(SUMMARY_COLUMN_WIDTH).fillMaxHeight(),
            )

            Column(
                modifier =
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState())
                        .padding(CinemaTheme.space.sm),
                verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.lg),
            ) {
                ShowtimeSection(
                    state = setupState,
                    is24Hour = is24Hour,
                )

                TriviaPacksSection(
                    packsState = packsState,
                    selectedKeys = activePackKeys,
                    artworkLoader = artworkLoader,
                    artworkRetryKey = artworkRetryKey,
                    onTogglePack = { pack -> setupState.togglePack(pack, packsState.packs) },
                )

                PreShowAndThemeSection(
                    showPreShowToggle = movie != null || setupState.timerEnabled,
                    transitionEnabled = slideshowPrefs.transitionEnabled,
                    activeTheme = slideshowPrefs.slideTheme,
                    onSetTransitionEnabled = actions.onSetTransitionEnabled,
                    onSelectTheme = actions.onSelectTheme,
                )
            }
        }

        if (showReplaceConfirm && activeShowTitle != null) {
            CinemaConfirmDialog(
                title = stringResource(R.string.packs_replace_title),
                message = stringResource(R.string.packs_replace_message, activeShowTitle),
                confirmLabel = stringResource(R.string.action_replace),
                cancelLabel = stringResource(R.string.action_keep_it),
                destructive = true,
                onConfirm = {
                    showReplaceConfirm = false
                    launchShow()
                },
                onDismiss = { showReplaceConfirm = false },
            )
        }
    }
}

private data class SetupSummaryModel(
    val movie: SourceMovie?,
    val showtimeMs: Long?,
    val nowMs: Long,
    val secondsPerSlide: Int?,
    val transitionEnabled: Boolean,
    val selectedPackTitle: String,
    val selectedPackCount: Int,
    val totalQuestions: Int,
)

@Composable
private fun SetupSummaryColumn(
    model: SetupSummaryModel,
    artworkLoader: RemoteArtworkLoader,
    artworkRetryKey: Any,
    startCtaFocus: FocusRequester,
    onChangeMovie: () -> Unit,
    onStartClick: () -> Unit,
    onPlayNow: (SourceMovie) -> Unit,
    onPreviewClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = CinemaTheme.colors
    val context = LocalContext.current
    val movie = model.movie
    val showtimeMs = model.showtimeMs

    val summaryText =
        if (showtimeMs == null) {
            stringResource(R.string.setup_untimed_summary)
        } else {
            val formattedClock = remember(context, showtimeMs) { DateFormat.getTimeFormat(context).format(Date(showtimeMs)) }
            val minutesUntil = ((showtimeMs - model.nowMs) / MS_PER_MINUTE).coerceAtLeast(1L).toInt()
            val secondsPerQuestion = (model.secondsPerSlide ?: DEFAULT_SECONDS_PER_SLIDE) * SLIDES_PER_QUESTION
            val estimatedQuestions = ((minutesUntil * SECONDS_PER_MINUTE) / secondsPerQuestion).coerceAtLeast(1)
            if (isOnLocalDay(showtimeMs, model.nowMs)) {
                stringResource(R.string.cinema_setup_summary_today, formattedClock, minutesUntil, estimatedQuestions)
            } else {
                stringResource(R.string.cinema_setup_summary_tomorrow, formattedClock, minutesUntil, estimatedQuestions)
            }
        }

    val packsLine =
        if (model.selectedPackCount <= 1) {
            stringResource(R.string.cinema_setup_packs_single, model.totalQuestions)
        } else {
            stringResource(R.string.cinema_setup_packs_selected, model.selectedPackCount, model.totalQuestions)
        }

    TvPanel(modifier = modifier) {
        if (movie != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TvSectionEyebrow(
                    text = stringResource(R.string.setup_eyebrow_movie),
                    color = colors.primary,
                )
                ChangeMovieButton(onClick = onChangeMovie)
            }

            SetupMovieSummary(
                movie = movie,
                artworkLoader = artworkLoader,
                artworkRetryKey = artworkRetryKey,
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.xs)) {
                TvSectionEyebrow(
                    text = stringResource(R.string.setup_eyebrow_trivia),
                    color = colors.primary,
                )
                Text(
                    text = stringResource(R.string.setup_title_trivia),
                    style = CinemaTheme.type.headline,
                    color = colors.onSurfaceStrong,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        val summaryShape = RoundedCornerShape(CinemaTheme.radii.card)
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clip(summaryShape)
                    .background(colors.surfaceDim, summaryShape)
                    .border(HAIRLINE_BORDER, colors.cardStroke, summaryShape)
                    .padding(horizontal = CinemaTheme.space.lg, vertical = CinemaTheme.space.md),
            verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.xs),
        ) {
            Text(
                text = summaryText,
                style = CinemaTheme.type.detail,
                color = colors.onSurfaceStrong,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (model.selectedPackTitle.isNotBlank()) {
                Text(
                    text = model.selectedPackTitle,
                    style = CinemaTheme.type.detail,
                    color = colors.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = packsLine,
                style = CinemaTheme.type.detail,
                color = colors.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Spacer(modifier = Modifier.weight(1f))

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm),
        ) {
            if (movie != null) {
                TvPrimaryButton(
                    text = stringResource(R.string.setup_start_movie_night),
                    onClick = onStartClick,
                    modifier = Modifier.fillMaxWidth().focusRequester(startCtaFocus),
                )
                TvSecondaryButton(
                    text = stringResource(R.string.setup_start_movie_now),
                    iconRes = R.drawable.ic_play,
                    onClick = { onPlayNow(movie) },
                    modifier = Modifier.fillMaxWidth(),
                )
                TvGhostButton(
                    text = stringResource(R.string.setup_preview_preshow),
                    onClick = onPreviewClick,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                TvPrimaryButton(
                    text = stringResource(R.string.home_start_trivia),
                    onClick = onStartClick,
                    modifier = Modifier.fillMaxWidth().focusRequester(startCtaFocus),
                )
                if (showtimeMs != null && model.transitionEnabled) {
                    TvGhostButton(
                        text = stringResource(R.string.setup_preview_preshow),
                        onClick = onPreviewClick,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Composable
private fun ChangeMovieButton(onClick: () -> Unit) {
    val colors = CinemaTheme.colors
    val shape = RoundedCornerShape(CinemaTheme.radii.control)
    var focused by remember { mutableStateOf(false) }

    Box(
        modifier =
            Modifier
                .semantics { role = Role.Button }
                .tvFocusableSurface(
                    shape = shape,
                    onClick = onClick,
                    focusedScale = CinemaTheme.focus.buttonScale,
                    onFocusChanged = { focused = it },
                ).clip(shape)
                .background(if (focused) colors.surfaceDim else Color.Transparent, shape)
                .padding(horizontal = CinemaTheme.space.md, vertical = CinemaTheme.space.xs),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(R.string.cinema_setup_change_movie),
            style = CinemaTheme.type.detail,
            color = if (focused) colors.onSurfaceStrong else colors.muted,
            maxLines = 1,
        )
    }
}

@Composable
private fun SetupMovieSummary(
    movie: SourceMovie,
    artworkLoader: RemoteArtworkLoader,
    artworkRetryKey: Any,
) {
    val colors = CinemaTheme.colors
    val posterBitmap =
        rememberRemoteArtwork(
            loader = artworkLoader,
            url = movie.primaryImageUrl,
            maxWidth = SUMMARY_POSTER_DECODE_W,
            maxHeight = SUMMARY_POSTER_DECODE_H,
            retryKey = artworkRetryKey,
        )
    val posterShape = RoundedCornerShape(CinemaTheme.radii.poster)
    val metaLine =
        listOfNotNull(
            movie.year?.toString(),
            movie.officialRating?.takeIf { it.isNotBlank() },
            movie.formattedRuntime(),
        ).joinToString(separator = " · ")

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
                Modifier
                    .size(width = SUMMARY_POSTER_WIDTH, height = SUMMARY_POSTER_HEIGHT)
                    .clip(posterShape)
                    .background(colors.surfaceDim, posterShape)
                    .border(HAIRLINE_BORDER, colors.cardStroke, posterShape),
            contentAlignment = Alignment.Center,
        ) {
            if (posterBitmap != null) {
                Image(
                    bitmap = posterBitmap,
                    contentDescription = movie.name,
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

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.xs),
        ) {
            Text(
                text = movie.name,
                style = CinemaTheme.type.title,
                color = colors.onSurfaceStrong,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (metaLine.isNotEmpty()) {
                Text(
                    text = metaLine,
                    style = CinemaTheme.type.detail,
                    color = colors.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            TvStatusBadge(
                label = stringResource(HomeChrome.sourceLabelRes(movie.sourceKind)),
                color = colors.onSurface,
                fillColor = colors.surfaceDim,
            )
        }
    }
}

@Composable
private fun ShowtimeSection(
    state: ShowSetupState,
    is24Hour: Boolean,
) {
    val colors = CinemaTheme.colors
    val displayHour =
        if (is24Hour) {
            state.hour24
        } else {
            when (val mod = state.hour24 % HALF_DAY_HOURS) {
                0 -> HALF_DAY_HOURS
                else -> mod
            }
        }
    val amPmLabel =
        stringResource(
            if (state.hour24 < HALF_DAY_HOURS) R.string.setup_am else R.string.setup_pm,
        )

    Column(verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.xs)) {
        TvSectionEyebrow(
            text =
                stringResource(
                    if (state.allowUntimed) R.string.setup_duration_eyebrow else R.string.setup_showtime_eyebrow,
                ),
        )

        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = CHIP_RAIL_PAD_H, vertical = CHIP_RAIL_PAD_V),
            horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm),
        ) {
            if (state.allowUntimed) {
                item(key = "no_timer") {
                    TvChoiceChip(
                        label = stringResource(R.string.setup_no_timer),
                        selected = !state.timerEnabled,
                        onClick = state::selectNoTimer,
                    )
                }
            }
            items(SHOWTIME_PRESETS, key = { it.first }) { (minutes, labelRes) ->
                TvChoiceChip(
                    label = stringResource(labelRes),
                    selected = state.timerEnabled && state.activePresetMinutes == minutes,
                    onClick = { state.applyPreset(minutes) },
                )
            }
        }

        if (state.timerEnabled) {
            Row(
                modifier = Modifier.padding(horizontal = CHIP_RAIL_PAD_H, vertical = CinemaTheme.space.xs),
                horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val hourDesc = stringResource(R.string.cinema_setup_hour_label)
                val minuteDesc = stringResource(R.string.cinema_setup_minute_label)

                StepperButton(
                    glyph = MINUS_GLYPH,
                    description = "$hourDesc -",
                    onClick = { state.stepHour(-1) },
                )
                TimeDigitTile(value = String.format(Locale.US, "%02d", displayHour))
                StepperButton(
                    glyph = PLUS_GLYPH,
                    description = "$hourDesc +",
                    onClick = { state.stepHour(1) },
                )

                Text(
                    text = ":",
                    style = CinemaTheme.type.display,
                    color = colors.muted,
                    modifier = Modifier.padding(horizontal = CinemaTheme.space.xs),
                )

                StepperButton(
                    glyph = MINUS_GLYPH,
                    description = "$minuteDesc -",
                    onClick = { state.stepMinute(-MINUTE_STEP) },
                )
                TimeDigitTile(value = String.format(Locale.US, "%02d", state.minute))
                StepperButton(
                    glyph = PLUS_GLYPH,
                    description = "$minuteDesc +",
                    onClick = { state.stepMinute(MINUTE_STEP) },
                )

                if (!is24Hour) {
                    Spacer(modifier = Modifier.width(CinemaTheme.space.xs))
                    TvChoiceChip(
                        label = amPmLabel,
                        selected = false,
                        onClick = state::toggleAmPm,
                    )
                }
            }
        }
    }
}

@Composable
private fun StepperButton(
    glyph: String,
    description: String,
    onClick: () -> Unit,
) {
    val colors = CinemaTheme.colors
    val shape = RoundedCornerShape(CinemaTheme.radii.control)
    var focused by remember { mutableStateOf(false) }

    Box(
        modifier =
            Modifier
                .size(STEPPER_SIZE)
                .semantics {
                    role = Role.Button
                    contentDescription = description
                }.tvFocusableSurface(
                    shape = shape,
                    onClick = onClick,
                    focusedScale = CinemaTheme.focus.buttonScale,
                    onFocusChanged = { focused = it },
                ).clip(shape)
                .background(if (focused) colors.surfaceDim else Color.Transparent, shape)
                .then(
                    if (focused) {
                        Modifier
                    } else {
                        Modifier.border(HAIRLINE_BORDER, colors.outline, shape)
                    },
                ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = glyph,
            style = CinemaTheme.type.headline,
            color = if (focused) colors.onSurfaceStrong else colors.onSurface,
            maxLines = 1,
        )
    }
}

@Composable
private fun TimeDigitTile(value: String) {
    val colors = CinemaTheme.colors
    val shape = RoundedCornerShape(CinemaTheme.radii.control)

    Box(
        modifier =
            Modifier
                .defaultMinSize(minWidth = DIGIT_TILE_WIDTH, minHeight = STEPPER_SIZE)
                .clip(shape)
                .background(colors.surfaceDim, shape)
                .border(HAIRLINE_BORDER, colors.cardStroke, shape)
                .padding(horizontal = CinemaTheme.space.md),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = value,
            style = CinemaTheme.type.headline.copy(fontFamily = CinemaTheme.type.mono.fontFamily),
            color = colors.onSurfaceStrong,
            maxLines = 1,
        )
    }
}

@Composable
private fun TriviaPacksSection(
    packsState: AvailablePacksState,
    selectedKeys: Set<String>,
    artworkLoader: RemoteArtworkLoader,
    artworkRetryKey: Any,
    onTogglePack: (SelectableTriviaPack) -> Unit,
) {
    val colors = CinemaTheme.colors

    Column(verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.xs)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TvSectionEyebrow(
                text = stringResource(R.string.home_eyebrow_packs),
                iconRes = R.drawable.ic_trivia,
            )
            if (packsState.loading && !packsState.serverHost.isNullOrBlank()) {
                Text(
                    text = stringResource(R.string.pack_source_loading, packsState.serverHost),
                    style = CinemaTheme.type.detail,
                    color = colors.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        val packRailState = rememberLazyListState()
        val firstPackKey = packsState.packs.firstOrNull()?.key
        LaunchedEffect(firstPackKey) {
            val selectedIndex = packsState.packs.indexOfFirst { it.key in selectedKeys }.coerceAtLeast(0)
            packRailState.scrollToItem(selectedIndex)
        }

        LazyRow(
            state = packRailState,
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = PACK_RAIL_PAD_H, vertical = PACK_RAIL_PAD_V),
            horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
        ) {
            items(packsState.packs, key = { it.key }) { pack ->
                val isSelected = pack.key in selectedKeys
                val onCardClick: (() -> Unit)? =
                    if (pack.playable) {
                        { onTogglePack(pack) }
                    } else {
                        null
                    }
                val coverBitmap =
                    rememberRemoteArtwork(
                        loader = artworkLoader,
                        url = pack.entry.cover,
                        maxWidth = PACK_COVER_DECODE_WIDTH_PX,
                        maxHeight = PACK_COVER_DECODE_HEIGHT_PX,
                        retryKey = artworkRetryKey,
                    )
                val questionSubtitle =
                    pack.entry.questionCount?.let { count ->
                        pluralStringResource(R.plurals.packs_questions, count, count)
                    }
                val statusColor =
                    when {
                        !pack.playable -> colors.disabled
                        pack.isBundled || pack.availabilityRes == R.string.pack_offline -> colors.primary
                        else -> colors.muted
                    }
                TvPackCard(
                    title = pack.entry.title,
                    subtitle = questionSubtitle,
                    statusText = stringResource(pack.availabilityRes),
                    statusColor = statusColor,
                    coverBitmap = coverBitmap,
                    onClick = onCardClick,
                    selected = isSelected,
                    playable = pack.playable,
                    modifier = Modifier.width(PACK_CARD_WIDTH),
                )
            }
        }
    }
}

@Composable
private fun PreShowAndThemeSection(
    showPreShowToggle: Boolean,
    transitionEnabled: Boolean,
    activeTheme: SlideThemeChoice,
    onSetTransitionEnabled: (Boolean) -> Unit,
    onSelectTheme: (SlideThemeChoice) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.xs)) {
        TvSectionEyebrow(text = stringResource(R.string.setup_preshow_theme_eyebrow))

        if (showPreShowToggle) {
            Box(modifier = Modifier.padding(horizontal = CHIP_RAIL_PAD_H, vertical = CinemaTheme.space.xs)) {
                TvChoiceChip(
                    label =
                        stringResource(
                            if (transitionEnabled) {
                                R.string.setup_preshow_toggle_on
                            } else {
                                R.string.setup_preshow_toggle_off
                            },
                        ),
                    selected = transitionEnabled,
                    onClick = { onSetTransitionEnabled(!transitionEnabled) },
                )
            }
        }

        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = CHIP_RAIL_PAD_H, vertical = CHIP_RAIL_PAD_V),
            horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm),
        ) {
            items(SLIDE_THEME_OPTIONS, key = { it.first.storageValue }) { (choice, labelRes) ->
                TvChoiceChip(
                    label = stringResource(labelRes),
                    selected = activeTheme == choice,
                    onClick = { onSelectTheme(choice) },
                )
            }
        }
    }
}

private val SHOWTIME_PRESETS: List<Pair<Int, Int>> =
    listOf(
        15 to R.string.cinema_setup_in_15,
        30 to R.string.cinema_setup_in_30,
        45 to R.string.cinema_setup_in_45,
        60 to R.string.cinema_setup_in_60,
    )

internal val SLIDE_THEME_OPTIONS: List<Pair<SlideThemeChoice, Int>> =
    listOf(
        SlideThemeChoice.PackDefault to R.string.cinema_theme_pack,
        SlideThemeChoice.TinkerNorthDark to R.string.cinema_theme_dark,
        SlideThemeChoice.TinkerNorthLight to R.string.cinema_theme_light,
        SlideThemeChoice.CinemaMidnight to R.string.cinema_theme_cinema_midnight,
        SlideThemeChoice.ClassicStarlight to R.string.cinema_theme_classic_starlight,
        SlideThemeChoice.Halloween to R.string.cinema_theme_halloween,
    )

private const val DEFAULT_PRESET_MINUTES = 30
private const val DEFAULT_PACK_QUESTIONS = 12
private const val DEFAULT_SECONDS_PER_SLIDE = 30
private const val SLIDES_PER_QUESTION = 2
private const val SECONDS_PER_MINUTE = 60
private const val MS_PER_MINUTE = 60_000L
private const val CLOCK_REFRESH_MS = 30_000L
private const val HOURS_IN_DAY = 24
private const val HALF_DAY_HOURS = 12
private const val MINUTES_IN_HOUR = 60
private const val MINUTE_STEP = 5
private const val SETUP_BACKDROP_DIM = 0.78f
private const val SETUP_BACKDROP_WIDTH_PX = 1920
private const val SETUP_BACKDROP_HEIGHT_PX = 1080
private const val SUMMARY_POSTER_DECODE_W = 280
private const val SUMMARY_POSTER_DECODE_H = 420
private const val PACK_COVER_DECODE_WIDTH_PX = 640
private const val PACK_COVER_DECODE_HEIGHT_PX = 360
private const val MINUS_GLYPH = "−"
private const val PLUS_GLYPH = "+"
private val SUMMARY_COLUMN_WIDTH = 348.dp
private val SUMMARY_POSTER_WIDTH = 56.dp
private val SUMMARY_POSTER_HEIGHT = 84.dp
private val POSTER_PLACEHOLDER_ICON_SIZE = 24.dp
private val HAIRLINE_BORDER = 1.dp
private val STEPPER_SIZE = 44.dp
private val DIGIT_TILE_WIDTH = 58.dp
private val CHIP_RAIL_PAD_H = 6.dp
private val CHIP_RAIL_PAD_V = 8.dp
private val PACK_RAIL_PAD_H = 8.dp
private val PACK_RAIL_PAD_V = 10.dp
private val PACK_CARD_WIDTH = 228.dp
