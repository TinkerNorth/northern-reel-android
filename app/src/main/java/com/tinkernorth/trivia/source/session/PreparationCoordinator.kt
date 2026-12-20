// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.session

import android.content.Context
import android.util.Log
import com.tinkernorth.trivia.R
import com.tinkernorth.trivia.core.content.audioTrackDocumentOf
import com.tinkernorth.trivia.core.content.parsePack
import com.tinkernorth.trivia.core.content.themeDocumentOf
import com.tinkernorth.trivia.core.media.ImageHeader
import com.tinkernorth.trivia.core.media.SNIFF_BYTES
import com.tinkernorth.trivia.core.media.isWithinPixelLimits
import com.tinkernorth.trivia.core.media.sniffAudio
import com.tinkernorth.trivia.core.media.sniffFont
import com.tinkernorth.trivia.core.media.sniffImage
import com.tinkernorth.trivia.core.model.AudioTrack
import com.tinkernorth.trivia.core.model.Catalog
import com.tinkernorth.trivia.core.model.EmojiDto
import com.tinkernorth.trivia.core.model.FinishTheLineDto
import com.tinkernorth.trivia.core.model.MixedUpTitleDto
import com.tinkernorth.trivia.core.model.MultipleChoiceDto
import com.tinkernorth.trivia.core.model.MysteryStarDto
import com.tinkernorth.trivia.core.model.Pack
import com.tinkernorth.trivia.core.model.PackDto
import com.tinkernorth.trivia.core.model.PackEntry
import com.tinkernorth.trivia.core.model.ParseReport
import com.tinkernorth.trivia.core.model.Parsed
import com.tinkernorth.trivia.core.model.PortraitDto
import com.tinkernorth.trivia.core.model.PortraitMode
import com.tinkernorth.trivia.core.model.PortraitSources
import com.tinkernorth.trivia.core.model.Question
import com.tinkernorth.trivia.core.model.SlideSeconds
import com.tinkernorth.trivia.core.model.SlideTheme
import com.tinkernorth.trivia.core.model.TINKERNORTH_THEME_ID
import com.tinkernorth.trivia.core.model.TrueFalseDto
import com.tinkernorth.trivia.core.net.BYTES_PER_MB
import com.tinkernorth.trivia.core.net.DocumentGateway
import com.tinkernorth.trivia.core.net.DocumentValidator
import com.tinkernorth.trivia.core.net.FREE_SPACE_MARGIN_BYTES
import com.tinkernorth.trivia.core.net.MAX_AUDIO_PLAYLIST_TRACKS
import com.tinkernorth.trivia.core.net.MAX_CREDITS
import com.tinkernorth.trivia.core.net.MAX_DOCUMENT_BYTES
import com.tinkernorth.trivia.core.net.MAX_PACK_DOWNLOAD_BYTES
import com.tinkernorth.trivia.core.net.MAX_QUESTIONS
import com.tinkernorth.trivia.core.net.TriviaHttpClient
import com.tinkernorth.trivia.core.net.isEchoableEtag
import com.tinkernorth.trivia.core.portrait.PictureFacts
import com.tinkernorth.trivia.core.portrait.PortraitAvailability
import com.tinkernorth.trivia.core.portrait.PortraitPlan
import com.tinkernorth.trivia.core.portrait.portraitPlanFor
import com.tinkernorth.trivia.core.session.ASSETS_FILE
import com.tinkernorth.trivia.core.session.DegradeReport
import com.tinkernorth.trivia.core.session.DownloadBudget
import com.tinkernorth.trivia.core.session.LoadedSession
import com.tinkernorth.trivia.core.session.MediaFile
import com.tinkernorth.trivia.core.session.MediaKind
import com.tinkernorth.trivia.core.session.MediaOutcome
import com.tinkernorth.trivia.core.session.PACK_FILE
import com.tinkernorth.trivia.core.session.SessionAssets
import com.tinkernorth.trivia.core.session.StoredPortrait
import com.tinkernorth.trivia.core.session.degradeReportOf
import com.tinkernorth.trivia.core.session.emojiWithoutPictures
import com.tinkernorth.trivia.core.session.encodeSessionAssets
import com.tinkernorth.trivia.core.session.keptSessionOf
import com.tinkernorth.trivia.core.session.mediaOf
import com.tinkernorth.trivia.core.session.packMusicPlaylistFor
import com.tinkernorth.trivia.core.session.packThemeFor
import com.tinkernorth.trivia.core.session.preparationEstimateBytes
import com.tinkernorth.trivia.core.session.sha256Hex
import com.tinkernorth.trivia.core.slideshow.FeaturedMovieInfo
import com.tinkernorth.trivia.core.slideshow.MovieSlides
import com.tinkernorth.trivia.core.slideshow.SessionMetadata
import com.tinkernorth.trivia.core.slideshow.Slide
import com.tinkernorth.trivia.core.slideshow.SlideThemeChoice
import com.tinkernorth.trivia.core.slideshow.questionDurationsOf
import com.tinkernorth.trivia.core.slideshow.timelineFor
import com.tinkernorth.trivia.di.AllowCleartext
import com.tinkernorth.trivia.di.IoDispatcher
import com.tinkernorth.trivia.source.catalog.BundledPack
import com.tinkernorth.trivia.source.media.canPlayMedia
import com.tinkernorth.trivia.source.portrait.PortraitFolder
import com.tinkernorth.trivia.source.portrait.PortraitMaker
import com.tinkernorth.trivia.source.system.hasLocalNetworkPermission
import com.tinkernorth.trivia.source.system.needsLocalNetworkPermission
import com.tinkernorth.trivia.source.theme.readBundledTheme
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/** Request for preparing one or more trivia packs as a timed or untimed Movie Night session. */
data class MovieNightPreparationRequest(
    val entries: List<PackEntry>,
    val catalog: Catalog,
    val themeChoice: SlideThemeChoice = SlideThemeChoice.PackDefault,
    val secondsPerSlide: Int? = null,
    val movieStartsAtMs: Long? = null,
    val featuredMovie: FeaturedMovieInfo? = null,
)

/**
 * What preparation needs from the device besides the network and the disk, passed as one: whether plain
 * HTTP and the local network may be reached, the app's own themes, and how a new session is named and
 * dated (the date is for display only).
 */
internal class PreparationEnvironment(
    val allowCleartext: Boolean,
    val localNetworkAllowed: () -> Boolean,
    val builtInTheme: (String) -> SlideTheme?,
    val canPlay: (File, MediaKind) -> Boolean,
    val newSessionId: () -> String = { UUID.randomUUID().toString() },
    val wallClockMs: () -> Long = System::currentTimeMillis,
    val bundledPack: () -> ByteArray = { error("No bundled pack resource") },
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        json: Json,
        @AllowCleartext allowCleartext: Boolean,
    ) : this(
        allowCleartext = allowCleartext,
        localNetworkAllowed = { hasLocalNetworkPermission(context) },
        builtInTheme = { id -> readBundledTheme(id, json, context.resources::openRawResource) },
        canPlay = ::canPlayMedia,
        bundledPack = { context.resources.openRawResource(R.raw.movie_night_mix).use { it.readBytes() } },
    )
}

