// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.jellyfin

import com.tinkernorth.trivia.core.jellyfin.DiscoveredJellyfinServer
import com.tinkernorth.trivia.core.jellyfin.JellyfinClient
import com.tinkernorth.trivia.core.jellyfin.JellyfinMovieFilter
import com.tinkernorth.trivia.core.jellyfin.JellyfinResult
import com.tinkernorth.trivia.core.jellyfin.JellyfinServerConfig
import com.tinkernorth.trivia.core.net.BYTES_PER_MB
import com.tinkernorth.trivia.core.sources.MediaFilter
import com.tinkernorth.trivia.core.sources.MediaSourceKind
import com.tinkernorth.trivia.core.sources.MoviePage
import com.tinkernorth.trivia.core.sources.SourceLoadException
import com.tinkernorth.trivia.core.sources.SourceLoadFailureReason
import com.tinkernorth.trivia.source.media.RemoteArtworkLoader
import com.tinkernorth.trivia.source.sources.JellyfinSourceAdapter
import com.tinkernorth.trivia.source.store.mapBackedPrefs
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@OptIn(ExperimentalCoroutinesApi::class)
class JellyfinPagingRepositoryTest {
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
    fun `repository fetchMoviesPage executes concurrently without mutating movies state or cancelling sibling calls`() =
        runTest {
            val env = createEnv(Dispatchers.IO, readTimeoutMs = 10_000)
            env.store.saveConnection(sampleConfig(env.store.deviceId()))

            val bothArrived = CountDownLatch(2)
            val bothWaitedOk = AtomicBoolean(true)
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        bothArrived.countDown()
                        if (!bothArrived.await(5, TimeUnit.SECONDS)) {
                            bothWaitedOk.set(false)
                        }
                        return if (request.target.contains("SearchTerm=Dune")) {
                            jsonResponse("""{"TotalRecordCount":1,"Items":[{"Id":"search-1","Name":"Dune"}]}""")
                        } else {
                            jsonResponse("""{"TotalRecordCount":4,"Items":[{"Id":"browse-2","Name":"Arrival"}]}""")
                        }
                    }
                }

            try {
                val browseDeferred =
                    async {
                        env.repository.fetchMoviesPage(
                            filter = JellyfinMovieFilter.ALL,
                            startIndex = 2,
                            limit = 2,
                        )
                    }
                val searchDeferred =
                    async {
                        env.repository.fetchMoviesPage(
                            filter = JellyfinMovieFilter.ALL,
                            searchQuery = "Dune",
                            startIndex = 0,
                            limit = 10,
                        )
                    }

                val browsePage = (browseDeferred.await() as JellyfinResult.Success).value
                val searchPage = (searchDeferred.await() as JellyfinResult.Success).value

                assertTrue(bothWaitedOk.get())
                assertEquals(0L, bothArrived.count)
                assertEquals(listOf("browse-2"), browsePage.movies.map { it.id })
                assertEquals(4, browsePage.totalRecordCount)
                assertEquals(listOf("search-1"), searchPage.movies.map { it.id })
                assertEquals(1, searchPage.totalRecordCount)
                assertEquals(JellyfinMoviesState.Idle, env.repository.movies.value)
            } finally {
                repeat(2) { bothArrived.countDown() }
            }
        }

    @Test
    fun `repository fetchMoviesPage returns error when disconnected`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val env = createEnv(dispatcher)

            val result = env.repository.fetchMoviesPage()

            assertTrue(result is JellyfinResult.Error)
        }

    @Test
    fun `adapter loadMoviesPage walks pages and maps totalCount, nextCursor, hasMore, and serverIdentifier`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val env = createEnv(dispatcher)
            env.store.saveConnection(sampleConfig(env.store.deviceId()))
            val adapter = JellyfinSourceAdapter(env.repository, backgroundScope)

            server.enqueue(
                jsonResponse(
                    """
                    {
                      "TotalRecordCount": 3,
                      "Items": [
                        {"Id": "jf-1", "Name": "Arrival", "ProductionYear": 2016},
                        {"Id": "jf-2", "Name": "Dune", "ProductionYear": 2021}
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
                        {"Id": "jf-3", "Name": "Interstellar", "ProductionYear": 2014}
                      ]
                    }
                    """.trimIndent(),
                ),
            )

            val first = adapter.loadMoviesPage(filter = MediaFilter.ALL, cursor = null, pageSize = 2).getOrThrow()
            assertEquals(listOf("jf-1", "jf-2"), first.items.map { it.id })
            assertTrue(first.items.all { it.sourceKind == MediaSourceKind.JELLYFIN && it.serverIdentifier == "srv-jf-1" })
            assertEquals(3, first.totalCount)
            assertEquals("2", first.nextCursor)
            assertTrue(first.hasMore)

            val second = adapter.loadMoviesPage(filter = MediaFilter.ALL, cursor = first.nextCursor, pageSize = 2).getOrThrow()
            assertEquals(listOf("jf-3"), second.items.map { it.id })
            assertEquals(3, second.totalCount)
            assertNull(second.nextCursor)
            assertFalse(second.hasMore)
        }

    @Test
    fun `adapter loadMoviesPage rejects malformed non-null cursors with empty terminal page`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val env = createEnv(dispatcher)
            env.store.saveConnection(sampleConfig(env.store.deviceId()))
            val adapter = JellyfinSourceAdapter(env.repository, backgroundScope)

            val malformedCursors = listOf("", " ", "abc", "-1", "+5", " 0 ", "99999999999999999999")
            for (badCursor in malformedCursors) {
                val page = adapter.loadMoviesPage(cursor = badCursor, pageSize = 20).getOrThrow()
                assertEquals(
                    MoviePage(items = emptyList(), totalCount = null, nextCursor = null, hasMore = false),
                    page,
                )
            }
            assertEquals(0, server.requestCount)
        }

    @Test
    fun `adapter loadMoviesPage fails when disconnected and maps typed failure reasons`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val env = createEnv(dispatcher)
            val adapter = JellyfinSourceAdapter(env.repository, backgroundScope)

            assertTrue(adapter.loadMoviesPage().isFailure)

            env.store.saveConnection(sampleConfig(env.store.deviceId()))
            server.enqueue(MockResponse.Builder().code(401).build())
            val unauthorized = adapter.loadMoviesPage().exceptionOrNull() as? SourceLoadException
            assertEquals(SourceLoadFailureReason.Unauthorized, unauthorized?.reason)

            server.enqueue(MockResponse.Builder().code(503).build())
            val serverError = adapter.loadMoviesPage().exceptionOrNull() as? SourceLoadException
            assertEquals(SourceLoadFailureReason.Other, serverError?.reason)

            val lanEnv = createEnv(dispatcher, localNetworkAllowed = { false })
            lanEnv.store.saveConnection(
                sampleConfig(lanEnv.store.deviceId(), serverUrl = "http://192.168.1.50:8096"),
            )
            val lanAdapter = JellyfinSourceAdapter(lanEnv.repository, backgroundScope)
            val lanFailure = lanAdapter.loadMoviesPage().exceptionOrNull() as? SourceLoadException
            assertEquals(SourceLoadFailureReason.LocalNetworkRequired, lanFailure?.reason)
        }

    @Test
    fun `adapter loadMovies delegates to first page using DEFAULT_MOVIES_LIMIT`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val env = createEnv(dispatcher)
            env.store.saveConnection(sampleConfig(env.store.deviceId()))
            val adapter = JellyfinSourceAdapter(env.repository, backgroundScope)

            server.enqueue(jsonResponse("""{"TotalRecordCount":1,"Items":[{"Id":"jf-1","Name":"Arrival"}]}"""))

            val movies = adapter.loadMovies(MediaFilter.UNWATCHED, searchQuery = "Arr").getOrThrow()
            assertEquals(listOf("jf-1"), movies.map { it.id })
            val target = server.takeRequest().target
            assertTrue(target, target.contains("StartIndex=0"))
            assertTrue(target, target.contains("Limit=${JellyfinClient.DEFAULT_MOVIES_LIMIT}"))
            assertTrue(target, target.contains("IsPlayed=false"))
            assertTrue(target, target.contains("SearchTerm=Arr"))
        }

    @Test
    fun `adapter loadMoviesPage uses a single config snapshot so serverId matches the queried server`() =
        runTest {
            val env = createEnv(Dispatchers.IO, readTimeoutMs = 10_000)
            env.store.saveConnection(sampleConfig(env.store.deviceId(), serverId = "srv-first"))
            val adapter = JellyfinSourceAdapter(env.repository, backgroundScope)

            val requestStarted = CountDownLatch(1)
            val allowRespond = CountDownLatch(1)
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        requestStarted.countDown()
                        allowRespond.await(5, TimeUnit.SECONDS)
                        return jsonResponse("""{"TotalRecordCount":1,"Items":[{"Id":"jf-1","Name":"Arrival"}]}""")
                    }
                }

            try {
                val pageDeferred = async(Dispatchers.Default) { adapter.loadMoviesPage(filter = MediaFilter.ALL, pageSize = 10) }
                assertTrue(requestStarted.await(5, TimeUnit.SECONDS))
                env.store.saveConnection(sampleConfig(env.store.deviceId(), serverId = "srv-second"))
                allowRespond.countDown()

                val page = pageDeferred.await().getOrThrow()
                assertEquals("srv-first", page.items.single().serverIdentifier)
            } finally {
                allowRespond.countDown()
            }
        }

    private fun TestScope.createEnv(
        dispatcher: CoroutineDispatcher,
        localNetworkAllowed: () -> Boolean = { true },
        readTimeoutMs: Int = 2_000,
    ): TestEnv {
        val store = JellyfinStore(mapBackedPrefs().first, json)
        val client =
            JellyfinClient(
                json = json,
                appVersion = "1.0.0",
                localNetworkAllowed = localNetworkAllowed,
                connectTimeoutMs = 2_000,
                readTimeoutMs = readTimeoutMs,
            )
        val discovery =
            object : JellyfinDiscoveryGateway {
                override suspend fun discover(timeoutMs: Long): List<DiscoveredJellyfinServer> = emptyList()
            }
        val launcher = JellyfinLauncher(client, this, dispatcher)
        val artworkLoader =
            RemoteArtworkLoader(
                memoryCacheBytes = 4 * BYTES_PER_MB,
                io = dispatcher,
                diskCacheDir = { File(folder.root, "jf_paging_art") },
                decodeAsset = { _, _, _ -> null },
                decodeFile = { _, _, _ -> null },
            )
        val repository = JellyfinRepository(store, client, discovery, launcher, dispatcher, artworkLoader)
        return TestEnv(repository, store)
    }

    private fun sampleConfig(
        deviceId: String,
        serverUrl: String = baseUrl,
        serverId: String = "srv-jf-1",
    ): JellyfinServerConfig =
        JellyfinServerConfig(
            serverUrl = serverUrl,
            serverName = "Home Jellyfin",
            serverId = serverId,
            userId = "u-1",
            userName = "Alex",
            accessToken = "tok-jf-1",
            deviceId = deviceId,
        )

    private data class TestEnv(
        val repository: JellyfinRepository,
        val store: JellyfinStore,
    )

    private fun jsonResponse(body: String): MockResponse =
        MockResponse
            .Builder()
            .code(200)
            .addHeader("Content-Type", "application/json")
            .body(body)
            .build()
}
