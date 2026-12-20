// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.kit

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import com.tinkernorth.trivia.ui.theme.CinemaTheme

/**
 * Canonical Dish / TinkerNorth outlined text field (`8dp` control radius, `surfaceDim` fill, `1dp`
 * `outline` border at rest and `primary` when focused). Keeps [label] cleanly distinct from
 * [placeholder] so forms never duplicate the same caption in both slots.
 */
@Composable
fun TvOutlinedField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    placeholder: String? = null,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    isError: Boolean = false,
) {
    val colors = CinemaTheme.colors
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth(),
        singleLine = true,
        isError = isError,
        textStyle = CinemaTheme.type.mono.copy(color = colors.onSurfaceStrong),
        label =
            label?.takeIf { it.isNotBlank() }?.let { fieldLabel ->
                {
                    Text(
                        text = fieldLabel,
                        style = CinemaTheme.type.detail,
                    )
                }
            },
        placeholder =
            placeholder?.takeIf { it.isNotBlank() }?.let { hint ->
                {
                    Text(
                        text = hint,
                        style = CinemaTheme.type.mono,
                        color = colors.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            },
        visualTransformation = visualTransformation,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        shape = RoundedCornerShape(CinemaTheme.radii.control),
        colors =
            OutlinedTextFieldDefaults.colors(
                focusedTextColor = colors.onSurfaceStrong,
                unfocusedTextColor = colors.onSurface,
                focusedContainerColor = colors.surfaceDim,
                unfocusedContainerColor = colors.surfaceDim,
                focusedBorderColor = colors.primary,
                unfocusedBorderColor = colors.outline,
                errorBorderColor = colors.error,
                focusedLabelColor = colors.primary,
                unfocusedLabelColor = colors.muted,
                errorLabelColor = colors.error,
                cursorColor = colors.primary,
            ),
    )
}
