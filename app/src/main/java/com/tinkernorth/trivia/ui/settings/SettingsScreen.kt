// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.settings

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tinkernorth.trivia.BuildConfig
import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.core.net.ServerAddress
import com.tinkernorth.trivia.core.slideshow.MusicLevel
import com.tinkernorth.trivia.core.slideshow.SECONDS_PER_SLIDE_CHOICES
import com.tinkernorth.trivia.core.slideshow.SlideThemeChoice
import com.tinkernorth.trivia.core.sources.LocalPlayerTarget
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.SourceSummary
import com.tinkernorth.trivia.source.store.SlideshowPreferences
import com.tinkernorth.trivia.source.update.UpdateNoticePhase
import com.tinkernorth.trivia.source.update.UpdateNoticeStatus
import com.tinkernorth.trivia.ui.common.ContextStringLookup
import com.tinkernorth.trivia.ui.common.DisplayCapabilitiesInfo
import com.tinkernorth.trivia.ui.common.resolve
import com.tinkernorth.trivia.ui.common.shortUrlOf
import com.tinkernorth.trivia.ui.kit.TvChoiceChip
import com.tinkernorth.trivia.ui.kit.TvCinematicBackdrop
import com.tinkernorth.trivia.ui.kit.TvHeaderBar
import com.tinkernorth.trivia.ui.kit.TvLeadingIconTile
import com.tinkernorth.trivia.ui.kit.TvListRow
import com.tinkernorth.trivia.ui.kit.TvPanel
import com.tinkernorth.trivia.ui.kit.TvQrDialog
import com.tinkernorth.trivia.ui.kit.TvSectionEyebrow
import com.tinkernorth.trivia.ui.kit.TvStatusBadge
import com.tinkernorth.trivia.ui.kit.TvToggleRow
import com.tinkernorth.trivia.ui.kit.tvFocusableSurface
import com.tinkernorth.trivia.ui.sources.TriviaServerDialogActions
import com.tinkernorth.trivia.ui.sources.TriviaServerEditDialog
import com.tinkernorth.trivia.ui.theme.CinemaTheme
import com.tinkernorth.trivia.ui.update.updateStatusLine
import androidx.compose.ui.semantics.selected as semanticsSelected

/** Top-level categories shown in the 2-column Dish TV Settings navigation rail. */
enum class SettingsCategory(
    @param:StringRes val labelRes: Int,
    @param:DrawableRes val iconRes: Int,
) {
    Connections(R.string.settings_cat_connections, R.drawable.ic_connections),
    Playback(R.string.cinema_settings_cat_playback, R.drawable.ic_playback),
    PreShow(R.string.settings_cat_preshow, R.drawable.ic_preshow),
    Display(R.string.cinema_settings_cat_display, R.drawable.ic_display),
    Updates(R.string.cinema_settings_cat_updates, R.drawable.ic_settings),
    SetupHelp(R.string.settings_cat_setup_help, R.drawable.ic_help),
    About(R.string.cinema_settings_cat_about, R.drawable.ic_info),
}

/** Combined immutable UI model rendered by [SettingsScreen]. */
data class SettingsScreenModel(
    val serverState: SettingsUiState,
    val activeSourceKind: MediaSourceKind?,
    val connectedSources: List<SourceSummary>,
    val installedExternalPlayers: Set<LocalPlayerTarget>,
    val slideshowPrefs: SlideshowPreferences,
    val displayCapabilities: DisplayCapabilitiesInfo,
    val crashReportingEnabled: Boolean,
    val updatesSupported: Boolean,
    val updateStatus: UpdateNoticeStatus,
)

