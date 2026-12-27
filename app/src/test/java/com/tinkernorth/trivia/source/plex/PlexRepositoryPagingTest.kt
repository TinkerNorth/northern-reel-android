// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.plex

import com.tinkernorth.trivia.core.net.BYTES_PER_MB
import com.tinkernorth.trivia.core.plex.DiscoveredPlexServer
import com.tinkernorth.trivia.core.plex.PlexClient
import com.tinkernorth.trivia.core.plex.PlexServerConfig
import com.tinkernorth.trivia.core.sources.MediaFilter
import com.tinkernorth.trivia.core.sources.SourceLoadException
import com.tinkernorth.trivia.core.sources.SourceLoadFailureReason
import com.tinkernorth.trivia.source.media.RemoteArtworkLoader
import com.tinkernorth.trivia.source.store.mapBackedPrefs
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class PlexRepositoryPagingTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val json =
        Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
            encodeDefaults = true
        }
    private val mediaServer = MockWebServer()
    private lateinit var mediaBaseUrl: String

    @Before
    fun setUp() {
        mediaServer.start()
        mediaBaseUrl = mediaServer.url("/").toString().trimEnd('/')
    }

    @After
    fun tearDown() {
        mediaServer.close()
    }

    @Test
    fun `loadMoviesPage walks pages with cursor and preserves totalCount`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val env = createEnv(dispatcher)
            env.store.saveConnection(sampleConfig(env.store.clientIdentifier(), sectionKeys = listOf("1")))

            mediaServer.enqueue(
                jsonResponse(
                    """
                    {
                      "MediaContainer": {
                        "totalSize": 3,
                        "size": 2,
                        "offset": 0,
                        "Metadata": [
                          {"ratingKey": "1", "title": "Alpha"},
                          {"ratingKey": "2", "title": "Beta"}
                        ]
                      }
                    }
                    """.trimIndent(),
                ),
            )
            mediaServer.enqueue(
                jsonResponse(
                    """
                    {
                      "MediaContainer": {
                        "totalSize": 3,
                        "size": 1,
                        "offset": 2,
                        "Metadata": [
                          {"ratingKey": "3", "title": "Gamma"}
                        ]
                      }
                    }
                    """.trimIndent(),
                ),
            )

            val first = env.repository.loadMoviesPage(filter = MediaFilter.ALL, cursor = null, pageSize = 2).getOrThrow()
            assertEquals(listOf("1", "2"), first.items.map { it.id })
            assertEquals(3, first.totalCount)
            assertTrue(first.hasMore)

            val second = env.repository.loadMoviesPage(filter = MediaFilter.ALL, cursor = first.nextCursor, pageSize = 2).getOrThrow()
            assertEquals(listOf("3"), second.items.map { it.id })
            assertEquals(3, second.totalCount)
            assertNull(second.nextCursor)
            assertFalse(second.hasMore)
        }

    @Test
    fun `loadMoviesPage refreshes stale sections on HTTP 404 only when cursor is null`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val env = createEnv(dispatcher)
            env.store.saveConnection(sampleConfig(env.store.clientIdentifier(), sectionKeys = listOf("99")))

            mediaServer.enqueue(MockResponse.Builder().code(404).build())
            mediaServer.enqueue(
                jsonResponse(
                    """{"MediaContainer":{"Directory":[{"key":"7","type":"movie","title":"Movies"}]}}""",
                ),
            )
            mediaServer.enqueue(
                jsonResponse(
                    """
                    {
                      "MediaContainer": {
                        "totalSize": 4,
                        "size": 2,
                        "offset": 0,
                        "Metadata": [
                          {"ratingKey": "1", "title": "Alpha"},
                          {"ratingKey": "2", "title": "Beta"}
                        ]
                      }
                    }
                    """.trimIndent(),
                ),
            )

            val page0 = env.repository.loadMoviesPage(filter = MediaFilter.ALL, cursor = null, pageSize = 2).getOrThrow()
            assertEquals(listOf("1", "2"), page0.items.map { it.id })
            assertEquals(4, page0.totalCount)
            assertTrue(page0.hasMore)

            val refreshedState = env.store.state.value as PlexConnectionState.Connected
            assertEquals(listOf("7"), refreshedState.config.movieSectionKeys)

            mediaServer.enqueue(MockResponse.Builder().code(404).build())
            val page1Result = env.repository.loadMoviesPage(filter = MediaFilter.ALL, cursor = page0.nextCursor, pageSize = 2)
            assertTrue(page1Result.isFailure)
            val exception = page1Result.exceptionOrNull() as? SourceLoadException
            assertEquals(SourceLoadFailureReason.Other, exception?.reason)

            assertTrue(mediaServer.takeRequest().target.startsWith("/library/sections/99/all?"))
            assertEquals("/library/sections", mediaServer.takeRequest().target)
            assertTrue(mediaServer.takeRequest().target.startsWith("/library/sections/7/all?"))
            assertTrue(mediaServer.takeRequest().target.startsWith("/library/sections/7/all?"))
            assertEquals(4, mediaServer.requestCount)
        }

    @Test
    fun `loadMoviesPage heals deleted section when one of two sections returns 404 on page zero while keeping 5xx degraded`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val env = createEnv(dispatcher)
            env.store.saveConnection(sampleConfig(env.store.clientIdentifier(), sectionKeys = listOf("1", "99")))

            mediaServer.enqueue(
                jsonResponse(
                    """
                    {
                      "MediaContainer": {
                        "totalSize": 3,
                        "size": 2,
                        "offset": 0,
                        "Metadata": [
                          {"ratingKey": "1", "title": "Alpha"},
                          {"ratingKey": "2", "title": "Beta"}
                        ]
                      }
                    }
                    """.trimIndent(),
                ),
            )
            mediaServer.enqueue(MockResponse.Builder().code(404).build())
            mediaServer.enqueue(
                jsonResponse(
                    """{"MediaContainer":{"Directory":[{"key":"1","type":"movie","title":"Movies"}]}}""",
                ),
            )
            mediaServer.enqueue(
                jsonResponse(
                    """
                    {
                      "MediaContainer": {
                        "totalSize": 3,
                        "size": 2,
                        "offset": 0,
                        "Metadata": [
                          {"ratingKey": "1", "title": "Alpha"},
                          {"ratingKey": "2", "title": "Beta"}
                        ]
                      }
                    }
                    """.trimIndent(),
                ),
            )

            val healedPage0 = env.repository.loadMoviesPage(filter = MediaFilter.ALL, cursor = null, pageSize = 2).getOrThrow()
            assertEquals(listOf("1", "2"), healedPage0.items.map { it.id })
            assertEquals(3, healedPage0.totalCount)
            assertTrue(healedPage0.hasMore)
            assertEquals(listOf("1"), (env.store.state.value as PlexConnectionState.Connected).config.movieSectionKeys)

            mediaServer.enqueue(
                jsonResponse(
                    """
                    {
                      "MediaContainer": {
                        "totalSize": 3,
                        "size": 1,
                        "offset": 2,
                        "Metadata": [
                          {"ratingKey": "3", "title": "Gamma"}
                        ]
                      }
                    }
                    """.trimIndent(),
                ),
            )
            val healedPage1 =
                env.repository.loadMoviesPage(filter = MediaFilter.ALL, cursor = healedPage0.nextCursor, pageSize = 2).getOrThrow()
            assertEquals(listOf("3"), healedPage1.items.map { it.id })
            assertFalse(healedPage1.hasMore)

            env.store.saveConnection(sampleConfig(env.store.clientIdentifier(), sectionKeys = listOf("1", "2")))
            mediaServer.enqueue(
                jsonResponse(
                    """
                    {
                      "MediaContainer": {
                        "totalSize": 1,
                        "size": 1,
                        "offset": 0,
                        "Metadata": [
                          {"ratingKey": "10", "title": "Healthy"}
                        ]
                      }
                    }
                    """.trimIndent(),
                ),
            )
            mediaServer.enqueue(MockResponse.Builder().code(503).build())
            val degradedPage = env.repository.loadMoviesPage(filter = MediaFilter.ALL, cursor = null, pageSize = 2).getOrThrow()
            assertEquals(listOf("10"), degradedPage.items.map { it.id })
            assertEquals(listOf("1", "2"), (env.store.state.value as PlexConnectionState.Connected).config.movieSectionKeys)
        }

    @Test
    fun `loadMoviesPage fails when disconnected and maps Unauthorized and LocalNetworkRequired`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val env = createEnv(dispatcher)

            assertTrue(env.repository.loadMoviesPage().isFailure)

            env.store.saveConnection(sampleConfig(env.store.clientIdentifier(), sectionKeys = listOf("1")))
            mediaServer.enqueue(MockResponse.Builder().code(401).build())
            val unauthorized = env.repository.loadMoviesPage().exceptionOrNull() as? SourceLoadException
            assertEquals(SourceLoadFailureReason.Unauthorized, unauthorized?.reason)

            val lanEnv = createEnv(dispatcher, localNetworkAllowed = { false })
            lanEnv.store.saveConnection(
                sampleConfig(
                    lanEnv.store.clientIdentifier(),
                    sectionKeys = listOf("1"),
                    serverUrl = "http://192.168.1.50:32400",
                ),
            )
            val lanFailure = lanEnv.repository.loadMoviesPage().exceptionOrNull() as? SourceLoadException
            assertEquals(SourceLoadFailureReason.LocalNetworkRequired, lanFailure?.reason)
        }

    @Test
    fun `loadMovies delegates to first page using DEFAULT_MOVIES_LIMIT`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val env = createEnv(dispatcher)
            env.store.saveConnection(sampleConfig(env.store.clientIdentifier(), sectionKeys = listOf("1")))

            mediaServer.enqueue(
                jsonResponse("""{"MediaContainer":{"totalSize":1,"size":1,"offset":0,"Metadata":[{"ratingKey":"1","title":"Dune"}]}}"""),
            )

            val movies = env.repository.loadMovies(MediaFilter.ALL).getOrThrow()
            assertEquals(listOf("1"), movies.map { it.id })
            val target = mediaServer.takeRequest().target
            assertTrue(target, target.contains("X-Plex-Container-Start=0"))
            assertTrue(target, target.contains("X-Plex-Container-Size=${PlexClient.DEFAULT_MOVIES_LIMIT}"))
        }

    private fun TestScope.createEnv(
        dispatcher: CoroutineDispatcher,
        localNetworkAllowed: () -> Boolean = { true },
    ): TestEnv {
        val store = PlexStore(mapBackedPrefs().first, json)
        val client =
            PlexClient(
                json = json,
                appVersion = "2.1.0",
                localNetworkAllowed = localNetworkAllowed,
                connectTimeoutMs = 2_000,
                readTimeoutMs = 1_000,
            )
        val discovery =
            object : PlexDiscoveryGateway {
                override suspend fun discover(timeoutMs: Long): List<DiscoveredPlexServer> = emptyList()
            }
        val launcher = PlexLauncher(client = client, appScope = this, io = dispatcher)
        val artworkLoader =
            RemoteArtworkLoader(
                memoryCacheBytes = 4 * BYTES_PER_MB,
                io = dispatcher,
                diskCacheDir = { File(folder.root, "plex_paging_art") },
                decodeAsset = { _, _, _ -> null },
                decodeFile = { _, _, _ -> null },
            )
        val repository =
            PlexRepository(
                store = store,
                client = client,
                discovery = discovery,
                launcher = launcher,
                appScope = backgroundScope,
                io = dispatcher,
                artworkLoader = artworkLoader,
            )
        return TestEnv(repository, store)
    }

    private fun sampleConfig(
        clientId: String,
        sectionKeys: List<String>,
        serverUrl: String = mediaBaseUrl,
    ): PlexServerConfig =
        PlexServerConfig(
            serverUrl = serverUrl,
            serverName = "Theater Plex",
            machineIdentifier = "srv-machine-77",
            authToken = "srv-tok",
            clientIdentifier = clientId,
            movieSectionKeys = sectionKeys,
        )

    private data class TestEnv(
        val repository: PlexRepository,
        val store: PlexStore,
    )

    private fun jsonResponse(body: String): MockResponse =
        MockResponse
            .Builder()
            .code(200)
            .addHeader("Content-Type", "application/json")
            .body(body)
            .build()
}