/**
 * Prepares a pack for offline play (docs/api.md has the rules): fetches and reads the pack, chooses its
 * theme and music, makes sure the device has room, downloads every file it uses three at a time into a
 * new session folder, keeps those whose first bytes are what their use needs, makes each mystery star's
 * portrait (PortraitMaker: its silhouette's mask, or a cut-out on the device), checks whether emoji shown
 * as text can be drawn, and writes assets.json. A file that fails only degrades its slide; the pack
 * itself failing is the only hard error. Cancellable between any two steps: a preparation that is
 * cancelled or fails deletes its own folder and touches no other. Its progress lives here, so a screen
 * made again shows it at once.
 */
@Singleton
class PreparationCoordinator
    @Inject
    internal constructor(
        private val documents: DocumentGateway,
        private val client: TriviaHttpClient,
        private val files: SessionFilesGateway,
        private val portraits: PortraitMaker,
        private val glyphs: GlyphChecker,
        private val json: Json,
        @IoDispatcher private val io: CoroutineDispatcher,
        private val environment: PreparationEnvironment,
        private val savedPacks: SavedPackStore,
    ) {
        private val lifetime = Mutex()
        private val progressState = MutableStateFlow(PreparationProgress())
        val progress: StateFlow<PreparationProgress> = progressState.asStateFlow()

        /** Prepares [request]'s pack into a new session folder, or says why the pack cannot be played. */
        suspend fun prepare(request: PreparationRequest): PreparationResult = lifetime.withLock { prepareExclusively(request) }

        /**
         * Prepares one or more packs for a timed Movie Night session. A single pack prepares through
         * the standard path with [MovieNightPreparationRequest.featuredMovie] attached; multiple packs
         * are prepared and merged into one shared session folder with collision-free question IDs.
         */
        suspend fun prepareMovieNight(request: MovieNightPreparationRequest): PreparationResult =
            lifetime.withLock { prepareMovieNightExclusively(request) }

        private suspend fun prepareMovieNightExclusively(request: MovieNightPreparationRequest): PreparationResult {
            val entries = request.entries.ifEmpty { listOf(BundledPack.entry) }
            if (entries.size == 1) {
                val single =
                    PreparationRequest(
                        entry = entries.single(),
                        catalog = request.catalog,
                        themeChoice = request.themeChoice,
                        secondsPerSlide = request.secondsPerSlide,
                        movieStartsAtMs = request.movieStartsAtMs,
                    )
                return when (val result = prepareExclusively(single)) {
                    is PreparationResult.Failed -> result
                    is PreparationResult.Prepared ->
                        PreparationResult.Prepared(MultiPackMerger.withFeaturedMovie(result.session, request.featuredMovie))
                }
            }
            return handOverPreparedFolder(io, files::delete) {
                progressState.value = PreparationProgress(PreparationStage.FetchingPack)
                var prepared = false
                val tempSessions = mutableListOf<LoadedSession>()
                try {
                    val result = prepareAndMergeMovieNight(request, entries, tempSessions)
                    prepared = result is PreparationResult.Prepared
                    Log.i(TAG, "movie night preparation: ${result.summary()}")
                    result
                } finally {
                    tempSessions.forEach { files.delete(it.metadata.sessionId) }
                    if (!prepared) progressState.value = PreparationProgress()
                }
            }
        }

        private suspend fun prepareAndMergeMovieNight(
            request: MovieNightPreparationRequest,
            entries: List<PackEntry>,
            tempSessions: MutableList<LoadedSession>,
        ): PreparationResult {
            var firstFailure: PreparationFailure? = null
            for (entry in entries) {
                currentCoroutineContext().ensureActive()
                val subRequest =
                    PreparationRequest(
                        entry = entry,
                        catalog = request.catalog,
                        themeChoice = request.themeChoice,
                        secondsPerSlide = request.secondsPerSlide,
                        movieStartsAtMs = null,
                    )
                when (val subResult = prepareFromSource(subRequest)) {
                    is PreparationResult.Prepared -> tempSessions += subResult.session.session
                    is PreparationResult.Failed -> {
                        if (firstFailure == null) firstFailure = subResult.failure
                        Log.w(TAG, "Movie Night pack ${entry.id} skipped: ${subResult.failure}")
                    }
                }
            }
            if (tempSessions.isEmpty()) {
                return PreparationResult.Failed(firstFailure ?: PreparationFailure.UnexpectedResponse)
            }
            if (tempSessions.size == 1) {
                val solo = tempSessions.removeAt(0)
                val updated =
                    solo.copy(
                        metadata =
                            solo.metadata.copy(
                                movieStartsAtMs = request.movieStartsAtMs,
                                featuredMovie = request.featuredMovie,
                            ),
                    )
                val slides =
                    slidesForMovieNight(
                        pack = updated.pack,
                        secondsPerSlide = request.secondsPerSlide,
                        sessionId = updated.metadata.sessionId,
                        movieStartsAtMs = request.movieStartsAtMs,
                    )
                progressState.value = PreparationProgress(PreparationStage.Done, summary = updated.assets.report)
                return PreparationResult.Prepared(PreparedSession(updated, slides))
            }
            return mergeMovieNightSessions(request, tempSessions)
        }

        private fun mergeMovieNightSessions(
            request: MovieNightPreparationRequest,
            sources: List<LoadedSession>,
        ): PreparationResult {
            val mergedId = environment.newSessionId()
            var handedOver = false
            try {
                progressState.value = PreparationProgress(PreparationStage.Finishing)
                val mergedFolder = files.create(mergedId)
                val built = buildMergedSession(mergedId, mergedFolder, request, sources)
                val (storedPack, packBytes) = MultiPackMerger.encodeMergedPack(built.pack, json)
                requireSpace(packBytes.size.toLong())
                files.write(mergedId, PACK_FILE, packBytes)
                val assetsBytes = encodeSessionAssets(built.assets, json)
                requireSpace(assetsBytes.size.toLong())
                files.write(mergedId, ASSETS_FILE, assetsBytes)
                val metadata =
                    SessionMetadata(
                        sessionId = mergedId,
                        packId = MultiPackMerger.combinedPackId(sources),
                        packTitle = built.title,
                        packVersionHash = sha256Hex(packBytes),
                        createdAtMs = environment.wallClockMs(),
                        themeChoice = request.themeChoice.storageValue,
                        movieStartsAtMs = request.movieStartsAtMs,
                        featuredMovie = request.featuredMovie,
                    )
                val loaded =
                    LoadedSession(
                        metadata = metadata,
                        pack = storedPack,
                        packTheme = built.theme,
                        music = built.musicTracks.firstOrNull(),
                        assets = built.assets,
                        folder = mergedFolder,
                        musicPlaylist = built.musicTracks,
                    )
                val slides =
                    slidesForMovieNight(
                        pack = storedPack,
                        secondsPerSlide = request.secondsPerSlide,
                        sessionId = mergedId,
                        movieStartsAtMs = request.movieStartsAtMs,
                    )
                progressState.value = PreparationProgress(PreparationStage.Done, summary = built.assets.report)
                handedOver = true
                return PreparationResult.Prepared(PreparedSession(loaded, slides))
            } catch (e: SpaceNeeded) {
                return PreparationResult.Failed(PreparationFailure.NotEnoughSpace(e.bytes + FREE_SPACE_MARGIN_BYTES))
            } catch (e: IOException) {
                Log.w(TAG, "merged movie night session could not be written", e)
                return PreparationResult.Failed(PreparationFailure.StorageFailed)
            } finally {
                if (!handedOver) files.delete(mergedId)
            }
        }

        private fun buildMergedSession(
            mergedId: String,
            mergedFolder: File,
            request: MovieNightPreparationRequest,
            sources: List<LoadedSession>,
        ): MergedSessionBuild {
            val primary = sources.first()
            val combinedTitle = combinedPackTitle(sources.map { it.metadata.packTitle })
            val baseSeconds = primary.pack.seconds
            val themeSource = sources.firstOrNull { it.packTheme.id != TINKERNORTH_THEME_ID } ?: primary
            val chosenTheme = themeSource.packTheme
            val chosenMusicTracks =
                sources
                    .flatMap(LoadedSession::musicPlaylist)
                    .distinctBy(AudioTrack::url)
                    .take(MAX_AUDIO_PLAYLIST_TRACKS)
            val chosenMusic = chosenMusicTracks.firstOrNull()
            val mergedQuestions = mutableListOf<Question>()
            val usedQuestionIds = mutableSetOf<String>()
            val mergedFiles = linkedMapOf<String, String>()
            val mergedPortraits = linkedMapOf<String, StoredPortrait>()
            val mergedEmojiWithoutGlyphs = mutableListOf<String>()
            val mergedCredits = mutableListOf<String>()
            val idMaps = List(sources.size) { mutableMapOf<String, String>() }
            val maxQuestionsInAnySource = sources.maxOfOrNull { it.pack.questions.size } ?: 0

            for (questionIndex in 0 until maxQuestionsInAnySource) {
                sources.forEachIndexed { packIndex, sub ->
                    val question = sub.pack.questions.getOrNull(questionIndex)
                    if (question != null && mergedQuestions.size < MAX_QUESTIONS) {
                        val newId = MultiPackMerger.prefixedQuestionId(packIndex, question.id, questionIndex, usedQuestionIds)
                        idMaps[packIndex][question.id] = newId
                        mergedQuestions += MultiPackMerger.rewriteQuestionForMerge(question, newId, sub.pack.seconds, baseSeconds)
                    }
                }
            }
            sources.forEachIndexed { packIndex, sub ->
                MultiPackMerger.copyMediaFiles(sub, mergedFolder, mergedFiles)
                val idMap = idMaps[packIndex]
                MultiPackMerger.copyPortraits(sub, idMap, mergedFolder, mergedPortraits)
                sub.assets.emojiWithoutGlyphs.mapNotNullTo(mergedEmojiWithoutGlyphs) { idMap[it] }
                sub.pack.credits.forEach { credit ->
                    if (credit !in mergedCredits && mergedCredits.size < MAX_CREDITS) mergedCredits += credit
                }
            }
            val mergedPack =
                Pack(
                    id = MERGED_PACK_ID,
                    title = combinedTitle,
                    seconds = baseSeconds,
                    theme = chosenTheme.id,
                    audio = chosenMusic?.id,
                    credits = mergedCredits,
                    questions = mergedQuestions,
                    audioPlaylist = chosenMusicTracks.map(AudioTrack::id),
                )
            val report =
                DegradeReport(
                    unknownTypeQuestions = sources.sumOf { it.assets.report.unknownTypeQuestions },
                    unreadableQuestions = sources.sumOf { it.assets.report.unreadableQuestions },
                    failedPictures = sources.sumOf { it.assets.report.failedPictures },
                    musicFailed = chosenMusic == null && primary.assets.report.musicFailed,
                    fontsFailed = themeSource.assets.report.fontsFailed,
                    emojiWithoutGlyphs = mergedEmojiWithoutGlyphs.size,
                    portraitsNotCutOut = sources.sumOf { it.assets.report.portraitsNotCutOut },
                )
            val packUrl =
                sources.firstNotNullOfOrNull { it.assets.packUrl.takeUnless { url -> url.startsWith("asset:") } }
                    ?: primary.assets.packUrl
            val assets =
                SessionAssets(
                    packUrl = packUrl,
                    theme = themeDocumentOf(chosenTheme),
                    music = chosenMusic?.let(::audioTrackDocumentOf),
                    musicPlaylist = chosenMusicTracks.map(::audioTrackDocumentOf),
                    files = mergedFiles,
                    portraits = mergedPortraits,
                    emojiWithoutGlyphs = mergedEmojiWithoutGlyphs,
                    report = report,
                )
            Log.d(TAG, "merged ${sources.size} packs into $mergedId (${mergedQuestions.size} questions, theme=${request.themeChoice})")
            return MergedSessionBuild(combinedTitle, mergedPack, chosenTheme, chosenMusicTracks, assets)
        }

        private suspend fun prepareExclusively(request: PreparationRequest): PreparationResult =
            handOverPreparedFolder(io, files::delete) {
                progressState.value = PreparationProgress(PreparationStage.FetchingPack)
                var prepared = false
                try {
                    val result = prepareFromSource(request)
                    prepared = result is PreparationResult.Prepared
                    Log.i(TAG, "preparation: ${result.summary()}")
                    result
                } finally {
                    // A preparation that did not get as far as a session, cancelled ones included, leaves
                    // nothing to show.
                    if (!prepared) progressState.value = PreparationProgress()
                }
            }

        private suspend fun prepareFromSource(request: PreparationRequest): PreparationResult {
            if (request.entry.url == BundledPack.entry.url) {
                val builtIn = readPack(environment.bundledPack(), BundledPack.entry.url, null)
                return prepareOrFail(request, builtIn)
            }
            val key = request.catalog.sourceUrl?.let { SavedPackStore.key(it, request.entry) }
            val saved = key?.let { savedPacks.find(it) }
            if (saved != null && canUseImmediately(request, saved)) {
                restoreSaved(request, saved, requireCurrentLook = !request.catalog.fromDisk)?.let { return it }
            }
            val validator =
                saved
                    ?.etag
                    ?.takeIf { saved.quality == SavedPackQuality.Prepared && saved.updated == request.entry.updated }
                    ?.let { DocumentValidator(saved.finalUrl, it) }
            val fetched = fetchPack(request.entry, validator)
            if (fetched is PackFetch.Unchanged || fetched is PackFetch.Failed) {
                val requireCurrentLook = fetched is PackFetch.Unchanged && !request.catalog.fromDisk
                saved?.let { restoreSaved(request, it, requireCurrentLook = requireCurrentLook) }?.let { restored ->
                    if (fetched is PackFetch.Unchanged && restored is PreparationResult.Prepared) {
                        rememberPrepared(request, restored.session, fetched.etag ?: saved.etag)
                    }
                    return restored
                }
            }
            // A 304 without a readable payload is retried unconditionally, as with the catalogue.
            return prepareOrFail(request, if (fetched is PackFetch.Unchanged) fetchPack(request.entry, null) else fetched, saved)
        }

        private fun canUseImmediately(
            request: PreparationRequest,
            saved: SavedPack,
        ): Boolean =
            request.catalog.fromDisk ||
                (
                    saved.quality == SavedPackQuality.Prepared &&
                        saved.updated == request.entry.updated &&
                        environment.wallClockMs() - saved.checkedAt in 0 until FRESH_PACK_MS
                )

        private suspend fun prepareOrFail(
            request: PreparationRequest,
            pack: PackFetch,
            saved: SavedPack? = null,
        ): PreparationResult =
            when (pack) {
                is PackFetch.Fetched -> prepareFetched(request, pack, saved)
                is PackFetch.Failed -> PreparationResult.Failed(pack.failure)
                is PackFetch.Unchanged -> PreparationResult.Failed(PreparationFailure.UnexpectedResponse)
            }

        private fun restoreSaved(
            request: PreparationRequest,
            info: SavedPack,
            requireCurrentLook: Boolean = false,
        ): PreparationResult? {
            val id = environment.newSessionId()
            var keep = false
            return try {
                val folder = files.create(id)
                if (!savedPacks.restore(info, folder)) return null
                val metadata =
                    SessionMetadata(
                        id,
                        request.entry.id,
                        info.title,
                        info.hash,
                        environment.wallClockMs(),
                        request.themeChoice.storageValue,
                        movieStartsAtMs = request.movieStartsAtMs,
                    )
                val restored =
                    keptSessionOf(
                        metadata,
                        files.read(id, PACK_FILE),
                        files.read(id, ASSETS_FILE),
                        folder,
                        json,
                        environment.allowCleartext,
                    )
                if (restored == null) {
                    savedPacks.forget(info)
                    return null
                }
                if (requireCurrentLook && !matchesCatalogLook(restored, request)) {
                    return null
                }
                progressState.value = PreparationProgress(PreparationStage.Done, summary = restored.assets.report)
                keep = true
                PreparationResult.Prepared(preparedSession(restored, request))
            } catch (e: IOException) {
                Log.w(TAG, "Saved show could not be prepared", e)
                PreparationResult.Failed(PreparationFailure.StorageFailed)
            } finally {
                if (!keep) files.delete(id)
            }
        }

        private fun matchesCatalogLook(
            restored: LoadedSession,
            request: PreparationRequest,
        ): Boolean {
            val expectedTheme = packThemeFor(restored.pack, request.entry, request.catalog, environment.builtInTheme)
            val expectedPlaylist = packMusicPlaylistFor(restored.pack, request.entry, request.catalog).map(::audioTrackDocumentOf)
            val storedPlaylist = restored.assets.musicPlaylist.ifEmpty { listOfNotNull(restored.assets.music) }
            return themeDocumentOf(expectedTheme) == restored.assets.theme &&
                expectedPlaylist == storedPlaylist
        }

        private suspend fun fetchPack(
            entry: PackEntry,
            validator: DocumentValidator?,
        ): PackFetch {
            if (needsLocalNetworkPermission(entry.url) && !environment.localNetworkAllowed()) {
                return PackFetch.Failed(PreparationFailure.LocalNetworkPermissionNeeded)
            }
            val reply = documents.fetch(entry.url, validator)
            val failure = reply.failure
            val bytes = reply.bytes
            return when {
                reply.notModified -> PackFetch.Unchanged(reply.etag?.takeIf(::isEchoableEtag))
                failure != null -> PackFetch.Failed(failureOf(failure))
                bytes == null -> PackFetch.Failed(PreparationFailure.UnexpectedResponse)
                else -> readPack(bytes, reply.finalUrl, reply.etag?.takeIf(::isEchoableEtag))
            }
        }

        private fun readPack(
            bytes: ByteArray,
            finalUrl: String,
            etag: String?,
        ): PackFetch =
            when (val parsed = parsePack(bytes, finalUrl, json, environment.allowCleartext)) {
                is Parsed.Rejected -> PackFetch.Failed(failureOf(parsed))
                is Parsed.Ok -> PackFetch.Fetched(bytes, finalUrl, parsed.model, parsed.report, etag)
            }

        private suspend fun prepareFetched(
            request: PreparationRequest,
            fetched: PackFetch.Fetched,
            saved: SavedPack?,
        ): PreparationResult {
            val packTheme = packThemeFor(fetched.pack, request.entry, request.catalog, environment.builtInTheme)
            val musicTracks = packMusicPlaylistFor(fetched.pack, request.entry, request.catalog)
            val media = mediaOf(fetched.pack, packTheme, musicTracks)
            val progressive = request.movieStartsAtMs != null && media.isNotEmpty()
            val estimate = preparationEstimateBytes(fetched.bytes.size.toLong(), if (progressive) emptyList() else media)
            if (!files.hasRoomFor(estimate)) {
                return PreparationResult.Failed(PreparationFailure.NotEnoughSpace(estimate + FREE_SPACE_MARGIN_BYTES))
            }
            val sessionId = environment.newSessionId()
            var handedOver = false
            try {
                files.create(sessionId)
                files.write(sessionId, PACK_FILE, fetched.bytes)
                val previouslyKept = reuseMedia(saved, fetched, media, files.folderOf(sessionId))
                val choices = Choices(packTheme, musicTracks, media, previouslyKept)
                val session =
                    if (progressive) {
                        questionsFirst(sessionId, request, fetched, choices)
                    } else {
                        fill(sessionId, request, fetched, choices).also { rememberFinished(request, it, fetched.etag) }
                    }
                handedOver = true
                return PreparationResult.Prepared(session)
            } catch (e: SpaceNeeded) {
                return PreparationResult.Failed(PreparationFailure.NotEnoughSpace(e.bytes + FREE_SPACE_MARGIN_BYTES))
            } catch (e: IOException) {
                Log.w(TAG, "session files could not be written", e)
                return PreparationResult.Failed(PreparationFailure.StorageFailed)
            } finally {
                portraits.release()
                if (!handedOver) files.delete(sessionId)
            }
        }

        private fun reuseMedia(
            saved: SavedPack?,
            fetched: PackFetch.Fetched,
            media: List<MediaFile>,
            folder: File,
        ): Map<String, MediaOutcome.Kept> {
            if (saved == null || saved.finalUrl != fetched.finalUrl || saved.hash != sha256Hex(fetched.bytes)) return emptyMap()
            val uses = media.groupBy(MediaFile::url)
            val linked = savedPacks.restoreMedia(saved, uses.keys, folder)
            return linked
                .mapNotNull { (url, name) ->
                    val file = File(folder, name)
                    val received = recognised(uses.getValue(url), file)
                    if (received != null && received.extension == file.extension) {
                        url to MediaOutcome.Kept(name, received.image)
                    } else {
                        file.delete()
                        null
                    }
                }.toMap()
        }

        /**
         * Publish usable questions first. Each completed asset manifest replaces its predecessor by rename,
         * so even process death during the optional downloads leaves the provisional session resumable.
         */
        private fun questionsFirst(
            sessionId: String,
            request: PreparationRequest,
            fetched: PackFetch.Fetched,
            choices: Choices,
        ): PreparedSession {
            val initial = finish(sessionId, request, fetched, choices, choices.kept, MadePortraits(emptyMap(), 0))
            rememberQuestions(request, initial, fetched.etag)
            return initial.copy(loadMedia = {
                withContext(io) {
                    lifetime.withLock {
                        try {
                            val cutoff = checkNotNull(request.movieStartsAtMs)
                            if (environment.wallClockMs() >= cutoff) return@withLock initial
                            requireSpace(preparationEstimateBytes(0, choices.media.filterNot { it.url in choices.kept }))
                            val full = fill(sessionId, request, fetched, choices)
                            currentCoroutineContext().ensureActive()
                            if (environment.wallClockMs() >= cutoff) return@withLock initial
                            rememberFinished(request, full, fetched.etag)
                            full.copy(session = full.session.copy(metadata = initial.session.metadata))
                        } catch (e: IOException) {
                            Log.w(TAG, "Optional media could not be kept", e)
                            initial
                        } finally {
                            portraits.release()
                        }
                    }
                }
            })
        }

        private fun rememberFinished(
            request: PreparationRequest,
            prepared: PreparedSession,
            etag: String?,
        ) {
            // A server can disappear between the pack and its media. Try the missing media on the next live launch.
            val losses = prepared.session.assets.report
            if (losses.failedPictures > 0 || losses.musicFailed || losses.fontsFailed) {
                rememberQuestions(request, prepared, etag)
            } else {
                rememberPrepared(request, prepared, etag)
            }
        }

        private fun rememberPrepared(
            request: PreparationRequest,
            prepared: PreparedSession,
            etag: String?,
        ) {
            remember(request, prepared, etag, SavedPackQuality.Prepared)
        }

        private fun rememberQuestions(
            request: PreparationRequest,
            prepared: PreparedSession,
            etag: String?,
        ) {
            remember(request, prepared, etag, SavedPackQuality.Questions)
        }

        private fun remember(
            request: PreparationRequest,
            prepared: PreparedSession,
            etag: String?,
            quality: SavedPackQuality,
        ) {
            val origin = request.catalog.sourceUrl ?: return
            val session = prepared.session
            val info =
                SavedPack(
                    key = SavedPackStore.key(origin, request.entry),
                    catalogUrl = origin,
                    id = request.entry.id,
                    url = request.entry.url,
                    language = request.entry.language,
                    questionCount = session.pack.questions.size,
                    hash = session.metadata.packVersionHash,
                    finalUrl = session.assets.packUrl,
                    updated = request.entry.updated,
                    etag = etag,
                    title = session.metadata.packTitle,
                    checkedAt = environment.wallClockMs(),
                    quality = quality,
                )
            savedPacks.save(info, session.folder)
        }

        private suspend fun fill(
            sessionId: String,
            request: PreparationRequest,
            fetched: PackFetch.Fetched,
            choices: Choices,
        ): PreparedSession {
            val reusedBytes = choices.kept.values.sumOf { files.fileOf(sessionId, it.fileName).length() }
            val budget = DownloadBudget(MAX_PACK_DOWNLOAD_BYTES - fetched.bytes.size - reusedBytes)
            val pending = choices.media.filterNot { it.url in choices.kept }
            val outcomes = choices.kept + downloadAll(sessionId, pending, budget)
            val made = portraitsOf(sessionId, fetched.pack, outcomes, keptFiles(outcomes))
            return finish(sessionId, request, fetched, choices, outcomes, made)
        }

        private fun finish(
            sessionId: String,
            request: PreparationRequest,
            fetched: PackFetch.Fetched,
            choices: Choices,
            outcomes: Map<String, MediaOutcome>,
            made: MadePortraits,
        ): PreparedSession {
            val kept = keptFiles(outcomes)
            progressState.value = PreparationProgress(PreparationStage.Finishing)
            val textEmoji = emojiWithoutPictures(fetched.pack, kept.filterValues(MediaKind.Image::accepts).keys)
            val glyphless = textEmoji.filterNot { glyphs.canDraw(it.emoji) }.map(Question::id)
            val report = degradeReportOf(fetched.report, choices.media, outcomes, glyphless.size, made.notCutOut)
            // Keep every track that arrived in authored order; if none arrived, the bundled track plays.
            val keptMusic = choices.musicTracks.filter { kept[it.url]?.let(MediaKind.Audio::accepts) == true }
            val music = keptMusic.firstOrNull()
            val assets =
                SessionAssets(
                    packUrl = fetched.finalUrl,
                    theme = themeDocumentOf(choices.packTheme),
                    music = music?.let(::audioTrackDocumentOf),
                    musicPlaylist = keptMusic.map(::audioTrackDocumentOf),
                    files = kept,
                    portraits = made.portraits,
                    emojiWithoutGlyphs = glyphless,
                    report = report,
                )
            val encoded = encodeSessionAssets(assets, json)
            requireSpace(encoded.size.toLong())
            files.write(sessionId, ASSETS_FILE, encoded)
            progressState.value = PreparationProgress(PreparationStage.Done, summary = report)
            val session =
                LoadedSession(
                    metadata = metadataOf(sessionId, request, fetched),
                    pack = fetched.pack,
                    packTheme = choices.packTheme,
                    music = music,
                    assets = assets,
                    folder = files.folderOf(sessionId),
                    musicPlaylist = keptMusic,
                )
            return preparedSession(session, request)
        }

        private fun preparedSession(
            session: LoadedSession,
            request: PreparationRequest,
        ): PreparedSession {
            val slides =
                slidesForMovieNight(
                    pack = session.pack,
                    secondsPerSlide = request.secondsPerSlide,
                    sessionId = session.metadata.sessionId,
                    movieStartsAtMs = request.movieStartsAtMs,
                )
            return PreparedSession(session, slides)
        }

        private fun slidesForMovieNight(
            pack: Pack,
            secondsPerSlide: Int?,
            sessionId: String,
            movieStartsAtMs: Long?,
        ): List<Slide> {
            val durations = questionDurationsOf(pack)
            return if (movieStartsAtMs != null) {
                MovieSlides(durations, secondsPerSlide, sessionId)
            } else {
                timelineFor(durations, secondsPerSlide)
            }
        }

        private fun metadataOf(
            sessionId: String,
            request: PreparationRequest,
            fetched: PackFetch.Fetched,
        ): SessionMetadata =
            SessionMetadata(
                sessionId = sessionId,
                // The entry's id is the pack's for good; the title is the pack's own, else the entry's.
                packId = request.entry.id,
                packTitle = fetched.pack.title ?: request.entry.title,
                packVersionHash = sha256Hex(fetched.bytes),
                createdAtMs = environment.wallClockMs(),
                themeChoice = request.themeChoice.storageValue,
                movieStartsAtMs = request.movieStartsAtMs,
            )

        private suspend fun downloadAll(
            sessionId: String,
            media: List<MediaFile>,
            budget: DownloadBudget,
        ): Map<String, MediaOutcome> {
            val byUrl = media.groupBy(MediaFile::url)
            progressState.value = PreparationProgress(PreparationStage.Downloading, done = 0, total = byUrl.size)
            val permits = Semaphore(PARALLEL_DOWNLOADS)
            val finished = AtomicInteger()
            return coroutineScope {
                byUrl
                    .map { (url, uses) ->
                        async {
                            permits.withPermit {
                                ensureActive()
                                val outcome = fetchMedia(sessionId, uses, budget)
                                val count = finished.incrementAndGet()
                                progressState.update { it.copy(done = maxOf(it.done, count)) }
                                url to outcome
                            }
                        }
                    }.awaitAll()
                    .toMap()
            }
        }

        // The download is capped at what is left of the pack's 250 MB, and interrupted when the
        // preparation is cancelled; the platform then ends the request and the client deletes the
        // partial file.
        private suspend fun fetchMedia(
            sessionId: String,
            uses: List<MediaFile>,
            budget: DownloadBudget,
        ): MediaOutcome {
            val url = uses.first().url
            val cap = budget.reserve(uses.maxOf { it.kind.maxBytes })
            if (cap == 0L) {
                Log.w(TAG, "Media left out: the pack's 250 MB are used up")
                return MediaOutcome.Missing
            }
            var written = 0L
            try {
                val target = files.downloadTarget(sessionId, url)
                val reply = runInterruptible { client.download(url, target, cap) }
                if (reply.failure != null) return MediaOutcome.Missing
                val outcome = keep(sessionId, uses, target)
                if (outcome is MediaOutcome.Kept) written = reply.bytesWritten
                return outcome
            } finally {
                budget.settle(cap, written)
            }
        }

        private fun keep(
            sessionId: String,
            uses: List<MediaFile>,
            target: File,
        ): MediaOutcome {
            val url = uses.first().url
            val recognised = recognised(uses, target)
            if (recognised == null) {
                Log.w(TAG, "Unrecognised media file")
                files.discardDownload(sessionId, url)
                return MediaOutcome.Missing
            }
            return try {
                MediaOutcome.Kept(files.keepDownload(sessionId, url, recognised.extension), recognised.image)
            } catch (_: IOException) {
                Log.w(TAG, "Media could not be kept")
                files.discardDownload(sessionId, url)
                MediaOutcome.Missing
            }
        }

        private fun recognised(
            uses: List<MediaFile>,
            target: File,
        ): Recognised? {
            val length = target.length()
            val head = readHead(target, SNIFF_BYTES)
            return head?.let { header ->
                uses.firstNotNullOfOrNull { use ->
                    recognise(use.kind, header)?.takeIf {
                        length <= use.kind.maxBytes && environment.canPlay(target, use.kind)
                    }
                }
            }
        }

        // Every portrait follows the contract's order with the pictures that arrived. The step counts the
        // portraits that need a mask or a cut-out; a placeholder needs neither.
        private suspend fun portraitsOf(
            sessionId: String,
            pack: Pack,
            outcomes: Map<String, MediaOutcome>,
            kept: Map<String, String>,
        ): MadePortraits {
            val stars = pack.questions.filterIsInstance<Question.MysteryStar>().map { star -> star to availabilityOf(star, outcomes) }
            val toMake = stars.filter { (star, arrived) -> portraitPlanFor(star.portrait, arrived) !is PortraitPlan.Placeholder }
            if (toMake.isNotEmpty()) progressState.value = PreparationProgress(PreparationStage.CuttingOut, done = 0, total = toMake.size)
            val folder = PortraitFolder(kept) { name -> files.fileOf(sessionId, name) }
            val counted = toMake.map { (star, _) -> star.id }.toSet()
            var done = 0
            val bySource = mutableMapOf<PortraitSources, StoredPortrait>()
            val made =
                stars.associate { (star, arrived) ->
                    val key = star.portrait.copy(credit = null)
                    val portrait =
                        bySource.getOrPut(key) {
                            if (star.id in counted) requireSpace(MAX_PORTRAIT_OUTPUT_BYTES)
                            portraits.portraitOf(star, arrived, folder)
                        }
                    if (star.id in counted) {
                        done += 1
                        progressState.update { it.copy(done = done) }
                    }
                    star.id to portrait
                }
            // An original that arrived puts cutting it out on the device ahead of the placeholder, so a star
            // left on the placeholder with its original is one the device could not cut out.
            val notCutOut = stars.count { (star, arrived) -> arrived.original != null && made[star.id]?.mode == PortraitMode.Placeholder }
            return MadePortraits(made, notCutOut)
        }

        private fun requireSpace(bytes: Long) {
            if (!files.hasRoomFor(bytes)) throw SpaceNeeded(bytes)
        }

        private class SpaceNeeded(
            val bytes: Long,
        ) : IOException()

        // Each mystery star's portrait by question id, and how many of them the device could not cut out.
        private class MadePortraits(
            val portraits: Map<String, StoredPortrait>,
            val notCutOut: Int,
        )

        // The theme, music and files preparation chose for a pack, before any of them is fetched.
        private class Choices(
            val packTheme: SlideTheme,
            val musicTracks: List<AudioTrack>,
            val media: List<MediaFile>,
            val kept: Map<String, MediaOutcome.Kept>,
        )

        private sealed interface PackFetch {
            class Fetched(
                val bytes: ByteArray,
                val finalUrl: String,
                val pack: Pack,
                val report: ParseReport,
                val etag: String?,
            ) : PackFetch

            data class Unchanged(
                val etag: String?,
            ) : PackFetch

            class Failed(
                val failure: PreparationFailure,
            ) : PackFetch
        }
    }

