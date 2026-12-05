package com.boom.harmix.sync

import com.boom.harmix.auth.UserSession
import com.boom.harmix.auth.UserSessionRepository
import com.boom.harmix.core.NetworkMonitor
import com.boom.harmix.data.cloud.FirestoreLibraryRepository
import com.boom.harmix.diagnostics.AppLogger
import com.boom.harmix.innertube.InnertubeRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

data class SyncSummary(
    val playlists: Int,
    val songs: Int,
    val likedSongs: Int = 0,
    val migratedPlaylists: Int = 0
)

/** Google needs the user to approve the YouTube scope: launch [intent]. */
class YtConsentRequiredException(val intent: android.content.Intent) :
    Exception("Google needs your permission to read YouTube playlists.")

/**
 * Syncs YouTube Music library & handles the automatic one-time migration of existing
 * Harmix Firestore playlists into the user's YouTube Music account.
 */
@Singleton
class YtMusicSyncRepository @Inject constructor(
    private val innertubeRepository: InnertubeRepository,
    private val firestoreLibraryRepository: FirestoreLibraryRepository,
    private val userSessionRepository: UserSessionRepository,
    private val networkMonitor: NetworkMonitor
) {

    suspend fun syncPlaylists(): SyncSummary = withContext(Dispatchers.IO) {
        networkMonitor.requireOnline()
        if (!innertubeRepository.isSignedIn) {
            throw IllegalStateException("Connect your YouTube Music account first.")
        }

        // 1. Run one-time auto-migration of any existing Harmix Firestore playlists -> YouTube Music
        val uid = (userSessionRepository.session.value as? UserSession.Authenticated)?.uid
        val migratedCount = if (uid != null) {
            runCatching { migrateLegacyFirestorePlaylistsIfNeeded(uid) }
                .onFailure { AppLogger.e(TAG, "Auto-migration failed (will retry later)", it) }
                .getOrDefault(0)
        } else {
            0
        }

        // 2. Refresh full live cache (playlists, Liked Music VLLM, subscribed artists, history)
        val snapshot = innertubeRepository.refreshLibraryCache(force = true)
        runCatching { innertubeRepository.refreshListeningHistory() }

        val playlistCount = snapshot.playlists.size + if (snapshot.likedPreview.isNotEmpty()) 1 else 0
        val likedCount = snapshot.likedTotalHint
        AppLogger.i(TAG, "Sync complete: $playlistCount playlists, $likedCount liked, $migratedCount migrated")
        SyncSummary(
            playlists = playlistCount,
            songs = likedCount,
            likedSongs = likedCount,
            migratedPlaylists = migratedCount
        )
    }

    /**
     * One-time automatic migration: pushes any existing Harmix-created Firestore playlists
     * to YouTube Music (1 `playlist/create` call per playlist), skipping playlists that
     * already exist by title in YouTube Music, and marks `migratedToYtMusic = true`
     * while keeping Firestore docs untouched as a safe read-only archive.
     */
    suspend fun migrateLegacyFirestorePlaylistsIfNeeded(uid: String): Int = withContext(Dispatchers.IO) {
        if (!innertubeRepository.isSignedIn) return@withContext 0
        if (innertubeRepository.isMigrationMarkedDone(uid)) return@withContext 0

        val alreadyMigratedRemote = runCatching {
            firestoreLibraryRepository.hasMigratedToYtMusic(uid)
        }.getOrDefault(false)
        if (alreadyMigratedRemote) {
            innertubeRepository.markMigrationDone(uid)
            return@withContext 0
        }

        val legacyPlaylists = firestoreLibraryRepository.fetchLegacyHarmixPlaylistsOnce(uid)
        if (legacyPlaylists.isEmpty()) {
            runCatching { firestoreLibraryRepository.markMigratedToYtMusic(uid) }
            innertubeRepository.markMigrationDone(uid)
            AppLogger.i(TAG, "No legacy Firestore playlists to migrate; marked complete.")
            return@withContext 0
        }

        val existingYtTitles = runCatching {
            innertubeRepository.getLibraryPlaylists().mapTo(HashSet()) { it.title.trim().lowercase() }
        }.getOrDefault(HashSet())

        var migrated = 0
        for (pl in legacyPlaylists) {
            val normalizedName = pl.name.trim().lowercase()
            if (normalizedName in existingYtTitles) {
                AppLogger.i(TAG, "Skipping migration of '${pl.name}' — already exists on YT Music")
                continue
            }
            val result = runCatching {
                innertubeRepository.createYtPlaylist(title = pl.name.trim(), initialTracks = pl.songs)
            }
            if (result.isSuccess) {
                migrated++
                existingYtTitles.add(normalizedName)
            } else {
                AppLogger.w(TAG, "Failed migrating playlist '${pl.name}'", result.exceptionOrNull())
            }
        }

        runCatching { firestoreLibraryRepository.markMigratedToYtMusic(uid) }
        innertubeRepository.markMigrationDone(uid)
        AppLogger.i(TAG, "One-time Firestore -> YT Music migration complete: migrated $migrated/${legacyPlaylists.size} playlists")
        migrated
    }

    private companion object {
        const val TAG = "HarmixYtmSync"
    }
}