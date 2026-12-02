package com.starchive.player.playback

import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionCommands
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.ListeningExecutorService
import com.google.common.util.concurrent.MoreExecutors
import com.starchive.player.R
import com.starchive.player.data.Artist
import com.starchive.player.data.ArtistListLayout
import com.starchive.player.data.ArtistSearch
import com.starchive.player.data.DownloadManager
import com.starchive.player.data.Repository
import com.starchive.player.data.SettingsDataStore
import com.starchive.player.data.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/**
 * Android Auto / MediaLibraryService callback.
 *
 * Exposes a four-tab browse tree (Live now, Artists, Favorites, Downloads) and resolves playback
 * requests into full MediaItems. Archive selections are expanded to the artist's full track
 * list so prev/next work inside that artist.
 */
@UnstableApi
class MediaLibrarySessionCallback(
    private val context: Context,
    private val repository: Repository,
    private val serviceScope: CoroutineScope,
    private val sleepTimer: SleepTimer,
    private val settings: SettingsDataStore,
    /** Offline sets, exposed to the car as the fourth tab. */
    private val downloads: DownloadManager,
    /** True while the phone is casting; the car must never drive a cast device. */
    private val isCastingProvider: () -> Boolean = { false },
) : MediaLibraryService.MediaLibrarySession.Callback {

    /** Auto-resume is attempted once per service lifetime, not per reconnecting controller. */
    private val autoResumeAttempted = java.util.concurrent.atomic.AtomicBoolean(false)

    /** True while a Stop is being handled, so the pause-save cannot resurrect a resume point. */
    @Volatile
    var stopInProgress: Boolean = false
        private set

    fun clearStopInProgress() {
        stopInProgress = false
    }

    private val executor: ListeningExecutorService =
        MoreExecutors.listeningDecorator(
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "StArchiveMediaLibraryCallback").apply { isDaemon = true }
            }
        )

    // --- Browse tree ---

    override fun onGetLibraryRoot(
        session: MediaLibraryService.MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        params: MediaLibraryService.LibraryParams?,
    ): ListenableFuture<LibraryResult<MediaItem>> = future {
        LibraryResult.ofItem(rootItem(), params)
    }

    override fun onGetChildren(
        session: MediaLibraryService.MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        parentId: String,
        page: Int,
        pageSize: Int,
        params: MediaLibraryService.LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = future {
        val children = loadChildren(parentId)
        LibraryResult.ofItemList(ImmutableList.copyOf(children), params)
    }

    /**
     * Car search. DJ-only by design: every set filename carries its DJ's prefix, so track results
     * are noise in a car — a DJ row opens straight into that DJ's folder.
     */
    override fun onSearch(
        session: MediaLibraryService.MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        query: String,
        params: MediaLibraryService.LibraryParams?,
    ): ListenableFuture<LibraryResult<Void>> = future {
        // A failed artist fetch must still answer: an unanswered search makes the car spin until
        // Android Auto times out, which reads as a frozen app.
        val results = runCatching { searchMediaItems(query) }.getOrDefault(emptyList())
        session.notifySearchResultChanged(browser, query, results.size, params)
        LibraryResult.ofVoid()
    }

    override fun onGetSearchResult(
        session: MediaLibraryService.MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        query: String,
        page: Int,
        pageSize: Int,
        params: MediaLibraryService.LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = future {
        val all = runCatching { searchMediaItems(query) }.getOrDefault(emptyList())
        val from = (page.coerceAtLeast(0).toLong() * pageSize.toLong().coerceAtLeast(1L))
            .coerceAtMost(all.size.toLong()).toInt()
        val to = if (pageSize <= 0) all.size
        else (from + pageSize).coerceAtMost(all.size)
        val slice = if (from >= all.size) emptyList() else all.subList(from, to)
        LibraryResult.ofItemList(ImmutableList.copyOf(slice), params)
    }

    /**
     * Rank DJs for a car search query, live ones first. Uses the cached artist list only — one
     * API call, already warmed by the Artists tab — so the car never waits on a fan-out.
     * The live roster is decoration on the rows, so a stale roster triggers a background refresh
     * instead of blocking the search.
     */
    private suspend fun searchMediaItems(query: String): List<MediaItem> {
        repository.loadArtists()
        if (repository.liveRosterAgeMs() > LIVE_ROSTER_TTL_MS) {
            serviceScope.launch { runCatching { repository.loadLive(forceRefresh = true) } }
        }
        val liveIds = repository.liveArtists.value.map { it.id.lowercase(java.util.Locale.ROOT) }.toSet()
        return ArtistSearch.rank(repository.artists.value, liveIds, query)
            .map { artist -> artist.toSearchMediaItem(artist.id.lowercase() in liveIds) }
    }

    override fun onGetItem(
        session: MediaLibraryService.MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        mediaId: String,
    ): ListenableFuture<LibraryResult<MediaItem>> = future {
        resolveMediaItem(mediaId)?.let {
            LibraryResult.ofItem(it, /* params= */ null)
        } ?: LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
    }

    // --- Playback resolution ---

    override fun onAddMediaItems(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: List<MediaItem>,
    ): ListenableFuture<List<MediaItem>> = future { resolveIncoming(mediaItems) }

    override fun onSetMediaItems(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = future {
        // The legacy player path (playFromMediaId) delivers items with a mediaId only and
        // no URI; they must be resolved before ExoPlayer builds a MediaSource.
        val resolved = resolveIncoming(mediaItems)
        val item = resolved.getOrNull(startIndex) ?: resolved.firstOrNull()
        if (item == null) {
            // A request we could not resolve (typically a voice query that matched no DJ) must not
            // wipe the queue: an empty playlist puts ExoPlayer into STATE_ENDED and silently stops
            // whatever was playing. Keep the current queue instead.
            val current = mediaSession.player
            if (current.mediaItemCount > 0) {
                return@future MediaSession.MediaItemsWithStartPosition(
                    (0 until current.mediaItemCount).map { current.getMediaItemAt(it) },
                    current.currentMediaItemIndex,
                    current.currentPosition,
                )
            }
            return@future MediaSession.MediaItemsWithStartPosition(emptyList(), 0, startPositionMs)
        }

        val mediaId = item.mediaId
        if (mediaId.startsWith(LIVE_PREFIX)) {
            // Live: exactly one item in the queue. Returning the whole resolved list left
            // every other station queued behind it, which is what gave the car a
            // next-track button on a live stream.
            return@future MediaSession.MediaItemsWithStartPosition(listOf(item), 0, startPositionMs)
        }

        // Only expand archive selections for Android Auto / Automotive OS controllers.
        // The phone UI builds its own queues via PlaybackManager and must not be overridden.
        if (!mediaSession.isAutoCompanionController(controller) && !mediaSession.isAutomotiveController(controller)) {
            return@future MediaSession.MediaItemsWithStartPosition(
                resolved,
                startIndex.coerceIn(0, (resolved.size - 1).coerceAtLeast(0)),
                startPositionMs,
            )
        }

        // Archive: expand to the artist's full track list, starting at the selected track.
        val track = repository.trackById(mediaId)
        if (track == null) {
            return@future MediaSession.MediaItemsWithStartPosition(
                resolved,
                startIndex.coerceIn(0, (resolved.size - 1).coerceAtLeast(0)),
                startPositionMs,
            )
        }
        val artist = Artist(track.artistId, track.artistName, thumbnailUrl = null, twitchAvatarUrl = null)
        val tracks = repository.tracks(artist)
        if (tracks.isEmpty()) {
            return@future MediaSession.MediaItemsWithStartPosition(
                resolved,
                startIndex.coerceIn(0, (resolved.size - 1).coerceAtLeast(0)),
                startPositionMs,
            )
        }
        // Keep offline sets offline: the Downloads tab exists precisely for this queue.
        val items = tracks.map { it.toDownloadMediaItem(downloads) ?: it.toArchiveMediaItem() }
        val index = tracks.indexOfFirst { it.id == mediaId }.coerceIn(0, items.size - 1)
        MediaSession.MediaItemsWithStartPosition(items, index, startPositionMs)
    }

    // --- Command filtering ---

    override fun onConnect(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
    ): MediaSession.ConnectionResult {
        // The service is exported so Android Auto can discover it, which also lets any
        // installed app bind to it. A stranger would otherwise get the whole library
        // browse tree plus setMediaItems: it could see what you listen to and push its
        // own items to be played under STarchive's UID. So a foreign controller gets no
        // session/library commands and no queue-replacing command; transport commands
        // stay, so hardware and legacy remote-control paths keep working.
        if (!isTrustedController(session, controller)) {
            val transportOnly = MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
                .removeAll(
                    Player.COMMAND_CHANGE_MEDIA_ITEMS,
                    Player.COMMAND_SET_MEDIA_ITEM,
                    Player.COMMAND_SET_SPEED_AND_PITCH,
                )
                .build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
                .setAvailableSessionCommands(SessionCommands.EMPTY)
                .setAvailablePlayerCommands(transportOnly)
                .build()
        }

        // A car controller is connecting: remember that the car has been used (so the
        // phone only asks the first-run question after a real drive) and resume the
        // last set if the user opted in.
        if (session.isAutoCompanionController(controller) || session.isAutomotiveController(controller)) {
            serviceScope.launch {
                runCatching { settings.markCarSeen() }
                runCatching { autoResumeForCar(session) }
            }
        }

        val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
            .add(SessionCommand(PlaybackService.COMMAND_SET_SLEEP_TIMER, Bundle.EMPTY))
            .add(SessionCommand(PlaybackService.COMMAND_CANCEL_SLEEP_TIMER, Bundle.EMPTY))
            .add(SessionCommand(PlaybackService.COMMAND_GET_SLEEP_TIMER_REMAINING, Bundle.EMPTY))
            .add(SessionCommand(PlaybackService.COMMAND_AA_STOP, Bundle.EMPTY))
            .add(SessionCommand(PlaybackService.COMMAND_AA_SEEK_BACK, Bundle.EMPTY))
            .add(SessionCommand(PlaybackService.COMMAND_AA_SEEK_FORWARD, Bundle.EMPTY))
            .build()
        // DEFAULT_PLAYER_COMMANDS is addAllCommands(), so seek/skip commands are available
        // unless explicitly removed. The car draws rewind/fast-forward/skip buttons whenever
        // they are advertised, including on live streams. Archive sets use custom session
        // commands for -30 s / +30 s instead.
        val playerCommands = MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
            .removeAll(
                Player.COMMAND_SEEK_BACK,
                Player.COMMAND_SEEK_FORWARD,
                Player.COMMAND_SEEK_TO_NEXT,
                Player.COMMAND_SEEK_TO_PREVIOUS,
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            )
            .add(Player.COMMAND_STOP)
            .add(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
            .build()
        val live = session.player.isLiveNow()
        return MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
            .setAvailableSessionCommands(sessionCommands)
            .setAvailablePlayerCommands(playerCommands)
            .setMediaButtonPreferences(mediaButtonPreferences(live))
            .build()
    }

    /**
     * Only controllers that are part of the app experience may drive the session: our own
     * package (phone UI, widget), the media-notification controller, and the car
     * (Auto companion / Automotive OS). Everything else is treated as a hostile app.
     */
    private fun isTrustedController(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
    ): Boolean {
        if (session.isAutoCompanionController(controller)) return true
        if (session.isAutomotiveController(controller)) return true
        if (session.isMediaNotificationController(controller)) return true
        return when (controller.packageName) {
            context.packageName -> true
            // System media-session plumbing (media buttons, assistant, System UI).
            "com.android.systemui", "android", "com.google.android.gms" -> true
            else -> false
        }
    }

    /**
     * Re-publish the media button preferences once the media-notification controller has
     * actually connected so the buttons match the currently-playing item (archive vs live).
     * The initial connection result already uses the current item, but this catches any
     * race and forces an immediate rebuild of the legacy PlaybackStateCompat.
     */
    override fun onPostConnect(session: MediaSession, controller: MediaSession.ControllerInfo) {
        // Only the media-notification controller's connection refreshes the legacy
        // PlaybackStateCompat that Android Auto reads (media3 1.11.1
        // MediaSessionImpl.setMediaButtonPreferences(ControllerInfo):578-590).
        if (!session.isMediaNotificationController(controller)) return
        runCatching {
            logLiveCommandDiagnostics(session.player, "onPostConnect")
            val live = session.player.isLiveNow()
            val buttons = mediaButtonPreferences(live)
            android.util.Log.i(
                "STArchiveAA",
                "onPostConnect pkg=${controller.packageName} buttons=${buttons.map { it.displayName }}",
            )
            // For the media-notification controller, the per-controller overload updates
            // the platform session AND rebuilds PlaybackStateCompat immediately. The global
            // overload only stores the preferences for future controllers and does not
            // trigger an immediate legacy state rebuild.
            session.setMediaButtonPreferences(controller, buttons)
        }
    }

    override fun onCustomCommand(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
        customCommand: SessionCommand,
        args: Bundle,
    ): ListenableFuture<SessionResult> {
        return when (customCommand.customAction) {
            PlaybackService.COMMAND_SET_SLEEP_TIMER -> {
                val minutes = customCommand.customExtras.getInt(PlaybackService.EXTRA_MINUTES, 0)
                if (minutes > 0) {
                    sleepTimer.start(minutes * 60_000L)
                } else {
                    sleepTimer.cancel()
                }
                Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS, Bundle.EMPTY))
            }
            PlaybackService.COMMAND_AA_SEEK_BACK,
            PlaybackService.COMMAND_AA_SEEK_FORWARD,
            -> {
                val delta = if (customCommand.customAction == PlaybackService.COMMAND_AA_SEEK_BACK) -30_000L else 30_000L
                val player = session.player
                val live = player.isLiveNow()
                if (live) {
                    Futures.immediateFuture(
                        SessionResult(SessionError.ERROR_NOT_SUPPORTED, Bundle.EMPTY)
                    )
                } else {
                    val duration = player.duration.takeIf { it > 0L } ?: Long.MAX_VALUE
                    player.seekTo((player.currentPosition + delta).coerceIn(0L, duration))
                    Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS, Bundle.EMPTY))
                }
            }
            PlaybackService.COMMAND_AA_STOP -> {
                stopInProgress = true
                val wasLive = session.player.isLiveNow()
                session.player.pause()
                session.player.stop()
                if (wasLive) {
                    // Leaving a stopped live item in the session keeps the car on the player
                    // screen. Dropping it closes the player and returns to the browse list.
                    session.player.clearMediaItems()
                }
                serviceScope.launch { repository.clearLastPlayback() }
                Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS, Bundle.EMPTY))
            }
            PlaybackService.COMMAND_CANCEL_SLEEP_TIMER -> {
                sleepTimer.cancel()
                Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS, Bundle.EMPTY))
            }
            PlaybackService.COMMAND_GET_SLEEP_TIMER_REMAINING -> {
                val extras = Bundle()
                sleepTimer.remainingMs()?.let { remainingMs ->
                    extras.putLong(PlaybackService.EXTRA_REMAINING_MS, remainingMs)
                }
                Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS, extras))
            }
            else -> Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
        }
    }

    /**
     * Resume the last archive set in the car. Deliberately conservative: only when the
     * user chose "on", only when nothing is queued, and never for a live stream — the
     * car joining a live set unasked would be a surprise, not a convenience.
     */
    private suspend fun autoResumeForCar(session: MediaSession) {
        if (!autoResumeAttempted.compareAndSet(false, true)) return
        if (isCastingProvider()) return
        if (settings.aaResumeChoice.first() != "on") return
        val player = session.player
        if (player.mediaItemCount > 0) return

        val resume = withContext(Dispatchers.IO) {
            val last = repository.lastPlaybackOnce() ?: return@withContext null
            val (trackId, positionMs) = last
            if (trackId.startsWith(LIVE_PREFIX)) return@withContext null
            val track = repository.trackById(trackId) ?: return@withContext null
            val artist = Artist(track.artistId, track.artistName, thumbnailUrl = null, twitchAvatarUrl = null)
            val tracks = repository.tracks(artist)
            if (tracks.isEmpty()) return@withContext null
            Triple(tracks, trackId, positionMs)
        } ?: return

        val (tracks, trackId, positionMs) = resume
        // Keep offline sets offline: the Downloads tab exists precisely for this queue.
        val items = tracks.map { it.toDownloadMediaItem(downloads) ?: it.toArchiveMediaItem() }
        val index = tracks.indexOfFirst { it.id == trackId }.coerceAtLeast(0)
        player.setMediaItems(items, index, positionMs)
        player.prepare()
        player.play()
    }

    /**
     * Car player buttons, expressed as media button preferences with CommandButton slots so
     * Android Auto (and the media notification) can place up to four buttons.
     *
     * Archive sets get the -/+30 s pair plus Stop; live streams get Stop (seeking a live
     * stream is meaningless, and the host's transport has no stop of its own).
     */
    fun mediaButtonPreferences(live: Boolean): List<CommandButton> {
        val stopButton = CommandButton.Builder(CommandButton.ICON_STOP)
            .setDisplayName(context.getString(R.string.aa_stop))
            .setSessionCommand(SessionCommand(PlaybackService.COMMAND_AA_STOP, Bundle.EMPTY))
        if (live) {
            return listOf(
                stopButton
                    .setSlots(CommandButton.SLOT_BACK)
                    .build(),
            )
        }
        // Custom session commands, not player commands: advertising COMMAND_SEEK_BACK/
        // FORWARD made the car draw its own seek buttons on LIVE streams too, where they
        // are meaningless. Custom buttons appear only where this layout puts them.
        return listOf(
            CommandButton.Builder(CommandButton.ICON_SKIP_BACK_30)
                .setDisplayName(context.getString(R.string.aa_seek_back_30))
                .setSessionCommand(SessionCommand(PlaybackService.COMMAND_AA_SEEK_BACK, Bundle.EMPTY))
                .build(),
            CommandButton.Builder(CommandButton.ICON_SKIP_FORWARD_30)
                .setDisplayName(context.getString(R.string.aa_seek_forward_30))
                .setSessionCommand(SessionCommand(PlaybackService.COMMAND_AA_SEEK_FORWARD, Bundle.EMPTY))
                .build(),
            stopButton
                .setSlots(CommandButton.SLOT_OVERFLOW)
                .build(),
        )
    }

    /** Release the background executor when the service is destroyed. */
    fun release() {
        executor.shutdown()
    }

    // --- Helpers ---

    private fun <T> future(block: suspend () -> T): ListenableFuture<T> =
        executor.submit(Callable { runBlocking(Dispatchers.IO) { block() } })

    /** Replace mediaId-only items with fully resolved items that carry a URI. */
    private suspend fun resolveIncoming(mediaItems: List<MediaItem>): List<MediaItem> =
        mediaItems.mapNotNull { item ->
            val voiceQuery = item.requestMetadata.searchQuery
            when {
                !voiceQuery.isNullOrBlank() -> resolveVoiceQuery(voiceQuery)
                item.localConfiguration != null -> item
                else -> resolveMediaItem(item.mediaId) ?: item
            }
        }

    /**
     * Turn a voice query ("play X on STArchive") into something playable, using the same matcher
     * as the car's search box. Live DJs win; otherwise the DJ's newest set plays.
     *
     * The voice path is fire-and-play — Android Auto has no surface on which to show a result
     * list — so this deliberately resolves rather than displaying.
     */
    private suspend fun resolveVoiceQuery(query: String): MediaItem? {
        repository.loadArtists()
        if (repository.liveRosterAgeMs() > LIVE_ROSTER_TTL_MS) {
            runCatching { repository.loadLive(forceRefresh = true) }
        }
        val liveIds = repository.liveArtists.value.map { it.id.lowercase(java.util.Locale.ROOT) }.toSet()
        val best = ArtistSearch.rank(repository.artists.value, liveIds, query).firstOrNull()
            ?: return null
        return if (best.id.lowercase() in liveIds) {
            best.toLiveMediaItem(repository)
        } else {
            runCatching { repository.tracks(best) }.getOrNull()
                ?.maxByOrNull { it.dateMillis }
                ?.toArchiveMediaItem()
        }
    }

    private suspend fun loadChildren(parentId: String): List<MediaItem> = when (parentId) {
        ID_ROOT -> listOf(
            liveNowFolder(),
            artistsFolderForPreference(),
            favoritesFolder(),
            downloadsFolder(),
        )
        ID_DOWNLOADS -> {
            // Offline sets, newest first. The MediaItem points at the local file so the car
            // plays without a network.
            downloads.downloaded.value.values
                .sortedByDescending { it.dateMillis }
                .mapNotNull { it.toDownloadMediaItem(downloads) }
        }
        ID_LIVE_NOW -> {
            // Browsing this folder is an explicit "who is live?" request, so re-ask the server.
            // Only the roster page is awaited (bounded); avatars are resolved in the background
            // because this runs on the single thread that serves every library callback.
            withTimeoutOrNull(LIVE_BROWSE_WAIT_MS) {
                repository.loadLiveRoster(forceRefresh = true)
            }
            serviceScope.launch { runCatching { repository.refreshLiveAvatars() } }
            repository.liveArtists.value.map { it.toLiveMediaItem(repository) }
        }
        ID_ARTISTS -> {
            repository.loadArtists()
            // Newest activity first, not A-Z. Prefer the newest set's date when the
            // repository already knows it, otherwise the artist folder's source date.
            // loadLatestDates() walks every artist, so it is warmed in the background
            // instead of blocking the browse request.
            serviceScope.launch { runCatching { repository.loadLatestDates() } }
            val newestByArtist = repository.latestDateByArtist.value
            repository.artists.value
                .sortedWith(
                    compareByDescending<Artist> { newestByArtist[it.id] ?: it.sourceDateMillis }
                        .thenBy { it.displayName.lowercase() }
                )
                .map { it.toArtistFolderMediaItem() }
        }
        ID_FAVORITES -> {
            // Car favourites are DJs, so this folder lists favourite artists as browsable
            // folders. Track favourites stay a phone-only concept and are not listed here.
            val ids = repository.favoriteArtists.first()
            if (ids.isEmpty()) {
                emptyList()
            } else {
                repository.loadArtists()
                val byId = repository.artists.value.associateBy { it.id.lowercase() }
                ids.mapNotNull { id ->
                    byId[id.lowercase()]?.toArtistFolderMediaItem()
                }
            }
        }
        else -> {
            if (parentId.startsWith(ARTIST_FOLDER_PREFIX)) {
                artistChildren(parentId)
            } else {
                emptyList()
            }
        }
    }

    /**
     * The cached live roster entry for [artistId], if that DJ is streaming right now.
     *
     * Browsing must not block on the live server, so the cached roster is used. Only when
     * the cache is still empty (first browse after connecting) does this kick off a fetch
     * and wait briefly for it; a slow or dead live server just means no live row this time.
     */
    private suspend fun liveEntryFor(artistId: String): Artist? {
        val roster = repository.liveArtists.value
        val stale = repository.liveRosterAgeMs() > LIVE_ROSTER_TTL_MS
        if (stale) {
            if (repository.liveRosterAgeMs() == Long.MAX_VALUE) {
                // Never fetched this session: this is the one case worth waiting for, because the
                // answer does not exist yet.
                serviceScope.launch { runCatching { repository.loadLive(forceRefresh = true) } }
                withTimeoutOrNull(LIVE_ROSTER_WAIT_MS) {
                    repository.liveArtists.first { repository.liveRosterAgeMs() != Long.MAX_VALUE }
                }
            } else {
                // Fetched before: refresh in the background and answer from cache. Waiting here
                // would cost the full timeout every time nobody is streaming, since an empty
                // roster is authoritative and never becomes non-empty.
                serviceScope.launch { runCatching { repository.loadLive(forceRefresh = true) } }
            }
        }
        return repository.liveArtists.value
            .firstOrNull { it.id.equals(artistId, ignoreCase = true) }
    }

    /**
     * Children of an artist folder: four sub-folders instead of a flat list of every set, so the
     * car offers thumb-sized targets rather than hundreds of rows while driving.
     *
     * The sub-folder ids reuse the artist id plus a suffix, so browsing into one lands back here.
     */
    private suspend fun artistChildren(parentId: String): List<MediaItem> {
        val rest = parentId.removePrefix(ARTIST_FOLDER_PREFIX)
        val artistId = rest.substringBefore(SUBFOLDER_SEPARATOR)
        repository.loadArtists()
        val artist = repository.artists.value.find { it.id == artistId }
            ?: Artist(artistId, artistId.replace('_', ' '), null, null)
        // Latest/All need the network; Downloads and Live do not, so a failure here degrades
        // rather than blanking the folder.
        val allSets = runCatching { repository.tracks(artist) }
            .getOrDefault(emptyList())
            .sortedByDescending { it.dateMillis }

        // Resume marker: the set this DJ was last left part-way through, if any.
        val positions = runCatching { repository.artistPositions.first() }.getOrDefault(emptyMap())
        val saved = positions[artistId.lowercase()] ?: positions[artistId]
        val resumeId = saved?.first
        val resumeMs = saved?.second ?: 0L

        fun setItems(tracks: List<Track>): List<MediaItem> = tracks.map { track ->
            val resume = track.id == resumeId && resumeMs > 0
            track.toArchiveMediaItem(
                subtitle = if (resume) "Resume ${formatPosition(resumeMs)}" else null,
            )
        }

        return when {
            rest.endsWith(DOWNLOADS_SUFFIX) ->
                downloads.downloaded.value.values
                    .filter { it.artistId.equals(artistId, ignoreCase = true) }
                    .sortedByDescending { it.dateMillis }
                    .mapNotNull { it.toDownloadMediaItem(downloads) }

            rest.endsWith(LATEST_SUFFIX) -> setItems(allSets.take(LATEST_SET_COUNT))
            rest.endsWith(ALL_SUFFIX) -> setItems(allSets)

            else -> buildList {
                liveEntryFor(artistId)?.let { add(it.toLiveMediaItem(repository)) }
                add(subFolderItem(rest, LATEST_SUFFIX, "Latest", "$LATEST_SET_COUNT newest sets"))
                add(subFolderItem(rest, ALL_SUFFIX, "All sets", "${allSets.size} sets"))
                add(
                    subFolderItem(
                        rest,
                        DOWNLOADS_SUFFIX,
                        "Downloads",
                        "Sets from this DJ saved on the phone",
                    )
                )
            }
        }
    }

    /** A folder row whose id is the artist folder id plus [suffix]. */
    private fun subFolderItem(
        artistFolderId: String,
        suffix: String,
        title: String,
        subtitle: String,
    ): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setIsBrowsable(true)
            .setIsPlayable(false)
            .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
            .build()
        return MediaItem.Builder()
            .setMediaId("$ARTIST_FOLDER_PREFIX$artistFolderId$suffix")
            .setMediaMetadata(metadata)
            .build()
    }

    /** m:ss or h:mm:ss, for the "Resume 12:34" subtitle. */
    private fun formatPosition(positionMs: Long): String {
        val totalSeconds = positionMs / 1000
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60
        return if (hours > 0) "%d:%02d:%02d".format(java.util.Locale.ROOT, hours, minutes, seconds)
        else "%d:%02d".format(java.util.Locale.ROOT, minutes, seconds)
    }

    /** Last resort: a media id that is itself a playable URL keeps working across restarts. */
    private fun mediaItemFromUri(mediaId: String): MediaItem? {
        val isUri = mediaId.startsWith("http://") || mediaId.startsWith("https://") || mediaId.startsWith("file://")
        if (!isUri) return null
        return MediaItem.Builder()
            .setMediaId(mediaId)
            .setUri(mediaId)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .build()
            )
            .build()
    }

    private suspend fun resolveMediaItem(mediaId: String): MediaItem? = when {
        mediaId == ID_ROOT -> rootItem()
        mediaId == ID_DOWNLOADS -> downloadsFolder()
        mediaId == ID_LIVE_NOW -> liveNowFolder()
        mediaId == ID_FAVORITES -> favoritesFolder()
        mediaId.startsWith(ARTIST_FOLDER_PREFIX) && mediaId.contains(SUBFOLDER_SEPARATOR) -> {
            val rest = mediaId.removePrefix(ARTIST_FOLDER_PREFIX)
            val artistId = rest.substringBefore(SUBFOLDER_SEPARATOR)
            val artist = repository.artists.value.find { it.id == artistId }
            when {
                rest.endsWith(LATEST_SUFFIX) ->
                    subFolderItem(rest.removeSuffix(LATEST_SUFFIX), LATEST_SUFFIX, "Latest", "$LATEST_SET_COUNT newest sets")
                rest.endsWith(ALL_SUFFIX) ->
                    subFolderItem(rest.removeSuffix(ALL_SUFFIX), ALL_SUFFIX, "All sets", "All sets")
                rest.endsWith(DOWNLOADS_SUFFIX) ->
                    subFolderItem(rest.removeSuffix(DOWNLOADS_SUFFIX), DOWNLOADS_SUFFIX, "Downloads", "Offline sets")
                else -> artist?.toArtistFolderMediaItem()
            }
        }
        mediaId == ID_ARTISTS -> artistsFolderForPreference()
        mediaId.startsWith(ARTIST_FOLDER_PREFIX) -> {
            val artistId = mediaId.removePrefix(ARTIST_FOLDER_PREFIX)
            repository.loadArtists()
            repository.artists.value.find { it.id == artistId }?.toArtistFolderMediaItem()
        }
        mediaId.startsWith(LIVE_PREFIX) -> {
            // Resolve from the id alone. Looking the DJ up in the live roster made this fail as
            // soon as they stopped streaming, and Android Auto turns that into
            // "Could not load your selection" while restoring or re-resolving the item.
            val artistId = mediaId.removePrefix(LIVE_PREFIX)
            val artist = repository.liveArtists.value.find { it.id == artistId }
                ?: repository.artists.value.find { it.id == artistId }
                ?: Artist(artistId, artistId, null, null)
            artist.toLiveMediaItem(repository)
        }
        else -> repository.trackById(mediaId)
            ?.let { track -> track.toDownloadMediaItem(downloads) ?: track.toArchiveMediaItem() }
            ?: mediaItemFromUri(mediaId)
    }

    private fun rootItem(): MediaItem = folderMediaItem(ID_ROOT, "STArchive", artworkUri = null)

    private fun liveNowFolder(): MediaItem = folderMediaItem(ID_LIVE_NOW, "Live now", artworkUri = null)

    private fun downloadsFolder(): MediaItem = folderMediaItem(ID_DOWNLOADS, "Downloads", artworkUri = null)

    private fun artistsFolder(): MediaItem = folderMediaItem(
        ID_ARTISTS,
        "Artists",
        artworkUri = null,
        browsableChildStyle = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM,
    )

    /**
     * The Artists tab, styled to match the phone's own List/Grid preference. AA has no layout
     * switch of its own, so the phone setting is the only control the user has; a change takes
     * effect the next time the car connects and asks for the root.
     */
    private suspend fun artistsFolderForPreference(): MediaItem {
        val layout = runCatching { repository.artistListLayout.first() }
            .getOrDefault(ArtistListLayout.GRID)
        val style = if (layout == ArtistListLayout.LIST) {
            MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM
        } else {
            MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM
        }
        return folderMediaItem(
            ID_ARTISTS,
            "Artists",
            artworkUri = null,
            browsableChildStyle = style,
        )
    }

    private fun favoritesFolder(): MediaItem = folderMediaItem(ID_FAVORITES, "Favorites", artworkUri = null)

    private fun folderMediaItem(
        id: String,
        title: String,
        artworkUri: Uri?,
        browsableChildStyle: Int? = null,
    ): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle(title)
            .setArtworkUri(artworkUri)
            .setIsBrowsable(true)
            .setIsPlayable(false)
            .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
        // Presentation hint for this folder's *children*: the car draws a grid instead of rows.
        if (browsableChildStyle != null) {
            metadata.setExtras(
                Bundle().apply {
                    putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, browsableChildStyle)
                }
            )
        }
        return MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(metadata.build())
            .build()
    }

    private fun Artist.toSearchMediaItem(isLive: Boolean): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle(displayName)
            .setArtworkUri(bestImageUrl?.let { Uri.parse(it) })
            .setIsBrowsable(true)
            .setIsPlayable(false)
            .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
        if (isLive) metadata.setSubtitle("Live now")
        return MediaItem.Builder()
            .setMediaId("$ARTIST_FOLDER_PREFIX$id")
            .setMediaMetadata(metadata.build())
            .build()
    }

    private fun Artist.toArtistFolderMediaItem(): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle(displayName)
            .setArtworkUri(bestImageUrl?.let { Uri.parse(it) })
            .setIsBrowsable(true)
            .setIsPlayable(false)
            .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
            .build()
        return MediaItem.Builder()
            .setMediaId("$ARTIST_FOLDER_PREFIX$id")
            .setMediaMetadata(metadata)
            .build()
    }

    private fun Artist.toLiveMediaItem(repository: Repository): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle("$displayName · Live")
            .setArtist(displayName)
            .setArtworkUri(bestImageUrl?.let { Uri.parse(it) })
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .build()
        return MediaItem.Builder()
            .setUri(repository.liveStreamUrlHigh(id))
            .setMediaId("$LIVE_PREFIX$id")
            .setMimeType(MimeTypes.AUDIO_MPEG)
            .setMediaMetadata(metadata)
            // Mark the item as live so ExoPlayer's timeline reports isCurrentMediaItemLive()
            // and MediaSessionLegacyStub clears ACTION_SEEK_TO from the PlaybackStateCompat.
            .setLiveConfiguration(MediaItem.LiveConfiguration.Builder().build())
            .build()
    }

    /**
     * A downloaded set as a car item: same metadata as the streaming version, but the URI points
     * at the local file so playback works offline. Null when the file has gone missing.
     */
    private fun Track.toDownloadMediaItem(downloads: DownloadManager): MediaItem? {
        val local = downloads.localUri(id) ?: return null
        val metadata = MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(artistName)
            .setArtworkUri(thumbnailUrl?.let { Uri.parse(it) })
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .build()
        return MediaItem.Builder()
            .setUri(local)
            .setMediaId(id)
            .setMimeType(mimeType ?: MimeTypes.AUDIO_MPEG)
            .setMediaMetadata(metadata)
            .build()
    }

    private fun Track.toArchiveMediaItem(subtitle: String? = null): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(artistName)
            .setArtworkUri(thumbnailUrl?.let { Uri.parse(it) })
            .apply { if (subtitle != null) setSubtitle(subtitle) }
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .build()
        return MediaItem.Builder()
            .setUri(url)
            .setMediaId(id)
            .setMimeType(mimeType ?: MimeTypes.AUDIO_MPEG)
            .setMediaMetadata(metadata)
            .build()
    }

    companion object {
        private const val ID_ROOT = "root"
        private const val ID_DOWNLOADS = "downloads"
        private const val ID_LIVE_NOW = "live-now"
        private const val ID_ARTISTS = "artists"
        private const val ID_FAVORITES = "favorites"
        private const val ARTIST_FOLDER_PREFIX = "artist-"
        private const val LIVE_PREFIX = "live-"

        /** Bounded wait for a first-time live fetch while browsing an artist folder. */
        private const val LIVE_ROSTER_WAIT_MS = 2500L

        /** How long a cached live roster is trusted while browsing an artist folder. */
        private const val LIVE_ROSTER_TTL_MS = 60_000L

        /** Separator between an artist folder id and its sub-folder suffix. */
        private const val SUBFOLDER_SEPARATOR = ":"
        private const val LATEST_SUFFIX = ":latest"
        private const val ALL_SUFFIX = ":all"
        private const val DOWNLOADS_SUFFIX = ":downloads"

        /** How many sets "Latest" lists. */
        private const val LATEST_SET_COUNT = 5

        /** Upper bound the browse callback will wait for the live roster page. */
        private const val LIVE_BROWSE_WAIT_MS = 2_000L

    }
}