// What a download's first bytes say it is, when that is what its use needs.
private fun keptFiles(outcomes: Map<String, MediaOutcome>): Map<String, String> =
    outcomes.mapNotNull { (url, outcome) -> (outcome as? MediaOutcome.Kept)?.let { url to it.fileName } }.toMap()

private class Recognised(
    val extension: String,
    val image: ImageHeader? = null,
)

private fun recognise(
    kind: MediaKind,
    head: ByteArray,
): Recognised? =
    when (kind) {
        MediaKind.Image ->
            sniffImage(head)
                ?.takeIf { isWithinPixelLimits(it.widthPx, it.heightPx) }
                ?.let { Recognised(it.format.extension, it) }
        MediaKind.Font -> sniffFont(head)?.let { Recognised(it.extension) }
        MediaKind.Audio -> sniffAudio(head)?.let { Recognised(it.extension) }
    }

private fun availabilityOf(
    star: Question.MysteryStar,
    outcomes: Map<String, MediaOutcome>,
): PortraitAvailability =
    PortraitAvailability(
        silhouette = factsOf(star.portrait.silhouette, outcomes),
        cutout = factsOf(star.portrait.cutout, outcomes),
        original = factsOf(star.portrait.original, outcomes),
    )

private fun factsOf(
    url: String?,
    outcomes: Map<String, MediaOutcome>,
): PictureFacts? {
    val image = (outcomes[url] as? MediaOutcome.Kept)?.image ?: return null
    return PictureFacts(image.widthPx, image.heightPx, image.hasAlpha)
}

