package com.boom.harmix.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.boom.harmix.auth.UserSession
import com.boom.harmix.auth.UserSessionRepository
import com.boom.harmix.data.cloud.ListeningHistoryEntry
import com.boom.harmix.data.cloud.ListeningHistoryRepository
import com.boom.harmix.innertube.InnertubeRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ListeningHistoryViewModel @Inject constructor(
    private val userSessionRepository: UserSessionRepository,
    private val listeningHistoryRepository: ListeningHistoryRepository,
    private val innertubeRepository: InnertubeRepository
) : ViewModel() {

    private val _history = MutableStateFlow<List<ListeningHistoryEntry>>(emptyList())
    val history: StateFlow<List<ListeningHistoryEntry>> = _history.asStateFlow()

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    init {
        viewModelScope.launch {
            combine(
                userSessionRepository.session,
                innertubeRepository.sessionFlow,
                innertubeRepository.cachedHistoryFlow
            ) { session, ytmSession, ytmCached ->
                Triple(session, ytmSession?.isSignedIn == true, ytmCached)
            }.collectLatest { (session, ytmSignedIn, ytmCached) ->
                if (ytmSignedIn) {
                    if (ytmCached.isNotEmpty()) {
                        _history.value = ytmCached.mapIndexed { idx, song ->
                            ListeningHistoryEntry(
                                id = "ytm_${idx}_${song.url}",
                                song = song,
                                playedAtMs = null
                            )
                        }
                    }
                    refresh()
                } else {
                    val authenticated = session as? UserSession.Authenticated
                    if (authenticated == null) {
                        _history.value = emptyList()
                    } else {
                        listeningHistoryRepository.getRecentHistory(authenticated.uid)
                            .collect { _history.value = it }
                    }
                }
            }
        }
    }

    fun refresh() {
        if (!innertubeRepository.isSignedIn || _isRefreshing.value) return
        viewModelScope.launch {
            _isRefreshing.value = true
            try {
                val tracks = innertubeRepository.refreshListeningHistory()
                if (tracks.isNotEmpty()) {
                    _history.value = tracks.mapIndexed { idx, song ->
                        ListeningHistoryEntry(
                            id = "ytm_${idx}_${song.url}",
                            song = song,
                            playedAtMs = null
                        )
                    }
                }
            } finally {
                _isRefreshing.value = false
            }
        }
    }
}