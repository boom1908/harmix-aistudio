package com.boom.harmix.innertube

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

data class YtMusicSession(
    val cookie: String,
    val visitorData: String? = null,
    val dataSyncId: String? = null,
    val pageId: String? = null,
    val authUser: String = "0",
    val clientVersion: String? = null,
    val accountName: String? = null,
    val accountHandle: String? = null,
    val accountEmail: String? = null,
    val accountAvatarUrl: String? = null
) {
    val isSignedIn: Boolean
        get() = cookie.isNotBlank() && extractSapisid(cookie) != null

    companion object {
        fun extractCookieValue(cookie: String, targetName: String): String? {
            for (part in cookie.split(';')) {
                val idx = part.indexOf('=')
                if (idx <= 0) continue
                val key = part.substring(0, idx).trim()
                if (key == targetName) {
                    val value = part.substring(idx + 1).trim()
                    if (value.isNotBlank()) return value
                }
            }
            return null
        }

        fun extractSapisid(cookie: String): String? =
            extractCookieValue(cookie, "SAPISID")
                ?: extractCookieValue(cookie, "__Secure-3PAPISID")
                ?: extractCookieValue(cookie, "__Secure-1PAPISID")
    }
}

@Singleton
class YtMusicSessionStore @Inject constructor(
    @ApplicationContext context: Context
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _session = MutableStateFlow(load())
    val session: StateFlow<YtMusicSession?> = _session.asStateFlow()

    private val _syncHistoryEnabled = MutableStateFlow(prefs.getBoolean(KEY_SYNC_HISTORY, true))
    val syncHistoryEnabled: StateFlow<Boolean> = _syncHistoryEnabled.asStateFlow()

    private val _audioQuality = MutableStateFlow(
        AudioQuality.fromId(prefs.getString(KEY_AUDIO_QUALITY, AudioQuality.HIGH.id))
    )
    val audioQuality: StateFlow<AudioQuality> = _audioQuality.asStateFlow()

    private val _songCacheEnabled = MutableStateFlow(prefs.getBoolean(KEY_SONG_CACHE_ENABLED, false))
    val songCacheEnabled: StateFlow<Boolean> = _songCacheEnabled.asStateFlow()

    private val _songCacheLimitMb = MutableStateFlow(
        prefs.getInt(KEY_SONG_CACHE_LIMIT_MB, DEFAULT_SONG_CACHE_LIMIT_MB)
            .coerceIn(MIN_SONG_CACHE_LIMIT_MB, MAX_SONG_CACHE_LIMIT_MB)
    )
    val songCacheLimitMb: StateFlow<Int> = _songCacheLimitMb.asStateFlow()

    val current: YtMusicSession?
        get() = _session.value

    fun setSyncHistoryEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SYNC_HISTORY, enabled).apply()
        _syncHistoryEnabled.value = enabled
    }

    fun setAudioQuality(quality: AudioQuality) {
        if (_audioQuality.value == quality) return
        prefs.edit().putString(KEY_AUDIO_QUALITY, quality.id).apply()
        _audioQuality.value = quality
    }

    fun setSongCacheEnabled(enabled: Boolean) {
        if (_songCacheEnabled.value == enabled) return
        prefs.edit().putBoolean(KEY_SONG_CACHE_ENABLED, enabled).apply()
        _songCacheEnabled.value = enabled
    }

    fun setSongCacheLimitMb(limitMb: Int) {
        val clamped = limitMb.coerceIn(MIN_SONG_CACHE_LIMIT_MB, MAX_SONG_CACHE_LIMIT_MB)
        if (_songCacheLimitMb.value == clamped) return
        prefs.edit().putInt(KEY_SONG_CACHE_LIMIT_MB, clamped).apply()
        _songCacheLimitMb.value = clamped
    }

    fun isMigrationMarkedDone(uid: String): Boolean =
        prefs.getBoolean("${KEY_MIGRATED_PREFIX}$uid", false)

    fun markMigrationDone(uid: String) {
        prefs.edit().putBoolean("${KEY_MIGRATED_PREFIX}$uid", true).apply()
    }

    fun save(session: YtMusicSession) {
        val encryptedCookie = SessionCrypto.encrypt(session.cookie)
        prefs.edit()
            .putString(KEY_COOKIE, encryptedCookie)
            .putString(KEY_VISITOR_DATA, session.visitorData)
            .putString(KEY_DATA_SYNC_ID, session.dataSyncId)
            .putString(KEY_PAGE_ID, session.pageId)
            .putString(KEY_AUTH_USER, session.authUser)
            .putString(KEY_CLIENT_VERSION, session.clientVersion)
            .putString(KEY_ACCOUNT_NAME, session.accountName)
            .putString(KEY_ACCOUNT_HANDLE, session.accountHandle)
            .putString(KEY_ACCOUNT_EMAIL, session.accountEmail)
            .putString(KEY_ACCOUNT_AVATAR, session.accountAvatarUrl)
            .apply()
        _session.value = session
    }

    fun updateVisitorData(visitorData: String) {
        val currentSession = _session.value
        if (currentSession != null) {
            save(currentSession.copy(visitorData = visitorData))
        } else {
            prefs.edit().putString(KEY_ANON_VISITOR_DATA, visitorData).apply()
        }
    }

    fun anonymousVisitorData(): String? = prefs.getString(KEY_ANON_VISITOR_DATA, null)

    fun preferredAudioClient(): String? = prefs.getString(KEY_PREFERRED_AUDIO_CLIENT, null)

    fun savePreferredAudioClient(profileId: String) {
        if (profileId.isBlank()) return
        if (prefs.getString(KEY_PREFERRED_AUDIO_CLIENT, null) != profileId) {
            prefs.edit().putString(KEY_PREFERRED_AUDIO_CLIENT, profileId).apply()
        }
    }

    /**
     * Clears a rejected `pageId` from the saved session so direct auth is used immediately
     * on every subsequent request and across cold restarts (eliminating repeated HTTP 500s).
     */
    fun clearDelegatedPageId() {
        val currentSession = _session.value ?: return
        if (currentSession.pageId.isNullOrBlank()) return
        prefs.edit().remove(KEY_PAGE_ID).apply()
        _session.value = currentSession.copy(pageId = null)
    }

    fun clear() {
        val anonVisitor = anonymousVisitorData()
        val syncHistory = _syncHistoryEnabled.value
        val preferredClient = preferredAudioClient()
        val audioQuality = _audioQuality.value
        val cacheEnabled = _songCacheEnabled.value
        val cacheLimitMb = _songCacheLimitMb.value
        prefs.edit()
            .remove(KEY_COOKIE)
            .remove(KEY_VISITOR_DATA)
            .remove(KEY_DATA_SYNC_ID)
            .remove(KEY_PAGE_ID)
            .remove(KEY_AUTH_USER)
            .remove(KEY_CLIENT_VERSION)
            .remove(KEY_ACCOUNT_NAME)
            .remove(KEY_ACCOUNT_HANDLE)
            .remove(KEY_ACCOUNT_EMAIL)
            .remove(KEY_ACCOUNT_AVATAR)
            .putBoolean(KEY_SYNC_HISTORY, syncHistory)
            .putString(KEY_AUDIO_QUALITY, audioQuality.id)
            .putBoolean(KEY_SONG_CACHE_ENABLED, cacheEnabled)
            .putInt(KEY_SONG_CACHE_LIMIT_MB, cacheLimitMb)
            .apply()
        if (anonVisitor != null) {
            prefs.edit().putString(KEY_ANON_VISITOR_DATA, anonVisitor).apply()
        }
        if (preferredClient != null) {
            prefs.edit().putString(KEY_PREFERRED_AUDIO_CLIENT, preferredClient).apply()
        }
        _session.value = null
    }

    private fun load(): YtMusicSession? {
        val rawStoredCookie = prefs.getString(KEY_COOKIE, null)?.takeIf { it.isNotBlank() } ?: return null
        val cookie = SessionCrypto.decrypt(rawStoredCookie)?.takeIf { it.isNotBlank() }
        if (cookie == null) {
            prefs.edit().remove(KEY_COOKIE).apply()
            return null
        }
        // Seamless one-time migration from legacy plaintext cookie to Android Keystore encryption
        if (!SessionCrypto.isEncrypted(rawStoredCookie)) {
            val reEncrypted = SessionCrypto.encrypt(cookie)
            if (SessionCrypto.isEncrypted(reEncrypted)) {
                prefs.edit().putString(KEY_COOKIE, reEncrypted).apply()
            }
        }
        return YtMusicSession(
            cookie = cookie,
            visitorData = prefs.getString(KEY_VISITOR_DATA, null),
            dataSyncId = prefs.getString(KEY_DATA_SYNC_ID, null),
            pageId = prefs.getString(KEY_PAGE_ID, null),
            authUser = prefs.getString(KEY_AUTH_USER, "0") ?: "0",
            clientVersion = prefs.getString(KEY_CLIENT_VERSION, null),
            accountName = prefs.getString(KEY_ACCOUNT_NAME, null),
            accountHandle = prefs.getString(KEY_ACCOUNT_HANDLE, null),
            accountEmail = prefs.getString(KEY_ACCOUNT_EMAIL, null),
            accountAvatarUrl = prefs.getString(KEY_ACCOUNT_AVATAR, null)
        )
    }

    companion object {
        const val PREFS_NAME = "harmix_ytm_session"
        const val DEFAULT_SONG_CACHE_LIMIT_MB = 1024
        const val MIN_SONG_CACHE_LIMIT_MB = 256
        const val MAX_SONG_CACHE_LIMIT_MB = 4096

        private const val KEY_COOKIE = "cookie"
        private const val KEY_VISITOR_DATA = "visitor_data"
        private const val KEY_ANON_VISITOR_DATA = "anon_visitor_data"
        private const val KEY_DATA_SYNC_ID = "data_sync_id"
        private const val KEY_PAGE_ID = "page_id"
        private const val KEY_AUTH_USER = "auth_user"
        private const val KEY_CLIENT_VERSION = "client_version"
        private const val KEY_ACCOUNT_NAME = "account_name"
        private const val KEY_ACCOUNT_HANDLE = "account_handle"
        private const val KEY_ACCOUNT_EMAIL = "account_email"
        private const val KEY_ACCOUNT_AVATAR = "account_avatar"
        private const val KEY_SYNC_HISTORY = "sync_history_enabled"
        private const val KEY_MIGRATED_PREFIX = "migrated_firestore_"
        private const val KEY_PREFERRED_AUDIO_CLIENT = "preferred_audio_client"
        private const val KEY_AUDIO_QUALITY = "audio_quality"
        private const val KEY_SONG_CACHE_ENABLED = "song_cache_enabled"
        private const val KEY_SONG_CACHE_LIMIT_MB = "song_cache_limit_mb"
    }
}