private fun PreparationResult.summary(): String =
    when (this) {
        is PreparationResult.Prepared -> "${session.session.pack.questions.size} questions, ${session.session.assets.report}"
        is PreparationResult.Failed -> "failed ($failure)"
    }

private const val TAG = "PreparationCoordinator"
private const val FRESH_PACK_MS = 24L * 60 * 60 * 1000
private const val MERGED_PACK_ID = "movie-night"
private const val MAX_QUESTION_ID_LENGTH = 64
private const val MASK_SUFFIX = ".mask.png"
private const val CUTOUT_SUFFIX = ".cutout.png"

// Downloads at a time: enough to hide each request's latency, few enough for a TV's network and disk.
private const val PARALLEL_DOWNLOADS = 3

// Two 1024-pixel RGBA squares, including PNG scan lines, headers and deflate overhead.
private const val MAX_PORTRAIT_OUTPUT_BYTES = 10L * BYTES_PER_MB

private class MergedSessionBuild(
    val title: String,
    val pack: Pack,
    val theme: SlideTheme,
    val musicTracks: List<AudioTrack>,
    val assets: SessionAssets,
)

internal fun combinedPackTitle(titles: List<String>): String =
    when (titles.size) {
        0 -> ""
        1 -> titles.first()
        2 -> "${titles[0]} + ${titles[1]}"
        else -> "${titles.first()} + ${titles.size - 1} more"
    }

