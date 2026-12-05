package com.boom.harmix.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.boom.harmix.BuildConfig
import com.boom.harmix.diagnostics.AppLogger
import com.boom.harmix.ui.components.HarmixChip
import com.boom.harmix.ui.theme.Charcoal
import com.boom.harmix.ui.theme.GlassCardBrush
import com.boom.harmix.ui.theme.GlassSpecularBorder
import com.boom.harmix.ui.theme.Ivory
import com.boom.harmix.ui.theme.PureBlack
import com.boom.harmix.ui.theme.SoftGrey
import kotlinx.coroutines.launch

@Composable
fun LogViewerScreen(
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var fullReport by remember { mutableStateOf("") }
    var isLoading by remember { mutableStateOf(true) }
    var selectedFilter by remember { mutableStateOf("All") }

    fun reloadLogs() {
        scope.launch {
            isLoading = true
            fullReport = AppLogger.readCombinedReport()
            isLoading = false
        }
    }

    LaunchedEffect(Unit) { reloadLogs() }

    val displayedText = remember(fullReport, selectedFilter) {
        if (selectedFilter == "All" || fullReport.isBlank()) {
            fullReport
        } else {
            val needle = when (selectedFilter) {
                "Errors" -> listOf("[E/", " E ", "Exception", "Error", "failed")
                "Sync" -> listOf("Sync", "Migr", "VLLM", "FEmusic")
                "InnerTube" -> listOf("InnerTube", "ytm", "WebView")
                "Playback" -> listOf("Playback", "ExoPlayer", "Media", "Radio", "Queue")
                "Updater" -> listOf("Updater", "Release", "APK")
                else -> emptyList()
            }
            fullReport.lineSequence()
                .filterIndexed { idx, line ->
                    idx < 5 || needle.any { line.contains(it, ignoreCase = true) }
                }
                .joinToString("\n")
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(PureBlack)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Charcoal)
                .padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.testTag("log_viewer_back")
            ) {
                Icon(Icons.Filled.ArrowBack, contentDescription = "Back", tint = Ivory)
            }
            Column(modifier = Modifier.weight(1f).padding(start = 4.dp)) {
                Text(
                    text = "Diagnostic Logs",
                    color = Ivory,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "v${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})",
                    color = SoftGrey,
                    style = MaterialTheme.typography.labelSmall
                )
            }
            IconButton(
                onClick = { reloadLogs() },
                modifier = Modifier.testTag("log_viewer_refresh")
            ) {
                Icon(Icons.Filled.Refresh, contentDescription = "Refresh logs", tint = Ivory)
            }
            IconButton(
                onClick = {
                    AppLogger.clear()
                    reloadLogs()
                    Toast.makeText(context, "App log buffer cleared", Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier.testTag("log_viewer_clear")
            ) {
                Icon(Icons.Filled.DeleteSweep, contentDescription = "Clear app logs", tint = SoftGrey)
            }
        }

        // Filter chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf("All", "Errors", "Sync", "InnerTube", "Playback", "Updater").forEach { filter ->
                HarmixChip(
                    text = filter,
                    selected = selectedFilter == filter,
                    onClick = { selectedFilter = filter }
                )
            }
        }

        // Log viewport
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 14.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(GlassCardBrush)
                .border(BorderStroke(1.dp, GlassSpecularBorder), RoundedCornerShape(20.dp))
                .padding(12.dp)
        ) {
            if (isLoading) {
                CircularProgressIndicator(
                    color = Ivory,
                    modifier = Modifier.align(Alignment.Center)
                )
            } else {
                SelectionContainer {
                    Text(
                        text = displayedText.ifBlank { "No matching log entries." },
                        color = Ivory.copy(alpha = 0.9f),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        // Copy button bar
        Button(
            onClick = {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                clipboard?.setPrimaryClip(ClipData.newPlainText("Harmix Logs", displayedText))
                Toast.makeText(context, "Diagnostic log copied to clipboard", Toast.LENGTH_SHORT).show()
            },
            enabled = displayedText.isNotBlank(),
            colors = ButtonDefaults.buttonColors(containerColor = Ivory, contentColor = PureBlack),
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp)
                .height(50.dp)
                .testTag("log_viewer_copy_button")
        ) {
            Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.size(8.dp))
            Text("Copy Full Log Report", fontWeight = FontWeight.Black)
        }
    }
}