/** Callbacks surfaced from [SettingsScreen] to [SettingsActivity]. */
data class SettingsScreenActions(
    val onOpenConnections: () -> Unit,
    val onSetRemoteAutoPlay: (Boolean) -> Unit,
    val onSetLocalPlayerTarget: (LocalPlayerTarget) -> Unit,
    val onChangeTriviaServer: (String) -> ServerAddress,
    val onUseDefaultServer: () -> Unit,
    val onCheckConnection: () -> Unit,
    val onCheckServerAddress: (String) -> Unit = { onCheckConnection() },
    val onClearConnectionCheck: () -> Unit = {},
    val onSetMusicLevel: (MusicLevel) -> Unit,
    val onSetSecondsPerSlide: (Int?) -> Unit,
    val onSetSlideTheme: (SlideThemeChoice) -> Unit,
    val onSetShowCountdownBadge: (Boolean) -> Unit,
    val onSetTransitionEnabled: (Boolean) -> Unit,
    val onSetChimesEnabled: (Boolean) -> Unit,
    val onSetVoiceEnabled: (Boolean) -> Unit,
    val onPreviewTransition: () -> Unit,
    val onSetPreferHighestResolution: (Boolean) -> Unit,
    val onSetWideColorGamut: (Boolean) -> Unit,
    val onSetUpdateChecksEnabled: (Boolean) -> Unit,
    val onCheckUpdatesNow: () -> Unit,
    val onOpenUpdate: (String) -> Unit,
    val onOpenWelcomeGuide: () -> Unit,
    val onOpenSupport: () -> Unit,
    val onOpenLicenses: () -> Unit,
    val onSetCrashReporting: (Boolean) -> Unit,
)

private data class QrLinkDialogData(
    val title: String,
    val url: String,
)

/**
 * 2-column 10-foot Dish TV Settings screen: left D-pad category rail with focus restoration paired
 * with a flat scrollable right detail column (zero nested panels), plus unified dialogs for Trivia
 * server editing and QR links.
 */
@Composable
fun SettingsScreen(
    model: SettingsScreenModel,
    actions: SettingsScreenActions,
    modifier: Modifier = Modifier,
) {
    val categories =
        remember(model.updatesSupported) {
            SettingsCategory.entries.filter { it != SettingsCategory.Updates || model.updatesSupported }
        }
    var selectedCategory by remember { mutableStateOf(SettingsCategory.Connections) }
    var showServerDialog by remember { mutableStateOf(false) }
    var qrLinkDialog by remember { mutableStateOf<QrLinkDialogData?>(null) }

    val railRequesters = remember { SettingsCategory.entries.associateWith { FocusRequester() } }
    val detailScrollState = rememberScrollState()

    LaunchedEffect(Unit) {
        runCatching { railRequesters.getValue(SettingsCategory.Connections).requestFocus() }
    }

    LaunchedEffect(selectedCategory) {
        detailScrollState.scrollTo(0)
    }

    Box(modifier = modifier.fillMaxSize()) {
        TvCinematicBackdrop(bitmap = null, dimStrength = SETTINGS_BACKDROP_DIM)

        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(
                        horizontal = CinemaTheme.space.safeHorizontal,
                        vertical = CinemaTheme.space.safeVertical,
                    ),
            verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.xl),
        ) {
            TvHeaderBar(
                eyebrow = stringResource(R.string.cinema_brand_lockup),
                title = stringResource(R.string.settings_title),
            )

            Row(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.xxl),
            ) {
                // Left category rail with focusRestorer so returning Left lands on selectedCategory.
                Column(
                    modifier =
                        Modifier
                            .width(CATEGORY_RAIL_WIDTH)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState())
                            .padding(CinemaTheme.space.sm)
                            .focusGroup()
                            .focusRestorer(),
                    verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.xs),
                ) {
                    categories.forEach { category ->
                        CategoryRailItem(
                            label = stringResource(category.labelRes),
                            iconRes = category.iconRes,
                            selected = selectedCategory == category,
                            onFocused = { selectedCategory = category },
                            onClick = { selectedCategory = category },
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .focusRequester(railRequesters.getValue(category)),
                        )
                    }
                }

                // Right settings detail column (zero nested outer TvPanel; 8dp focus-ring clearance).
                Column(
                    modifier =
                        Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .verticalScroll(detailScrollState)
                            .padding(CinemaTheme.space.sm),
                    verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.lg),
                ) {
                    when (selectedCategory) {
                        SettingsCategory.Connections ->
                            MovieSourcesSettingsPane(
                                model = model,
                                actions = actions,
                                onOpenChangeServer = { showServerDialog = true },
                            )
                        SettingsCategory.Playback ->
                            PlaybackSettingsPane(
                                prefs = model.slideshowPrefs,
                                onSetMusicLevel = actions.onSetMusicLevel,
                                onSetSeconds = actions.onSetSecondsPerSlide,
                                onSetTheme = actions.onSetSlideTheme,
                                onSetHudBadge = actions.onSetShowCountdownBadge,
                            )
                        SettingsCategory.PreShow ->
                            PreShowSettingsPane(
                                prefs = model.slideshowPrefs,
                                onSetTransitionEnabled = actions.onSetTransitionEnabled,
                                onSetChimesEnabled = actions.onSetChimesEnabled,
                                onSetVoiceEnabled = actions.onSetVoiceEnabled,
                                onPreviewTransition = actions.onPreviewTransition,
                            )
                        SettingsCategory.Display ->
                            DisplaySettingsPane(
                                capabilities = model.displayCapabilities,
                                preferHighestRes = model.slideshowPrefs.preferHighestResolution,
                                wideColorEnabled = model.slideshowPrefs.wideColorGamutEnabled,
                                onSetPreferHighestRes = actions.onSetPreferHighestResolution,
                                onSetWideColor = actions.onSetWideColorGamut,
                            )
                        SettingsCategory.Updates ->
                            UpdatesSettingsPane(
                                status = model.updateStatus,
                                onSetChecksEnabled = actions.onSetUpdateChecksEnabled,
                                onCheckNow = actions.onCheckUpdatesNow,
                                onOpenUpdate = actions.onOpenUpdate,
                            )
                        SettingsCategory.SetupHelp ->
                            SetupHelpSettingsPane(
                                onOpenWelcomeGuide = actions.onOpenWelcomeGuide,
                                onOpenSupport = actions.onOpenSupport,
                            )
                        SettingsCategory.About ->
                            AboutSettingsPane(
                                crashReportingEnabled = model.crashReportingEnabled,
                                onOpenQr = { title, url -> qrLinkDialog = QrLinkDialogData(title, url) },
                                onOpenLicenses = actions.onOpenLicenses,
                                onSetCrashReporting = actions.onSetCrashReporting,
                            )
                    }
                }
            }
        }

        if (showServerDialog) {
            TriviaServerEditDialog(
                currentAddress = model.serverState.server.address,
                isDefault = model.serverState.server.isDefault,
                checkStatus = model.serverState.check,
                actions =
                    TriviaServerDialogActions(
                        onSave = actions.onChangeTriviaServer,
                        onUseDefault = {
                            actions.onUseDefaultServer()
                            showServerDialog = false
                        },
                        onDismiss = {
                            actions.onClearConnectionCheck()
                            showServerDialog = false
                        },
                        onCheckConnection = actions.onCheckServerAddress,
                    ),
            )
        }

        qrLinkDialog?.let { qr ->
            TvQrDialog(
                title = qr.title,
                url = qr.url,
                onDismiss = { qrLinkDialog = null },
            )
        }
    }
}

