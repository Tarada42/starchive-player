package com.starchive.player.playback

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import com.starchive.player.StArchiveApp
import com.google.common.util.concurrent.ListenableFuture
import com.starchive.player.data.DownloadManager
import com.starchive.player.data.Repository
import com.starchive.player.data.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Thin wrapper around a MediaController connected to [PlaybackService].
 * Holds a queue of [Track]s so the UI and Android Auto refer to the same items.
 */
@UnstableApi
class PlaybackManager(private val context: Context, private val scope: CoroutineScope) {

    private val repository: Repository by lazy { (context.applicationContext as StArchiveApp).repository }
    private val downloadManager: DownloadManager by lazy { (context.applicationContext as StArchiveApp).downloadManager }

    private var controller: MediaController? = null
    var controllerFuture: ListenableFuture<MediaController>? = null

    private val _current = MutableStateFlow<Track?>(null)
    val current: StateFlow<Track?> = _current

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying

    private val _positionMs = MutableStateFlow(0L)
    val positionMs: StateFlow<Long> = _positionMs

    private val _durationMs = MutableStateFlow(0L)
    val durationMs: StateFlow<Long> = _durationMs

    private val _shuffleEnabled = MutableStateFlow(false)
    val shuffleEnabled: StateFlow<Boolean> = _shuffleEnabled

    private val _queue = MutableStateFlow<List<Track>>(emptyList())
    val queue: StateFlow<List<Track>> = _queue

    private val _sleepTimerMinutes = MutableStateFlow<Int?>(null)
    val sleepTimerMinutes: StateFlow<Int?> = _sleepTimerMinutes

    private val _sleepTimerRemainingMs = MutableStateFlow<Long?>(null)
    val sleepTimerRemainingMs: StateFlow<Long?> = _sleepTimerRemainingMs

    private var pendingPlay: Pair<List<Track>, Int>? = null
    private var lastPersistedTrackId: String? = null
    private var wasRemotePlayback = false
    // App-only playback volume (0..100) — applied as player gain, never system volume.
    private var appVolumePercent = 100
    // Last values we told the home-screen widget about, so we only re-render on change.
    private var lastWidgetTrackId: String? = null
    private var lastWidgetPlaying = false

    /**
     * Reacts to the MediaSession swapping the underlying player. When the service moves
     * playback back to the local ExoPlayer after a cast session ends, the controller's
     * device info flips from remote to local. That is the signal to re-issue the last
     * user-selected track from the authoritative queue, using its real local/stream URI.
     */
    private val deviceInfoListener = object : Player.Listener {
        override fun onDeviceInfoChanged(deviceInfo: DeviceInfo) {
            val isRemote = deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE
            val isLocal = deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_LOCAL
            if (isLocal && wasRemotePlayback) {
                restoreLocalPlayback()
            }
            wasRemotePlayback = isRemote
        }
    }

    private fun restoreLocalPlayback() {
        val tracks = _queue.value
        val currentTrack = _current.value ?: return
        val index = tracks.indexOfFirst { it.id == currentTrack.id }.coerceAtLeast(0)
        val positionMs = if (currentTrack.id.startsWith("live-")) {
            0L
        } else {
            _positionMs.value.coerceAtLeast(0L)
        }
        play(tracks, index, positionMs, cancelSleepTimer = false)
    }

    fun connect() {
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        controllerFuture = future
        future.addListener({
            controller = future.get()
            val c = controller ?: return@addListener
            c.addListener(deviceInfoListener)
            // Apply the persisted app-only volume once the session is bound.
            scope.launch {
                appVolumePercent = repository.appVolume.first().coerceIn(0, 100)
                c.volume = appVolumePercent / 100f
            }
            wasRemotePlayback = c.deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE
            startPositionTicker()
            startSleepTimerTicker()
            pendingPlay?.let { (tracks, index) ->
                pendingPlay = null
                play(tracks, index)
            }
        }, { runnable -> scope.launch { withContext(Dispatchers.Main) { runnable.run() } } })
    }

