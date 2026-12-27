// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.ui.common

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.navigation.ActivityNavigator
import androidx.navigation.NavGraph
import androidx.navigation.NavGraphNavigator
import androidx.navigation.NavInflater
import androidx.navigation.NavigatorProvider
import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.SourceMovie
import com.tinkernorth.trivia.ui.licenses.LicenseTextActivity
import com.tinkernorth.trivia.ui.menu.MainActivity

/** Movie identity and handoff metadata shared by transition preview and post-show screens. */
data class HandoffMovieRef(
    val id: String? = null,
    val title: String? = null,
    val backdropUrl: String? = null,
    val sourceKind: MediaSourceKind? = null,
    val externalPlaybackUri: String? = null,
    val serverIdentifier: String? = null,
    val imdbId: String? = null,
)

/** Converts a [SourceMovie] into [HandoffMovieRef] for navigation extras. */
fun SourceMovie.toHandoffMovieRef(): HandoffMovieRef =
    HandoffMovieRef(
        id = id,
        title = name,
        backdropUrl = backdropImageUrl,
        sourceKind = sourceKind,
        externalPlaybackUri = externalPlaybackUri,
        serverIdentifier = serverIdentifier,
        imdbId = imdbId,
    )

/** Extras for launching `PlayerActivity` in dry-run pre-show preview mode. */
data class TransitionPreviewArgs(
    val movie: HandoffMovieRef = HandoffMovieRef(),
    val movieSubtitle: String? = null,
    val posterUrl: String? = null,
)

/** Extras for launching `EndActivity` after trivia ends or after a movie handoff attempt. */
data class EndHandoffArgs(
    val launchOutcome: String? = null,
    val movie: HandoffMovieRef = HandoffMovieRef(),
    val playerLabel: String? = null,
    val failureReason: String? = null,
)

