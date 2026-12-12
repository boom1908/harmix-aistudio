package com.boom.harmix.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.boom.harmix.core.OfflineException
import com.boom.harmix.extractor.StreamItem
import com.boom.harmix.innertube.InnertubeRepository
import com.boom.harmix.innertube.RemotePlaylistPage
import com.boom.harmix.innertube.canonicalYouTubeUrl
import com.boom.harmix.innertube.extractVideoIdFromUrl
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed class RemotePlaylistUiState {
    data object Loading : RemotePlaylistUiState()
    data class Content(
        val page: RemotePlaylistPage,
        val isRefreshing: Boolean = false,
        val isLoadingMore: Boolean = false,
        val errorBanner: String? = null
    ) : RemotePlaylistUiState()
    data class Error(val message: String, val offline: Boolean = false) : RemotePlaylistUiState()
}

@HiltViewModel
class RemotePlaylistViewModel @Inject constructor(
    private val innertubeRepository: InnertubeRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow<RemotePlaylistUiState>(RemotePlaylistUiState.Loading)
    val uiState: StateFlow<RemotePlaylistUiState> = _uiState.asStateFlow()

    private val _isSavingCopy = MutableStateFlow(false)
    val isSavingCopy: StateFlow<Boolean> = _isSavingCopy.asStateFlow()

    val isYtMusicSignedIn: Boolean get() = innertubeRepository.isSignedIn

    private var loadedBrowseId: String? = null
    private var activeLoadJob: Job? = null

    fun load(
        browseId: String,
        fallbackTitle: String,
        fallbackThumb: String?,
        forceRefresh: Boolean = false
    ) {
        if (browseId.isBlank()) return
        if (!forceRefresh && loadedBrowseId == browseId && _uiState.value is RemotePlaylistUiState.Content) {
            return
        }
        loadedBrowseId = browseId
        activeLoadJob?.cancel()

        activeLoadJob = viewModelScope.launch {
            val cached = innertubeRepository.getCachedPlaylistPage(browseId)
            if (cached != null && (cached.tracks.isNotEmpty() || cached.isEditable)) {
                _uiState.value = RemotePlaylistUiState.Content(
                    page = cached.copy(
                        title = cached.title.ifBlank { fallbackTitle.ifBlank { "Playlist" } },
                        thumbnailUrl = cached.thumbnailUrl ?: fallbackThumb
                    ),
                    isRefreshing = true
                )
            } else {
                _uiState.value = RemotePlaylistUiState.Loading
            }

            try {
                // Page 1 loads first so song cards #1..#100 render immediately in top-to-bottom order
                val fresh = innertubeRepository.fetchRemotePlaylistPage(
                    browseId = browseId,
                    fallbackTitle = fallbackTitle,
                    fallbackThumb = fallbackThumb
                )
                val initialPage = if (fresh.tracks.isNotEmpty() || fresh.isEditable || cached == null) {
                    fresh
                } else {
                    cached
                }
                val hasMore = !initialPage.continuation.isNullOrBlank()
                _uiState.value = RemotePlaylistUiState.Content(
                    page = initialPage,
                    isRefreshing = false,
                    isLoadingMore = hasMore
                )
                // Automatically stream all remaining continuation pages sequentially (first-to-last order)
                if (hasMore) {
                    streamRemainingPages(initialPage)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: OfflineException) {
                if (cached != null) {
                    _uiState.value = RemotePlaylistUiState.Content(
                        page = cached,
                        isRefreshing = false,
                        isLoadingMore = false,
                        errorBanner = "Offline — showing cached tracks"
                    )
                } else {
                    _uiState.value = RemotePlaylistUiState.Error(
                        e.message ?: "You're offline.",
                        offline = true
                    )
                }
            } catch (e: Exception) {
                if (cached != null) {
                    _uiState.value = RemotePlaylistUiState.Content(
                        page = cached,
                        isRefreshing = false,
                        isLoadingMore = false,
                        errorBanner = "Showing cached playlist"
                    )
                } else {
                    _uiState.value = RemotePlaylistUiState.Error(
                        e.message ?: "Couldn't load playlist."
                    )
                }
            }
        }
    }

    /**
     * Manual retry entry point in case a transient network error interrupted automatic loading.
     */
    fun loadMore() {
        val current = _uiState.value as? RemotePlaylistUiState.Content ?: return
        if (current.isLoadingMore || current.page.continuation.isNullOrBlank()) return

        activeLoadJob?.cancel()
        activeLoadJob = viewModelScope.launch {
            _uiState.value = current.copy(isLoadingMore = true, errorBanner = null)
            streamRemainingPages(current.page)
        }
    }

    private suspend fun streamRemainingPages(startPage: RemotePlaylistPage) {
        var currentPage = startPage
        val seenTokens = HashSet<String>()
        var pagesFetched = 1

        while (true) {
            val token = currentPage.continuation?.takeIf { it.isNotBlank() } ?: break
            if (pagesFetched >= MAX_AUTO_PAGES || !seenTokens.add(token)) break

            try {
                val updated = innertubeRepository.loadMoreRemotePlaylist(currentPage)
                val madeProgress = updated.tracks.size > currentPage.tracks.size
                val nextToken = updated.continuation?.takeIf { it.isNotBlank() && it != token }
                val finalPage = if (!madeProgress && nextToken == null) {
                    updated.copy(continuation = null)
                } else {
                    updated.copy(continuation = nextToken)
                }
                currentPage = finalPage
                pagesFetched++

                val moreRemaining = !currentPage.continuation.isNullOrBlank() && pagesFetched < MAX_AUTO_PAGES
                val latest = _uiState.value as? RemotePlaylistUiState.Content
                // Preserve any local title rename or track removal that happened while streaming
                val mergedPage = if (latest != null && latest.page.browseId == currentPage.browseId) {
                    currentPage.copy(title = latest.page.title.ifBlank { currentPage.title })
                } else {
                    currentPage
                }
                _uiState.value = RemotePlaylistUiState.Content(
                    page = mergedPage,
                    isRefreshing = false,
                    isLoadingMore = moreRemaining,
                    errorBanner = null
                )
                if (!madeProgress && nextToken == null) break
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.value = RemotePlaylistUiState.Content(
                    page = currentPage,
                    isRefreshing = false,
                    isLoadingMore = false,
                    errorBanner = "Couldn't load remaining tracks"
                )
                return
            }
        }

        val latest = _uiState.value as? RemotePlaylistUiState.Content ?: return
        if (latest.isLoadingMore) {
            _uiState.value = latest.copy(isLoadingMore = false)
        }
    }

    fun renamePlaylist(newTitle: String, onResult: (Boolean, String) -> Unit) {
        val current = _uiState.value as? RemotePlaylistUiState.Content ?: return
        val trimmed = newTitle.trim()
        if (trimmed.isBlank()) return
        viewModelScope.launch {
            try {
                innertubeRepository.renameYtPlaylist(current.page.browseId, trimmed)
                val latest = _uiState.value as? RemotePlaylistUiState.Content ?: current
                _uiState.value = latest.copy(page = latest.page.copy(title = trimmed))
                onResult(true, "Renamed to '$trimmed'")
            } catch (e: Exception) {
                onResult(false, e.message ?: "Couldn't rename playlist.")
            }
        }
    }

    fun deletePlaylist(onResult: (Boolean, String) -> Unit) {
        val current = _uiState.value as? RemotePlaylistUiState.Content ?: return
        viewModelScope.launch {
            try {
                innertubeRepository.deleteYtPlaylist(current.page.browseId)
                onResult(true, "Deleted from YouTube Music")
            } catch (e: Exception) {
                onResult(false, e.message ?: "Couldn't delete playlist.")
            }
        }
    }

    fun removeTrack(song: StreamItem, onResult: (Boolean, String) -> Unit) {
        val current = _uiState.value as? RemotePlaylistUiState.Content ?: return
        val videoId = extractVideoIdFromUrl(song.url)
        val setId = videoId?.let { current.page.setVideoIds[it] }
        val targetCanonical = canonicalYouTubeUrl(song.url)
        viewModelScope.launch {
            try {
                innertubeRepository.removeTrackFromYtPlaylist(
                    playlistId = current.page.browseId,
                    item = song,
                    knownSetVideoId = setId
                )
                val latest = _uiState.value as? RemotePlaylistUiState.Content ?: current
                val updatedTracks = latest.page.tracks.filterNot { canonicalYouTubeUrl(it.url) == targetCanonical }
                _uiState.value = latest.copy(page = latest.page.copy(tracks = updatedTracks))
                onResult(true, "Removed from playlist")
            } catch (e: Exception) {
                onResult(false, e.message ?: "Couldn't remove track.")
            }
        }
    }

    fun saveCopyToYtMusic(title: String, songs: List<StreamItem>, onResult: (Boolean, String) -> Unit) {
        if (_isSavingCopy.value || songs.isEmpty()) return
        if (!innertubeRepository.isSignedIn) {
            onResult(false, "Connect YouTube Music first to save playlists.")
            return
        }
        viewModelScope.launch {
            _isSavingCopy.value = true
            try {
                val cleanTitle = title.ifBlank { "Saved Playlist" }
                innertubeRepository.createYtPlaylist(cleanTitle, songs)
                onResult(true, "Saved '$cleanTitle' to YouTube Music")
            } catch (e: Exception) {
                onResult(false, e.message ?: "Couldn't save playlist copy.")
            } finally {
                _isSavingCopy.value = false
            }
        }
    }

    companion object {
        private const val MAX_AUTO_PAGES = 40
    }
}