private object MultiPackMerger {
    fun withFeaturedMovie(
        prepared: PreparedSession,
        featuredMovie: FeaturedMovieInfo?,
    ): PreparedSession {
        if (featuredMovie == null) return prepared
        val updated = prepared.session.copy(metadata = prepared.session.metadata.copy(featuredMovie = featuredMovie))
        val wrappedLoader =
            prepared.loadMedia?.let { loader ->
                suspend {
                    val enhanced = loader()
                    val metadata = enhanced.session.metadata.copy(featuredMovie = featuredMovie)
                    enhanced.copy(session = enhanced.session.copy(metadata = metadata))
                }
            }
        return prepared.copy(session = updated, loadMedia = wrappedLoader)
    }

    fun combinedPackId(sources: List<LoadedSession>): String {
        val joined = sources.joinToString("+") { it.metadata.packId }
        return joined.take(MAX_QUESTION_ID_LENGTH)
    }

    fun prefixedQuestionId(
        packIndex: Int,
        rawId: String,
        questionIndex: Int,
        used: MutableSet<String>,
    ): String {
        val prefix = "${packIndex}_"
        val candidate = (prefix + rawId).take(MAX_QUESTION_ID_LENGTH)
        if (used.add(candidate)) return candidate
        val suffix = "_$questionIndex"
        val room = (MAX_QUESTION_ID_LENGTH - prefix.length - suffix.length).coerceAtLeast(0)
        val fallback = prefix + rawId.take(room) + suffix
        used.add(fallback)
        return fallback
    }

