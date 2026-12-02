package com.starchive.player.ui

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.starchive.player.data.Artist
import com.starchive.player.data.ArtistListLayout
import com.starchive.player.data.Repository
import com.starchive.player.data.Track
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface UiState<out T> {
    data object Loading : UiState<Nothing>
    data class Success<T>(val data: T) : UiState<T>
    data class Error(val message: String) : UiState<Nothing>
}

enum class ArtistSort { NAME, DATE }

class MainViewModel(private val repo: Repository) : ViewModel() {

    private val _tracks = MutableStateFlow<UiState<List<Track>>>(UiState.Loading)
    val tracks: StateFlow<UiState<List<Track>>> = _tracks.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _searchResults = MutableStateFlow<UiState<List<Track>>>(UiState.Success(emptyList()))
    val searchResults: StateFlow<UiState<List<Track>>> = _searchResults.asStateFlow()

    private val _artistSort = MutableStateFlow(ArtistSort.DATE)
    val artistSort: StateFlow<ArtistSort> = _artistSort.asStateFlow()

    /** Ascending vs descending for the current sort; clicking the active chip toggles it. */
    private val _sortAscending = MutableStateFlow(false)
    val sortAscending: StateFlow<Boolean> = _sortAscending.asStateFlow()

    private val _favoriteTrackObjects = MutableStateFlow<UiState<List<Track>>>(UiState.Success(emptyList()))
    val favoriteTrackObjects: StateFlow<UiState<List<Track>>> = _favoriteTrackObjects.asStateFlow()

    /** Last network failure while loading artists, so the UI can show a real error
        instead of sitting on Loading forever when the server is unreachable. */
    private val _artistsLoadError = MutableStateFlow<String?>(null)

    /** Date each DJ was first seen with, so refreshes cannot reorder the list mid-scroll. */
    private val sortDates = mutableMapOf<String, Long>()

    private fun freezeDates(artists: List<Artist>, dates: Map<String, Long>) {
        val ids = artists.mapTo(HashSet()) { it.id }
        sortDates.keys.retainAll(ids)
        artists.forEach { a ->
            sortDates.getOrPut(a.id) { a.sourceDateMillis.takeIf { it > 0L } ?: dates[a.id] ?: 0L }
        }
    }