    /** Play [tracks] starting at [startIndex]. When [startPositionMs] > 0, resume at
     *  that position within the starting track (for last-played / favourite-DJ resume).
     *  A new user playback session cancels any active sleep timer. */
    fun play(
        tracks: List<Track>,
        startIndex: Int,
        startPositionMs: Long = 0L,
        cancelSleepTimer: Boolean = true,
    ) {
        val c = controller
        if (c == null) {
            pendingPlay = tracks to startIndex
            return
        }
        if (cancelSleepTimer) cancelSleepTimer()
        _queue.value = tracks
        val items = tracks.map { it.toMediaItemWithLocal(downloadManager) }
        c.setMediaItems(items, startIndex, startPositionMs.coerceAtLeast(0L))
        c.prepare()
        c.play()
        _current.value = tracks.getOrNull(startIndex)
    }

    /** Play just one track (e.g. a favourite or a search hit). */
    fun playTrack(track: Track, startPositionMs: Long = 0L) = play(listOf(track), 0, startPositionMs)

    fun togglePlayPause() {
        val c = controller ?: return
        if (c.isPlaying) c.pause() else c.play()
    }

    /** Toggles shuffle mode on the current queue (Media3 handles the order). */
    fun toggleShuffle() {
        val c = controller ?: return
        // media3 Player API is boolean: getShuffleModeEnabled() / setShuffleModeEnabled(boolean).
        // (The getter is NOT named isShuffleModeEnabled — that was the compile error.)
        val target = !c.getShuffleModeEnabled()
        c.setShuffleModeEnabled(target)
        _shuffleEnabled.value = target
    }

    /** Jump straight to the queue item at [index]. */
    fun jumpTo(index: Int) {
        val c = controller ?: return
        val q = _queue.value
        if (index !in q.indices) return
        // media3 has no seekToMediaItem(int); playlist-index seek is seekTo(index, 0).
        c.seekTo(index, 0L)
        _current.value = q[index]
    }

    /** Remove the queue item at [index] (playback keeps going / advances normally). */
    fun removeAt(index: Int) {
        val c = controller ?: return
        val q = _queue.value
        if (index !in q.indices) return
        val newList = q.toMutableList().also { it.removeAt(index) }
        c.removeMediaItem(index)
        _queue.value = newList
        val ci = c.currentMediaItemIndex
        _current.value = newList.getOrNull(ci)
    }

    /** Move a queue item (drag-free reorder via up/down controls). Rebuilds the queue
     *  preserving current track + position + play state, which is unambiguous even in
     *  shuffle mode. */
    fun moveItem(fromIndex: Int, toIndex: Int) {
        if (fromIndex == toIndex) return
        val q = _queue.value.toMutableList()
        if (fromIndex !in q.indices || toIndex !in q.indices) return
        val item = q.removeAt(fromIndex)
        q.add(toIndex, item)
        rebuildQueue(q)
    }

    /** Empty the queue and stop playback. */
    fun clearQueue() {
        val c = controller ?: return
        c.clearMediaItems()
        _queue.value = emptyList()
        _current.value = null
        _isPlaying.value = false
        _positionMs.value = 0L
        _durationMs.value = 0L
    }

    /** Re-issue the whole queue from [newList], preserving the current track, its
     *  position and whether it was playing. */
    private fun rebuildQueue(newList: List<Track>) {
        val c = controller ?: return
        val items = newList.map { it.toMediaItemWithLocal(downloadManager) }
        val currentId = _current.value?.id
        val index = newList.indexOfFirst { it.id == currentId }.coerceAtLeast(0)
        val pos = _positionMs.value.coerceAtLeast(0L)
        val wasPlaying = c.isPlaying
        c.setMediaItems(items, index, pos)
        c.prepare()
        if (wasPlaying) c.play()
        _queue.value = newList
        _current.value = newList.getOrNull(index)
    }

    fun next() = controller?.seekToNextMediaItem()
    fun previous() = controller?.seekToPreviousMediaItem()