    fun rewriteQuestionForMerge(
        question: Question,
        newId: String,
        packSeconds: SlideSeconds,
        baseSeconds: SlideSeconds,
    ): Question {
        val common =
            question.common.copy(
                id = newId,
                questionSeconds = question.common.questionSeconds ?: packSeconds.question.takeIf { it != baseSeconds.question },
                answerSeconds = question.common.answerSeconds ?: packSeconds.answer.takeIf { it != baseSeconds.answer },
            )
        return when (question) {
            is Question.MultipleChoice -> question.copy(common = common)
            is Question.TrueFalse -> question.copy(common = common)
            is Question.FinishTheLine -> question.copy(common = common)
            is Question.MixedUpTitle -> question.copy(common = common)
            is Question.Emoji -> question.copy(common = common)
            is Question.MysteryStar -> question.copy(common = common)
        }
    }

    fun copyMediaFiles(
        source: LoadedSession,
        destination: File,
        mergedFiles: MutableMap<String, String>,
    ) {
        for ((url, fileName) in source.assets.files) {
            val srcFile = File(source.folder, fileName)
            if (!srcFile.isFile) continue
            val dstFile = File(destination, fileName)
            if (!dstFile.isFile) moveOrCopy(srcFile, dstFile)
            mergedFiles[url] = fileName
        }
    }

