// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.menu

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.core.sources.SourceSummary
import com.tinkernorth.trivia.ui.common.isTelevision
import com.tinkernorth.trivia.ui.kit.TvGhostButton
import com.tinkernorth.trivia.ui.kit.tvFocusableSurface
import com.tinkernorth.trivia.ui.theme.CinemaTheme

/** Immutable display inputs for [LibrarySearchBarRow]. */
internal data class LibrarySearchBarState(
    val query: String,
    val connectedSources: List<SourceSummary>,
    val voiceSearchAvailable: Boolean,
    val voiceSearchError: VoiceSearchFeedback?,
    val hasSearchRails: Boolean,
    val isEditing: Boolean,
    val editFocusToken: Int,
)

/** Callbacks surfaced by [LibrarySearchBarRow] for keyboard and voice search interactions. */
internal data class LibrarySearchBarActions(
    val onQueryChanged: (String) -> Unit,
    val onSubmit: () -> Unit,
    val onClearQuery: (keepEditing: Boolean) -> Unit,
    val onLaunchVoiceSearch: () -> Unit,
    val onExitSearch: () -> Unit,
    val onEnterEditing: () -> Unit,
    val onExitEditing: (restoreBoxFocus: Boolean) -> Unit,
)

/**
 * 10-foot TV and touch search bar row with hoisted click-to-edit D-pad discipline (no unwanted IME
 * pop on remount, ShowSetup return, or voice search), Clear button with safe focus return, optional
 * Voice button, touch-only Close button, and quiet inline feedback/hint beneath the bar.
 */
@Composable
internal fun LibrarySearchBarRow(
    state: LibrarySearchBarState,
    searchBoxFocus: FocusRequester,
    actions: LibrarySearchBarActions,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val isTv = remember(context) { context.isTelevision() }

    val placeholder =
        if (state.connectedSources.size == 1) {
            val only = state.connectedSources.single()
            val name =
                only.serverName?.takeIf { it.isNotBlank() }
                    ?: stringResource(HomeChrome.sourceLabelRes(only.kind))
            stringResource(R.string.cinema_search_placeholder_one, name)
        } else {
            stringResource(R.string.cinema_search_placeholder_all)
        }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(CinemaTheme.space.xs),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = SEARCH_ROW_PAD_V),
            horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (state.isEditing) {
                TvSearchEditingField(
                    query = state.query,
                    placeholder = placeholder,
                    editFocusToken = state.editFocusToken,
                    onQueryChanged = actions.onQueryChanged,
                    onSubmit = actions.onSubmit,
                    onExitEditing = actions.onExitEditing,
                    modifier = Modifier.weight(1f),
                )
            } else {
                TvSearchNavigatingBox(
                    query = state.query,
                    placeholder = placeholder,
                    searchBoxFocus = searchBoxFocus,
                    onQueryChanged = actions.onQueryChanged,
                    onEnterEditing = actions.onEnterEditing,
                    modifier = Modifier.weight(1f),
                )
            }

            if (state.query.isNotEmpty()) {
                SearchBarActionChip(
                    label = stringResource(R.string.cinema_search_clear),
                    iconRes = R.drawable.ic_cross,
                    onClick = { actions.onClearQuery(!isTv) },
                )
            }

            if (state.voiceSearchAvailable) {
                SearchBarActionChip(
                    label = stringResource(R.string.cinema_search_voice),
                    iconRes = R.drawable.ic_mic,
                    contentDescription = stringResource(R.string.cinema_search_voice_cd),
                    onClick = {
                        actions.onExitEditing(false)
                        actions.onLaunchVoiceSearch()
                    },
                )
            }

            if (!isTv) {
                TvGhostButton(
                    text = stringResource(R.string.action_close),
                    onClick = {
                        actions.onExitEditing(false)
                        actions.onExitSearch()
                    },
                )
            }
        }

        SearchInlineHint(
            query = state.query,
            hasSearchRails = state.hasSearchRails,
            voiceSearchError = state.voiceSearchError,
        )
    }
}