    /** Artists exposed with their avatars; loading state derived from emptiness. */
    val artists: StateFlow<UiState<List<Artist>>> = combine(
        combine(repo.artists, _artistSort, _sortAscending) { list, sort, asc -> Triple(list, sort, asc) },
        repo.latestDateByArtist,
    ) { (list, sort, asc), dates ->
        freezeDates(list, dates)
        val sorted = when (sort) {
            ArtistSort.NAME -> if (asc) list.sortedBy { it.displayName.lowercase() }
                else list.sortedByDescending { it.displayName.lowercase() }
            // By the source's own per-artist date (folder last-modified), falling back
            // to the persisted track-derived date. Default (asc=false) = newest first.
            //
            // The date for an artist changes between refreshes (their folder was modified),
            // which used to re-sort the whole list under the user's finger mid-tap. Dates are
            // therefore frozen on first sight of each DJ: an id keeps the date it was first
            // seen with, and only genuinely new DJs are inserted by their own date.
            ArtistSort.DATE -> {
                val keyed = list.sortedWith(
                    compareByDescending<Artist> { a ->
                        sortDates[a.id] ?: a.sourceDateMillis.takeIf { it > 0L } ?: dates[a.id] ?: 0L
                    }.thenBy { it.displayName.lowercase(java.util.Locale.ROOT) }
                )
                if (asc) keyed.reversed() else keyed
            }
        }
        when {
            list.isEmpty() && _artistsLoadError.value != null ->
                UiState.Error(_artistsLoadError.value ?: "Could not load artists")
            list.isEmpty() -> UiState.Loading
            else -> UiState.Success(sorted)
        }
    }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), UiState.Loading)

    val favoriteTracks: StateFlow<Set<String>> = repo.favoriteTracks
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    val favoriteArtists: StateFlow<Set<String>> = repo.favoriteArtists
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    // AA sort state mirrors the phone: NAME/DATE and ascending/descending.
    private val _aaSort = MutableStateFlow(ArtistSort.DATE)
    val aaSort: StateFlow<ArtistSort> = _aaSort.asStateFlow()
    private val _aaSortAscending = MutableStateFlow(false)
    val aaSortAscending: StateFlow<Boolean> = _aaSortAscending.asStateFlow()

    /** Current live DJs, exposed for the Android Auto browse tree. */
    val liveArtists: StateFlow<List<Artist>> = repo.liveArtists
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _liveRefreshing = MutableStateFlow(false)

    /** High-quality MP3 restream URL for a live DJ. */
    fun liveStreamUrlHigh(username: String): String = repo.liveStreamUrlHigh(username)

    /** Low-quality Ogg restream URL for a live DJ. */
    fun liveStreamUrlLow(username: String): String = repo.liveStreamUrlLow(username)

    /** Playable HQ restream URL for a live DJ's Twitch channel. */
    @Deprecated("Use liveStreamUrlHigh or liveStreamUrlLow")
    fun liveStreamUrl(username: String): String = liveStreamUrlHigh(username)

    /** Last-played track/position + per-artist resume points. */
    val lastTrackId: StateFlow<String?> = repo.lastTrackId
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val lastPositionMs: StateFlow<Long> = repo.lastPositionMs
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0L)
    val artistPositions: StateFlow<Map<String, Pair<String, Long>>> = repo.artistPositions
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    /** Recently played resume points, hydrated from the ordered history and current artists.
     *  Unresolvable (deleted) tracks and live streams are skipped. */
    val recentResumePoints: StateFlow<List<ResumePoint>> = combine(
        repo.recentHistory,
        repo.artists,
    ) { history, artists ->
        val artistMap = artists.associateBy { it.id }
        history.mapNotNull { entry ->
            if (entry.trackId.startsWith("live-")) return@mapNotNull null
            val artist = artistMap[entry.artistId] ?: return@mapNotNull null
            val tracks = runCatching { repo.tracks(artist) }.getOrElse { return@mapNotNull null }
            val index = tracks.indexOfFirst { it.id == entry.trackId }.takeIf { it >= 0 } ?: return@mapNotNull null
            ResumePoint(artist, tracks, index, entry.positionMs)
        }
    }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Remove a single track's resume entry from the recent history. */
    fun removeResumePoint(trackId: String) {
        viewModelScope.launch { repo.removeRecent(trackId) }
    }

    /** Remove all resume entries from the continue-listening list. */
    fun clearResumePoints() {
        viewModelScope.launch { repo.clearRecentHistory() }
    }

    /** A playable resume point. */
    data class ResumePoint(val artist: Artist, val tracks: List<Track>, val index: Int, val positionMs: Long)

    /** Resolve the last-played track into a full resume point for launch, or null if none. */
    suspend fun lastResumePoint(): ResumePoint? {
        val trackId = repo.lastTrackId.first() ?: return null
        val pos = repo.lastPositionMs.first()
        val track = runCatching { repo.trackById(trackId) }.getOrNull() ?: return null
        val artist = repo.artists.value.find { it.id == track.artistId }
            ?: Artist(track.artistId, track.artistName, null, null)
        val tracks = runCatching { repo.tracks(artist) }.getOrElse { return null }
        val index = tracks.indexOfFirst { it.id == trackId }.takeIf { it >= 0 } ?: 0
        return ResumePoint(artist, tracks, index, pos)
    }

    /** Resolve the saved resume point for a single artist (favourite-DJ resume), or null. */
    suspend fun resumePointForArtist(artist: Artist): ResumePoint? {
        val saved = repo.artistPositions.first()[artist.id] ?: return null
        val tracks = runCatching { repo.tracks(artist) }.getOrElse { return null }
        val index = tracks.indexOfFirst { it.id == saved.first }
        if (index < 0) return null
        return ResumePoint(artist, tracks, index, saved.second)
    }

    /** Grid / list layout for the Browse artist screen. */
    val artistListLayout: StateFlow<ArtistListLayout> = repo.artistListLayout
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ArtistListLayout.GRID)

    /** App-only playback volume (0..100). */
    val appVolume: StateFlow<Int> = repo.appVolume
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 100)

    val recentSearches: StateFlow<List<String>> = repo.recentSearches
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun loadArtists(forceRefresh: Boolean = false) {
        viewModelScope.launch {
            _artistsLoadError.value = null
            runCatching { repo.loadArtists(forceRefresh) }
                .onFailure { e -> _artistsLoadError.value = e.message ?: "Could not load artists" }
            launch { repo.refreshAvatars() }
            launch { repo.loadLive(forceRefresh) }
            launch { repo.loadLatestDates() }
        }
    }

    /** Sort the artist list with the same logic used on the phone. */
    fun sortedArtists(artists: List<Artist>, dates: Map<String, Long>, sort: ArtistSort, asc: Boolean): List<Artist> {
        return when (sort) {
            ArtistSort.NAME -> if (asc) artists.sortedBy { it.displayName.lowercase() }
                else artists.sortedByDescending { it.displayName.lowercase() }
            ArtistSort.DATE -> {
                val keyed = artists.sortedByDescending { a -> a.sourceDateMillis.takeIf { it > 0L } ?: dates[a.id] ?: 0L }
                if (asc) keyed.reversed() else keyed
            }
        }
    }

    fun loadLive(forceRefresh: Boolean = false) {
        viewModelScope.launch {
            if (forceRefresh) _liveRefreshing.value = true
            try {
                repo.loadLive(forceRefresh)
            } finally {
                if (forceRefresh) _liveRefreshing.value = false
            }
        }
    }

    /** True while a user-requested live roster refresh is in flight (drives the Refresh label). */
    val liveRefreshing: StateFlow<Boolean> = _liveRefreshing.asStateFlow()

    fun toggleArtistListLayout() {
        val next = if (artistListLayout.value == ArtistListLayout.GRID) ArtistListLayout.LIST else ArtistListLayout.GRID
        viewModelScope.launch { repo.setArtistListLayout(next) }
    }

    fun setArtistSort(sort: ArtistSort) {
        // Clicking the already-active sort reverses its direction; switching sort
        // picks a sensible default direction (NAME asc, DATE newest-first).
        if (sort == _artistSort.value) {
            _sortAscending.value = !_sortAscending.value
        } else {
            _artistSort.value = sort
            _sortAscending.value = sort == ArtistSort.NAME
        }
    }

    /** Mirror sort change to AA sort state so both surfaces stay in sync. */
    fun setAASort(sort: ArtistSort) {
        if (sort == _aaSort.value) {
            _aaSortAscending.value = !_aaSortAscending.value
        } else {
            _aaSort.value = sort
            _aaSortAscending.value = sort == ArtistSort.NAME
        }
    }

    fun loadTracks(artist: Artist) {
        _tracks.value = UiState.Loading
        viewModelScope.launch {
            runCatching { repo.tracks(artist) }
                .onSuccess { _tracks.value = UiState.Success(it) }
                .onFailure { _tracks.value = UiState.Error(it.message ?: "Could not load tracks") }
        }
    }

    /** Resolves favorite track ids into full track objects (artwork, url, etc). */
    fun loadFavoriteTrackObjects() {
        viewModelScope.launch {
            _favoriteTrackObjects.value = UiState.Loading
            val ids = favoriteTracks.value
            runCatching { repo.favoriteTrackObjects(ids) }
                .onSuccess { _favoriteTrackObjects.value = UiState.Success(it) }
                .onFailure { _favoriteTrackObjects.value = UiState.Error(it.message ?: "Could not load favorites") }
        }
    }

    fun onSearchQueryChange(query: String) {
        _searchQuery.value = query
        if (query.isBlank()) {
            _searchResults.value = UiState.Success(emptyList())
            return
        }
        viewModelScope.launch {
            _searchResults.value = UiState.Loading
            runCatching { repo.search(query) }
                .onSuccess { _searchResults.value = UiState.Success(it) }
                .onFailure { _searchResults.value = UiState.Error(it.message ?: "Search failed") }
        }
    }

    /** Records a committed search (e.g. submit / track tapped) into persisted history. */
    fun recordSearch(query: String) {
        if (query.isBlank()) return
        viewModelScope.launch { repo.recordSearch(query) }
    }

    fun clearSearchHistory() {
        viewModelScope.launch { repo.clearSearchHistory() }
    }

    fun toggleFavoriteTrack(track: Track) {
        viewModelScope.launch { repo.toggleFavoriteTrack(track) }
    }

    fun toggleFavoriteArtist(artist: Artist) {
        viewModelScope.launch { repo.toggleFavoriteArtist(artist) }
    }

    class Factory(private val context: Context) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass == MainViewModel::class.java)
            return MainViewModel(Repository(context)) as T
        }
    }
}