    fun copyPortraits(
        source: LoadedSession,
        idMap: Map<String, String>,
        destination: File,
        mergedPortraits: MutableMap<String, StoredPortrait>,
    ) {
        val mediaNames = source.assets.files.values
        for ((oldId, portrait) in source.assets.portraits) {
            val newId = idMap[oldId] ?: continue
            val newMask = portrait.mask?.let { copyPortraitAsset(source.folder, it, destination, "$newId$MASK_SUFFIX") }
            val newReveal =
                portrait.reveal?.let { revealName ->
                    if (revealName in mediaNames) {
                        revealName
                    } else {
                        copyPortraitAsset(source.folder, revealName, destination, "$newId$CUTOUT_SUFFIX")
                    }
                }
            mergedPortraits[newId] = StoredPortrait(portrait.mode, newMask, newReveal)
        }
    }

    private fun copyPortraitAsset(
        sourceFolder: File,
        sourceName: String,
        destinationFolder: File,
        targetName: String,
    ): String? {
        val srcFile = File(sourceFolder, sourceName)
        if (!srcFile.isFile) return null
        val dstFile = File(destinationFolder, targetName)
        if (!dstFile.isFile) moveOrCopy(srcFile, dstFile)
        return targetName
    }

    private fun moveOrCopy(
        source: File,
        target: File,
    ) {
        if (!source.renameTo(target)) {
            source.copyTo(target, overwrite = true)
        }
    }

