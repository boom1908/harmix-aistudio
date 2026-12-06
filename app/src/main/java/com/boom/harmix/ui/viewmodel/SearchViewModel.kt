package com.boom.harmix.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.boom.harmix.core.OfflineException
import com.boom.harmix.data.local.SearchHistoryStore
import com.boom.harmix.extractor.StreamItem
import com.boom.harmix.innertube.ArtistSearchHit
import com.boom.harmix.innertube.ExploreFeedData
import com.boom.harmix.innertube.ExploreMoodCard
import com.boom.harmix.innertube.InnertubeRepository
import com.boom.harmix.innertube.SearchSuggestionItem
import com.boom.harmix.innertube.YtLinkTarget
import com.boom.harmix.innertube.YtMusicPlaylistCard
import com.boom.harmix.innertube.parseYouTubeLink
import com.boom.harmix.metadata.MetadataRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed class SearchUiState {
    data object Idle : SearchUiState()
    data object Loading : SearchUiState()
    data class Success(
        val items: List<StreamItem>,
        val artists: List<ArtistSearchHit> = emptyList(),
        val playlists: List<YtMusicPlaylistCard> = emptyList()
    ) : SearchUiState()
    data class Error(val message: String, val offline: Boolean = false) : SearchUiState()
}

data class ExploreUiState(
    val feed: ExploreFeedData = ExploreFeedData(moodCards = InnertubeRepository.DEFAULT_EXPLORE_MOODS),
    val isLoading: Boolean = false,
    val error: String? = null
)

