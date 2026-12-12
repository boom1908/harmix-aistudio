package com.boom.harmix.data.local

import com.boom.harmix.auth.UserSession
import com.boom.harmix.auth.UserSessionRepository
import com.boom.harmix.data.cloud.FirestoreLibraryRepository
import com.boom.harmix.data.local.dao.PlaylistDao
import com.boom.harmix.data.local.dao.SavedSongDao
import com.boom.harmix.data.local.entity.PlaylistEntity
import com.boom.harmix.data.local.entity.PlaylistSongCrossRef
import com.boom.harmix.data.local.entity.SavedSongEntity
import com.boom.harmix.extractor.StreamItem
import com.boom.harmix.innertube.InnertubeRepository
import com.boom.harmix.innertube.isUrlLiked
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

data class PlaylistUi(
    val id: Long,
    val name: String,
    val songs: List<StreamItem>,
    val remoteBrowseId: String? = null
)

/**
 * Unified library repository:
 * - Guest Mode: local Room database.
 * - Authenticated Mode: 2-way YouTube Music via [InnertubeRepository] + local disk cache.
 *   Never writes new playlists or liked songs to Firestore (Firestore is kept solely for
 *   Harmix-exclusive user profile, listening time, and one-time legacy playlist migration).
 */
@Singleton
class LibraryRepository @Inject constructor(
    private val savedSongDao: SavedSongDao,
    private val playlistDao: PlaylistDao,
    private val userSessionRepository: UserSessionRepository,
    private val firestoreLibraryRepository: FirestoreLibraryRepository,
    private val innertubeRepository: InnertubeRepository
) {

    fun getSavedSongs(): Flow<List<StreamItem>> =
        userSessionRepository.session.flatMapLatest { session ->
            when (session) {
                UserSession.Guest -> savedSongDao.getAllSongs().map { list -> list.map { it.toStreamItem() } }
                is UserSession.Authenticated -> innertubeRepository.likedSongsFlow
                else -> emptyFlow()
            }
        }

    fun getLikedSongs(): Flow<List<StreamItem>> =
        userSessionRepository.session.flatMapLatest { session ->
            when (session) {
                UserSession.Guest -> savedSongDao.getLikedSongs().map { list -> list.map { it.toStreamItem() } }
                is UserSession.Authenticated -> innertubeRepository.likedSongsFlow
                else -> emptyFlow()
            }
        }

    fun getLikedUrls(): Flow<Set<String>> =
        userSessionRepository.session.flatMapLatest { session ->
            when (session) {
                UserSession.Guest -> savedSongDao.getLikedUrls().map { it.toSet() }
                is UserSession.Authenticated -> innertubeRepository.likedUrlsFlow
                else -> emptyFlow()
            }
        }

    suspend fun saveSong(item: StreamItem) {
        if (authenticatedUid() != null) {
            if (innertubeRepository.isSignedIn) {
                val likedSet = innertubeRepository.cachedLibraryFlow.value?.likedUrls.orEmpty()
                if (!isUrlLiked(item.url, likedSet)) innertubeRepository.toggleLikeTrack(item)
            }
            return
        }
        savedSongDao.insertSong(item.toEntity(liked = true))
    }

    suspend fun removeSong(item: StreamItem) {
        if (authenticatedUid() != null) {
            if (innertubeRepository.isSignedIn) {
                val likedSet = innertubeRepository.cachedLibraryFlow.value?.likedUrls.orEmpty()
                if (isUrlLiked(item.url, likedSet)) innertubeRepository.toggleLikeTrack(item)
            }
            return
        }
        savedSongDao.deleteSongByUrl(item.url)
    }

    /** Heart toggle used by the player and track rows (2-way synced with YouTube Music). */
    suspend fun toggleLike(item: StreamItem): Boolean {
        if (authenticatedUid() != null) {
            if (!innertubeRepository.isSignedIn) {
                return false
            }
            return innertubeRepository.toggleLikeTrack(item)
        }
        val alreadySaved = savedSongDao.isSongSaved(item.url)
        return if (!alreadySaved) {
            savedSongDao.insertSong(item.toEntity(liked = true))
            true
        } else {
            val liked = savedSongDao.isLiked(item.url)
            savedSongDao.setLiked(item.url, !liked)
            !liked
        }
    }

    suspend fun isSongSaved(url: String): Boolean {
        if (authenticatedUid() != null) {
            return isUrlLiked(url, innertubeRepository.cachedLibraryFlow.value?.likedUrls.orEmpty())
        }
        return savedSongDao.isSongSaved(url)
    }

    fun getPlaylists(): Flow<List<PlaylistUi>> =
        userSessionRepository.session.flatMapLatest { session ->
            when (session) {
                UserSession.Guest -> playlistDao.getPlaylistsWithSongs().map { list ->
                    list.map { withSongs ->
                        PlaylistUi(
                            id = withSongs.playlist.playlistId,
                            name = withSongs.playlist.name,
                            songs = withSongs.songs.map { it.toStreamItem() }
                        )
                    }
                }
                is UserSession.Authenticated -> flowOf(emptyList())
                else -> emptyFlow()
            }
        }

    fun getPlaylist(playlistId: Long): Flow<PlaylistUi?> =
        userSessionRepository.session.flatMapLatest { session ->
            when (session) {
                UserSession.Guest -> combine(
                    playlistDao.getPlaylist(playlistId),
                    playlistDao.getPlaylistSongs(playlistId)
                ) { playlist, songs ->
                    playlist?.let {
                        PlaylistUi(it.playlistId, it.name, songs.map { song -> song.toStreamItem() })
                    }
                }
                is UserSession.Authenticated -> firestoreLibraryRepository.getPlaylist(session.uid, playlistId)
                else -> emptyFlow()
            }
        }

    suspend fun createPlaylist(name: String): Long {
        if (authenticatedUid() != null) {
            if (innertubeRepository.isSignedIn) {
                innertubeRepository.createYtPlaylist(name)
            }
            return -1L
        }
        return playlistDao.insertPlaylist(PlaylistEntity(name = name))
    }

    suspend fun getOrCreateRemotePlaylist(remoteId: String, name: String): Long {
        if (authenticatedUid() != null) return -1L
        val matches = playlistDao.findPlaylistsByRemoteId(remoteId)
        if (matches.isNotEmpty()) {
            val canonical = matches.first()
            if (canonical.name != name) playlistDao.renamePlaylist(canonical.playlistId, name)
            return canonical.playlistId
        }
        return playlistDao.insertPlaylist(PlaylistEntity(name = name, remoteId = remoteId))
    }

    suspend fun addSongToPlaylistIfAbsent(playlistId: Long, item: StreamItem): Boolean {
        if (authenticatedUid() != null) return false
        if (playlistDao.isSongInPlaylist(playlistId, item.url)) return false
        addSongToPlaylist(playlistId, item)
        return true
    }

    suspend fun renamePlaylist(playlistId: Long, name: String) {
        if (authenticatedUid() != null) return
        if (name.isNotBlank()) playlistDao.renamePlaylist(playlistId, name)
    }

    suspend fun addSongToPlaylist(playlistId: Long, item: StreamItem) {
        if (authenticatedUid() != null) return
        savedSongDao.insertSongIfAbsent(item.toEntity())
        if (playlistDao.isSongInPlaylist(playlistId, item.url)) return
        val nextPosition = playlistDao.getNextPosition(playlistId)
        playlistDao.addSongToPlaylist(
            PlaylistSongCrossRef(playlistId = playlistId, songUrl = item.url, position = nextPosition)
        )
    }

    suspend fun mergeSongsIntoPlaylist(playlistId: Long, items: List<StreamItem>): Int {
        if (items.isEmpty() || authenticatedUid() != null) return 0
        var added = 0
        for (item in items) {
            if (addSongToPlaylistIfAbsent(playlistId, item)) added++
        }
        return added
    }

    suspend fun removeSongFromPlaylist(playlistId: Long, songUrl: String) {
        if (authenticatedUid() != null) return
        playlistDao.removeSongFromPlaylist(playlistId, songUrl)
    }

    suspend fun deletePlaylist(playlistId: Long) {
        if (authenticatedUid() != null) return
        playlistDao.deletePlaylist(playlistId)
    }

    private fun authenticatedUid(): String? =
        (userSessionRepository.session.value as? UserSession.Authenticated)?.uid
}

private fun SavedSongEntity.toStreamItem() = StreamItem(
    title = title,
    url = url,
    thumbnailUrl = thumbnailUrl,
    uploader = uploader
)

private fun StreamItem.toEntity(liked: Boolean = false) = SavedSongEntity(
    url = url,
    title = title,
    thumbnailUrl = thumbnailUrl,
    uploader = uploader,
    liked = liked
)