@Composable
private fun CategoryRailItem(
    label: String,
    @DrawableRes iconRes: Int,
    selected: Boolean,
    onFocused: () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = CinemaTheme.colors
    val shape = RoundedCornerShape(CinemaTheme.radii.control)
    var isFocused by remember { mutableStateOf(false) }

    val background =
        when {
            selected -> colors.primaryFill
            isFocused -> colors.surfaceDim
            else -> Color.Transparent
        }
    val borderColor =
        when {
            isFocused -> Color.Transparent
            selected -> colors.primary
            else -> Color.Transparent
        }
    val contentColor =
        when {
            selected -> colors.primary
            isFocused -> colors.onSurfaceStrong
            else -> colors.onSurface
        }
    val iconTint =
        when {
            selected -> colors.primary
            isFocused -> colors.onSurfaceStrong
            else -> colors.muted
        }

    Row(
        modifier =
            modifier
                .semantics {
                    role = Role.Tab
                    semanticsSelected = selected
                }.tvFocusableSurface(
                    shape = shape,
                    onClick = onClick,
                    focusedScale = CinemaTheme.focus.buttonScale,
                    onFocusChanged = { focused ->
                        isFocused = focused
                        if (focused) onFocused()
                    },
                ).clip(shape)
                .background(background, shape)
                .then(
                    if (borderColor != Color.Transparent) {
                        Modifier.border(RAIL_ITEM_BORDER, borderColor, shape)
                    } else {
                        Modifier
                    },
                ).defaultMinSize(minHeight = RAIL_ITEM_HEIGHT)
                .padding(horizontal = CinemaTheme.space.lg, vertical = CinemaTheme.space.md),
        horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(RAIL_ICON_SIZE),
        )
        Text(
            text = label,
            style = CinemaTheme.type.body,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PlaybackSettingsPane(
    prefs: SlideshowPreferences,
    onSetMusicLevel: (MusicLevel) -> Unit,
    onSetSeconds: (Int?) -> Unit,
    onSetTheme: (SlideThemeChoice) -> Unit,
    onSetHudBadge: (Boolean) -> Unit,
) {
    val colors = CinemaTheme.colors

    TvSectionEyebrow(
        text = stringResource(R.string.cinema_settings_cat_playback).uppercase(LocalLocale.current.platformLocale),
        iconRes = R.drawable.ic_playback,
    )

    TvPanel(elevated = false, modifier = Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.settings_music),
            style = CinemaTheme.type.title,
            color = colors.onSurfaceStrong,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm),
            verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm),
        ) {
            MUSIC_CHOICES.forEach { (level, labelRes) ->
                TvChoiceChip(
                    label = stringResource(labelRes),
                    selected = prefs.musicLevel == level,
                    onClick = { onSetMusicLevel(level) },
                )
            }
        }
    }

    TvPanel(elevated = false, modifier = Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.settings_seconds_per_slide),
            style = CinemaTheme.type.title,
            color = colors.onSurfaceStrong,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm),
            verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm),
        ) {
            TvChoiceChip(
                label = stringResource(R.string.settings_pack_default),
                selected = prefs.secondsPerSlide == null,
                onClick = { onSetSeconds(null) },
            )
            SECONDS_PER_SLIDE_CHOICES.forEach { seconds ->
                TvChoiceChip(
                    label = stringResource(R.string.settings_seconds_choice, seconds),
                    selected = prefs.secondsPerSlide == seconds,
                    onClick = { onSetSeconds(seconds) },
                )
            }
        }
    }

    TvPanel(elevated = false, modifier = Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.settings_slide_theme),
            style = CinemaTheme.type.title,
            color = colors.onSurfaceStrong,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm),
            verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm),
        ) {
            SETTINGS_SLIDE_THEME_OPTIONS.forEach { (choice, labelRes) ->
                TvChoiceChip(
                    label = stringResource(labelRes),
                    selected = prefs.slideTheme == choice,
                    onClick = { onSetTheme(choice) },
                )
            }
        }
    }

    TvToggleRow(
        title = stringResource(R.string.cinema_settings_hud_title),
        subtitle = stringResource(R.string.cinema_settings_hud_body),
        checked = prefs.showCountdownBadge,
        onCheckedChange = onSetHudBadge,
    )
}

