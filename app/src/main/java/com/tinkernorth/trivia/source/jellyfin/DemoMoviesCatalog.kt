// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.jellyfin

import com.tinkernorth.trivia.core.jellyfin.JellyfinMovie
import com.tinkernorth.trivia.core.jellyfin.JellyfinMovieFilter

/**
 * Bundled CC0 demo cinema library so Movie Night can be previewed without a Jellyfin server.
 * Poster and backdrop URIs reference the six original artwork pairs in `assets/demo_movies/`.
 */
object DemoMoviesCatalog {
    private val catalog: List<JellyfinMovie> =
        listOf(
            JellyfinMovie(
                id = "demo:chrono-drift",
                name = "Chrono Drift",
                year = 1985,
                runtimeTicks = minutesToTicks(116),
                officialRating = "PG",
                communityRating = 8.5,
                overview =
                    "When a teenage clockmaker's garage prototype tears a seam in the autumn of 1985, " +
                        "she wakes up thirty years earlier with a failing battery and a borrowed roadster. " +
                        "Racing against a storm that only strikes once a century, she must outsmart a rival " +
                        "inventor and mend the timeline before her own memories fade.",
                genres = listOf("Sci-Fi", "Adventure"),
                primaryImageUrl = "asset:///demo_movies/chrono_drift_poster.webp",
                backdropImageUrl = "asset:///demo_movies/chrono_drift_backdrop.webp",
                videoBadge = "4K HDR",
                audioBadge = "5.1",
                played = false,
                isDemo = true,
            ),
            JellyfinMovie(
                id = "demo:starlight-voyager",
                name = "Starlight Voyager",
                year = 2024,
                runtimeTicks = minutesToTicks(138),
                officialRating = "PG-13",
                communityRating = 8.7,
                overview =
                    "A lone cartographer aboard a solar-sail vessel intercepts a melodic beacon drifting " +
                        "from beyond the outer rim of charted space. Crossing a luminous nebula where gravity " +
                        "bends time itself, her crew uncovers an ancient archive holding the key to humanity's next home.",
                genres = listOf("Sci-Fi", "Odyssey"),
                primaryImageUrl = "asset:///demo_movies/starlight_voyager_poster.webp",
                backdropImageUrl = "asset:///demo_movies/starlight_voyager_backdrop.webp",
                videoBadge = "4K Dolby Vision",
                audioBadge = "Dolby Atmos",
                played = false,
                isDemo = true,
            ),
            JellyfinMovie(
                id = "demo:midnight-hollow",
                name = "Midnight Hollow",
                year = 1993,
                runtimeTicks = minutesToTicks(102),
                officialRating = "PG",
                communityRating = 8.1,
                overview =
                    "Hidden behind an iron gate at the edge of a lantern-lit village lies a valley where " +
                        "autumn leaves whisper riddles and stray shadows come to life. Two curious siblings " +
                        "follow a silver fox past the curfew bell and must restore the valley's sleeping chime before dawn.",
                genres = listOf("Fantasy", "Family"),
                primaryImageUrl = "asset:///demo_movies/midnight_hollow_poster.webp",
                backdropImageUrl = "asset:///demo_movies/midnight_hollow_backdrop.webp",
                videoBadge = "4K HDR",
                audioBadge = "5.1",
                played = true,
                isDemo = true,
            ),
            JellyfinMovie(
                id = "demo:deep-horizon",
                name = "Deep Horizon",
                year = 2019,
                runtimeTicks = minutesToTicks(108),
                officialRating = "G",
                communityRating = 8.2,
                overview =
                    "Equipped with a glass-domed bathysphere and a notebook of hand-drawn maps, a young " +
                        "marine biologist descends into an uncharted bioluminescent trench. Alongside a playful " +
                        "giant manta and a skeptical veteran captain, she fights to protect a hidden reef from a salvage fleet.",
                genres = listOf("Adventure", "Family"),
                primaryImageUrl = "asset:///demo_movies/deep_horizon_poster.webp",
                backdropImageUrl = "asset:///demo_movies/deep_horizon_backdrop.webp",
                videoBadge = "4K HDR",
                audioBadge = "5.1",
                played = false,
                isDemo = true,
            ),
            JellyfinMovie(
                id = "demo:clockwork-express",
                name = "The Clockwork Express",
                year = 2011,
                runtimeTicks = minutesToTicks(124),
                officialRating = "PG",
                communityRating = 8.0,
                overview =
                    "Aboard a brass-trimmed sleeper train crossing snowbound alpine passes, a retired " +
                        "watchmaker discovers that every passenger carries a matching brass key. As the locomotive " +
                        "climbs toward a midnight summit, she pieces together a century-old puzzle locked in the mail car.",
                genres = listOf("Mystery", "Adventure"),
                primaryImageUrl = "asset:///demo_movies/clockwork_express_poster.webp",
                backdropImageUrl = "asset:///demo_movies/clockwork_express_backdrop.webp",
                videoBadge = "4K HDR",
                audioBadge = "5.1",
                played = true,
                isDemo = true,
            ),
            JellyfinMovie(
                id = "demo:summit-of-echoes",
                name = "Summit of Echoes",
                year = 2022,
                runtimeTicks = minutesToTicks(131),
                officialRating = "PG-13",
                communityRating = 8.4,
                overview =
                    "High in a frozen mountain observatory, a rescue pilot and a seismologist uncover a " +
                        "covert signal bouncing off the glacier's ice wall. Cut off from base camp as a blizzard " +
                        "seals the ridge, they have six hours to reach the relay tower and broadcast the truth.",
                genres = listOf("Action", "Thriller"),
                primaryImageUrl = "asset:///demo_movies/summit_of_echoes_poster.webp",
                backdropImageUrl = "asset:///demo_movies/summit_of_echoes_backdrop.webp",
                videoBadge = "4K HDR",
                audioBadge = "Dolby Atmos",
                played = false,
                isDemo = true,
            ),
        )

