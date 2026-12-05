package com.boom.harmix.updater

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.boom.harmix.BuildConfig
import com.boom.harmix.diagnostics.AppLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

data class AppUpdateInfo(
    val tagName: String,
    val releaseName: String,
    val remoteBuildNumber: Int,
    val releaseNotes: String,
    val apkDownloadUrl: String,
    val apkSizeBytes: Long,
    val releasePageUrl: String
)

sealed class UpdateUiState {
    data object Idle : UpdateUiState()
    data object Checking : UpdateUiState()
    data class UpToDate(val currentVersion: String) : UpdateUiState()
    data class Available(val info: AppUpdateInfo) : UpdateUiState()
    data class Downloading(val info: AppUpdateInfo, val progress: Float, val downloadedBytes: Long) : UpdateUiState()
    data class ReadyToInstall(val info: AppUpdateInfo, val apkFile: File) : UpdateUiState()
    data class Error(val message: String) : UpdateUiState()
}

/**
 * Checks GitHub Releases (`boom1908/harmix-aistudio`) for newer Harmix APK builds,
 * downloads `harmix-debug.apk` with live progress, and launches the Android package installer.
 */
@Singleton
class AppUpdateManager @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val prefs = context.getSharedPreferences("harmix_updater", Context.MODE_PRIVATE)

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .callTimeout(180, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val _state = MutableStateFlow<UpdateUiState>(UpdateUiState.Idle)
    val state: StateFlow<UpdateUiState> = _state.asStateFlow()

    val installedVersionLabel: String
        get() = "v${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})"

    suspend fun checkForUpdate(manual: Boolean = false) = withContext(Dispatchers.IO) {
        if (_state.value is UpdateUiState.Downloading) return@withContext
        if (manual) {
            _state.value = UpdateUiState.Checking
        }
        AppLogger.i(TAG, "Checking GitHub Releases (manual=$manual, installed=$installedVersionLabel)")

        try {
            val request = Request.Builder()
                .url(LATEST_RELEASE_API)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "Harmix-Android/${BuildConfig.VERSION_NAME}")
                .build()

            val body = http.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("GitHub API returned HTTP ${resp.code}")
                }
                resp.body?.string().orEmpty()
            }

            val root = JSONObject(body)
            val tagName = root.optString("tag_name").trim()
            val releaseName = root.optString("name").trim().ifBlank { "Harmix $tagName" }
            val releaseNotes = root.optString("body").trim()
            val htmlUrl = root.optString("html_url").trim().ifBlank { RELEASES_WEB_URL }
            val assets = root.optJSONArray("assets")

            var apkUrl: String? = null
            var apkSize = 0L
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val name = asset.optString("name")
                    if (name.endsWith(".apk", ignoreCase = true)) {
                        apkUrl = asset.optString("browser_download_url").takeIf { it.isNotBlank() }
                        apkSize = asset.optLong("size", 0L)
                        if (name.equals("harmix-debug.apk", ignoreCase = true)) break
                    }
                }
            }

            if (tagName.isBlank() || apkUrl.isNullOrBlank()) {
                AppLogger.w(TAG, "Latest release ($tagName) has no downloadable APK asset")
                if (manual) _state.value = UpdateUiState.UpToDate(installedVersionLabel)
                return@withContext
            }

            val remoteBuild = parseBuildNumber(tagName)
            val isNewer = isRemoteNewer(tagName, remoteBuild)
            AppLogger.i(TAG, "Latest release: $tagName (build=$remoteBuild, isNewer=$isNewer)")

            val dismissedTag = prefs.getString(KEY_DISMISSED_TAG, null)
            if (isNewer && (manual || dismissedTag != tagName)) {
                _state.value = UpdateUiState.Available(
                    AppUpdateInfo(
                        tagName = tagName,
                        releaseName = releaseName,
                        remoteBuildNumber = remoteBuild,
                        releaseNotes = releaseNotes,
                        apkDownloadUrl = apkUrl,
                        apkSizeBytes = apkSize,
                        releasePageUrl = htmlUrl
                    )
                )
            } else if (manual) {
                _state.value = UpdateUiState.UpToDate(installedVersionLabel)
            }
        } catch (e: Exception) {
            AppLogger.e(TAG, "Update check failed", e)
            if (manual) {
                _state.value = UpdateUiState.Error(e.message ?: "Couldn't check for updates.")
            }
        }
    }

    suspend fun downloadAndInstall(info: AppUpdateInfo) = withContext(Dispatchers.IO) {
        if (_state.value is UpdateUiState.Downloading) return@withContext
        _state.value = UpdateUiState.Downloading(info, 0f, 0L)
        AppLogger.i(TAG, "Downloading update ${info.tagName} from ${info.apkDownloadUrl}")

        try {
            val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
            val apkFile = File(updatesDir, "harmix-${info.tagName.replace(Regex("[^a-zA-Z0-9._-]"), "_")}.apk")
            val tmpFile = File(updatesDir, "harmix-update.tmp")

            val request = Request.Builder()
                .url(info.apkDownloadUrl)
                .header("User-Agent", "Harmix-Android/${BuildConfig.VERSION_NAME}")
                .build()

            http.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Download failed (HTTP ${resp.code})")
                }
                val body = resp.body ?: throw IllegalStateException("Empty APK response")
                val totalBytes = body.contentLength().takeIf { it > 0L } ?: info.apkSizeBytes
                var downloaded = 0L
                var lastEmit = 0L

                body.byteStream().use { input ->
                    FileOutputStream(tmpFile).use { output ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            val now = System.currentTimeMillis()
                            if (now - lastEmit >= 120L) {
                                lastEmit = now
                                val progress = if (totalBytes > 0L) {
                                    (downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                                } else {
                                    0f
                                }
                                _state.value = UpdateUiState.Downloading(info, progress, downloaded)
                            }
                        }
                    }
                }
            }

            if (apkFile.exists()) apkFile.delete()
            if (!tmpFile.renameTo(apkFile)) {
                tmpFile.copyTo(apkFile, overwrite = true)
                tmpFile.delete()
            }

            AppLogger.i(TAG, "Update downloaded (${apkFile.length()} bytes): ${apkFile.name}")
            _state.value = UpdateUiState.ReadyToInstall(info, apkFile)
            launchApkInstaller(apkFile)
        } catch (e: Exception) {
            AppLogger.e(TAG, "Update download failed", e)
            _state.value = UpdateUiState.Error(e.message ?: "Download failed.")
        }
    }

    fun launchApkInstaller(apkFile: File): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
                val settingsIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(settingsIntent)
                AppLogger.w(TAG, "Opened Unknown App Sources settings so user can permit APK install")
                return false
            }

            val contentUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile
            )
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(contentUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(installIntent)
            true
        } catch (e: Exception) {
            AppLogger.e(TAG, "Failed launching APK installer", e)
            _state.value = UpdateUiState.Error(e.message ?: "Couldn't open APK installer.")
            false
        }
    }

    fun dismissForNow(tagName: String? = null) {
        if (!tagName.isNullOrBlank()) {
            prefs.edit().putString(KEY_DISMISSED_TAG, tagName).apply()
        }
        _state.value = UpdateUiState.Idle
    }

    fun clearStatus() {
        _state.value = UpdateUiState.Idle
    }

    private fun parseBuildNumber(tagName: String): Int {
        // Matches v0.1.42 -> 42, or trailing integer segment
        val segments = tagName.removePrefix("v").removePrefix("V").split(".")
        return segments.lastOrNull()?.filter { it.isDigit() }?.toIntOrNull() ?: 0
    }

    private fun isRemoteNewer(tagName: String, remoteBuild: Int): Boolean {
        val localVersion = BuildConfig.VERSION_NAME.removePrefix("v").removePrefix("V")
        val remoteVersion = tagName.removePrefix("v").removePrefix("V")
        if (remoteVersion == localVersion) return false

        val localParts = localVersion.split(".").map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val remoteParts = remoteVersion.split(".").map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val maxLen = maxOf(localParts.size, remoteParts.size)
        for (i in 0 until maxLen) {
            val l = localParts.getOrElse(i) { 0 }
            val r = remoteParts.getOrElse(i) { 0 }
            if (r != l) return r > l
        }
        return remoteBuild > BuildConfig.VERSION_CODE
    }

    companion object {
        private const val TAG = "HarmixUpdater"
        private const val LATEST_RELEASE_API =
            "https://api.github.com/repos/boom1908/harmix-aistudio/releases/latest"
        private const val RELEASES_WEB_URL =
            "https://github.com/boom1908/harmix-aistudio/releases"
        private const val KEY_DISMISSED_TAG = "dismissed_tag"
    }
}