@HiltViewModel
class SearchViewModel @Inject constructor(
    private val innertubeRepository: InnertubeRepository,
    private val metadataRepository: MetadataRepository,
    private val searchHistoryStore: SearchHistoryStore
) : ViewModel() {

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    private val _uiState = MutableStateFlow<SearchUiState>(SearchUiState.Idle)
    val uiState: StateFlow<SearchUiState> = _uiState.asStateFlow()

    private val _suggestions = MutableStateFlow<List<SearchSuggestionItem>>(emptyList())
    val suggestions: StateFlow<List<SearchSuggestionItem>> = _suggestions.asStateFlow()

    private val _remoteRecentSearches = MutableStateFlow<List<SearchSuggestionItem>>(emptyList())
    val remoteRecentSearches: StateFlow<List<SearchSuggestionItem>> = _remoteRecentSearches.asStateFlow()

    private val _detectedLink = MutableStateFlow<YtLinkTarget?>(null)
    val detectedLink: StateFlow<YtLinkTarget?> = _detectedLink.asStateFlow()

    private val _isResolvingLink = MutableStateFlow(false)
    val isResolvingLink: StateFlow<Boolean> = _isResolvingLink.asStateFlow()

    private val _openingMoodId = MutableStateFlow<String?>(null)
    val openingMoodId: StateFlow<String?> = _openingMoodId.asStateFlow()

    private val _exploreState = MutableStateFlow(
        ExploreUiState(
            feed = ExploreFeedData(moodCards = InnertubeRepository.DEFAULT_EXPLORE_MOODS),
            isLoading = false
        )
    )
    val exploreState: StateFlow<ExploreUiState> = _exploreState.asStateFlow()

    val history: StateFlow<List<String>> = searchHistoryStore.history

    private var suggestionJob: Job? = null

    init {
        loadExplore(forceRefresh = false)
        refreshRemoteSearchHistory()
    }

    fun refreshRemoteSearchHistory() {
        if (!innertubeRepository.isSignedIn) return
        viewModelScope.launch {
            val dismissed = searchHistoryStore.dismissedRemote.value
            val synced = runCatching {
                innertubeRepository.getSearchSuggestions("").filter { it.isHistory }
            }.getOrDefault(emptyList())
                .filterNot { it.query.trim().lowercase() in dismissed }
            _remoteRecentSearches.value = synced
        }
    }

    fun loadExplore(forceRefresh: Boolean = false) {
        viewModelScope.launch {
            val cached = innertubeRepository.getCachedExploreFeed()
            if (cached != null && cached.moodCards.isNotEmpty()) {
                _exploreState.value = ExploreUiState(
                    feed = cached,
                    isLoading = forceRefresh
                )
            } else {
                _exploreState.value = _exploreState.value.copy(isLoading = true, error = null)
            }

            try {
                val fresh = innertubeRepository.getExploreFeed(forceRefresh = forceRefresh)
                _exploreState.value = ExploreUiState(feed = fresh, isLoading = false, error = null)
            } catch (e: OfflineException) {
                _exploreState.value = _exploreState.value.copy(
                    isLoading = false,
                    error = if (cached == null) "Connect to the internet to refresh moods." else null
                )
            } catch (e: Exception) {
                _exploreState.value = _exploreState.value.copy(
                    isLoading = false,
                    error = if (cached == null) (e.message ?: "Couldn't refresh Explore.") else null
                )
            }
        }
    }

    fun openMoodPlaylist(
        mood: ExploreMoodCard,
        onOpen: (browseId: String, title: String, thumb: String?) -> Unit,
        onError: (String) -> Unit
    ) {
        if (_openingMoodId.value != null) return
        viewModelScope.launch {
            _openingMoodId.value = mood.id
            try {
                val playlist = innertubeRepository.resolveMoodPlaylist(mood)
                if (playlist != null) {
                    onOpen(
                        playlist.browseId,
                        playlist.title.ifBlank { mood.title },
                        playlist.thumbnailUrl
                    )
                } else {
                    onError("Couldn't find a curated playlist for ${mood.title}.")
                }
            } catch (e: OfflineException) {
                onError(e.message ?: "You're offline.")
            } catch (e: Exception) {
                onError(e.message ?: "Couldn't open ${mood.title} playlist.")
            } finally {
                _openingMoodId.value = null
            }
        }
    }

    fun onQueryChanged(newQuery: String) {
        _query.value = newQuery
        val link = parseYouTubeLink(newQuery)
        _detectedLink.value = link

        if (newQuery.isBlank()) {
            suggestionJob?.cancel()
            _suggestions.value = emptyList()
            _uiState.value = SearchUiState.Idle
            return
        }

        if (link != null) {
            suggestionJob?.cancel()
            _suggestions.value = emptyList()
            return
        }

        // Debounced live autocomplete + synced YT Music history suggestions
        suggestionJob?.cancel()
        suggestionJob = viewModelScope.launch {
            delay(180)
            val dismissed = searchHistoryStore.dismissedRemote.value
            val fetched = runCatching {
                innertubeRepository.getSearchSuggestions(newQuery.trim())
            }.getOrDefault(emptyList())
                .filterNot { it.isHistory && it.query.trim().lowercase() in dismissed }
            if (_query.value == newQuery) {
                _suggestions.value = fetched.take(8)
            }
        }
    }

    fun clearQuery() {
        suggestionJob?.cancel()
        _query.value = ""
        _detectedLink.value = null
        _suggestions.value = emptyList()
        _uiState.value = SearchUiState.Idle
    }

    fun resolveTrackLink(videoId: String, onResolved: (StreamItem) -> Unit) {
        if (_isResolvingLink.value) return
        viewModelScope.launch {
            _isResolvingLink.value = true
            try {
                val track = innertubeRepository.resolveTrackByVideoId(videoId)
                onResolved(track)
            } finally {
                _isResolvingLink.value = false
            }
        }
    }

    fun removeSuggestionHistory(item: SearchSuggestionItem) {
        searchHistoryStore.remove(item.query)
        _suggestions.value = _suggestions.value.filterNot { it.query.equals(item.query, ignoreCase = true) }
        _remoteRecentSearches.value = _remoteRecentSearches.value.filterNot { it.query.equals(item.query, ignoreCase = true) }
        val token = item.feedbackToken
        if (!token.isNullOrBlank()) {
            viewModelScope.launch {
                innertubeRepository.removeSearchHistorySuggestion(token)
            }
        }
    }

    fun runSearch(customQuery: String? = null) {
        val currentQuery = (customQuery ?: _query.value).trim()
        if (currentQuery.isEmpty()) {
            _uiState.value = SearchUiState.Idle
            return
        }
        suggestionJob?.cancel()
        _suggestions.value = emptyList()
        if (customQuery != null) {
            _query.value = currentQuery
            _detectedLink.value = parseYouTubeLink(currentQuery)
        }
        searchHistoryStore.add(currentQuery)

        viewModelScope.launch {
            _uiState.value = SearchUiState.Loading
            try {
                val (songs, artists, playlists) = coroutineScope {
                    val songsDef = async {
                        runCatching { innertubeRepository.searchSongs(currentQuery, limit = 25) }
                            .getOrDefault(emptyList())
                    }
                    val artistsDef = async {
                        runCatching { innertubeRepository.searchArtists(currentQuery, limit = 6) }
                            .getOrDefault(emptyList())
                    }
                    val playlistsDef = async {
                        runCatching { innertubeRepository.searchPlaylists(currentQuery, limit = 6) }
                            .getOrDefault(emptyList())
                    }
                    Triple(songsDef.await(), artistsDef.await(), playlistsDef.await())
                }

                val finalSongs = songs.ifEmpty {
                    runCatching { metadataRepository.search(currentQuery) }.getOrDefault(emptyList())
                }

                _uiState.value = if (finalSongs.isEmpty() && artists.isEmpty() && playlists.isEmpty()) {
                    SearchUiState.Error("No results found")
                } else {
                    SearchUiState.Success(
                        items = finalSongs,
                        artists = artists,
                        playlists = playlists
                    )
                }
                refreshRemoteSearchHistory()
            } catch (e: OfflineException) {
                _uiState.value = SearchUiState.Error(e.message ?: "You're offline.", offline = true)
            } catch (e: Exception) {
                _uiState.value = SearchUiState.Error(e.message ?: "Unknown search error")
            }
        }
    }

    fun selectHistory(term: String) {
        runSearch(term)
    }

    fun removeHistory(term: String) {
        searchHistoryStore.remove(term)
        val matchingRemote = _remoteRecentSearches.value.firstOrNull { it.query.equals(term, ignoreCase = true) }
        _remoteRecentSearches.value = _remoteRecentSearches.value.filterNot { it.query.equals(term, ignoreCase = true) }
        _suggestions.value = _suggestions.value.filterNot { it.isHistory && it.query.equals(term, ignoreCase = true) }
        matchingRemote?.feedbackToken?.let { token ->
            viewModelScope.launch { innertubeRepository.removeSearchHistorySuggestion(token) }
        }
    }

    fun clearHistory() {
        val currentRemote = _remoteRecentSearches.value
        searchHistoryStore.clear(alsoDismissRemoteTerms = currentRemote.map { it.query })
        _remoteRecentSearches.value = emptyList()
        _suggestions.value = _suggestions.value.filterNot { it.isHistory }

        val tokens = currentRemote.mapNotNull { it.feedbackToken?.takeIf { t -> t.isNotBlank() } }
        if (tokens.isNotEmpty()) {
            viewModelScope.launch {
                tokens.forEach { token ->
                    runCatching { innertubeRepository.removeSearchHistorySuggestion(token) }
                }
            }
        }
    }
}
