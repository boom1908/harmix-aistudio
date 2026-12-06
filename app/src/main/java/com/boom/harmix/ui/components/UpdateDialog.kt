package com.boom.harmix.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.boom.harmix.ui.theme.Charcoal
import com.boom.harmix.ui.theme.Ivory
import com.boom.harmix.ui.theme.PureBlack
import com.boom.harmix.ui.theme.SoftGrey
import com.boom.harmix.updater.AppUpdateInfo
import com.boom.harmix.updater.UpdateUiState
import java.io.File
import java.util.Locale

@Composable
fun AppUpdateDialog(
    state: UpdateUiState,
    onDownload: (AppUpdateInfo) -> Unit,
    onInstall: (File) -> Unit,
    onDismiss: (tagName: String?) -> Unit
) {
    when (state) {
        is UpdateUiState.Available -> {
            val info = state.info
            val sizeMb = if (info.apkSizeBytes > 0L) {
                String.format(Locale.US, " · %.1f MB", info.apkSizeBytes / (1024f * 1024f))
            } else {
                ""
            }
            AlertDialog(
                onDismissRequest = { onDismiss(info.tagName) },
                containerColor = Charcoal,
                title = {
                    Text(
                        text = "Update available (${info.tagName})",
                        color = Ivory,
                        fontWeight = FontWeight.Bold
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "${info.releaseName}$sizeMb",
                            color = SoftGrey,
                            style = MaterialTheme.typography.labelMedium
                        )
                        if (info.releaseNotes.isNotBlank()) {
                            Text(
                                text = info.releaseNotes,
                                color = Ivory.copy(alpha = 0.85f),
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier
                                    .heightIn(max = 200.dp)
                                    .verticalScroll(rememberScrollState())
                            )
                        }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = { onDownload(info) },
                        colors = ButtonDefaults.buttonColors(containerColor = Ivory, contentColor = PureBlack),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.testTag("update_download_button")
                    ) {
                        Text("Download & Install", fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = { onDismiss(info.tagName) },
                        modifier = Modifier.testTag("update_later_button")
                    ) {
                        Text("Later", color = SoftGrey)
                    }
                }
            )
        }

        is UpdateUiState.Downloading -> {
            val pct = (state.progress * 100f).toInt().coerceIn(0, 100)
            val mbDone = state.downloadedBytes / (1024f * 1024f)
            AlertDialog(
                onDismissRequest = {},
                containerColor = Charcoal,
                title = {
                    Text(
                        text = "Downloading ${state.info.tagName}",
                        color = Ivory,
                        fontWeight = FontWeight.Bold
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (state.progress > 0f) {
                            LinearProgressIndicator(
                                progress = { state.progress },
                                color = Ivory,
                                trackColor = PureBlack,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Text(
                                text = String.format(Locale.US, "%d%% (%.1f MB)", pct, mbDone),
                                color = SoftGrey,
                                style = MaterialTheme.typography.bodySmall
                            )
                        } else {
                            LinearProgressIndicator(
                                color = Ivory,
                                trackColor = PureBlack,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Text(
                                text = "Starting download...",
                                color = SoftGrey,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                },
                confirmButton = {}
            )
        }

        is UpdateUiState.ReadyToInstall -> {
            AlertDialog(
                onDismissRequest = { onDismiss(null) },
                containerColor = Charcoal,
                title = {
                    Text(
                        text = "Ready to install ${state.info.tagName}",
                        color = Ivory,
                        fontWeight = FontWeight.Bold
                    )
                },
                text = {
                    Text(
                        text = "If Android prompted you to allow 'Install unknown apps', enable it for Harmix and tap Install again.",
                        color = SoftGrey,
                        style = MaterialTheme.typography.bodySmall
                    )
                },
                confirmButton = {
                    Button(
                        onClick = { onInstall(state.apkFile) },
                        colors = ButtonDefaults.buttonColors(containerColor = Ivory, contentColor = PureBlack),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.testTag("update_install_now_button")
                    ) {
                        Text("Install APK", fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { onDismiss(null) }) {
                        Text("Close", color = SoftGrey)
                    }
                }
            )
        }

        else -> Unit
    }
}