@Composable
private fun TvSearchEditingField(
    query: String,
    placeholder: String,
    editFocusToken: Int,
    onQueryChanged: (String) -> Unit,
    onSubmit: () -> Unit,
    onExitEditing: (restoreBoxFocus: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = CinemaTheme.colors
    val shape = RoundedCornerShape(CinemaTheme.radii.control)
    val keyboardController = LocalSoftwareKeyboardController.current
    val inputFocusRequester = remember { FocusRequester() }
    var hadInputFocus by remember { mutableStateOf(false) }

    var textFieldValueState by remember {
        mutableStateOf(TextFieldValue(text = query, selection = TextRange(query.length)))
    }
    var lastTextValue by remember(query) { mutableStateOf(query) }
    val textFieldValue =
        if (textFieldValueState.text == query) {
            textFieldValueState
        } else {
            TextFieldValue(text = query, selection = TextRange(query.length))
        }
    SideEffect {
        if (textFieldValueState.text != query) {
            textFieldValueState = textFieldValue
        }
    }

    LaunchedEffect(editFocusToken) {
        runCatching { inputFocusRequester.requestFocus() }
        keyboardController?.show()
    }

    BackHandler(enabled = true) {
        keyboardController?.hide()
        onExitEditing(true)
    }

    Row(
        modifier =
            modifier
                .height(SEARCH_BAR_HEIGHT)
                .clip(shape)
                .background(colors.surfaceDim, shape)
                .border(EDITING_BORDER_WIDTH, colors.primary, shape)
                .padding(horizontal = CinemaTheme.space.lg),
        horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_search),
            contentDescription = null,
            tint = colors.primary,
            modifier = Modifier.size(SEARCH_ICON_SIZE),
        )
        BasicTextField(
            value = textFieldValue,
            onValueChange = { updated ->
                val textChanged = updated.text != lastTextValue
                lastTextValue = updated.text
                textFieldValueState = updated
                if (textChanged) {
                    onQueryChanged(updated.text)
                }
            },
            singleLine = true,
            textStyle = CinemaTheme.type.body.copy(color = colors.onSurfaceStrong),
            cursorBrush = SolidColor(colors.primary),
            keyboardOptions =
                KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                    imeAction = ImeAction.Search,
                ),
            keyboardActions =
                KeyboardActions(
                    onSearch = {
                        keyboardController?.hide()
                        onSubmit()
                    },
                ),
            modifier =
                Modifier
                    .weight(1f)
                    .focusRequester(inputFocusRequester)
                    .onFocusChanged { state ->
                        if (state.isFocused) {
                            hadInputFocus = true
                        } else if (hadInputFocus) {
                            keyboardController?.hide()
                            onExitEditing(false)
                        }
                    }.onPreviewKeyEvent { keyEvent ->
                        val native = keyEvent.nativeKeyEvent
                        if (isEnterKeyDown(native)) {
                            keyboardController?.hide()
                            onSubmit()
                            true
                        } else {
                            false
                        }
                    },
            decorationBox = { innerTextField ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) {
                        Text(
                            text = placeholder,
                            style = CinemaTheme.type.body,
                            color = colors.muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    innerTextField()
                }
            },
        )
    }
}

