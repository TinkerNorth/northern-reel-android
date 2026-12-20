// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.source.session

import android.util.Log
import com.tinkernorth.trivia.core.model.Catalog
import com.tinkernorth.trivia.core.model.PackEntry
import com.tinkernorth.trivia.core.model.SlideTheme
import com.tinkernorth.trivia.core.session.ASSETS_FILE
import com.tinkernorth.trivia.core.session.BUILT_IN_THEME_IDS
import com.tinkernorth.trivia.core.session.LoadedSession
import com.tinkernorth.trivia.core.session.PACK_FILE
import com.tinkernorth.trivia.core.session.SlidePicture
import com.tinkernorth.trivia.core.session.effectiveTheme
import com.tinkernorth.trivia.core.session.encodeSessionAssets
import com.tinkernorth.trivia.core.session.keptSessionOf
import com.tinkernorth.trivia.core.session.pictureFilesOf
import com.tinkernorth.trivia.core.slideshow.FeaturedMovieInfo
import com.tinkernorth.trivia.core.slideshow.MovieSlides
import com.tinkernorth.trivia.core.slideshow.MusicLevel
import com.tinkernorth.trivia.core.slideshow.SessionSnapshot
import com.tinkernorth.trivia.core.slideshow.SessionStatus
import com.tinkernorth.trivia.core.slideshow.Slide
import com.tinkernorth.trivia.core.slideshow.SlideThemeChoice
import com.tinkernorth.trivia.core.slideshow.SlideshowEffect
import com.tinkernorth.trivia.core.slideshow.SlideshowEvent
import com.tinkernorth.trivia.core.slideshow.SlideshowPhase
import com.tinkernorth.trivia.core.slideshow.SlideshowReduction
import com.tinkernorth.trivia.core.slideshow.SlideshowState
import com.tinkernorth.trivia.core.slideshow.finish
import com.tinkernorth.trivia.core.slideshow.fitMovieWindow
import com.tinkernorth.trivia.core.slideshow.musicVolume
import com.tinkernorth.trivia.core.slideshow.questionDurationsOf
import com.tinkernorth.trivia.core.slideshow.reduce
import com.tinkernorth.trivia.core.slideshow.timelineFor
import com.tinkernorth.trivia.source.catalog.BundledPack
import com.tinkernorth.trivia.source.media.BitmapLoader
import com.tinkernorth.trivia.source.music.MusicGateway
import com.tinkernorth.trivia.source.store.SessionStore
import com.tinkernorth.trivia.source.store.SlideshowPreferences
import com.tinkernorth.trivia.source.store.SlideshowPreferencesStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Runs the trivia session for the whole process, so turning the screen, a TV switching display modes or
 * the player screen coming back never stops or doubles the clock. It owns the slideshow machine's state
 * and runs its effects: the slide on screen, the snapshot in the session store, the music, the one tick
 * timer (a single delayed job per slide end, on the monotonic clock), decoding pictures ahead, and
 * deleting a session. It starts preparations and adopts what they make: a new session's READY snapshot
 * is written and made durable before the session it replaces is deleted, and a preparation cancelled or
 * failed leaves the old session as it was. A kept session is read back on demand, paused where it stood.
 * The Settings changes reach a live show: seconds per slide, the end behaviour, the music level and the
 * slide theme. Every command is safe from any thread.
 */
