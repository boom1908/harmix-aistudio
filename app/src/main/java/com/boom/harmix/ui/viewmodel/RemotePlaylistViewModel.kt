package com.boom.harmix.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.boom.harmix.core.OfflineException
import com.boom.harmix.data.local.LibraryRepository
import com.boom.harmix.extractor.StreamItem
import com.boom.harmix.innertube.InnertubeRepository
import com.boom.harmix.innertube.RemotePlaylistPage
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
    private val innertubeRepository: InnertubeRepository,
    private val libraryRepository: LibraryRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow<RemotePlaylistUiState>(RemotePlaylistUiState.Loading)
    val uiState: StateFlow<RemotePlaylistUiState> = _uiState.asStateFlow()

    private val _isSavingCopy = MutableStateFlow(false)
    val isSavingCopy: StateFlow<Boolean> = _isSavingCopy.asStateFlow()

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
            if (cached != null && cached.tracks.isNotEmpty()) {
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
                if (fresh.tracks.isNotEmpty()) {
                    _uiState.value = RemotePlaylistUiState.Content(page = fresh, isRefreshing = false)
                } else if (cached != null) {
                    _uiState.value = RemotePlaylistUiState.Content(
                        page = cached,
                        isRefreshing = false
                    )
                } else {
                    _uiState.value = RemotePlaylistUiState.Content(page = fresh, isRefreshing = false)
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

    fun saveCopyToHarmix(title: String, songs: List<StreamItem>, onSaved: () -> Unit) {
        if (_isSavingCopy.value || songs.isEmpty()) return
        viewModelScope.launch {
            _isSavingCopy.value = true
            try {
                val playlistId = libraryRepository.createPlaylist(title.ifBlank { "Saved Playlist" })
                libraryRepository.mergeSongsIntoPlaylist(playlistId, songs)
                onSaved()
            } finally {
                _isSavingCopy.value = false
            }
        }
    }
}
