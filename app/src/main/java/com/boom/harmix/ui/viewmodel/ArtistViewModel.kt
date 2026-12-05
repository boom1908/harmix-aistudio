package com.boom.harmix.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.boom.harmix.core.OfflineException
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
        val browseId: String? = null,
        val artistName: String,
        val avatarUrl: String?,
        val subscribers: String?,
        val isSubscribed: Boolean = false,
        val songs: List<StreamItem>
    ) : ArtistUiState()
    data class Error(val message: String, val offline: Boolean = false) : ArtistUiState()
}

@HiltViewModel
class ArtistViewModel @Inject constructor(
    private val innertubeRepository: InnertubeRepository,
    private val metadataRepository: MetadataRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow<ArtistUiState>(ArtistUiState.Loading)
    val uiState: StateFlow<ArtistUiState> = _uiState.asStateFlow()

    private val _isSaving = MutableStateFlow(false)
    val isSaving: StateFlow<Boolean> = _isSaving.asStateFlow()

    private val _isTogglingSub = MutableStateFlow(false)
    val isTogglingSub: StateFlow<Boolean> = _isTogglingSub.asStateFlow()

    val isYtMusicSignedIn: Boolean get() = innertubeRepository.isSignedIn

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
                val page = innertubeRepository.getArtistPage(
                    artistName = artistName,
                    browseId = browseId,
                    seedVideoId = seedVideoId,
                    limit = 30
                )

                if (page != null && page.topSongs.isNotEmpty()) {
                    _uiState.value = ArtistUiState.Success(
                        browseId = page.browseId,
                        artistName = page.name.ifBlank { artistName },
                        avatarUrl = page.avatarUrl ?: initialAvatarUrl ?: page.topSongs.firstOrNull()?.thumbnailUrl,
                        subscribers = page.subscribers,
                        isSubscribed = page.isSubscribed,
                        songs = page.topSongs
                    )
                    return@launch
                }

                val fallbackSongs = metadataRepository.getArtistTopTracks(artistName, limit = 25)
                _uiState.value = ArtistUiState.Success(
                    browseId = page?.browseId ?: browseId,
                    artistName = page?.name?.ifBlank { artistName } ?: artistName,
                    avatarUrl = page?.avatarUrl ?: initialAvatarUrl ?: fallbackSongs.firstOrNull()?.thumbnailUrl,
                    subscribers = page?.subscribers,
                    isSubscribed = page?.isSubscribed == true,
                    songs = fallbackSongs
                )
            } catch (e: OfflineException) {
                _uiState.value = ArtistUiState.Error(e.message ?: "You're offline.", offline = true)
            } catch (e: Exception) {
                _uiState.value = ArtistUiState.Error(e.message ?: "Couldn't load artist tracks.")
            }
        }
    }

    fun toggleSubscribe(onResult: (Boolean, String) -> Unit = { _, _ -> }) {
        val current = _uiState.value as? ArtistUiState.Success ?: return
        val channelId = current.browseId?.takeIf { it.startsWith("UC") } ?: return
        if (!innertubeRepository.isSignedIn) {
            onResult(false, "Connect YouTube Music first to subscribe.")
            return
        }
        if (_isTogglingSub.value) return
        viewModelScope.launch {
            _isTogglingSub.value = true
            try {
                val next = innertubeRepository.toggleSubscribeArtist(
                    channelId = channelId,
                    name = current.artistName,
                    avatarUrl = current.avatarUrl,
                    currentlySubscribed = current.isSubscribed
                )
                _uiState.value = current.copy(isSubscribed = next)
                onResult(true, if (next) "Subscribed to ${current.artistName}" else "Unsubscribed")
            } catch (e: Exception) {
                onResult(false, e.message ?: "Couldn't update subscription.")
            } finally {
                _isTogglingSub.value = false
            }
        }
    }

    fun saveArtistPlaylist(
        playlistName: String,
        songs: List<StreamItem>,
        onResult: (Boolean, String) -> Unit
    ) {
        if (_isSaving.value || songs.isEmpty()) return
        if (!innertubeRepository.isSignedIn) {
            onResult(false, "Connect YouTube Music first to save playlists.")
            return
        }
        viewModelScope.launch {
            _isSaving.value = true
            try {
                innertubeRepository.createYtPlaylist(playlistName, songs)
                onResult(true, "Saved '$playlistName' to YouTube Music!")
            } catch (e: Exception) {
                onResult(false, e.message ?: "Couldn't save playlist.")
            } finally {
                _isSaving.value = false
            }
        }
    }
}