@Composable
private fun PreShowSettingsPane(
    prefs: SlideshowPreferences,
    onSetTransitionEnabled: (Boolean) -> Unit,
    onSetChimesEnabled: (Boolean) -> Unit,
    onSetVoiceEnabled: (Boolean) -> Unit,
    onPreviewTransition: () -> Unit,
) {
    TvSectionEyebrow(
        text = stringResource(R.string.settings_cat_preshow).uppercase(LocalLocale.current.platformLocale),
        iconRes = R.drawable.ic_preshow,
    )

    TvToggleRow(
        title = stringResource(R.string.cinema_settings_transition_title),
        subtitle = stringResource(R.string.cinema_settings_transition_body),
        checked = prefs.transitionEnabled,
        onCheckedChange = onSetTransitionEnabled,
    )

    TvToggleRow(
        title = stringResource(R.string.cinema_settings_chimes_title),
        subtitle = stringResource(R.string.cinema_settings_chimes_body),
        checked = prefs.chimesEnabled,
        onCheckedChange = onSetChimesEnabled,
    )

    TvToggleRow(
        title = stringResource(R.string.cinema_settings_voice_title),
        subtitle = stringResource(R.string.cinema_settings_voice_body),
        checked = prefs.voiceAnnouncementEnabled,
        onCheckedChange = onSetVoiceEnabled,
    )

    TvListRow(
        title = stringResource(R.string.settings_preview_preshow),
        subtitle = stringResource(R.string.settings_preview_preshow_body),
        iconRes = R.drawable.ic_play,
        onClick = onPreviewTransition,
    )
}

