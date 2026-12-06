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
    private val prefs = context.getSharedPreferences("harmix_ytm_session", Context.MODE_PRIVATE)

    private val _session = MutableStateFlow(load())
    val session: StateFlow<YtMusicSession?> = _session.asStateFlow()

    private val _syncHistoryEnabled = MutableStateFlow(prefs.getBoolean(KEY_SYNC_HISTORY, true))
    val syncHistoryEnabled: StateFlow<Boolean> = _syncHistoryEnabled.asStateFlow()

    val current: YtMusicSession?
        get() = _session.value

    fun setSyncHistoryEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SYNC_HISTORY, enabled).apply()
        _syncHistoryEnabled.value = enabled
    }

    fun isMigrationMarkedDone(uid: String): Boolean =
        prefs.getBoolean("${KEY_MIGRATED_PREFIX}$uid", false)

    fun markMigrationDone(uid: String) {
        prefs.edit().putBoolean("${KEY_MIGRATED_PREFIX}$uid", true).apply()
    }

    fun save(session: YtMusicSession) {
        prefs.edit()
            .putString(KEY_COOKIE, session.cookie)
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
        val cookie = prefs.getString(KEY_COOKIE, null)?.takeIf { it.isNotBlank() } ?: return null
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

    private companion object {
        const val KEY_COOKIE = "cookie"
        const val KEY_VISITOR_DATA = "visitor_data"
        const val KEY_ANON_VISITOR_DATA = "anon_visitor_data"
        const val KEY_DATA_SYNC_ID = "data_sync_id"
        const val KEY_PAGE_ID = "page_id"
        const val KEY_AUTH_USER = "auth_user"
        const val KEY_CLIENT_VERSION = "client_version"
        const val KEY_ACCOUNT_NAME = "account_name"
        const val KEY_ACCOUNT_HANDLE = "account_handle"
        const val KEY_ACCOUNT_EMAIL = "account_email"
        const val KEY_ACCOUNT_AVATAR = "account_avatar"
        const val KEY_SYNC_HISTORY = "sync_history_enabled"
        const val KEY_MIGRATED_PREFIX = "migrated_firestore_"
        const val KEY_PREFERRED_AUDIO_CLIENT = "preferred_audio_client"
    }
}