@Singleton
class SessionCoordinator internal constructor(
    private val store: SessionStore,
    private val files: SessionFilesGateway,
    private val prepare: suspend (PreparationRequest) -> PreparationResult,
    private val music: MusicGateway,
    private val prefetch: (File, List<SlidePicture>) -> Unit,
    private val preferences: StateFlow<SlideshowPreferences>,
    private val scope: CoroutineScope,
    private val environment: SessionEnvironment,
    private val prepareMulti: (suspend (MovieNightPreparationRequest) -> PreparationResult)? = null,
) {
    @Inject
    constructor(
        store: SessionStore,
        files: SessionFilesGateway,
        preparation: PreparationCoordinator,
        music: MusicGateway,
        bitmaps: BitmapLoader,
        preferences: SlideshowPreferencesStore,
        scope: CoroutineScope,
        environment: SessionEnvironment,
    ) : this(
        store,
        files,
        preparation::prepare,
        music,
        bitmaps::prefetch,
        preferences.state,
        scope,
        environment,
        preparation::prepareMovieNight,
    )

    private val lock = Any()
    private val uiState = MutableStateFlow(SessionUiModel())
    val state: StateFlow<SessionUiModel> = uiState.asStateFlow()

    // Everything below is guarded by lock.
    private var applied: SlideshowPreferences = preferences.value
    private var machine = SlideshowState(endBehaviour = applied.endBehaviour)
    private var loaded: LoadedSession? = null
    private var shownSlide: Int? = null
    private var tick: Job? = null
    private var deadline: Job? = null
    private var hostVisible = false
    private var playWhenVisible: ((Long) -> SlideshowEvent)? = null
    private var restoring = false
    private var afterRestore: ((Long) -> SlideshowEvent)? = null
    private var preparation: Job? = null
    private var mediaPreparation: Job? = null
    private var lastRequest: PendingRequest? = null
    private var failure: PreparationFailure? = null

    // The app's own themes, read once off the main thread; until then a session shows its pack's theme.
    @Volatile private var builtInThemes: Map<String, SlideTheme> = emptyMap()

    init {
        music.setFocusLossListener(::onFocusLost)
        music.setTrackFailureListener(::onTrackFailed)
        scope.launch(environment.io) { readBuiltInThemes() }
        scope.launch { preferences.collect(::onPreferences) }
    }

    /** Prepares [entry]'s pack from [catalog] as a new session; a session already there waits, paused, until it is ready. */
    fun start(
        entry: PackEntry,
        catalog: Catalog,
        movieStartsAtMs: Long? = null,
    ) {
        val settings = preferences.value
        val request = PreparationRequest(entry, catalog, settings.slideTheme, settings.secondsPerSlide, movieStartsAtMs)
        startPreparing(PendingRequest.Single(request))
    }

    /**
     * Prepares one or more trivia packs as a Movie Night session, running until [movieStartsAtMs]
     * when provided or playing through the full pack untimed when [movieStartsAtMs] is null, and
     * attaching optional [featuredMovie] metadata to the live session and persisted snapshot.
     */
    fun startMovieNight(
        entries: List<PackEntry>,
        catalog: Catalog?,
        movieStartsAtMs: Long? = null,
        featuredMovie: FeaturedMovieInfo? = null,
    ) {
        val settings = preferences.value
        val selected = entries.ifEmpty { listOf(BundledPack.entry) }
        val effectiveCatalog =
            catalog ?: if (selected.size == 1 && selected.single().url == BundledPack.entry.url) {
                BundledPack.catalog
            } else {
                Catalog(selected, emptyMap(), emptyMap(), defaultTheme = null, defaultAudio = null)
            }
        val pending =
            if (selected.size == 1) {
                PendingRequest.Single(
                    request =
                        PreparationRequest(
                            entry = selected.single(),
                            catalog = effectiveCatalog,
                            themeChoice = settings.slideTheme,
                            secondsPerSlide = settings.secondsPerSlide,
                            movieStartsAtMs = movieStartsAtMs,
                        ),
                    featuredMovie = featuredMovie,
                )
            } else {
                PendingRequest.Multi(
                    MovieNightPreparationRequest(
                        entries = selected,
                        catalog = effectiveCatalog,
                        themeChoice = settings.slideTheme,
                        secondsPerSlide = settings.secondsPerSlide,
                        movieStartsAtMs = movieStartsAtMs,
                        featuredMovie = featuredMovie,
                    ),
                )
            }
        startPreparing(pending)
    }

    /** Jumps immediately from active trivia (ready, playing, or paused) to [SessionPhase.Finished] for Pre-Movie Transition. */
    fun skipToMovieTime() {
        synchronized(lock) {
            if (loaded == null || machine.phase !in SKIPPABLE_PHASES) return
            val fadeMusic = machine.phase == SlideshowPhase.Playing
            deadline?.cancel()
            playWhenVisible = null
            applyLocked(finish(machine), fadeMusicStop = fadeMusic)
            publishLocked()
        }
    }

    fun retry() {
        synchronized(lock) { lastRequest }?.let(::startPreparing)
    }

    /** Abandons a preparation in progress, or its failure: its folder goes, and a session already there stays. */
    fun cancelPreparation() {
        synchronized(lock) {
            if (preparation == null && failure == null) return
            preparation?.cancel()
            preparation = null
            failure = null
            playWhenVisible = null
            scheduleDeadlineLocked()
            publishLocked()
        }
    }

    fun startPrepared() = dispatch(SlideshowEvent::Start)

    fun pause() = dispatch(SlideshowEvent::Pause)

    fun resume() = dispatchOrRestore(SlideshowEvent::Resume)

    fun next() = dispatch(SlideshowEvent::Next)

    fun previous() = dispatch(SlideshowEvent::Previous)

    fun startOver() = dispatchOrRestore(SlideshowEvent::StartOver)

    /** Another app or the assistant took the audio: the show pauses, as if the host had paused it. */
    fun onFocusLost() = dispatch(SlideshowEvent::FocusLost)

    /** A player opened after its movie started returns directly to the menu. */
    fun onHostStarted(): Boolean =
        synchronized(lock) {
            val kept = store.state.value
            val ended = kept?.movieStartsAtMs?.let { it <= environment.wallNowMs() || kept.status == SessionStatus.Finished } == true
            val expiredAway = !hostVisible && preparation == null && failure == null && ended
            hostVisible = true
            reconcileMovieTimeLocked()
            startIfVisibleLocked()
            publishLocked()
            expiredAway
        }

    /** Android adjusted the wall clock while the player was open. */
    fun onClockChanged() {
        synchronized(lock) {
            reconcileMovieTimeLocked()
            if (machine.phase == SlideshowPhase.Playing && machine.session?.movieStartsAtMs != null) {
                dispatchLocked(SlideshowEvent.DurationsChanged(machine.slides, environment.nowMs()))
            }
            publishLocked()
        }
    }

    /** The player screen went out of sight (Home, another app): the show pauses, and its exact place is saved. */
    fun onHostStopped() {
        synchronized(lock) {
            hostVisible = false
            afterRestore = null
            playWhenVisible = null
            dispatchLocked(SlideshowEvent.Pause(environment.nowMs()))
            publishLocked()
        }
    }

    /** Ends the trivia: the session, its snapshot and its folder go, and so does a preparation in progress. */
    fun stop() {
        synchronized(lock) {
            preparation?.cancel()
            preparation = null
            failure = null
            afterRestore = null
            playWhenVisible = null
            deadline?.cancel()
            if (loaded != null) dispatchLocked(SlideshowEvent.Stop) else forgetStoredLocked()
            publishLocked()
        }
    }

    /** Reads the kept session back, when there is one and none is on: it comes back paused where it stood. */
    fun restoreIfNeeded() = restore(then = null)

    // ── Commands into the machine ───────────────────────────────────────────

    private fun dispatch(event: (Long) -> SlideshowEvent) {
        synchronized(lock) {
            dispatchLocked(event(environment.nowMs()))
            publishLocked()
        }
    }

    // A command from the main menu may come before the kept session is read back: it is applied once it is.
    private fun dispatchOrRestore(event: (Long) -> SlideshowEvent) {
        synchronized(lock) {
            val snapshot = store.state.value
            val defer = !hostVisible && snapshot?.movieStartsAtMs != null
            if (defer) playWhenVisible = event
            if (loaded == null && snapshot != null) {
                restore(then = event.takeUnless { defer })
            } else if (!defer) {
                dispatchLocked(event(environment.nowMs()))
                publishLocked()
            }
        }
    }

    private fun dispatchLocked(event: SlideshowEvent) {
        if (event != SlideshowEvent.Stop && expireShowLocked()) return
        val reduction = reduce(machine, event)
        val movieTime = reduction.next.session?.movieStartsAtMs
        applyLocked(
            if (movieTime == null) reduction else reduction.fitMovieWindow(movieTime - environment.wallNowMs(), environment.nowMs()),
        )
    }

    private fun expireShowLocked(): Boolean {
        val movieTime = machine.session?.movieStartsAtMs ?: return false
        if (machine.phase == SlideshowPhase.Finished) return true
        if (movieTime > environment.wallNowMs()) return false
        val fadeMusic = machine.phase == SlideshowPhase.Playing
        applyLocked(finish(machine), fadeMusicStop = fadeMusic)
        return true
    }

    private fun applyLocked(
        reduction: SlideshowReduction,
        fadeMusicStop: Boolean = false,
    ) {
        machine = reduction.next
        reduction.effects.forEach { effect -> runLocked(effect, fadeMusicStop) }
    }

    private fun runLocked(
        effect: SlideshowEffect,
        fadeMusicStop: Boolean = false,
    ) {
        when (effect) {
            is SlideshowEffect.ShowSlide -> shownSlide = effect.index
            is SlideshowEffect.Persist -> store.write(effect.snapshot)
            SlideshowEffect.MusicPlay -> music.play()
            SlideshowEffect.MusicPause -> music.pause()
            SlideshowEffect.MusicRestart -> music.restart()
            SlideshowEffect.MusicStop -> if (fadeMusicStop) music.fadeOutAndStop() else music.stop()
            is SlideshowEffect.Prefetch -> prefetchLocked(effect.fromIndex)
            is SlideshowEffect.ScheduleTick -> scheduleTickLocked(effect.atMs)
            SlideshowEffect.CancelTick -> cancelTickLocked()
            SlideshowEffect.ShowEnd -> {
                mediaPreparation?.cancel()
                shownSlide = null
            }
            SlideshowEffect.DeleteSession -> deleteSessionLocked()
        }
    }

    // ── The tick ────────────────────────────────────────────────────────────

    private fun scheduleTickLocked(atMs: Long) {
        tick?.cancel()
        tick =
            scope.launch {
                delay((atMs - environment.nowMs()).coerceAtLeast(0))
                fireTick()
            }
    }

    private fun cancelTickLocked() {
        tick?.cancel()
        tick = null
    }

    private fun CoroutineScope.fireTick() {
        synchronized(lock) {
            // A tick cancelled or replaced while it waited for the lock no longer counts.
            if (!isActive) return
            dispatchLocked(SlideshowEvent.Tick(environment.nowMs()))
            publishLocked()
        }
    }

    private fun startIfVisibleLocked() {
        if (!hostVisible || preparation != null || failure != null || machine.session == null) return
        val event = playWhenVisible?.invoke(environment.nowMs()) ?: return
        playWhenVisible = null
        // Resume from the main menu also plays a freshly prepared show that the host left before it started.
        val start = event is SlideshowEvent.Resume && machine.phase == SlideshowPhase.Ready
        dispatchLocked(if (start) SlideshowEvent.Start(environment.nowMs()) else event)
    }

    // Wall time gates only the end of the evening; slide progress and pauses keep their monotonic clock.
    private fun reconcileMovieTimeLocked() {
        expireShowLocked()
        val pending = pendingMovieTimeLocked()
        if (pending != null && pending <= environment.wallNowMs()) {
            preparation?.cancel()
            preparation = null
            failure = PreparationFailure.MovieStarted
            playWhenVisible = null
        }
        scheduleDeadlineLocked()
    }

    private fun pendingMovieTimeLocked(): Long? =
        lastRequest?.movieStartsAtMs?.takeIf { preparation != null || (failure != null && failure != PreparationFailure.MovieStarted) }

    private fun scheduleDeadlineLocked() {
        deadline?.cancel()
        val playingUntil = machine.session?.movieStartsAtMs?.takeUnless { machine.phase == SlideshowPhase.Finished }
        val until = listOfNotNull(playingUntil, pendingMovieTimeLocked()).minOrNull() ?: return
        deadline =
            scope.launch {
                delay((until - environment.wallNowMs()).coerceAtLeast(0))
                synchronized(lock) {
                    if (isActive) {
                        reconcileMovieTimeLocked()
                        publishLocked()
                    }
                }
            }
    }

    // ── Preparing and adopting ──────────────────────────────────────────────

    private fun startPreparing(pending: PendingRequest) {
        synchronized(lock) {
            preparation?.cancel()
            mediaPreparation?.cancel()
            lastRequest = pending
            playWhenVisible = SlideshowEvent::Start
            failure = null
            // A playing session waits, paused, until the new one is ready or the host gives up on it.
            dispatchLocked(SlideshowEvent.Pause(environment.nowMs()))
            preparation = scope.launch { prepareAndAdopt(pending) }
            reconcileMovieTimeLocked()
            publishLocked()
        }
    }

    private suspend fun prepareAndAdopt(pending: PendingRequest) {
        val job = currentCoroutineContext().job
        val result =
            when (pending) {
                is PendingRequest.Single -> prepare(pending.request)
                is PendingRequest.Multi ->
                    prepareMulti?.invoke(pending.request) ?: PreparationResult.Failed(PreparationFailure.UnexpectedResponse)
            }
        when (result) {
            is PreparationResult.Prepared -> {
                val prepared = result.session
                val session = prepared.session
                val metadata =
                    session.metadata.copy(
                        movieStartsAtMs = pending.movieStartsAtMs,
                        featuredMovie = pending.featuredMovie ?: session.metadata.featuredMovie,
                    )
                adopt(prepared.copy(session = session.copy(metadata = metadata)), job)
            }
            is PreparationResult.Failed ->
                synchronized(lock) {
                    if (preparation !== job) return
                    preparation = null
                    failure = result.failure
                    reconcileMovieTimeLocked()
                    publishLocked()
                }
        }
    }

    private suspend fun adopt(
        prepared: PreparedSession,
        job: Job,
    ) {
        val newId = prepared.session.metadata.sessionId
        val replaced =
            synchronized(lock) {
                if (preparation === job) reconcileMovieTimeLocked()
                if (preparation === job) {
                    switchToLocked(prepared)
                } else {
                    publishLocked()
                    Abandoned
                }
            }
        withContext(NonCancellable + environment.io) {
            when (replaced) {
                // Cancelled as it finished: the folder it handed over goes.
                Abandoned -> files.delete(newId)
                is Replaced -> {
                    // The old session's files go only once the new snapshot is on the disk.
                    val durable = store.flush()
                    val oldId = replaced.sessionId
                    if (durable && oldId != null && oldId != newId) files.delete(oldId)
                    finishMedia(prepared)
                }
            }
        }
    }

    private fun finishMedia(prepared: PreparedSession) {
        val id = prepared.session.metadata.sessionId
        val fetch = prepared.loadMedia
        synchronized(lock) {
            if (fetch == null || loaded?.metadata?.sessionId != id || preparation != null || machine.phase == SlideshowPhase.Finished) {
                files.release(id)
                return
            }
            mediaPreparation =
                scope
                    .launch(environment.io) {
                        try {
                            val enhanced = fetch().session
                            synchronized(lock) {
                                val current = loaded
                                if (isActive && current?.metadata?.sessionId == id) {
                                    load(
                                        current.copy(
                                            assets = enhanced.assets,
                                            music = enhanced.music,
                                            musicPlaylist = enhanced.musicPlaylist,
                                        ),
                                    )
                                    shownSlide?.let(::prefetchLocked)
                                    publishLocked()
                                }
                            }
                        } catch (_: IOException) {
                            Log.w(TAG, "Optional media unavailable; continuing with saved questions")
                        }
                    }.also { job -> job.invokeOnCompletion { files.release(id) } }
        }
    }

    // The new session takes the old one's place; returns the session it replaced.
    private fun switchToLocked(prepared: PreparedSession): Replaced {
        val previous = loaded?.metadata?.sessionId ?: store.state.value?.sessionId
        preparation = null
        cancelTickLocked()
        shownSlide = null
        load(prepared.session)
        machine = SlideshowState(endBehaviour = applied.endBehaviour)
        dispatchLocked(SlideshowEvent.Prepared(slidesOf(prepared.session), prepared.session.metadata))
        reconcileMovieTimeLocked()
        startIfVisibleLocked()
        publishLocked()
        Log.i(TAG, "session ready: ${prepared.session.pack.questions.size} questions")
        return Replaced(previous)
    }

    // ── Restoring ───────────────────────────────────────────────────────────

    private fun restore(then: ((Long) -> SlideshowEvent)?) {
        synchronized(lock) {
            if (loaded != null) {
                then?.let { dispatchLocked(it(environment.nowMs())) }
                publishLocked()
                return
            }
            val snapshot = store.state.value ?: return
            if (then != null) afterRestore = then
            if (restoring) return
            restoring = true
            publishLocked()
            scope.launch(environment.io) { finishRestore(snapshot) }
        }
    }

    private fun finishRestore(snapshot: SessionSnapshot) {
        val id = snapshot.sessionId
        val packBytes = files.read(id, PACK_FILE)
        val assetsBytes = files.read(id, ASSETS_FILE)
        val kept = keptSessionOf(snapshot, packBytes, assetsBytes, files.folderOf(id), environment.json, environment.allowCleartext)
        synchronized(lock) {
            restoring = false
            val stillKept = store.state.value?.sessionId == id && loaded == null
            when {
                // Stopped or replaced while it was being read.
                !stillKept -> Unit
                kept == null -> {
                    Log.w(TAG, "kept session could not be read back, dropped")
                    forgetStoredLocked()
                }
                else -> {
                    load(kept)
                    machine = SlideshowState(endBehaviour = applied.endBehaviour)
                    dispatchLocked(SlideshowEvent.Restore(snapshot, slidesOf(kept, snapshot.questionCycle)))
                    reconcileMovieTimeLocked()
                    afterRestore?.let { dispatchLocked(it(environment.nowMs())) }
                    startIfVisibleLocked()
                    Log.i(TAG, "session restored at slide ${machine.index}")
                }
            }
            afterRestore = null
            publishLocked()
        }
    }

    // ── Settings ────────────────────────────────────────────────────────────

    private fun onPreferences(settings: SlideshowPreferences) {
        synchronized(lock) {
            val before = applied
            applied = settings
            val session = loaded
            if (session != null && settings.musicLevel != before.musicLevel) applyMusicVolumeLocked(session, settings.musicLevel)
            if (settings.endBehaviour != before.endBehaviour) dispatchLocked(SlideshowEvent.EndBehaviourChanged(settings.endBehaviour))
            if (session != null && settings.secondsPerSlide != before.secondsPerSlide) {
                dispatchLocked(SlideshowEvent.DurationsChanged(slidesOf(session), environment.nowMs()))
            }
            publishLocked()
        }
    }

    private fun readBuiltInThemes() {
        val ids = BUILT_IN_THEME_IDS + SlideThemeChoice.entries.mapNotNull(SlideThemeChoice::themeId)
        val themes = ids.mapNotNull { id -> environment.builtInTheme(id)?.let { id to it } }.toMap()
        synchronized(lock) {
            builtInThemes = themes
            publishLocked()
        }
    }

    // ── Sessions ────────────────────────────────────────────────────────────

    private fun load(session: LoadedSession) {
        loaded = session
        val playlistFiles = session.musicFiles
        if (playlistFiles.size > 1) {
            val files = playlistFiles.map { (_, file) -> file }
            val volumes = playlistFiles.associate { (track, file) -> file to musicVolume(applied.musicLevel, track.gainDb) }
            music.setPlaylist(files, volumes)
        } else {
            music.setTrack(session.musicFile)
            music.setVolume(volumeFor(applied.musicLevel, session))
        }
    }

    private fun applyMusicVolumeLocked(
        session: LoadedSession,
        level: MusicLevel,
    ) {
        val playlistFiles = session.musicFiles
        if (playlistFiles.size > 1) {
            val files = playlistFiles.map { (_, file) -> file }
            val volumes = playlistFiles.associate { (track, file) -> file to musicVolume(level, track.gainDb) }
            music.setPlaylist(files, volumes)
        } else {
            music.setVolume(volumeFor(level, session))
        }
    }

    private fun onTrackFailed(file: File) {
        val fallback =
            synchronized(lock) {
                val session = loaded ?: return
                val playlistFiles = session.musicFiles
                if (playlistFiles.none { (_, trackFile) -> trackFile == file } && file != session.musicFile) return
                val remaining = playlistFiles.filterNot { (_, trackFile) -> trackFile == file }.map { (track, _) -> track }
                val remainingDtos =
                    remaining.mapNotNull { track ->
                        session.assets.musicPlaylist.firstOrNull { it.id == track.id }
                    }
                val assets =
                    session.assets.copy(
                        music = remainingDtos.firstOrNull(),
                        musicPlaylist = remainingDtos,
                        report = session.assets.report.copy(musicFailed = true),
                    )
                session.copy(music = remaining.firstOrNull(), musicPlaylist = remaining, assets = assets).also {
                    load(it)
                    publishLocked()
                }
            }
        scope.launch(environment.io) {
            try {
                files.write(fallback.metadata.sessionId, ASSETS_FILE, encodeSessionAssets(fallback.assets, environment.json))
            } catch (_: IOException) {
                Log.w(TAG, "Bundled music choice could not be saved")
            }
        }
    }

    private fun slidesOf(
        session: LoadedSession,
        cycle: Int = (machine.slides as? MovieSlides)?.cycle ?: 0,
    ): List<Slide> {
        val questions = questionDurationsOf(session.pack)
        return if (session.metadata.movieStartsAtMs == null) {
            timelineFor(questions, applied.secondsPerSlide)
        } else {
            MovieSlides(questions, applied.secondsPerSlide, session.metadata.sessionId, cycle.coerceAtLeast(0))
        }
    }

    private fun themeOf(session: LoadedSession): SlideTheme = effectiveTheme(applied.slideTheme, session.packTheme, builtInThemes::get)

    private fun prefetchLocked(fromIndex: Int) {
        val session = loaded ?: return
        val theme = themeOf(session)
        val slides = (fromIndex..fromIndex + 1).mapNotNull(machine.slides::getOrNull)
        val pictures =
            slides.flatMap { slide ->
                pictureFilesOf(session.pack.questions[slide.questionIndex], slide.kind, theme, session.assets)
            }
        prefetch(session.folder, pictures.distinct())
    }

    private fun deleteSessionLocked() {
        mediaPreparation?.cancel()
        mediaPreparation = null
        val id = loaded?.metadata?.sessionId ?: store.state.value?.sessionId
        loaded = null
        shownSlide = null
        store.clear()
        if (id != null) scope.launch(environment.io) { files.delete(id) }
        Log.i(TAG, "session stopped")
    }

    // The kept session, never read back, goes: its snapshot first, so a crash leaves only a folder to sweep.
    private fun forgetStoredLocked() {
        val id = store.state.value?.sessionId ?: return
        store.clear()
        scope.launch(environment.io) { files.delete(id) }
    }

    private fun publishLocked() {
        val session = loaded
        val featured =
            if (preparation != null) {
                lastRequest?.featuredMovie ?: session?.metadata?.featuredMovie
            } else {
                session?.metadata?.featuredMovie
            }
        uiState.value =
            SessionUiModel(
                phase = phaseLocked(),
                slideshow = machine,
                session = session,
                theme = session?.let(::themeOf),
                currentSlide = shownSlide,
                failure = failure,
                featuredMovie = featured,
            )
    }

    private fun phaseLocked(): SessionPhase =
        when {
            preparation != null -> SessionPhase.Preparing
            failure != null -> SessionPhase.Failed
            restoring && loaded == null -> SessionPhase.Restoring
            else -> phaseOf(machine.phase)
        }
}

