package com.boom.harmix.playback

import com.boom.harmix.diagnostics.AppLogger
import com.boom.harmix.innertube.InnertubeClient
import com.boom.harmix.innertube.YtMusicSessionStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Full 3-step YouTube Music playback history tracker modeled after BitChord's `PlaybackTracker`:
 *
 * 1. `videostatsPlaybackUrl` when a track starts playing (creates the history entry).
 * 2. `atrUrl` after ~5 seconds of listening (confirms the play actually occurred).
 * 3. `videostatsWatchtimeUrl` periodically every ~30 seconds AND with `final=1` when the
 *    track ends, switches, or stops (gives the play weight in YT Music history & mixes).
 *
 * All three share one 16-character `cpn` (client playback nonce) per play and run strictly
 * best-effort on [Dispatchers.IO] so failures never disrupt playback.
 */
@Singleton
class PlaybackHistoryTracker @Inject constructor(
    private val innertubeClient: InnertubeClient,
    private val sessionStore: YtMusicSessionStore
) {
    private class PlaySession(
        val videoId: String,
        val cpn: String,
        val tracking: InnertubeClient.PlaybackTrackingData
    ) {
        var reportedSeconds: Long = 0L
        var flushingTo: Long = 0L
        var atrSent: Boolean = false
        var lastPositionSeconds: Long = 0L
    }

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val lock = Mutex()

    @Volatile
    private var activeSession: PlaySession? = null

    @Volatile
    private var openingVideoId: String? = null

    private val _registeredPlays = MutableStateFlow(0)
    val registeredPlays: StateFlow<Int> = _registeredPlays.asStateFlow()

    /**
     * Call whenever a YouTube track is actively playing with its current playback position.
     * Automatically opens a new tracking session for new tracks, sends `atr` after ~5s, and
     * flushes periodic `watchtime` pings every 30s.
     */
    fun onPlaybackProgress(videoId: String, positionSeconds: Long) {
        if (!isEnabled() || !VIDEO_ID_REGEX.matches(videoId)) return
        val safeSec = positionSeconds.coerceAtLeast(0L)

        val current = activeSession
        if (current != null && current.videoId == videoId) {
            current.lastPositionSeconds = maxOf(current.lastPositionSeconds, safeSec)

            // Step 2: ATR ping after elapsedMediaTimeSeconds (typically 5s)
            val atrUrl = current.tracking.atrUrl
            if (!current.atrSent && atrUrl != null && safeSec >= current.tracking.atrDelaySeconds) {
                current.atrSent = true
                scope.launch {
                    val code = runCatching {
                        innertubeClient.pingAtr(atrUrl, current.cpn)
                    }.getOrDefault(-1)
                    AppLogger.d(TAG, "YT Music ATR ping for $videoId (HTTP $code)")
                }
            }

            // Step 3 (periodic): Watchtime ping every 30 seconds of progress
            if (safeSec >= current.flushingTo + REPORT_INTERVAL_SECONDS) {
                scope.launch {
                    flush(current, safeSec, final = false)
                }
            }
            return
        }

        // New track started: finalize previous session (if any) and open a fresh one
        if (openingVideoId == videoId) return
        openingVideoId = videoId
        scope.launch {
            try {
                closeActiveSession()
                openSessionWithRetry(videoId)
            } finally {
                if (openingVideoId == videoId) openingVideoId = null
            }
        }
    }

    /**
     * Call when the track ends, switches, or the playback service shuts down so Google receives
     * the closing `final=1` watchtime ping.
     */
    fun onTrackEndedOrSwitched(positionSeconds: Long? = null) {
        openingVideoId = null
        scope.launch {
            withContext(NonCancellable) {
                closeActiveSession(positionSeconds)
            }
        }
    }

    private fun isEnabled(): Boolean =
        innertubeClient.isSignedIn && sessionStore.syncHistoryEnabled.value

    private suspend fun openSessionWithRetry(videoId: String) {
        for (attempt in 0 until OPEN_ATTEMPTS) {
            if (!isEnabled()) return
            val settled = try {
                openOnce(videoId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.w(
                    TAG,
                    "YT Music history start failed for $videoId (${attempt + 1}/$OPEN_ATTEMPTS): ${e.message}"
                )
                false
            }
            if (settled) return
            if (attempt < OPEN_ATTEMPTS - 1) delay(OPEN_RETRY_DELAY_MS)
        }
    }

    private suspend fun openOnce(videoId: String): Boolean = lock.withLock {
        if (!isEnabled()) return@withLock true
        val tracking = innertubeClient.fetchPlaybackTracking(videoId)
        if (tracking == null) {
            AppLogger.d(TAG, "No playbackTracking returned for $videoId")
            return@withLock false
        }
        val cpn = innertubeClient.newPlaybackCpn()
        val status = innertubeClient.pingPlaybackStart(tracking.playbackUrl, cpn)
        if (status !in 200..299) {
            AppLogger.w(TAG, "YT Music playback start ping for $videoId returned HTTP $status")
            return@withLock false
        }
        activeSession = PlaySession(videoId = videoId, cpn = cpn, tracking = tracking)
        _registeredPlays.value += 1
        AppLogger.i(TAG, "Synced YT Music history start for $videoId (HTTP $status)")
        true
    }

    private suspend fun closeActiveSession(overridePositionSeconds: Long? = null) {
        val prev = lock.withLock {
            val s = activeSession
            activeSession = null
            s
        } ?: return
        val finalSec = maxOf(
            prev.lastPositionSeconds,
            overridePositionSeconds?.coerceAtLeast(0L) ?: 0L,
            1L
        )
        flush(prev, finalSec, final = true)
    }

    private suspend fun flush(target: PlaySession, positionSeconds: Long, final: Boolean) {
        val watchtimeUrl = target.tracking.watchtimeUrl ?: return
        if (!final && positionSeconds <= target.reportedSeconds) return
        target.flushingTo = maxOf(target.flushingTo, positionSeconds)
        lock.withLock {
            val status = runCatching {
                innertubeClient.pingWatchtime(
                    baseUrl = watchtimeUrl,
                    cpn = target.cpn,
                    seconds = positionSeconds,
                    final = final
                )
            }.getOrDefault(-1)
            target.reportedSeconds = maxOf(target.reportedSeconds, positionSeconds)
            AppLogger.d(
                TAG,
                "YT Music watchtime ${positionSeconds}s for ${target.videoId}${if (final) " (final)" else ""} (HTTP $status)"
            )
        }
    }

    private companion object {
        const val TAG = "HarmixHistorySync"
        const val REPORT_INTERVAL_SECONDS = 30L
        const val OPEN_ATTEMPTS = 3
        const val OPEN_RETRY_DELAY_MS = 2_000L
        val VIDEO_ID_REGEX = Regex("""^[A-Za-z0-9_-]{11}$""")
    }
}
