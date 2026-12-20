// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.common

import android.app.Activity
import android.content.pm.ActivityInfo
import android.os.Build
import android.view.Display

/**
 * Snapshot of the connected Android TV's physical display mode, wide colour gamut and HDR
 * capabilities, surfaced in Settings and used to tune bitmap decoding and window output.
 */
data class DisplayCapabilitiesInfo(
    val physicalWidth: Int,
    val physicalHeight: Int,
    val refreshRateHz: Float,
    val maxSupportedWidth: Int,
    val maxSupportedHeight: Int,
    val maxSupportedRefreshHz: Float,
    val isWideColorGamut: Boolean,
    val isHdr: Boolean,
    val hdrFormats: List<String>,
) {
    val is4kOrHigher: Boolean get() = physicalWidth >= UHD_WIDTH && physicalHeight >= UHD_HEIGHT

    fun summaryLabel(): String {
        val res = "${physicalWidth}x$physicalHeight"
        val hz = "${refreshRateHz.toInt()} Hz"
        val gamut =
            when {
                isHdr && hdrFormats.isNotEmpty() -> "Wide Colour · ${hdrFormats.first()}"
                isHdr -> "Wide Colour · HDR"
                isWideColorGamut -> "Wide Colour (DCI-P3)"
                else -> "sRGB"
            }
        return "$res @ $hz · $gamut"
    }
}

/**
 * Configures an Android TV activity window for maximum visual fidelity:
 * - Requests wide colour gamut (DCI-P3) or HDR colour mode when supported by the TV panel.
 * - Selects the highest physical display resolution mode (e.g. 3840x2160 @ 60 Hz) without
 *   causing unnecessary HDMI mode switches when already on the optimal mode.
 */
object TvDisplayManager {
    fun configureWindow(
        activity: Activity,
        preferHighestResolution: Boolean = true,
        wideColorGamut: Boolean = true,
    ) {
        val window = activity.window ?: return
        val display = currentDisplay(activity)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && wideColorGamut) {
            val supportsHdr = display?.isHdr == true
            val supportsWide = activity.resources.configuration.isScreenWideColorGamut
            val desiredColorMode =
                when {
                    supportsHdr -> ActivityInfo.COLOR_MODE_HDR
                    supportsWide -> ActivityInfo.COLOR_MODE_WIDE_COLOR_GAMUT
                    else -> ActivityInfo.COLOR_MODE_DEFAULT
                }
            if (window.colorMode != desiredColorMode) {
                window.colorMode = desiredColorMode
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            window.colorMode = ActivityInfo.COLOR_MODE_DEFAULT
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM && wideColorGamut && display?.isHdr == true) {
            val attrs = window.attributes
            // Moderate HDR headroom: keeps white text comfortable in a darkened room while
            // preserving highlight detail on 4K movie backdrops.
            if (attrs.desiredHdrHeadroom != CINEMA_HDR_HEADROOM) {
                attrs.desiredHdrHeadroom = CINEMA_HDR_HEADROOM
                window.attributes = attrs
            }
        }

        if (preferHighestResolution && display != null) {
            val bestMode = bestDisplayMode(display.supportedModes)
            if (bestMode != null && bestMode.modeId != display.mode.modeId) {
                val attrs = window.attributes
                if (attrs.preferredDisplayModeId != bestMode.modeId) {
                    attrs.preferredDisplayModeId = bestMode.modeId
                    window.attributes = attrs
                }
            }
        }
    }

    fun inspectCapabilities(activity: Activity): DisplayCapabilitiesInfo {
        val display = currentDisplay(activity)
        val activeMode = display?.mode
        val bestMode = display?.supportedModes?.let(::bestDisplayMode) ?: activeMode
        val isWide =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                activity.resources.configuration.isScreenWideColorGamut
        val isHdr = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && display?.isHdr == true
        val formats = hdrFormatLabels(display)
        return DisplayCapabilitiesInfo(
            physicalWidth = activeMode?.physicalWidth ?: FALLBACK_WIDTH,
            physicalHeight = activeMode?.physicalHeight ?: FALLBACK_HEIGHT,
            refreshRateHz = activeMode?.refreshRate ?: FALLBACK_HZ,
            maxSupportedWidth = bestMode?.physicalWidth ?: FALLBACK_WIDTH,
            maxSupportedHeight = bestMode?.physicalHeight ?: FALLBACK_HEIGHT,
            maxSupportedRefreshHz = bestMode?.refreshRate ?: FALLBACK_HZ,
            isWideColorGamut = isWide,
            isHdr = isHdr,
            hdrFormats = formats,
        )
    }

    internal fun bestDisplayMode(modes: Array<Display.Mode>): Display.Mode? =
        modes.maxWithOrNull(
            compareBy<Display.Mode> { it.physicalWidth.toLong() * it.physicalHeight.toLong() }
                .thenBy { it.refreshRate },
        )

    private fun currentDisplay(activity: Activity): Display? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            activity.display
        } else {
            @Suppress("DEPRECATION")
            activity.windowManager.defaultDisplay
        }

    private fun hdrFormatLabels(display: Display?): List<String> {
        if (display == null) return emptyList()
        val types =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                display.mode.supportedHdrTypes
            } else {
                @Suppress("DEPRECATION")
                display.hdrCapabilities?.supportedHdrTypes ?: IntArray(0)
            }
        return buildList {
            for (type in types) {
                val label =
                    when (type) {
                        Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION -> "Dolby Vision"
                        Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS -> "HDR10+"
                        Display.HdrCapabilities.HDR_TYPE_HDR10 -> "HDR10"
                        Display.HdrCapabilities.HDR_TYPE_HLG -> "HLG"
                        else -> null
                    }
                if (label != null) add(label)
            }
        }.distinct()
    }
}

private const val UHD_WIDTH = 3840
private const val UHD_HEIGHT = 2160
private const val FALLBACK_WIDTH = 1920
private const val FALLBACK_HEIGHT = 1080
private const val FALLBACK_HZ = 60f
private const val CINEMA_HDR_HEADROOM = 2.0f