@Composable
private fun DisplaySettingsPane(
    capabilities: DisplayCapabilitiesInfo,
    preferHighestRes: Boolean,
    wideColorEnabled: Boolean,
    onSetPreferHighestRes: (Boolean) -> Unit,
    onSetWideColor: (Boolean) -> Unit,
) {
    val colors = CinemaTheme.colors

    TvSectionEyebrow(
        text = stringResource(R.string.cinema_settings_cat_display).uppercase(LocalLocale.current.platformLocale),
        iconRes = R.drawable.ic_display,
    )

    TvPanel(elevated = false, modifier = Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.cinema_settings_display_current),
            style = CinemaTheme.type.detail,
            color = colors.muted,
        )
        Text(
            text = capabilities.summaryLabel(),
            style = CinemaTheme.type.mono,
            color = colors.primary,
        )
        if (capabilities.hdrFormats.isNotEmpty() || capabilities.is4kOrHigher) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm),
                verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.xs),
            ) {
                if (capabilities.is4kOrHigher) {
                    TvStatusBadge(
                        label = UHD_BADGE,
                        color = colors.primary,
                        fillColor = colors.primaryFill,
                    )
                }
                capabilities.hdrFormats.forEach { format ->
                    TvStatusBadge(
                        label = format,
                        color = colors.primary,
                        fillColor = colors.primaryFill,
                    )
                }
            }
        }
    }

    TvToggleRow(
        title = stringResource(R.string.cinema_settings_display_4k_title),
        subtitle = stringResource(R.string.cinema_settings_display_4k_body),
        checked = preferHighestRes,
        onCheckedChange = onSetPreferHighestRes,
    )

    TvToggleRow(
        title = stringResource(R.string.cinema_settings_display_wcg_title),
        subtitle = stringResource(R.string.cinema_settings_display_wcg_body),
        checked = wideColorEnabled,
        onCheckedChange = onSetWideColor,
    )
}

@Composable
private fun UpdatesSettingsPane(
    status: UpdateNoticeStatus,
    onSetChecksEnabled: (Boolean) -> Unit,
    onCheckNow: () -> Unit,
    onOpenUpdate: (String) -> Unit,
) {
    val colors = CinemaTheme.colors
    val line = remember(status) { updateStatusLine(status) }
    val bodyText =
        line.versionArg?.let { stringResource(line.body, it) }
            ?: stringResource(line.body)
    val rowClick: (() -> Unit)? =
        if (line.actionable) {
            {
                if (status.phase == UpdateNoticePhase.Available) {
                    onOpenUpdate(status.downloadUrl)
                } else {
                    onCheckNow()
                }
            }
        } else {
            null
        }

    TvSectionEyebrow(
        text = stringResource(R.string.settings_section_updates),
        iconRes = R.drawable.ic_settings,
    )

    TvToggleRow(
        title = stringResource(R.string.settings_update_checks_title),
        subtitle = stringResource(R.string.settings_update_checks_body),
        checked = status.checksEnabled,
        onCheckedChange = onSetChecksEnabled,
    )

    TvListRow(
        title = stringResource(line.title),
        subtitle = bodyText,
        iconRes = R.drawable.ic_settings,
        statusDotColor = if (status.phase == UpdateNoticePhase.Available) colors.primary else null,
        onClick = rowClick,
    )
}

@Composable
private fun SetupHelpSettingsPane(
    onOpenWelcomeGuide: () -> Unit,
    onOpenSupport: () -> Unit,
) {
    TvSectionEyebrow(
        text = stringResource(R.string.settings_cat_setup_help).uppercase(LocalLocale.current.platformLocale),
        iconRes = R.drawable.ic_help,
    )

    TvListRow(
        title = stringResource(R.string.settings_welcome_guide_title),
        subtitle = stringResource(R.string.settings_welcome_guide_body),
        iconRes = R.drawable.ic_help,
        onClick = onOpenWelcomeGuide,
    )

    SupportSettingsRow(onClick = onOpenSupport)
}

@Composable
private fun SupportSettingsRow(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = CinemaTheme.colors
    val shape = RoundedCornerShape(CinemaTheme.radii.card)
    var isFocused by remember { mutableStateOf(false) }

    val backgroundColor = if (isFocused) colors.surfaceDim else colors.surface
    val borderColor = if (isFocused) Color.Transparent else colors.cardStroke

    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .tvFocusableSurface(
                    shape = shape,
                    onClick = onClick,
                    focusedScale = CinemaTheme.focus.cardScale,
                    onFocusChanged = { isFocused = it },
                ).clip(shape)
                .background(backgroundColor, shape)
                .then(
                    if (borderColor != Color.Transparent) {
                        Modifier.border(ROW_BORDER_WIDTH, borderColor, shape)
                    } else {
                        Modifier
                    },
                ).padding(horizontal = CinemaTheme.space.xl, vertical = CinemaTheme.space.lg),
        horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.lg),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TvLeadingIconTile(
            iconRes = R.drawable.ic_heart,
            tint = colors.support,
            containerColor = colors.errorFill,
        )

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.xs),
        ) {
            Text(
                text = stringResource(R.string.settings_support_title),
                style = CinemaTheme.type.title,
                color = colors.onSurfaceStrong,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(R.string.settings_support_body),
                style = CinemaTheme.type.detail,
                color = colors.muted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Icon(
            painter = painterResource(R.drawable.ic_chevron_right),
            contentDescription = null,
            tint = if (isFocused) colors.onSurfaceStrong else colors.muted,
            modifier = Modifier.size(RAIL_ICON_SIZE),
        )
    }
}

