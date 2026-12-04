package com.boom.harmix.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.boom.harmix.HarmixApplication
import com.boom.harmix.auth.UserSession
import com.boom.harmix.auth.UserSessionRepository
import com.boom.harmix.data.cloud.ListeningHistoryRepository
import com.boom.harmix.data.local.LibraryRepository
import com.boom.harmix.extractor.StreamItem
import com.boom.harmix.innertube.InnertubeRepository
import com.boom.harmix.innertube.extractVideoIdFromUrl
import com.boom.harmix.innertube.normalizeArtistName
import com.boom.harmix.metadata.MetadataRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

data class ArtistUi(
    val name: String,
    val browseId: String? = null,
    val avatarUrl: String? = null,
    val seedVideoId: String? = null
)

sealed class HomeUiState {
    data object Loading : HomeUiState()
    data class Success(
        val items: List<StreamItem>,
        val forYou: List<StreamItem> = emptyList(),
        val dailyMix: List<StreamItem> = emptyList(),
        val topArtists: List<ArtistUi> = emptyList(),
        val recentPlaylists: List<com.boom.harmix.data.local.PlaylistUi> = emptyList()
    ) : HomeUiState()
    data class Error(val message: String, val offline: Boolean = false) : HomeUiState()
}

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val metadataRepository: MetadataRepository,
    private val innertubeRepository: InnertubeRepository,
    private val libraryRepository: LibraryRepository,
    private val listeningHistoryRepository: ListeningHistoryRepository,
    private val userSessionRepository: UserSessionRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow<HomeUiState>(HomeUiState.Loading)
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    private var loaded = false
    private var loadedForSignedInUser: Boolean? = null

    fun retry() {
        loaded = false
        loadedForSignedInUser = null
        loadRecommendations()
    }

    fun loadRecommendations() {
        val authenticated = userSessionRepository.session.value as? UserSession.Authenticated
        val signedIn = authenticated != null
        if (loaded && loadedForSignedInUser == signedIn) return
        loaded = true
        loadedForSignedInUser = signedIn

        viewModelScope.launch {
            _uiState.value = HomeUiState.Loading
            try {
                // Wait for background Python engine initialization (up to 12s on cold install)
                var elapsedMs = 0L
                while (!HarmixApplication.isReady && HarmixApplication.startupError == null && elapsedMs < 12_000L) {
                    delay(250)
                    elapsedMs += 250
                }

                if (HarmixApplication.startupError != null) {
                    _uiState.value = HomeUiState.Error("Audio engine alert: ${HarmixApplication.startupError}")
                    return@launch
                }

                val trending = metadataRepository.getTrending()
                if (authenticated != null) {
                    val uid = authenticated.uid
                    val liked = libraryRepository.getLikedSongs().first()
                    val history = listeningHistoryRepository.getRecentHistory(uid).first()
                    val userPlaylists = libraryRepository.getPlaylists().first()

                    // Group user's listened & liked tracks by normalized primary artist name,
                    // keeping a real seed videoId from the user's own tracks so InnerTube can
                    // resolve the EXACT artist channel browseId (no ARJN vs Arjan Dhillon collisions!).
                    val allUserSongs = liked + history.map { it.song }
                    data class ArtistSeedBucket(
                        val displayName: String,
                        val count: Int,
                        val seedVideoId: String?,
                        val fallbackThumb: String?
                    )
                    val buckets = allUserSongs
                        .mapNotNull { song ->
                            val primary = extractPrimaryArtist(song.uploader)
                            if (primary.isBlank()) null else primary to song
                        }
                        .groupBy { (name, _) -> normalizeArtistName(name) }
                        .filterKeys { it.isNotBlank() }
                        .values
                        .map { entries ->
                            val firstSong = entries.first().second
                            ArtistSeedBucket(
                                displayName = entries.first().first,
                                count = entries.size,
                                seedVideoId = entries.firstNotNullOfOrNull { extractVideoIdFromUrl(it.second.url) },
                                fallbackThumb = firstSong.thumbnailUrl
                            )
                        }
                        .sortedByDescending { it.count }

                    val artistNames = buckets.map { it.displayName }
                    val dateSeed = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())

                    val (resolvedDailyMix, resolvedForYou, resolvedTopArtists) = coroutineScope {
                        // 1. If connected to YouTube Music, fetch real YT Music mixes & subscribed artists in parallel
                        val ytmMixesDef = async {
                            if (innertubeRepository.isSignedIn) {
                                runCatching { innertubeRepository.getPersonalizedHomeMixes() }
                                    .getOrDefault(emptyList<StreamItem>() to emptyList())
                            } else {
                                emptyList<StreamItem>() to emptyList()
                            }
                        }
                        val ytmSubscribedArtistsDef = async {
                            if (innertubeRepository.isSignedIn) {
                                runCatching { innertubeRepository.getSubscribedArtists(limit = 8) }
                                    .getOrDefault(emptyList())
                            } else {
                                emptyList()
                            }
                        }
                        // 2. Resolve real YouTube Music artist channel browseId + real circular portrait avatar!
                        val localResolvedArtistsDef = async {
                            val topSeeds = buckets.take(8).map {
                                Triple(it.displayName, it.seedVideoId, it.fallbackThumb)
                            }
                            if (topSeeds.isNotEmpty()) {
                                innertubeRepository.resolveArtistCardsParallel(topSeeds)
                            } else {
                                emptyList()
                            }
                        }
                        // 3. Fallback local Daily Mix & Quick Picks
                        val localDailyMixDef = async {
                            runCatching { metadataRepository.getDailyMix(artistNames, dateSeed, limit = 20) }
                                .getOrDefault(emptyList())
                        }
                        val localForYouDef = async {
                            if (artistNames.isNotEmpty()) {
                                runCatching { metadataRepository.getForYou(artistNames.take(5), limit = 16) }
                                    .getOrDefault(emptyList())
                            } else {
                                emptyList()
                            }
                        }

                        val (ytmDailyMix, ytmQuickPicks) = ytmMixesDef.await()
                        val ytmSubArtists = ytmSubscribedArtistsDef.await()
                        val localResolvedArtists = localResolvedArtistsDef.await()
                        val localDailyMix = localDailyMixDef.await()
                        val localForYou = localForYouDef.await()

                        // Combine local resolved artists (with real browseId + real portrait!) + YT Music subscribed artists
                        val bucketMap = buckets.associateBy { normalizeArtistName(it.displayName) }
                        val mergedArtists = buildList {
                            val seenKeys = HashSet<String>()
                            for (card in localResolvedArtists) {
                                val key = card.browseId.ifBlank { normalizeArtistName(card.name) }
                                if (seenKeys.add(key)) {
                                    add(
                                        ArtistUi(
                                            name = card.name,
                                            browseId = card.browseId.ifBlank { null },
                                            avatarUrl = card.avatarUrl,
                                            seedVideoId = bucketMap[normalizeArtistName(card.name)]?.seedVideoId
                                        )
                                    )
                                }
                            }
                            for (sub in ytmSubArtists) {
                                val key = sub.browseId.ifBlank { normalizeArtistName(sub.name) }
                                if (seenKeys.add(key)) {
                                    add(
                                        ArtistUi(
                                            name = sub.name,
                                            browseId = sub.browseId.ifBlank { null },
                                            avatarUrl = sub.avatarUrl
                                        )
                                    )
                                }
                            }
                        }.take(12)

                        val finalDailyMix = ytmDailyMix.ifEmpty { localDailyMix }
                        val finalQuickPicks = ytmQuickPicks.ifEmpty { localForYou }
                        Triple(finalDailyMix, finalQuickPicks, mergedArtists)
                    }

                    val sidePlaylists = mutableListOf<com.boom.harmix.data.local.PlaylistUi>()
                    if (liked.isNotEmpty()) {
                        sidePlaylists.add(
                            com.boom.harmix.data.local.PlaylistUi(
                                id = -1L,
                                name = "Liked songs",
                                songs = liked
                            )
                        )
                    }
                    sidePlaylists.addAll(userPlaylists.take(3))

                    _uiState.value = HomeUiState.Success(
                        items = trending,
                        forYou = resolvedForYou.ifEmpty { trending },
                        dailyMix = resolvedDailyMix.ifEmpty { trending.take(16) },
                        topArtists = resolvedTopArtists,
                        recentPlaylists = sidePlaylists.take(3)
                    )
                } else {
                    _uiState.value = if (trending.isEmpty()) {
                        HomeUiState.Error("YouTube Music returned no trending tracks")
                    } else {
                        HomeUiState.Success(trending)
                    }
                }
            } catch (e: com.boom.harmix.core.OfflineException) {
                _uiState.value = HomeUiState.Error(e.message ?: "You're offline.", offline = true)
            } catch (e: Exception) {
                _uiState.value = HomeUiState.Error(e.message ?: "Unknown error fetching recommendations")
            }
        }
    }

    fun savePlaylist(name: String, songs: List<StreamItem>, onSaved: (Long) -> Unit = {}) {
        viewModelScope.launch {
            val playlistId = libraryRepository.createPlaylist(name)
            songs.forEach { song ->
                libraryRepository.addSongToPlaylistIfAbsent(playlistId, song)
            }
            onSaved(playlistId)
        }
    }

    private fun extractPrimaryArtist(raw: String): String {
        val cleaned = raw.replace(Regex("""\s*-\s*Topic$""", RegexOption.IGNORE_CASE), "").trim()
        return cleaned
            .split(Regex("""\s*(?:,|&|feat\.?|ft\.?|×| x )\s*""", RegexOption.IGNORE_CASE))
            .firstOrNull()
            ?.trim()
            .orEmpty()
    }
}