// Activity destinations can't carry <action> children, so navigate by destination id, not action id.
// Drives ActivityNavigator directly instead of NavController: setGraph() auto-navigates to the start
// destination whenever its back queue is empty, which would stack a spurious main menu under every
// screen opened from another activity.
class TriviaNavigator(
    private val activity: Activity,
    // How a stack reset builds its intent; a test stands in a recorder to read the target screen.
    private val newIntent: (Context, Class<*>) -> Intent = ::Intent,
) {
    private val navigator by lazy { ActivityNavigator(activity) }

    private val graph: NavGraph by lazy(::inflateGraph)

    private fun inflateGraph(): NavGraph {
        val provider =
            NavigatorProvider().apply {
                addNavigator(NavGraphNavigator(this))
                addNavigator(navigator)
            }
        return NavInflater(activity, provider).inflate(R.navigation.nav_graph)
    }

    private fun go(
        destinationId: Int,
        args: Bundle? = null,
    ) {
        navigator.navigate(graph.findNode(destinationId) as ActivityNavigator.Destination, args, null, null)
    }

    /**
     * Back to the main menu, closing this screen and every screen between it and the menu, so leaving
     * the trivia never lands on the pack list and never stacks a second menu.
     */
    fun toMainMenu() {
        reset(StackReset.TO_MAIN_MENU)
        activity.finish()
    }

    /** Opens the Welcome guide screen (for reviewing how Trivia and optional movie connections work). */
    fun toWelcomeGuide() {
        go(R.id.welcomeActivity)
    }

    /**
     * Opens the Connections screen for managing movie sources and the trivia server. When
     * [initialSource] is given, opens directly onto that source's setup pane; when [finishOnConnect]
     * is true, closes automatically once a movie source connects; when [startReconnect] is true,
     * opens directly into that source's reconnect flow instead of its manage pane.
     */
    fun toConnections(
        initialSource: MediaSourceKind? = null,
        finishOnConnect: Boolean = false,
        startReconnect: Boolean = false,
    ) {
        val args =
            Bundle().apply {
                putString(EXTRA_INITIAL_SOURCE, initialSource?.storageKey)
                putBoolean(EXTRA_FINISH_ON_CONNECT, finishOnConnect)
                putBoolean(EXTRA_START_RECONNECT, startReconnect)
            }
        go(R.id.connectionsActivity, args)
    }

    fun toPackList() {
        go(R.id.packListActivity)
    }

    /** The trivia: whatever the session coordinator has on, preparing, ready, playing or paused. */
    fun toPlayer() {
        go(R.id.playerActivity)
    }

    /** Launches the player in dry-run pre-show transition preview mode (never opens an external player). */
    fun toTransitionPreview(args: TransitionPreviewArgs = TransitionPreviewArgs()) {
        val movie = args.movie
        val bundle =
            Bundle().apply {
                putBoolean(EXTRA_PREVIEW_TRANSITION, true)
                putString(EXTRA_PREVIEW_MOVIE_TITLE, movie.title)
                putString(EXTRA_PREVIEW_MOVIE_SUBTITLE, args.movieSubtitle)
                putString(EXTRA_PREVIEW_BACKDROP_URL, movie.backdropUrl)
                putString(EXTRA_PREVIEW_POSTER_URL, args.posterUrl)
                putString(EXTRA_PREVIEW_MOVIE_ID, movie.id)
                putString(EXTRA_PREVIEW_SOURCE_KIND, movie.sourceKind?.storageKey)
                putString(EXTRA_PREVIEW_EXTERNAL_URI, movie.externalPlaybackUri)
                putString(EXTRA_PREVIEW_SERVER_ID, movie.serverIdentifier)
                putString(EXTRA_PREVIEW_IMDB_ID, movie.imdbId)
            }
        go(R.id.playerActivity, bundle)
    }

    /** Opens the end of a trivia session or the post-show movie handoff screen. */
    fun toEnd(args: EndHandoffArgs? = null) {
        val bundle =
            if (args == null || (args.launchOutcome == null && args.movie.title == null && args.failureReason == null)) {
                null
            } else {
                val movie = args.movie
                Bundle().apply {
                    putString(EXTRA_END_LAUNCH_OUTCOME, args.launchOutcome)
                    putString(EXTRA_END_MOVIE_TITLE, movie.title)
                    putString(EXTRA_END_MOVIE_ID, movie.id)
                    putString(EXTRA_END_BACKDROP_URL, movie.backdropUrl)
                    putString(EXTRA_END_SOURCE_KIND, movie.sourceKind?.storageKey)
                    putString(EXTRA_END_EXTERNAL_URI, movie.externalPlaybackUri)
                    putString(EXTRA_END_SERVER_ID, movie.serverIdentifier)
                    putString(EXTRA_END_IMDB_ID, movie.imdbId)
                    putString(EXTRA_END_PLAYER_LABEL, args.playerLabel)
                    putString(EXTRA_FAILURE_REASON, args.failureReason)
                }
            }
        go(R.id.endActivity, bundle)
    }

    fun toSettings() {
        go(R.id.settingsActivity)
    }

    fun toLicenses() {
        go(R.id.licensesActivity)
    }

    /** A licence text bundled with the app, at [assetPath] in the assets, titled with what it credits. */
    fun toLicenseText(
        assetPath: String,
        title: String,
    ) {
        val args =
            Bundle().apply {
                putString(LicenseTextActivity.EXTRA_ASSET_PATH, assetPath)
                putString(LicenseTextActivity.EXTRA_TITLE, title)
            }
        go(R.id.licenseTextActivity, args)
    }

    fun toDonate() {
        go(R.id.donateActivity)
    }

    private fun reset(reset: StackReset) {
        activity.startActivity(newIntent(activity, reset.target).addFlags(reset.flags))
    }

    companion object {
        const val EXTRA_INITIAL_SOURCE = "extra_initial_source"
        const val EXTRA_FINISH_ON_CONNECT = "extra_finish_on_connect"
        const val EXTRA_START_RECONNECT = "extra_start_reconnect"

        const val EXTRA_PREVIEW_TRANSITION = "extra_preview_transition"
        const val EXTRA_PREVIEW_MOVIE_TITLE = "extra_preview_movie_title"
        const val EXTRA_PREVIEW_MOVIE_SUBTITLE = "extra_preview_movie_subtitle"
        const val EXTRA_PREVIEW_BACKDROP_URL = "extra_preview_backdrop_url"
        const val EXTRA_PREVIEW_POSTER_URL = "extra_preview_poster_url"
        const val EXTRA_PREVIEW_MOVIE_ID = "extra_preview_movie_id"
        const val EXTRA_PREVIEW_MOVIE_IS_DEMO = "extra_preview_movie_is_demo"
        const val EXTRA_PREVIEW_SOURCE_KIND = "extra_preview_source_kind"
        const val EXTRA_PREVIEW_EXTERNAL_URI = "extra_preview_external_uri"
        const val EXTRA_PREVIEW_SERVER_ID = "extra_preview_server_id"
        const val EXTRA_PREVIEW_IMDB_ID = "extra_preview_imdb_id"

        const val EXTRA_END_LAUNCH_OUTCOME = "extra_end_launch_outcome"
        const val EXTRA_END_MOVIE_TITLE = "extra_end_movie_title"
        const val EXTRA_END_MOVIE_ID = "extra_end_movie_id"
        const val EXTRA_END_BACKDROP_URL = "extra_end_backdrop_url"
        const val EXTRA_END_MOVIE_IS_DEMO = "extra_end_movie_is_demo"
        const val EXTRA_END_SOURCE_KIND = "extra_end_source_kind"
        const val EXTRA_END_EXTERNAL_URI = "extra_end_external_uri"
        const val EXTRA_END_SERVER_ID = "extra_end_server_id"
        const val EXTRA_END_IMDB_ID = "extra_end_imdb_id"
        const val EXTRA_END_PLAYER_LABEL = "extra_end_player_label"
        const val EXTRA_FAILURE_REASON = "extra_failure_reason"
    }
}

// A launch that resets the back stack, which a nav-graph destination cannot express.
internal enum class StackReset(
    val target: Class<out Activity>,
    val flags: Int,
) {
    // The main menu is the root of the app's task, so CLEAR_TOP drops every screen stacked above it.
    // Without SINGLE_TOP the menu is made again rather than handed the intent, so it shows the trivia
    // as it stands now and puts the focus where a menu opening fresh puts it. When the menu is not in
    // the task at all (the player started from adb), it simply opens.
    TO_MAIN_MENU(MainActivity::class.java, Intent.FLAG_ACTIVITY_CLEAR_TOP),
}