    fun skipForward(millis: Long = 30_000L) = controller?.seekTo(controller?.currentPosition?.plus(millis) ?: 0L)
    fun skipBackward(millis: Long = 30_000L) = controller?.seekTo((controller?.currentPosition?.minus(millis) ?: 0L).coerceAtLeast(0L))

    fun seekTo(ms: Long) = controller?.seekTo(ms)

    /** App-only volume (0..100): applied as player gain — never touches the system volume. */
    fun setAppVolume(percent: Int) {
        val p = percent.coerceIn(0, 100)
        appVolumePercent = p
        controller?.volume = p / 100f
        scope.launch { repository.setAppVolume(p) }
    }

    fun stop() {
        val c = controller
        if (c != null) {
            c.pause()
            c.seekTo(0L)
            // Drop the timeline so the ticker can't re-persist a stale 'current' after stop.
            runCatching { c.clearMediaItems() }
        }
        _isPlaying.value = false
        _positionMs.value = 0L
        _current.value = null
        _queue.value = emptyList()
        lastWidgetTrackId = null
        lastWidgetPlaying = false
        scope.launch { repository.clearLastPlayback() }
        scope.launch { repository.clearNowPlaying() }
        context.sendBroadcast(Intent(ACTION_WIDGET_UPDATE).setPackage(context.packageName))
    }

    /** Arms the sleep timer for [minutes] (15/30/45/60). 0 or negative cancels. */
    fun setSleepTimer(minutes: Int) {
        if (minutes > 0) {
            sendSleepTimerCommand(PlaybackService.COMMAND_SET_SLEEP_TIMER) { extras ->
                extras.putInt(PlaybackService.EXTRA_MINUTES, minutes)
            }
            _sleepTimerMinutes.value = minutes
            _sleepTimerRemainingMs.value = minutes * 60_000L
        } else {
            cancelSleepTimer()
        }
    }

    /** Cancels an armed sleep timer and clears the UI state. */
    fun cancelSleepTimer() {
        sendSleepTimerCommand(PlaybackService.COMMAND_CANCEL_SLEEP_TIMER)
        _sleepTimerMinutes.value = null
        _sleepTimerRemainingMs.value = null
    }

    private fun sendSleepTimerCommand(
        action: String,
        configureExtras: (Bundle) -> Unit = {},
    ) {
        val c = controller ?: return
        val extras = Bundle().apply(configureExtras)
        val command = SessionCommand(action, extras)
        val future: ListenableFuture<SessionResult> = c.sendCustomCommand(command, Bundle.EMPTY)
        future.addListener({
            runCatching { future.get() }
        }, { runnable -> scope.launch { withContext(Dispatchers.Main) { runnable.run() } } })
    }

    /** Polls the service for the remaining sleep time while a timer is active. */
    private fun startSleepTimerTicker() {
        scope.launch {
            while (true) {
                delay(5_000L)
                if (_sleepTimerMinutes.value != null) {
                    querySleepTimerRemaining()
                }
            }
        }
    }

    private fun querySleepTimerRemaining() {
        val c = controller ?: return
        val command = SessionCommand(PlaybackService.COMMAND_GET_SLEEP_TIMER_REMAINING, Bundle.EMPTY)
        val future: ListenableFuture<SessionResult> = c.sendCustomCommand(command, Bundle.EMPTY)
        future.addListener({
            val result = runCatching { future.get() }.getOrNull() ?: return@addListener
            if (result.resultCode == SessionResult.RESULT_SUCCESS) {
                val extras = result.extras
                if (extras.containsKey(PlaybackService.EXTRA_REMAINING_MS)) {
                    _sleepTimerRemainingMs.value = extras.getLong(PlaybackService.EXTRA_REMAINING_MS)
                } else {
                    // Timer has expired or was cancelled.
                    _sleepTimerMinutes.value = null
                    _sleepTimerRemainingMs.value = null
                }
            }
        }, { runnable -> scope.launch { withContext(Dispatchers.Main) { runnable.run() } } })
    }

