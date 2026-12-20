// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.settings

import androidx.annotation.StringRes
import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.core.net.AddressProblem

/** What to fix in a server address that cannot be used, shown under the server address field. */
@StringRes
internal fun addressProblemMessageOf(problem: AddressProblem): Int =
    when (problem) {
        AddressProblem.Blank -> R.string.server_error_blank
        AddressProblem.NotAWebAddress -> R.string.server_error_not_a_web_address
        AddressProblem.UnsupportedScheme -> R.string.server_error_scheme
        AddressProblem.CleartextNotAllowed -> R.string.server_error_cleartext
        AddressProblem.NoHost -> R.string.server_error_no_host
        AddressProblem.UserInfo -> R.string.server_error_user_info
        AddressProblem.QueryOrFragment -> R.string.server_error_query
        AddressProblem.InvalidCharacters -> R.string.server_error_characters
    }
