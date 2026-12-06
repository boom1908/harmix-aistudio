package com.boom.harmix.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.boom.harmix.auth.UserSessionRepository
import com.boom.harmix.auth.UsernameSaveResult
import com.boom.harmix.extractor.YtDlpRepository
import com.boom.harmix.innertube.AudioQuality
import com.boom.harmix.innertube.InnertubeRepository
import com.boom.harmix.playback.AudioCacheManager
import com.boom.harmix.updater.AppUpdateManager
import com.boom.harmix.updater.UpdateUiState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

data class UsernameUiState(
    val saving: Boolean = false,
    val error: String? = null,
    val successMessage: String? = null
)

@HiltViewModel
class UsernameViewModel @Inject constructor(
    private val userSession: UserSessionRepository,
    private val innertubeRepository: InnertubeRepository,
    private val appUpdateManager: AppUpdateManager,
    private val audioCacheManager: AudioCacheManager,
    private val ytDlpRepository: YtDlpRepository
) : ViewModel() {
    val session: StateFlow<com.boom.harmix.auth.UserSession> = userSession.session
    val syncHistoryEnabled: StateFlow<Boolean> = innertubeRepository.syncHistoryEnabledFlow
    val audioQuality: StateFlow<AudioQuality> = innertubeRepository.audioQualityFlow
    val songCacheEnabled: StateFlow<Boolean> = audioCacheManager.cacheEnabled
    val songCacheLimitMb: StateFlow<Int> = audioCacheManager.cacheLimitMb
    val songCacheUsedBytes: StateFlow<Long> = audioCacheManager.cacheUsedBytes
    val updateState: StateFlow<UpdateUiState> = appUpdateManager.state
    val installedVersionLabel: String get() = appUpdateManager.installedVersionLabel

    private val _uiState = MutableStateFlow(UsernameUiState())
    val uiState: StateFlow<UsernameUiState> = _uiState.asStateFlow()

    fun setSyncHistoryEnabled(enabled: Boolean) {
        innertubeRepository.setSyncHistoryEnabled(enabled)
    }

    fun setAudioQuality(quality: AudioQuality) {
        innertubeRepository.setAudioQuality(quality)
        ytDlpRepository.clearStreamUrlCache()
    }

    fun setSongCacheEnabled(enabled: Boolean) {
        audioCacheManager.setCacheEnabled(enabled)
    }

    fun setSongCacheLimitMb(limitMb: Int) {
        audioCacheManager.setCacheLimitMb(limitMb)
    }

    fun clearSongCache() {
        audioCacheManager.clearCache()
    }

    fun refreshSongCacheUsage() {
        audioCacheManager.refreshUsage()
    }

    fun checkForUpdates() {
        viewModelScope.launch {
            appUpdateManager.checkForUpdate(manual = true)
        }
    }

    fun saveUsername(rawName: String) {
        val name = rawName
        if (!USERNAME_REGEX.matches(name)) {
            _uiState.value = UsernameUiState(
                error = "Use only lowercase letters, digits, dots, and underscores."
            )
            return
        }

        viewModelScope.launch {
            _uiState.value = UsernameUiState(saving = true)
            _uiState.value = when (val result = userSession.saveUsername(name)) {
                is UsernameSaveResult.Success -> UsernameUiState(
                    successMessage = "Username saved."
                )
                UsernameSaveResult.UsernameTaken -> UsernameUiState(
                    error = "Username already taken."
                )
                is UsernameSaveResult.Failure -> UsernameUiState(error = result.message)
            }
        }
    }

    companion object {
        val USERNAME_REGEX = Regex("^[a-z0-9._]+$")
    }
}