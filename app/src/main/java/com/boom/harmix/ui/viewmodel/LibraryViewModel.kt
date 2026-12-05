package com.boom.harmix.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.boom.harmix.core.OfflineException
import com.boom.harmix.data.local.LibraryRepository
import com.boom.harmix.data.local.PlaylistUi
import com.boom.harmix.extractor.StreamItem
import com.boom.harmix.innertube.InnertubeRepository
import com.boom.harmix.innertube.YtMusicPlaylistCard
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val libraryRepository: LibraryRepository,
    private val innertubeRepository: InnertubeRepository
) : ViewModel() {

    val savedSongs: StateFlow<List<StreamItem>> = libraryRepository.getSavedSongs()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val likedSongs: StateFlow<List<StreamItem>> = libraryRepository.getLikedSongs()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val playlists: StateFlow<List<PlaylistUi>> = libraryRepository.getPlaylists()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val isYtMusicConnected: StateFlow<Boolean> = innertubeRepository.sessionFlow
        .map { it?.isSignedIn == true }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), innertubeRepository.isSignedIn)

    val ytMusicPlaylists: StateFlow<List<YtMusicPlaylistCard>> = innertubeRepository.cachedLibraryFlow
        .map { snapshot -> snapshot?.playlists.orEmpty().map { it.toModel() } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val ytMusicLikedPreview: StateFlow<List<StreamItem>> = innertubeRepository.cachedLibraryFlow
        .map { snapshot -> snapshot?.likedPreview.orEmpty().map { it.toStreamItem() } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val ytMusicLikedCount: StateFlow<Int> = innertubeRepository.cachedLibraryFlow
        .map { snapshot -> snapshot?.likedTotalHint ?: 0 }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    private val _isRefreshingYtMusic = MutableStateFlow(false)
    val isRefreshingYtMusic: StateFlow<Boolean> = _isRefreshingYtMusic.asStateFlow()

    private val _ytMusicError = MutableStateFlow<String?>(null)
    val ytMusicError: StateFlow<String?> = _ytMusicError.asStateFlow()

    init {
        viewModelScope.launch {
            innertubeRepository.sessionFlow.collectLatest { session ->
                if (session?.isSignedIn == true) {
                    refreshYtMusic(force = false)
                }
            }
        }
    }

    fun refreshYtMusic(force: Boolean = true) {
        if (!innertubeRepository.isSignedIn || _isRefreshingYtMusic.value) return
        viewModelScope.launch {
            _isRefreshingYtMusic.value = true
            _ytMusicError.value = null
            try {
                innertubeRepository.refreshLibraryCache(force = force)
            } catch (e: OfflineException) {
                _ytMusicError.value = "Offline — showing cached YouTube Music library"
            } catch (e: Exception) {
                _ytMusicError.value = e.message ?: "Couldn't refresh YouTube Music library"
            } finally {
                _isRefreshingYtMusic.value = false
            }
        }
    }

    fun createPlaylist(name: String) {
        if (name.isBlank()) return
        viewModelScope.launch { libraryRepository.createPlaylist(name) }
    }

    fun removeSong(item: StreamItem) {
        viewModelScope.launch { libraryRepository.removeSong(item) }
    }

    fun removeSongFromPlaylist(playlistId: Long, songUrl: String) {
        viewModelScope.launch { libraryRepository.removeSongFromPlaylist(playlistId, songUrl) }
    }

    fun renamePlaylist(playlistId: Long, name: String) {
        viewModelScope.launch { libraryRepository.renamePlaylist(playlistId, name) }
    }

    fun deletePlaylist(playlistId: Long) {
        viewModelScope.launch { libraryRepository.deletePlaylist(playlistId) }
    }
}