    private val favoriteIds: Set<String> =
        setOf(
            "demo:starlight-voyager",
            "demo:chrono-drift",
            "demo:summit-of-echoes",
        )

    /** Returns every bundled demo movie in curated showcase order. */
    fun all(): List<JellyfinMovie> = catalog

    /** Returns bundled demo movies filtered by [filter] and optional case-insensitive [searchTerm]. */
    fun movies(
        filter: JellyfinMovieFilter = JellyfinMovieFilter.ALL,
        searchTerm: String? = null,
    ): List<JellyfinMovie> {
        val filtered =
            when (filter) {
                JellyfinMovieFilter.ALL -> catalog
                JellyfinMovieFilter.RECENTLY_ADDED -> catalog.sortedByDescending { it.year ?: 0 }
                JellyfinMovieFilter.UNWATCHED -> catalog.filterNot { it.played }
                JellyfinMovieFilter.FAVORITES -> catalog.filter { it.id in favoriteIds }
            }
        val query = searchTerm?.trim()?.takeIf { it.isNotEmpty() } ?: return filtered
        return filtered.filter { movie -> matchesQuery(movie, query) }
    }

    /** Looks up a bundled demo movie by its [id], or null when absent. */
    fun byId(id: String): JellyfinMovie? = catalog.firstOrNull { it.id == id }

    private fun matchesQuery(
        movie: JellyfinMovie,
        query: String,
    ): Boolean =
        movie.name.contains(query, ignoreCase = true) ||
            movie.genres.any { it.contains(query, ignoreCase = true) } ||
            movie.overview?.contains(query, ignoreCase = true) == true ||
            movie.year?.toString()?.contains(query) == true

    private fun minutesToTicks(minutes: Int): Long = minutes.toLong() * JellyfinMovie.TICKS_PER_MINUTE
}
