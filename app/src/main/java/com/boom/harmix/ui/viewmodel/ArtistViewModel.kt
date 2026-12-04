package com.boom.harmix.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.boom.harmix.core.OfflineException
import com.boom.harmix.data.local.LibraryRepository
import com.boom.harmix.extractor.StreamItem
import com.boom.harmix.innertube.InnertubeRepository
import com.boom.harmix.metadata.MetadataRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed class ArtistUiState {
    data object Loading : ArtistUiState()
    data class Success(
        val artistName: String,
        val avatarUrl: String?,
        val subscribers: String?,
        val songs: List<StreamItem>
    ) : ArtistUiState()
    data class Error(val message: String, val offline: Boolean = false) : ArtistUiState()
}

@HiltViewModel
class ArtistViewModel @Inject constructor(
    private val innertubeRepository: InnertubeRepository,
    private val metadataRepository: MetadataRepository,
    private val libraryRepository: LibraryRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow<ArtistUiState>(ArtistUiState.Loading)
    val uiState: StateFlow<ArtistUiState> = _uiState.asStateFlow()

    private val _isSaving = MutableStateFlow(false)
    val isSaving: StateFlow<Boolean> = _isSaving.asStateFlow()

    private var loadedKey: String? = null

    fun loadArtist(
        artistName: String,
        browseId: String? = null,
        seedVideoId: String? = null,
        initialAvatarUrl: String? = null,
        forceReload: Boolean = false
    ) {
        val key = "$artistName|${browseId.orEmpty()}|${seedVideoId.orEmpty()}"
        if (!forceReload && loadedKey == key && _uiState.value is ArtistUiState.Success) return
        loadedKey = key

        viewModelScope.launch {
            _uiState.value = ArtistUiState.Loading
            try {
                // 1. Primary path: Pure Kotlin InnerTube real artist page (exact UC... channel!)
                val page = innertubeRepository.getArtistPage(
                    artistName = artistName,
                    browseId = browseId,
                    seedVideoId = seedVideoId,
                    limit = 30
                )

                if (page != null && page.topSongs.isNotEmpty()) {
                    _uiState.value = ArtistUiState.Success(
                        artistName = page.name.ifBlank { artistName },
                        avatarUrl = page.avatarUrl ?: initialAvatarUrl ?: page.topSongs.firstOrNull()?.thumbnailUrl,
                        subscribers = page.subscribers,
                        songs = page.topSongs
                    )
                    return@launch
                }

                // 2. Fallback only if no YouTube Music artist channel exists for this name
                val fallbackSongs = metadataRepository.getArtistTopTracks(artistName, limit = 25)
                _uiState.value = ArtistUiState.Success(
                    artistName = page?.name?.ifBlank { artistName } ?: artistName,
                    avatarUrl = page?.avatarUrl ?: initialAvatarUrl ?: fallbackSongs.firstOrNull()?.thumbnailUrl,
                    subscribers = page?.subscribers,
                    songs = fallbackSongs
                )
            } catch (e: OfflineException) {
                _uiState.value = ArtistUiState.Error(e.message ?: "You're offline.", offline = true)
            } catch (e: Exception) {
                _uiState.value = ArtistUiState.Error(e.message ?: "Couldn't load artist tracks.")
            }
        }
    }

    fun saveArtistPlaylist(
        playlistName: String,
        songs: List<StreamItem>,
        onSaved: () -> Unit
    ) {
        if (_isSaving.value || songs.isEmpty()) return
        viewModelScope.launch {
            _isSaving.value = true
            try {
                val playlistId = libraryRepository.createPlaylist(playlistName)
                songs.forEach { song ->
                    libraryRepository.addSongToPlaylistIfAbsent(playlistId, song)
                }
                onSaved()
            } finally {
                _isSaving.value = false
            }
        }
    }
}
