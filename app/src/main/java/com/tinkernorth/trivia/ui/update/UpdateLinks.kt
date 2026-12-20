// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.update

import androidx.activity.ComponentActivity
import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.ui.common.isTelevision
import com.tinkernorth.trivia.ui.common.openLink

/**
 * Opens the release on offer: on a TV, the QR code of the newest release's page, an address that is short and
 * never changes; on a phone, the release's own page ([downloadUrl]) in the browser.
 */
fun ComponentActivity.openUpdate(downloadUrl: String) {
    val url = if (isTelevision()) getString(R.string.url_latest_release) else downloadUrl
    openLink(url, getString(R.string.settings_update_download_title))
}
