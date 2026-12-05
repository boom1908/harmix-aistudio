package com.boom.harmix.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.boom.harmix.core.OfflineException
import com.boom.harmix.data.local.SearchHistoryStore
import com.boom.harmix.extractor.StreamItem
import com.boom.harmix.innertube.ArtistSearchHit
import com.boom.harmix.innertube.ExploreFeedData
import com.boom.harmix.innertube.InnertubeRepository
import com.boom.harmix.innertube.YtMusicPlaylistCard
import com.boom.harmix.metadata.MetadataRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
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

    private val _exploreState = MutableStateFlow(
        ExploreUiState(
            feed = ExploreFeedData(moodCards = InnertubeRepository.DEFAULT_EXPLORE_MOODS),
            isLoading = true
        )
    )
    val exploreState: StateFlow<ExploreUiState> = _exploreState.asStateFlow()

    val history: StateFlow<List<String>> = searchHistoryStore.history

    init {
        loadExplore(forceRefresh = false)
    }

    fun loadExplore(forceRefresh: Boolean = false) {
        viewModelScope.launch {
            val cached = innertubeRepository.getCachedExploreFeed()
            if (cached != null) {
                _exploreState.value = ExploreUiState(
                    feed = cached.copy(
                        moodCards = cached.moodCards.ifEmpty { InnertubeRepository.DEFAULT_EXPLORE_MOODS }
                    ),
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
                    error = if (cached == null) "Connect to the internet to load Explore." else null
                )
            } catch (e: Exception) {
                _exploreState.value = _exploreState.value.copy(
                    isLoading = false,
                    error = if (cached == null) (e.message ?: "Couldn't load Explore.") else null
                )
            }
        }
    }

    fun onQueryChanged(newQuery: String) {
        _query.value = newQuery
        if (newQuery.isBlank()) {
            _uiState.value = SearchUiState.Idle
        }
    }

    fun clearQuery() {
        _query.value = ""
        _uiState.value = SearchUiState.Idle
    }

    fun runSearch(customQuery: String? = null) {
        val currentQuery = (customQuery ?: _query.value).trim()
        if (currentQuery.isEmpty()) {
            _uiState.value = SearchUiState.Idle
            return
        }
        if (customQuery != null) {
            _query.value = currentQuery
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

    fun removeHistory(term: String) = searchHistoryStore.remove(term)

    fun clearHistory() = searchHistoryStore.clear()
}
