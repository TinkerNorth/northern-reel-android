// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.emby

import com.tinkernorth.trivia.core.emby.DiscoveredEmbyServer
import com.tinkernorth.trivia.core.emby.EmbyClient
import com.tinkernorth.trivia.core.emby.EmbyServerConfig
import com.tinkernorth.trivia.core.net.BYTES_PER_MB
import com.tinkernorth.trivia.core.sources.MediaFilter
import com.tinkernorth.trivia.core.sources.MoviePage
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
class EmbyRepositoryPagingTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val json =
        Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
            encodeDefaults = true
        }
    private val server = MockWebServer()
    private lateinit var baseUrl: String

    @Before
    fun setUp() {
        server.start()
        baseUrl = server.url("/").toString().trimEnd('/')
    }

    @After
    fun tearDown() {
        server.close()
    }

    @Test
    fun `loadMoviesPage walks pages and maps totalCount, nextCursor, and hasMore`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val env = createEnv(dispatcher)
            env.store.saveConnection(sampleConfig(env.store.deviceId()))

            server.enqueue(
                jsonResponse(
                    """
                    {
                      "TotalRecordCount": 3,
                      "Items": [
                        {"Id": "emby-1", "Name": "Arrival"},
                        {"Id": "emby-2", "Name": "Dune"}
                      ]
                    }
                    """.trimIndent(),
                ),
            )
            server.enqueue(
                jsonResponse(
                    """
                    {
                      "TotalRecordCount": 3,
                      "Items": [
                        {"Id": "emby-3", "Name": "Interstellar"}
                      ]
                    }
                    """.trimIndent(),
                ),
            )

            val first = env.repository.loadMoviesPage(filter = MediaFilter.ALL, cursor = null, pageSize = 2).getOrThrow()
            assertEquals(listOf("emby-1", "emby-2"), first.items.map { it.id })
            assertEquals(3, first.totalCount)
            assertEquals("2", first.nextCursor)
            assertTrue(first.hasMore)

            val second = env.repository.loadMoviesPage(filter = MediaFilter.ALL, cursor = first.nextCursor, pageSize = 2).getOrThrow()
            assertEquals(listOf("emby-3"), second.items.map { it.id })
            assertEquals(3, second.totalCount)
            assertNull(second.nextCursor)
            assertFalse(second.hasMore)
        }

    @Test
    fun `loadMoviesPage rejects malformed non-null cursors with empty terminal page`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val env = createEnv(dispatcher)
            env.store.saveConnection(sampleConfig(env.store.deviceId()))

            val malformedCursors = listOf("", " ", "abc", "-1", "+3", " 1 ", "99999999999999999999")
            for (badCursor in malformedCursors) {
                val page = env.repository.loadMoviesPage(cursor = badCursor, pageSize = 20).getOrThrow()
                assertEquals(
                    MoviePage(items = emptyList(), totalCount = null, nextCursor = null, hasMore = false),
                    page,
                )
            }
            assertEquals(0, server.requestCount)
        }

    @Test
    fun `loadMoviesPage fails when disconnected and maps typed failure reasons`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val env = createEnv(dispatcher)

            assertTrue(env.repository.loadMoviesPage().isFailure)

            env.store.saveConnection(sampleConfig(env.store.deviceId()))
            server.enqueue(MockResponse.Builder().code(401).build())
            val unauthorized = env.repository.loadMoviesPage().exceptionOrNull() as? SourceLoadException
            assertEquals(SourceLoadFailureReason.Unauthorized, unauthorized?.reason)

            server.enqueue(MockResponse.Builder().code(503).build())
            val serverError = env.repository.loadMoviesPage().exceptionOrNull() as? SourceLoadException
            assertEquals(SourceLoadFailureReason.Other, serverError?.reason)

            val lanEnv = createEnv(dispatcher, localNetworkAllowed = { false })
            lanEnv.store.saveConnection(
                sampleConfig(lanEnv.store.deviceId(), serverUrl = "http://192.168.1.60:8096"),
            )
            val lanFailure = lanEnv.repository.loadMoviesPage().exceptionOrNull() as? SourceLoadException
            assertEquals(SourceLoadFailureReason.LocalNetworkRequired, lanFailure?.reason)
        }

    @Test
    fun `loadMovies delegates to first page using DEFAULT_MOVIES_LIMIT`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val env = createEnv(dispatcher)
            env.store.saveConnection(sampleConfig(env.store.deviceId()))

            server.enqueue(jsonResponse("""{"TotalRecordCount":1,"Items":[{"Id":"emby-1","Name":"Dune"}]}"""))

            val movies = env.repository.loadMovies(MediaFilter.RECENTLY_ADDED, searchQuery = "Du").getOrThrow()
            assertEquals(listOf("emby-1"), movies.map { it.id })
            val target = server.takeRequest().target
            assertTrue(target, target.contains("StartIndex=0"))
            assertTrue(target, target.contains("Limit=${EmbyClient.DEFAULT_MOVIES_LIMIT}"))
            assertTrue(target, target.contains("SearchTerm=Du"))
        }

    private fun TestScope.createEnv(
        dispatcher: CoroutineDispatcher,
        localNetworkAllowed: () -> Boolean = { true },
    ): TestEnv {
        val store = EmbyStore(mapBackedPrefs().first, json)
        val client =
            EmbyClient(
                json = json,
                appVersion = "1.0.0",
                localNetworkAllowed = localNetworkAllowed,
                connectTimeoutMs = 2_000,
                readTimeoutMs = 1_000,
            )
        val discovery =
            object : EmbyDiscoveryGateway {
                override suspend fun discover(timeoutMs: Long): List<DiscoveredEmbyServer> = emptyList()
            }
        val launcher = EmbyLauncher(client = client, appScope = this, io = dispatcher)
        val artworkLoader =
            RemoteArtworkLoader(
                memoryCacheBytes = 4 * BYTES_PER_MB,
                io = dispatcher,
                diskCacheDir = { File(folder.root, "emby_paging_art") },
                decodeAsset = { _, _, _ -> null },
                decodeFile = { _, _, _ -> null },
            )
        val repository =
            EmbyRepository(
                store = store,
                client = client,
                discovery = discovery,
                launcher = launcher,
                artworkLoader = artworkLoader,
                appScope = backgroundScope,
                io = dispatcher,
            )
        return TestEnv(repository, store)
    }

    private fun sampleConfig(
        deviceId: String,
        serverUrl: String = baseUrl,
    ): EmbyServerConfig =
        EmbyServerConfig(
            serverUrl = serverUrl,
            serverName = "Home Emby",
            serverId = "srv-emby-1",
            userId = "u-1",
            userName = "Alex",
            accessToken = "tok-emby-1",
            deviceId = deviceId,
        )

    private data class TestEnv(
        val repository: EmbyRepository,
        val store: EmbyStore,
    )

    private fun jsonResponse(body: String): MockResponse =
        MockResponse
            .Builder()
            .code(200)
            .addHeader("Content-Type", "application/json")
            .body(body)
            .build()
}