@Composable
private fun AboutSettingsPane(
    crashReportingEnabled: Boolean,
    onOpenQr: (String, String) -> Unit,
    onOpenLicenses: () -> Unit,
    onSetCrashReporting: (Boolean) -> Unit,
) {
    val colors = CinemaTheme.colors
    val context = LocalContext.current
    val lookup = remember(context) { ContextStringLookup(context) }
    val privacyUrl = stringResource(R.string.url_privacy_policy)
    val sourceUrl = stringResource(R.string.url_source_code)
    val privacyTitle = stringResource(R.string.settings_privacy_policy)
    val sourceTitle = stringResource(R.string.settings_source_code)
    val brand = stringResource(R.string.brand_tinkernorth)
    val versionText =
        remember(lookup) {
            versionLineOf(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE).resolve(lookup)
        }

    TvSectionEyebrow(
        text = stringResource(R.string.settings_section_about),
        iconRes = R.drawable.ic_info,
    )

    TvListRow(
        title = privacyTitle,
        subtitle = shortUrlOf(privacyUrl),
        iconRes = R.drawable.ic_info,
        onClick = { onOpenQr(privacyTitle, privacyUrl) },
    )

    TvListRow(
        title = sourceTitle,
        subtitle = shortUrlOf(sourceUrl),
        iconRes = R.drawable.ic_info,
        onClick = { onOpenQr(sourceTitle, sourceUrl) },
    )

    TvListRow(
        title = stringResource(R.string.licenses_title),
        subtitle = stringResource(R.string.settings_licenses_body),
        iconRes = R.drawable.ic_info,
        onClick = onOpenLicenses,
    )

    TvToggleRow(
        title = stringResource(R.string.settings_crash_reports),
        subtitle = stringResource(R.string.settings_crash_reports_body, brand),
        checked = crashReportingEnabled,
        onCheckedChange = onSetCrashReporting,
    )

    TvPanel(elevated = false, modifier = Modifier.fillMaxWidth()) {
        TvSectionEyebrow(text = stringResource(R.string.settings_version_label))
        Text(
            text = versionText,
            style = CinemaTheme.type.mono,
            color = colors.onSurface,
        )
    }
}

private val MUSIC_CHOICES: List<Pair<MusicLevel, Int>> =
    listOf(
        MusicLevel.Off to R.string.settings_music_off,
        MusicLevel.Low to R.string.settings_music_low,
        MusicLevel.Medium to R.string.settings_music_medium,
        MusicLevel.High to R.string.settings_music_high,
    )

private val SETTINGS_SLIDE_THEME_OPTIONS: List<Pair<SlideThemeChoice, Int>> =
    listOf(
        SlideThemeChoice.PackDefault to R.string.cinema_theme_pack,
        SlideThemeChoice.TinkerNorthDark to R.string.cinema_theme_dark,
        SlideThemeChoice.TinkerNorthLight to R.string.cinema_theme_light,
        SlideThemeChoice.CinemaMidnight to R.string.cinema_theme_cinema_midnight,
        SlideThemeChoice.ClassicStarlight to R.string.cinema_theme_classic_starlight,
        SlideThemeChoice.Halloween to R.string.cinema_theme_halloween,
    )

private const val SETTINGS_BACKDROP_DIM = 0.72f
private const val UHD_BADGE = "4K UHD"
private val CATEGORY_RAIL_WIDTH = 240.dp
private val RAIL_ITEM_HEIGHT = 48.dp
private val RAIL_ITEM_BORDER = 1.dp
private val RAIL_ICON_SIZE = 20.dp
private val ROW_BORDER_WIDTH = 1.dp