    fun encodeMergedPack(
        pack: Pack,
        json: Json,
    ): Pair<Pack, ByteArray> {
        var questions = pack.questions
        while (true) {
            val currentPack = if (questions.size == pack.questions.size) pack else pack.copy(questions = questions)
            val dto =
                PackDto(
                    schemaVersion = 1,
                    id = currentPack.id,
                    title = currentPack.title,
                    questionSeconds = currentPack.seconds.question,
                    answerSeconds = currentPack.seconds.answer,
                    theme = currentPack.theme,
                    audio = currentPack.audio,
                    audioPlaylist = currentPack.audioPlaylist.takeIf { it.isNotEmpty() }?.map(::JsonPrimitive),
                    credits = currentPack.credits.map(::JsonPrimitive),
                    questions = questions.map { encodeQuestionDto(it, json) },
                )
            val bytes = json.encodeToString(PackDto.serializer(), dto).toByteArray()
            if (bytes.size <= MAX_DOCUMENT_BYTES || questions.size <= 1) return currentPack to bytes
            questions = questions.dropLast((questions.size / 4).coerceAtLeast(1))
        }
    }

    private fun encodeQuestionDto(
        question: Question,
        json: Json,
    ): JsonElement =
        when (question) {
            is Question.MultipleChoice -> json.encodeToJsonElement(MultipleChoiceDto.serializer(), multipleChoiceDtoOf(question))
            is Question.TrueFalse -> json.encodeToJsonElement(TrueFalseDto.serializer(), trueFalseDtoOf(question))
            is Question.FinishTheLine -> json.encodeToJsonElement(FinishTheLineDto.serializer(), finishTheLineDtoOf(question))
            is Question.MixedUpTitle -> json.encodeToJsonElement(MixedUpTitleDto.serializer(), mixedUpTitleDtoOf(question))
            is Question.Emoji -> json.encodeToJsonElement(EmojiDto.serializer(), emojiDtoOf(question))
            is Question.MysteryStar -> json.encodeToJsonElement(MysteryStarDto.serializer(), mysteryStarDtoOf(question))
        }

    private fun multipleChoiceDtoOf(q: Question.MultipleChoice): MultipleChoiceDto =
        MultipleChoiceDto(
            id = q.common.id,
            type = "multiple_choice",
            funFact = q.common.funFact,
            movie = q.common.movie,
            image = q.common.image,
            questionSeconds = q.common.questionSeconds,
            answerSeconds = q.common.answerSeconds,
            round = q.round.wireName,
            prompt = q.prompt,
            options = q.options,
            answer = q.answer,
        )

    private fun trueFalseDtoOf(q: Question.TrueFalse): TrueFalseDto =
        TrueFalseDto(
            id = q.common.id,
            type = "true_false",
            funFact = q.common.funFact,
            movie = q.common.movie,
            image = q.common.image,
            questionSeconds = q.common.questionSeconds,
            answerSeconds = q.common.answerSeconds,
            statement = q.statement,
            answer = q.answer,
        )

    private fun finishTheLineDtoOf(q: Question.FinishTheLine): FinishTheLineDto =
        FinishTheLineDto(
            id = q.common.id,
            type = "finish_the_line",
            funFact = q.common.funFact,
            movie = q.common.movie,
            image = q.common.image,
            questionSeconds = q.common.questionSeconds,
            answerSeconds = q.common.answerSeconds,
            line = q.line,
            answer = q.answer,
            fullLine = q.fullLine,
            speaker = q.speaker,
        )

    private fun mixedUpTitleDtoOf(q: Question.MixedUpTitle): MixedUpTitleDto =
        MixedUpTitleDto(
            id = q.common.id,
            type = "mixed_up_title",
            funFact = q.common.funFact,
            movie = q.common.movie,
            image = q.common.image,
            questionSeconds = q.common.questionSeconds,
            answerSeconds = q.common.answerSeconds,
            title = q.title,
            scrambled = q.scrambled,
            hint = q.hint,
        )

    private fun emojiDtoOf(q: Question.Emoji): EmojiDto =
        EmojiDto(
            id = q.common.id,
            type = "emoji",
            funFact = q.common.funFact,
            movie = q.common.movie,
            image = q.common.image,
            questionSeconds = q.common.questionSeconds,
            answerSeconds = q.common.answerSeconds,
            emoji = q.emoji,
            images = q.images.takeIf { it.isNotEmpty() }?.map(::JsonPrimitive),
            answer = q.answer,
        )

    private fun mysteryStarDtoOf(q: Question.MysteryStar): MysteryStarDto =
        MysteryStarDto(
            id = q.common.id,
            type = "mystery_star",
            funFact = q.common.funFact,
            movie = q.common.movie,
            image = q.common.image,
            questionSeconds = q.common.questionSeconds,
            answerSeconds = q.common.answerSeconds,
            name = q.name,
            clues = q.clues,
            reveal = q.reveal,
            portrait = portraitDtoOf(q.portrait),
        )

    private fun portraitDtoOf(portrait: PortraitSources): PortraitDto {
        val focusX = portrait.focus.x.toString()
        val focusY = portrait.focus.y.toString()
        return PortraitDto(
            silhouette = portrait.silhouette,
            cutout = portrait.cutout,
            original = portrait.original,
            credit = portrait.credit,
            focus =
                JsonObject(
                    mapOf(
                        "x" to JsonPrimitive(focusX.toDouble()),
                        "y" to JsonPrimitive(focusY.toDouble()),
                    ),
                ),
        )
    }
}

// withContext can discard an IO result if its caller is cancelled before resuming. Keep the
// folder owned here until the caller actually receives the result.
internal suspend fun handOverPreparedFolder(
    io: CoroutineDispatcher,
    discard: (String) -> Unit,
    prepare: suspend () -> PreparationResult,
): PreparationResult {
    var pending: String? = null
    try {
        return withContext(io) {
            prepare().also {
                pending =
                    (it as? PreparationResult.Prepared)
                        ?.session
                        ?.session
                        ?.metadata
                        ?.sessionId
            }
        }.also { pending = null }
    } finally {
        pending?.let { id -> withContext(NonCancellable + io) { discard(id) } }
    }
}
