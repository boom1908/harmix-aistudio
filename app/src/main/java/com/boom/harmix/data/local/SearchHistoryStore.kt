package com.boom.harmix.data.local

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.boom.harmix.auth.UserSession
import com.boom.harmix.auth.UserSessionRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Local-first recent search store keyed by active account.
 *
 * Updates synchronously on every [add], [remove], and [clear] so recent searches
 * reflect immediately in the Search UI and Clear always works reliably, including
 * remembering cleared/dismissed remote YT Music search terms so they do not
 * immediately pop back before YouTube processes feedback removal.
 */
@Singleton
class SearchHistoryStore @Inject constructor(
    @ApplicationContext context: Context,
    private val userSessionRepository: UserSessionRepository
) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("harmix_search_history", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var activeBucket: String = resolveBucket(userSessionRepository.session.value)

    private val _history = MutableStateFlow(readBucket(activeBucket))
    val history: StateFlow<List<String>> = _history.asStateFlow()

    private val _dismissedRemote = MutableStateFlow(readDismissed(activeBucket))
    val dismissedRemote: StateFlow<Set<String>> = _dismissedRemote.asStateFlow()

    init {
        scope.launch {
            userSessionRepository.session.collectLatest { session ->
                val nextBucket = resolveBucket(session)
                activeBucket = nextBucket
                _history.value = readBucket(nextBucket)
                _dismissedRemote.value = readDismissed(nextBucket)
            }
        }
    }

    fun add(term: String) {
        val clean = term.trim()
        if (clean.isEmpty()) return
        val bucket = activeBucket
        val normalized = clean.lowercase()

        // If this query was previously cleared/dismissed, un-dismiss it now that the user searched it again
        if (normalized in _dismissedRemote.value) {
            val nextDismissed = _dismissedRemote.value - normalized
            persistDismissed(bucket, nextDismissed)
        }

        val updated = (listOf(clean) + _history.value.filterNot { it.equals(clean, ignoreCase = true) })
            .take(MAX_ENTRIES)
        persistBucket(bucket, updated)
    }

    fun remove(term: String) {
        val clean = term.trim()
        if (clean.isEmpty()) return
        val bucket = activeBucket
        val updated = _history.value.filterNot { it.equals(clean, ignoreCase = true) }
        persistBucket(bucket, updated)
        persistDismissed(bucket, _dismissedRemote.value + clean.lowercase())
    }

    fun clear(alsoDismissRemoteTerms: Collection<String> = emptyList()) {
        val bucket = activeBucket
        val extraDismissed = alsoDismissRemoteTerms
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
        val allDismissed = (_dismissedRemote.value + extraDismissed + _history.value.map { it.lowercase() })
            .take(MAX_DISMISSED)
            .toSet()
        persistBucket(bucket, emptyList())
        persistDismissed(bucket, allDismissed)
    }

    private fun resolveBucket(session: UserSession): String = when (session) {
        is UserSession.Authenticated -> "u_${session.uid}"
        else -> "guest"
    }

    private fun persistBucket(bucket: String, list: List<String>) {
        _history.value = list
        prefs.edit {
            putString(termsKey(bucket), list.joinToString(SEPARATOR))
        }
    }

    private fun readBucket(bucket: String): List<String> {
        val raw = prefs.getString(termsKey(bucket), null)
            ?: if (bucket == "guest") prefs.getString(LEGACY_KEY, "") else ""
        return raw.orEmpty()
            .split(SEPARATOR)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }
            .take(MAX_ENTRIES)
    }

    private fun persistDismissed(bucket: String, set: Set<String>) {
        _dismissedRemote.value = set
        prefs.edit {
            putStringSet(dismissedKey(bucket), set)
        }
    }

    private fun readDismissed(bucket: String): Set<String> =
        prefs.getStringSet(dismissedKey(bucket), emptySet())
            ?.map { it.trim().lowercase() }
            ?.filter { it.isNotEmpty() }
            ?.toSet()
            .orEmpty()

    private fun termsKey(bucket: String): String = "terms_$bucket"
    private fun dismissedKey(bucket: String): String = "dismissed_$bucket"

    private companion object {
        const val LEGACY_KEY = "terms"
        const val SEPARATOR = "\u001F"
        const val MAX_ENTRIES = 12
        const val MAX_DISMISSED = 60
    }
}