    fun release() {
        controller?.removeListener(deviceInfoListener)
        controller?.release()
        controller = null
    }

    private fun startPositionTicker() {
        scope.launch {
            while (true) {
                val c = controller
                if (c != null) {
                    _isPlaying.value = c.isPlaying
                    _positionMs.value = c.currentPosition.coerceAtLeast(0L)
                    _durationMs.value = c.duration.coerceAtLeast(0L)
                    _shuffleEnabled.value = c.getShuffleModeEnabled()
                    // Which queue item is active?
                    val idx = c.currentMediaItemIndex
                    if (idx in _queue.value.indices) _current.value = _queue.value[idx]
                    persistIfChanged()
                    notifyWidgetIfChanged()
                }
                delay(500)
            }
        }
    }

    /** Persist the current track + position (throttled to once per ~2s per track) so a
     *  fresh app launch can resume exactly where the user left off. Live restreams are
     *  skipped — they're indefinite streams with no meaningful resume position. */
    private fun persistIfChanged() {
        val track = _current.value ?: return
        if (track.id.startsWith("live-")) return
        if (_positionMs.value <= 0L) return
        if (track.id == lastPersistedTrackId && _positionMs.value % 2000L > 500L) return
        lastPersistedTrackId = track.id
        scope.launch { repository.saveLastPlayback(track, _positionMs.value) }
    }

    /** Re-render the home-screen widget only when the current track or play state
     *  actually changed (throttles the frequent ticker updates). Live streams are
     *  included — the widget shows the live DJ's title/artist. */
    private fun notifyWidgetIfChanged() {
        val track = _current.value
        val trackId = track?.id
        val playing = _isPlaying.value
        if (trackId == lastWidgetTrackId && playing == lastWidgetPlaying) return
        lastWidgetTrackId = trackId
        lastWidgetPlaying = playing
        scope.launch { repository.saveNowPlayingTrack(track, playing) }
        context.sendBroadcast(Intent(ACTION_WIDGET_UPDATE).setPackage(context.packageName))
    }

    companion object {
        /** Broadcast action the home-screen widget listens to for "re-render now". */
        const val ACTION_WIDGET_UPDATE = "com.starchive.player.widget.UPDATE"
    }
}

/** Map a scraped [Track] to a Media3 item, carrying artwork + metadata for the notification. */
fun Track.toMediaItem(): MediaItem {
    val metadata = MediaMetadata.Builder()
        .setTitle(title)
        .setArtist(artistName)
        .setArtworkUri(thumbnailUrl?.let { android.net.Uri.parse(it) })
        .setIsBrowsable(false)
        .setIsPlayable(true)
        .build()
    return MediaItem.Builder()
        .setUri(url)
        .setMediaId(id)
        .setMimeType(mimeType ?: MimeTypes.AUDIO_MPEG)
        .setMediaMetadata(metadata)
        .applyLiveConfigIfLive(id)
        .build()
}

/** Attaches an empty live configuration to live items so ExoPlayer reports them as live. */
private fun MediaItem.Builder.applyLiveConfigIfLive(mediaId: String): MediaItem.Builder {
    if (mediaId.startsWith("live-")) {
        setLiveConfiguration(MediaItem.LiveConfiguration.Builder().build())
    }
    return this
}

/**
 * Same as [toMediaItem], but plays the local downloaded file instead of streaming
 * when a copy exists (offline playback, saves mobile data).
 */
fun Track.toMediaItemWithLocal(downloadManager: DownloadManager): MediaItem {
    val local = downloadManager.localUri(id)
    if (local != null) {
        val metadata = MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(artistName)
            .setArtworkUri(thumbnailUrl?.let { android.net.Uri.parse(it) })
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .build()
        return MediaItem.Builder()
            .setUri(local)
            .setMediaId(id)
            .setMimeType(MimeTypes.AUDIO_MPEG)
            .setMediaMetadata(metadata)
            .applyLiveConfigIfLive(id)
            .build()
    }
    return toMediaItem()
}