@Composable
private fun TvSearchNavigatingBox(
    query: String,
    placeholder: String,
    searchBoxFocus: FocusRequester,
    onQueryChanged: (String) -> Unit,
    onEnterEditing: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = CinemaTheme.colors
    val shape = RoundedCornerShape(CinemaTheme.radii.control)
    var wrapperFocused by remember { mutableStateOf(false) }
    val boxDescription =
        if (query.isNotEmpty()) {
            stringResource(R.string.dot_join, stringResource(R.string.cinema_search_action), query)
        } else {
            placeholder
        }

    Row(
        modifier =
            modifier
                .height(SEARCH_BAR_HEIGHT)
                .semantics {
                    role = Role.Button
                    contentDescription = boxDescription
                }.focusRequester(searchBoxFocus)
                .onPreviewKeyEvent { keyEvent ->
                    handleNavigatingKeyEvent(
                        native = keyEvent.nativeKeyEvent,
                        query = query,
                        onQueryChanged = onQueryChanged,
                        onEnterEditing = onEnterEditing,
                    )
                }.tvFocusableSurface(
                    shape = shape,
                    onClick = onEnterEditing,
                    focusedScale = CinemaTheme.focus.buttonScale,
                    onFocusChanged = { wrapperFocused = it },
                ).clip(shape)
                .background(colors.surfaceDim, shape)
                .then(
                    if (wrapperFocused) {
                        Modifier
                    } else {
                        Modifier.border(REST_BORDER_WIDTH, colors.outline, shape)
                    },
                ).padding(horizontal = CinemaTheme.space.lg),
        horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_search),
            contentDescription = null,
            tint = if (wrapperFocused) colors.primary else colors.muted,
            modifier = Modifier.size(SEARCH_ICON_SIZE),
        )
        Text(
            text = query.ifEmpty { placeholder },
            style = CinemaTheme.type.body,
            color = if (query.isNotEmpty()) colors.onSurfaceStrong else colors.muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).clearAndSetSemantics {},
        )
    }
}

private fun isEnterKeyDown(native: KeyEvent): Boolean =
    native.action == KeyEvent.ACTION_DOWN &&
        (native.keyCode == KeyEvent.KEYCODE_ENTER || native.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER)

private fun handleNavigatingKeyEvent(
    native: KeyEvent,
    query: String,
    onQueryChanged: (String) -> Unit,
    onEnterEditing: () -> Unit,
): Boolean {
    if (native.action != KeyEvent.ACTION_DOWN) return false
    val unicode = native.unicodeChar
    return when {
        unicode != 0 &&
            !Character.isISOControl(unicode) &&
            !native.isCtrlPressed &&
            !native.isAltPressed -> {
            onQueryChanged(query + unicode.toChar())
            onEnterEditing()
            true
        }
        native.keyCode == KeyEvent.KEYCODE_DEL && query.isNotEmpty() -> {
            onQueryChanged(query.dropLast(1))
            onEnterEditing()
            true
        }
        else -> false
    }
}

@Composable
private fun SearchBarActionChip(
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
                        Modifier.border(REST_BORDER_WIDTH, borderColor, shape)
                    } else {
                        Modifier
                    },
                ).defaultMinSize(minHeight = SEARCH_BAR_HEIGHT)
                .padding(horizontal = ACTION_CHIP_PAD_H, vertical = ACTION_CHIP_PAD_V),
        horizontalArrangement = Arrangement.spacedBy(CinemaTheme.space.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(ACTION_CHIP_ICON_SIZE),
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

@Composable
private fun SearchInlineHint(
    query: String,
    hasSearchRails: Boolean,
    voiceSearchError: VoiceSearchFeedback?,
) {
    val colors = CinemaTheme.colors
    when {
        voiceSearchError != null -> {
            Text(
                text = stringResource(voiceFeedbackTextRes(voiceSearchError)),
                style = CinemaTheme.type.detail,
                color = colors.warning,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        query.trim().length == 1 && !hasSearchRails -> {
            Text(
                text = stringResource(R.string.cinema_search_keep_typing),
                style = CinemaTheme.type.detail,
                color = colors.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private val SEARCH_BAR_HEIGHT = 52.dp
private val SEARCH_ROW_PAD_V = 6.dp
private val SEARCH_ICON_SIZE = 20.dp
private val REST_BORDER_WIDTH = 1.dp
private val EDITING_BORDER_WIDTH = 2.dp
private val ACTION_CHIP_PAD_H = 16.dp
private val ACTION_CHIP_PAD_V = 12.dp
private val ACTION_CHIP_ICON_SIZE = 18.dp
