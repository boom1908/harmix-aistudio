package com.boom.harmix.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.boom.harmix.core.OfflineException
import com.boom.harmix.extractor.StreamItem
import com.boom.harmix.innertube.ArtistSearchHit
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
    private val innertubeRepository: InnertubeRepository
) : ViewModel() {

    val isYtMusicConnected: StateFlow<Boolean> = innertubeRepository.sessionFlow
        .map { it?.isSignedIn == true }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), innertubeRepository.isSignedIn)

    val ytMusicPlaylists: StateFlow<List<YtMusicPlaylistCard>> = innertubeRepository.cachedLibraryFlow
        .map { snapshot -> snapshot?.playlists.orEmpty().map { it.toModel() } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val ytMusicLikedSongs: StateFlow<List<StreamItem>> = innertubeRepository.cachedLibraryFlow
        .map { snapshot -> snapshot?.likedPreview.orEmpty().map { it.toStreamItem() } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val ytMusicLikedCount: StateFlow<Int> = innertubeRepository.cachedLibraryFlow
        .map { snapshot -> snapshot?.likedTotalHint ?: 0 }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val subscribedArtists: StateFlow<List<ArtistSearchHit>> = innertubeRepository.cachedLibraryFlow
        .map { snapshot -> snapshot?.subscribedArtists.orEmpty().map { it.toModel() } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _isRefreshingYtMusic = MutableStateFlow(false)
    val isRefreshingYtMusic: StateFlow<Boolean> = _isRefreshingYtMusic.asStateFlow()

    private val _isCreatingPlaylist = MutableStateFlow(false)
    val isCreatingPlaylist: StateFlow<Boolean> = _isCreatingPlaylist.asStateFlow()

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

    fun createYtMusicPlaylist(name: String, onResult: (Boolean, String) -> Unit = { _, _ -> }) {
        val clean = name.trim()
        if (clean.isBlank() || _isCreatingPlaylist.value) return
        if (!innertubeRepository.isSignedIn) {
            onResult(false, "Connect YouTube Music first to create playlists.")
            return
        }
        viewModelScope.launch {
            _isCreatingPlaylist.value = true
            try {
                innertubeRepository.createYtPlaylist(clean)
                onResult(true, "Created '$clean' on YouTube Music")
            } catch (e: Exception) {
                onResult(false, e.message ?: "Couldn't create playlist.")
            } finally {
                _isCreatingPlaylist.value = false
            }
        }
    }
}