private sealed interface PendingRequest {
    val movieStartsAtMs: Long?
    val featuredMovie: FeaturedMovieInfo?

    data class Single(
        val request: PreparationRequest,
        override val featuredMovie: FeaturedMovieInfo? = null,
    ) : PendingRequest {
        override val movieStartsAtMs: Long? get() = request.movieStartsAtMs
    }

    data class Multi(
        val request: MovieNightPreparationRequest,
    ) : PendingRequest {
        override val movieStartsAtMs: Long? get() = request.movieStartsAtMs
        override val featuredMovie: FeaturedMovieInfo? get() = request.featuredMovie
    }
}

private val SKIPPABLE_PHASES = setOf(SlideshowPhase.Ready, SlideshowPhase.Playing, SlideshowPhase.Paused)

private sealed interface Adoption

// The preparation was cancelled or replaced as it finished.
private data object Abandoned : Adoption

// The new session is on; [sessionId] is the one it replaced, if any.
private data class Replaced(
    val sessionId: String?,
) : Adoption

private fun phaseOf(phase: SlideshowPhase): SessionPhase =
    when (phase) {
        SlideshowPhase.Preparing, SlideshowPhase.Stopped -> SessionPhase.None
        SlideshowPhase.Ready -> SessionPhase.Ready
        SlideshowPhase.Playing -> SessionPhase.Playing
        SlideshowPhase.Paused -> SessionPhase.Paused
        SlideshowPhase.Finished -> SessionPhase.Finished
    }

// The bundled track is normalised, so it plays at the level as it is; a pack's own track brings its gain.
private fun volumeFor(
    level: MusicLevel,
    session: LoadedSession,
): Float = musicVolume(level, session.music?.gainDb ?: 0f)

private const val TAG = "SessionCoordinator"
