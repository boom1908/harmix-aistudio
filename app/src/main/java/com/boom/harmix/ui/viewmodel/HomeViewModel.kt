package com.boom.harmix.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.boom.harmix.auth.UserSession
import com.boom.harmix.auth.UserSessionRepository
import com.boom.harmix.data.cloud.ListeningHistoryRepository
import com.boom.harmix.data.local.LibraryRepository
import com.boom.harmix.data.local.PlaylistUi
import com.boom.harmix.extractor.StreamItem
import com.boom.harmix.innertube.InnertubeRepository
import com.boom.harmix.innertube.extractVideoIdFromUrl
import com.boom.harmix.innertube.normalizeArtistName
import com.boom.harmix.metadata.MetadataRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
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
        val recentPlaylists: List<PlaylistUi> = emptyList()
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
                val trending = runCatching { innertubeRepository.getTrendingCurated(limit = 20) }
                    .getOrDefault(emptyList())
                    .ifEmpty {
                        runCatching { metadataRepository.getTrending() }.getOrDefault(emptyList())
                    }

                if (authenticated != null) {
                    val uid = authenticated.uid
                    val liked = runCatching { libraryRepository.getLikedSongs().first() }.getOrDefault(emptyList())
                    val ytmHistoryCached = innertubeRepository.cachedHistoryFlow.value
                    val history = ytmHistoryCached.ifEmpty {
                        runCatching { listeningHistoryRepository.getRecentHistory(uid).first().map { it.song } }
                            .getOrDefault(emptyList())
                    }

                    val cachedSnap = innertubeRepository.cachedLibraryFlow.value
                    val ytmLikedCached = cachedSnap?.likedPreview.orEmpty().map { it.toStreamItem() }
                    val allUserSongs = (history + liked + ytmLikedCached).distinctBy { it.url }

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

                    val seedVideoIds = allUserSongs
                        .take(30)
                        .shuffled()
                        .mapNotNull { extractVideoIdFromUrl(it.url) }
                        .distinct()
                        .take(2)

                    val (resolvedDailyMix, resolvedForYou, resolvedTopArtists) = coroutineScope {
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
                                val cachedSubs = cachedSnap?.subscribedArtists.orEmpty().map { it.toModel() }
                                cachedSubs.ifEmpty {
                                    runCatching { innertubeRepository.getSubscribedArtists(limit = 10) }
                                        .getOrDefault(emptyList())
                                }
                            } else {
                                emptyList()
                            }
                        }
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
                        val radioBlendsDef = seedVideoIds.map { vid ->
                            async {
                                runCatching {
                                    innertubeRepository.getRadioQueue(videoId = vid, limit = 14)
                                }.getOrDefault(emptyList())
                            }
                        }

                        val (ytmDailyMix, ytmQuickPicks) = ytmMixesDef.await()
                        val ytmSubArtists = ytmSubscribedArtistsDef.await()
                        val localResolvedArtists = localResolvedArtistsDef.await()
                        val radioBlends = radioBlendsDef.awaitAll().flatten().distinctBy { it.url }

                        val bucketMap = buckets.associateBy { normalizeArtistName(it.displayName) }
                        val mergedArtists = buildList {
                            val seenKeys = HashSet<String>()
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
                        }.take(12)

                        val blendedDailyMix = (ytmDailyMix + radioBlends)
                            .distinctBy { it.url }
                            .take(20)

                        val dailyMixUrls = blendedDailyMix.mapTo(HashSet()) { it.url }
                        val blendedQuickPicks = (ytmQuickPicks + radioBlends.filterNot { it.url in dailyMixUrls })
                            .distinctBy { it.url }
                            .take(18)

                        Triple(blendedDailyMix, blendedQuickPicks, mergedArtists)
                    }

                    // Build Home's 3 side cards from live cached YouTube Music library
                    val sidePlaylists = mutableListOf<PlaylistUi>()
                    if (innertubeRepository.isSignedIn || ytmLikedCached.isNotEmpty()) {
                        sidePlaylists.add(
                            PlaylistUi(
                                id = -1L,
                                name = "Liked Music",
                                songs = ytmLikedCached.ifEmpty { liked },
                                remoteBrowseId = "VLLM"
                            )
                        )
                    }
                    cachedSnap?.playlists.orEmpty().take(3).forEach { card ->
                        sidePlaylists.add(
                            PlaylistUi(
                                id = -2L,
                                name = card.title,
                                songs = card.thumbnailUrl?.let { thumb ->
                                    listOf(StreamItem(title = card.title, url = card.browseId, thumbnailUrl = thumb))
                                }.orEmpty(),
                                remoteBrowseId = card.browseId
                            )
                        )
                    }

                    _uiState.value = HomeUiState.Success(
                        items = trending,
                        forYou = resolvedForYou.ifEmpty { trending },
                        dailyMix = resolvedDailyMix.ifEmpty { trending.take(16) },
                        topArtists = resolvedTopArtists,
                        recentPlaylists = sidePlaylists.take(3)
                    )
                } else {
                    _uiState.value = if (trending.isEmpty()) {
                        HomeUiState.Error("Couldn't load music right now. Pull to retry.")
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

    fun savePlaylist(name: String, songs: List<StreamItem>, onResult: (Boolean, String) -> Unit = { _, _ -> }) {
        viewModelScope.launch {
            if (innertubeRepository.isSignedIn) {
                runCatching { innertubeRepository.createYtPlaylist(name, songs) }
                    .onSuccess { onResult(true, "Saved '$name' to YouTube Music!") }
                    .onFailure { onResult(false, it.message ?: "Couldn't save playlist.") }
            } else {
                onResult(false, "Connect YouTube Music first to save playlists.")
            }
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
