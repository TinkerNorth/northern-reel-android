// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui

import android.app.Activity
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Assert.fail

/**
 * Walks a screen's focus with the remote the way a viewer does: one key press at a time, checking after
 * each that something has the focus and that it lies inside the window. [read] says what the walk
 * records of each focused view (its id, or its place in a list), on the main thread.
 */
internal fun <A : Activity, T> ActivityScenario<A>.focusWalk(
    keys: List<Int>,
    read: (View) -> T,
): List<T> {
    val seen = mutableListOf(checkedFocus("at first", read))
    for ((step, key) in keys.withIndex()) {
        pressKey(key)
        seen += checkedFocus("after key ${step + 1} of ${keys.size}", read)
    }
    return seen
}

/** Waits until [condition] holds on the main thread, the way the screen settles after it opens. */
internal fun <A : Activity> ActivityScenario<A>.awaitScreen(
    what: String,
    condition: (A) -> Boolean,
) {
    val deadline = SystemClock.uptimeMillis() + AWAIT_MS
    while (SystemClock.uptimeMillis() < deadline) {
        var met = false
        onActivity { met = condition(it) }
        if (met) return
        SystemClock.sleep(POLL_MS)
    }
    fail("timed out waiting for $what")
}

/** Collects every text and content-description label currently exposed in the active window. */
internal fun windowLabels(): List<String> {
    val root = InstrumentationRegistry.getInstrumentation().uiAutomation.rootInActiveWindow ?: return emptyList()
    return buildList { collectNodeLabels(root, this) }
}

/** Waits until the active window's accessibility labels satisfy [condition]. */
internal fun awaitWindowLabels(
    what: String,
    condition: (List<String>) -> Boolean,
): List<String> {
    val deadline = SystemClock.uptimeMillis() + AWAIT_MS
    var last = emptyList<String>()
    while (SystemClock.uptimeMillis() < deadline) {
        last = windowLabels()
        if (condition(last)) return last
        SystemClock.sleep(POLL_MS)
    }
    fail("timed out waiting for $what; saw $last")
    return last
}

/** Returns the text or content description of the currently focused accessibility node, if any. */
internal fun focusedWindowLabel(): String? {
    val root = InstrumentationRegistry.getInstrumentation().uiAutomation.rootInActiveWindow ?: return null
    val focused = findDeepestFocusedNode(root) ?: root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return null
    val direct = (focused.contentDescription ?: focused.text)?.toString()
    if (!direct.isNullOrBlank()) return direct
    return buildList { collectNodeLabels(focused, this) }.firstOrNull { it.isNotBlank() }
}

private fun findDeepestFocusedNode(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
    var deepest: AccessibilityNodeInfo? = if (node.isFocused) node else null
    for (index in 0 until node.childCount) {
        val child = node.getChild(index) ?: continue
        findDeepestFocusedNode(child)?.let { deepest = it }
    }
    return deepest
}

/** Waits until the currently focused accessibility node reports [expectedLabel]. */
internal fun awaitFocusedWindowLabel(
    what: String,
    expectedLabel: String,
) {
    val deadline = SystemClock.uptimeMillis() + AWAIT_MS
    var last: String? = null
    while (SystemClock.uptimeMillis() < deadline) {
        last = focusedWindowLabel()
        if (last == expectedLabel) return
        SystemClock.sleep(POLL_MS)
    }
    fail("timed out waiting for focus on $what ($expectedLabel); last focused was $last")
}

private fun collectNodeLabels(
    node: AccessibilityNodeInfo,
    destination: MutableList<String>,
) {
    (node.contentDescription ?: node.text)?.toString()?.let(destination::add)
    for (index in 0 until node.childCount) {
        node.getChild(index)?.let { collectNodeLabels(it, destination) }
    }
}

/** The focus as a remote user starts: out of touch mode, where a TV always is. */
internal fun leaveTouchMode() {
    InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
}

/**
 * Runs [block] with animations removed, as a host can remove them in the system settings, and puts the
 * setting back after. A key press here waits until the screen has nothing left to do, which never comes
 * while an endless animation runs (the support reminder's heart beats for as long as the row shows); with
 * animations removed the app draws the row still.
 */
internal fun withAnimationsRemoved(block: () -> Unit) {
    val before = shell("settings get global $ANIMATOR_DURATION_SCALE").trim()
    shell("settings put global $ANIMATOR_DURATION_SCALE 0")
    try {
        block()
    } finally {
        val restore =
            if (before == "null" || before.isEmpty()) {
                "delete global $ANIMATOR_DURATION_SCALE"
            } else {
                "put global $ANIMATOR_DURATION_SCALE $before"
            }
        shell("settings $restore")
    }
}

// Runs a shell command as the instrumentation and waits for it to finish, returning what it printed.
private fun shell(command: String): String {
    val output = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
    return ParcelFileDescriptor.AutoCloseInputStream(output).use { it.readBytes().decodeToString() }
}

private fun pressKey(keyCode: Int) {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    instrumentation.sendKeyDownUpSync(keyCode)
    instrumentation.waitForIdleSync()
}

// The focus must never be missing, not even for a frame; a list scrolls the newly focused card into
// view over a few frames, so whether it lies inside the window is judged once that has settled.
private fun <A : Activity, T> ActivityScenario<A>.checkedFocus(
    step: String,
    read: (View) -> T,
): T {
    val deadline = SystemClock.uptimeMillis() + SETTLE_MS
    var inside = false
    while (!inside && SystemClock.uptimeMillis() < deadline) {
        onActivity { activity -> inside = isInsideWindow(activity, focusedIn(activity, step)) }
        if (!inside) SystemClock.sleep(POLL_MS)
    }
    var value: Result<T>? = null
    onActivity { activity ->
        value =
            runCatching {
                val focused = focusedIn(activity, step)
                assertTrue("$step: the focused view at ${boundsOf(focused)} leaves the window", isInsideWindow(activity, focused))
                read(focused)
            }
    }
    return checkNotNull(value).getOrThrow()
}

private fun focusedIn(
    activity: Activity,
    step: String,
): View {
    val focused = checkNotNull(activity.currentFocus) { "$step: nothing has the focus" }
    assertTrue("$step: the focused view is not shown", focused.isShown)
    return focused
}

private fun isInsideWindow(
    activity: Activity,
    focused: View,
): Boolean {
    val decor = activity.window.decorView
    return Rect(0, 0, decor.width, decor.height).contains(boundsOf(focused))
}

private fun boundsOf(view: View): Rect {
    val location = IntArray(2).also(view::getLocationInWindow)
    return Rect(location[0], location[1], location[0] + view.width, location[1] + view.height)
}

private const val ANIMATOR_DURATION_SCALE = "animator_duration_scale"
private const val AWAIT_MS = 10_000L
private const val SETTLE_MS = 2_000L
private const val POLL_MS = 50L
