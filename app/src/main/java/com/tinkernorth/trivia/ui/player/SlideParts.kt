// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.player

import android.graphics.Outline
import android.view.View
import android.view.ViewOutlineProvider
import androidx.core.view.isVisible
import com.tinkernorth.trivia.core.session.PictureSlot
import com.tinkernorth.trivia.databinding.ViewSlideFunFactBinding
import com.tinkernorth.trivia.databinding.ViewSlideMedallionBinding
import java.io.File

/**
 * A question's pictogram in its medallion (view_slide_medallion), ringed in [ring], or in the muted
 * colour where [ring] would vanish into the disc (a light theme's paper or yellow on white); gone
 * without a picture.
 */
class MedallionPart(
    private val binding: ViewSlideMedallionBinding,
) {
    init {
        binding.pictogram.clipToOutline = true
        binding.pictogram.outlineProvider =
            object : ViewOutlineProvider() {
                override fun getOutline(
                    view: View,
                    outline: Outline,
                ) {
                    outline.setOval(0, 0, view.width, view.height)
                }
            }
    }

    fun bind(
        pictogram: File?,
        ring: Int,
        style: SlideStyle,
    ) {
        val colors = style.colors
        binding.root.paintDisc(colors.surface, visibleOn(ring, colors.surface, colors.muted))
        binding.root.isVisible = pictogram != null
        style.media.picture(binding.pictogram, pictogram, PictureSlot.Pictogram, binding.pictogram::setImageBitmap)
    }
}

/** The fun fact card under an answer (view_slide_fun_fact); gone when the question has none. */
class FunFactPart(
    private val binding: ViewSlideFunFactBinding,
) {
    private val label = SlideText(binding.funFactLabel, display = true)
    private val text = SlideText(binding.funFact, display = false)

    fun bind(
        funFact: String?,
        style: SlideStyle,
    ) {
        val colors = style.colors
        binding.root.isVisible = funFact != null
        binding.root.paintCard(colors.surface, colors.surfaceStroke)
        label.paint(colors.muted, style)
        text.paint(colors.onSurface, style)
        text.view.text = funFact
    }
}
