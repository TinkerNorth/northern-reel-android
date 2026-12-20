// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.common

import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner

/**
 * Closes the dialog when [owner] goes, for a dialog no screen keeps track of: its window would otherwise
 * outlive the screen it belongs to.
 */
fun AlertDialog.dismissWhenDestroyed(owner: LifecycleOwner) {
    val closeWithOwner = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_DESTROY) dismiss() }
    owner.lifecycle.addObserver(closeWithOwner)
    setOnDismissListener { owner.lifecycle.removeObserver(closeWithOwner) }
}
