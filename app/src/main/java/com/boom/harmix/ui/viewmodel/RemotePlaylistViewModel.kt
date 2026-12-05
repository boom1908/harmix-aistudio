package com.boom.harmix.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.boom.harmix.core.OfflineException
import com.boom.harmix.extractor.StreamItem
import com.boom.harmix.innertube.InnertubeRepository
import com.boom.harmix.innertube.RemotePlaylistPage
import com.boom.harmix.innertube.extractVideoIdFromUrl
import dagger.hilt.android.lifecycle.HiltViewModel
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

        viewModelScope.launch {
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
                val fresh = innertubeRepository.fetchRemotePlaylistPage(
                    browseId = browseId,
                    fallbackTitle = fallbackTitle,
                    fallbackThumb = fallbackThumb
                )
                if (fresh.tracks.isNotEmpty() || fresh.isEditable || cached == null) {
                    _uiState.value = RemotePlaylistUiState.Content(page = fresh, isRefreshing = false)
                } else {
                    _uiState.value = RemotePlaylistUiState.Content(page = cached, isRefreshing = false)
                }
            } catch (e: OfflineException) {
                if (cached != null) {
                    _uiState.value = RemotePlaylistUiState.Content(
                        page = cached,
                        isRefreshing = false,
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

    fun loadMore() {
        val current = _uiState.value as? RemotePlaylistUiState.Content ?: return
        if (current.isLoadingMore || current.page.continuation.isNullOrBlank()) return

        viewModelScope.launch {
            _uiState.value = current.copy(isLoadingMore = true, errorBanner = null)
            try {
                val updated = innertubeRepository.loadMoreRemotePlaylist(current.page)
                _uiState.value = RemotePlaylistUiState.Content(
                    page = updated,
                    isRefreshing = false,
                    isLoadingMore = false
                )
            } catch (e: Exception) {
                _uiState.value = current.copy(
                    isLoadingMore = false,
                    errorBanner = e.message ?: "Couldn't load more tracks."
                )
            }
        }
    }

    fun renamePlaylist(newTitle: String, onResult: (Boolean, String) -> Unit) {
        val current = _uiState.value as? RemotePlaylistUiState.Content ?: return
        val trimmed = newTitle.trim()
        if (trimmed.isBlank()) return
        viewModelScope.launch {
            try {
                innertubeRepository.renameYtPlaylist(current.page.browseId, trimmed)
                _uiState.value = current.copy(page = current.page.copy(title = trimmed))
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
        viewModelScope.launch {
            try {
                innertubeRepository.removeTrackFromYtPlaylist(
                    playlistId = current.page.browseId,
                    item = song,
                    knownSetVideoId = setId
                )
                val updatedTracks = current.page.tracks.filterNot { it.url == song.url }
                _uiState.value = current.copy(page = current.page.copy(tracks = updatedTracks))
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
}
