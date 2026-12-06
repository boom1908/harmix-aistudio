package com.boom.harmix.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.boom.harmix.R
import com.boom.harmix.auth.UserSession
import com.boom.harmix.innertube.AudioQuality
import com.boom.harmix.playback.AudioCacheManager
import com.boom.harmix.ui.components.GhostPillButton
import com.boom.harmix.ui.components.HarmixLogo
import com.boom.harmix.ui.components.LocalBottomOverlayPadding
import com.boom.harmix.ui.components.PageHeader
import com.boom.harmix.ui.theme.Bone
import com.boom.harmix.ui.theme.CoolGray
import com.boom.harmix.ui.theme.DeepMidnight
import com.boom.harmix.ui.theme.EmberRed
import com.boom.harmix.ui.theme.GlassBorder
import com.boom.harmix.ui.theme.GlassFill
import com.boom.harmix.ui.theme.GlassSpecularBorder
import com.boom.harmix.ui.theme.Ivory
import com.boom.harmix.ui.theme.MistWhite
import com.boom.harmix.ui.theme.PureBlack
import com.boom.harmix.ui.theme.SoftGrey
import com.boom.harmix.ui.theme.SunsetGold
import com.boom.harmix.ui.viewmodel.UsernameViewModel
import com.boom.harmix.updater.UpdateUiState

@Composable
fun UsernameSetupScreen(
    viewModel: UsernameViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        HarmixLogo(size = 72)
        Spacer(Modifier.height(24.dp))
        Text(
            text = "Choose your username",
            color = SunsetGold,
            style = androidx.compose.material3.MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Black
        )
        Text(
            text = "This is required to finish setting up your Harmix account.",
            color = CoolGray,
            style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 8.dp, bottom = 24.dp)
        )
        UsernameForm(
            initialUsername = "",
            submitLabel = "Continue",
            uiState = uiState,
            onSubmit = viewModel::saveUsername
        )
    }
}

@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    viewModel: UsernameViewModel = hiltViewModel()
) {
    val session by viewModel.session.collectAsStateWithLifecycle()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val syncHistoryEnabled by viewModel.syncHistoryEnabled.collectAsStateWithLifecycle()
    val audioQuality by viewModel.audioQuality.collectAsStateWithLifecycle()
    val songCacheEnabled by viewModel.songCacheEnabled.collectAsStateWithLifecycle()
    val songCacheLimitMb by viewModel.songCacheLimitMb.collectAsStateWithLifecycle()
    val songCacheUsedBytes by viewModel.songCacheUsedBytes.collectAsStateWithLifecycle()
    val updateState by viewModel.updateState.collectAsStateWithLifecycle()
    val bottomOverlayPadding = LocalBottomOverlayPadding.current
    val currentUsername = (session as? UserSession.Authenticated)?.username.orEmpty()

    LaunchedEffect(Unit) {
        viewModel.refreshSongCacheUsage()
    }

    Column(modifier = Modifier.fillMaxSize()) {
        PageHeader(
            title = "Settings",
            subtitle = "Manage your Harmix account & updates",
            showLogo = false,
            trailing = {
                IconButton(onClick = onBack, modifier = Modifier.testTag("settings_back_button")) {
                    Icon(Icons.Filled.ArrowBack, contentDescription = "Back", tint = MistWhite)
                }
            }
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Text(
                text = "Profile",
                color = Bone,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            UsernameForm(
                initialUsername = currentUsername,
                submitLabel = "Save username",
                uiState = uiState,
                onSubmit = viewModel::saveUsername
            )

            // YouTube Music Sync card
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(GlassFill, RoundedCornerShape(24.dp))
                    .border(1.dp, GlassBorder, RoundedCornerShape(24.dp))
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "YouTube Music Sync",
                    color = Bone,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            text = "Sync listening history",
                            color = Ivory,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Report played tracks to YouTube Music to keep your history & mixes personalized.",
                            color = CoolGray,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    Switch(
                        checked = syncHistoryEnabled,
                        onCheckedChange = viewModel::setSyncHistoryEnabled,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = PureBlack,
                            checkedTrackColor = Ivory,
                            uncheckedThumbColor = SoftGrey,
                            uncheckedTrackColor = GlassFill
                        ),
                        modifier = Modifier.testTag("settings_sync_history_switch")
                    )
                }
            }

            // Audio Quality & On-Disk Song Cache card
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(GlassFill, RoundedCornerShape(24.dp))
                    .border(1.dp, GlassBorder, RoundedCornerShape(24.dp))
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.GraphicEq,
                        contentDescription = null,
                        tint = Ivory,
                        modifier = Modifier.size(22.dp)
                    )
                    Text(
                        text = stringResource(R.string.settings_audio_storage_title),
                        color = Bone,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }

                // Audio Quality selector
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.settings_audio_quality_label),
                        color = Ivory,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AudioQuality.entries.forEach { option ->
                            val selected = audioQuality == option
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(if (selected) Ivory else GlassFill)
                                    .border(
                                        width = 1.dp,
                                        color = if (selected) Ivory else GlassBorder,
                                        shape = RoundedCornerShape(16.dp)
                                    )
                                    .clickable { viewModel.setAudioQuality(option) }
                                    .testTag("settings_audio_quality_${option.id}"),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = option.label,
                                    color = if (selected) PureBlack else Ivory,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                    Text(
                        text = audioQuality.detail,
                        color = CoolGray,
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                HorizontalDivider(color = GlassBorder)

                // Toggleable Song Cache switch
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            text = stringResource(R.string.settings_cache_songs_title),
                            color = Ivory,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = stringResource(R.string.settings_cache_songs_subtitle),
                            color = CoolGray,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    Switch(
                        checked = songCacheEnabled,
                        onCheckedChange = viewModel::setSongCacheEnabled,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = PureBlack,
                            checkedTrackColor = Ivory,
                            uncheckedThumbColor = SoftGrey,
                            uncheckedTrackColor = GlassFill
                        ),
                        modifier = Modifier.testTag("settings_cache_songs_switch")
                    )
                }

                if (songCacheEnabled || songCacheUsedBytes > 0L) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (songCacheEnabled) {
                            Text(
                                text = stringResource(R.string.settings_cache_limit_label),
                                color = Ivory,
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                AudioCacheManager.CACHE_LIMIT_OPTIONS_MB.forEach { limitMb ->
                                    val selected = songCacheLimitMb == limitMb
                                    Box(
                                        modifier = Modifier
                                            .height(48.dp)
                                            .clip(RoundedCornerShape(14.dp))
                                            .background(if (selected) Ivory else GlassFill)
                                            .border(
                                                width = 1.dp,
                                                color = if (selected) Ivory else GlassBorder,
                                                shape = RoundedCornerShape(14.dp)
                                            )
                                            .clickable { viewModel.setSongCacheLimitMb(limitMb) }
                                            .padding(horizontal = 16.dp)
                                            .testTag("settings_cache_limit_$limitMb"),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = AudioCacheManager.formatLimitMb(limitMb),
                                            color = if (selected) PureBlack else Ivory,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }

                        val limitBytes = (songCacheLimitMb.toLong() * 1024L * 1024L).coerceAtLeast(1L)
                        val progress = (songCacheUsedBytes.toFloat() / limitBytes.toFloat()).coerceIn(0f, 1f)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${AudioCacheManager.formatBytes(songCacheUsedBytes)} used",
                                color = Ivory,
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "Limit ${AudioCacheManager.formatLimitMb(songCacheLimitMb)}",
                                color = CoolGray,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        LinearProgressIndicator(
                            progress = { progress },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(999.dp)),
                            color = Ivory,
                            trackColor = GlassBorder
                        )

                        OutlinedButton(
                            onClick = { viewModel.clearSongCache() },
                            enabled = songCacheUsedBytes > 0L,
                            border = BorderStroke(1.dp, GlassSpecularBorder),
                            shape = RoundedCornerShape(18.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Ivory),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("settings_clear_cache_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.DeleteOutline,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.size(8.dp))
                            Text(
                                text = stringResource(R.string.settings_cache_clear_button),
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            // App Updates card (GitHub Releases)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(GlassFill, RoundedCornerShape(24.dp))
                    .border(1.dp, GlassBorder, RoundedCornerShape(24.dp))
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.SystemUpdate,
                        contentDescription = null,
                        tint = Ivory,
                        modifier = Modifier.size(22.dp)
                    )
                    Column {
                        Text(
                            text = "App Updates",
                            color = Bone,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Installed: ${viewModel.installedVersionLabel}",
                            color = CoolGray,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }

                val statusMessage = when (val st = updateState) {
                    UpdateUiState.Checking -> "Checking GitHub Releases..."
                    is UpdateUiState.UpToDate -> "You're on the latest version (${st.currentVersion})."
                    is UpdateUiState.Available -> "Update available: ${st.info.tagName}"
                    is UpdateUiState.Downloading -> "Downloading update (${(st.progress * 100).toInt()}%)..."
                    is UpdateUiState.ReadyToInstall -> "Update ${st.info.tagName} ready to install."
                    is UpdateUiState.Error -> st.message
                    UpdateUiState.Idle -> "Fetch the newest Harmix build directly from GitHub Releases."
                }
                Text(
                    text = statusMessage,
                    color = if (updateState is UpdateUiState.Error) EmberRed else SoftGrey,
                    style = MaterialTheme.typography.bodySmall
                )

                OutlinedButton(
                    onClick = { viewModel.checkForUpdates() },
                    enabled = updateState !is UpdateUiState.Checking && updateState !is UpdateUiState.Downloading,
                    border = BorderStroke(1.dp, GlassSpecularBorder),
                    shape = RoundedCornerShape(18.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Ivory),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("settings_check_updates_button")
                ) {
                    if (updateState is UpdateUiState.Checking) {
                        CircularProgressIndicator(
                            color = Ivory,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(18.dp)
                        )
                    } else {
                        Text("Check for updates", fontWeight = FontWeight.Bold)
                    }
                }
            }

            Spacer(Modifier.height(bottomOverlayPadding))
        }
    }
}

@Composable
private fun UsernameForm(
    initialUsername: String,
    submitLabel: String,
    uiState: com.boom.harmix.ui.viewmodel.UsernameUiState,
    onSubmit: (String) -> Unit
) {
    var username by remember(initialUsername) { mutableStateOf(initialUsername) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(GlassFill, RoundedCornerShape(24.dp))
            .border(1.dp, GlassBorder, RoundedCornerShape(24.dp))
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "Change username",
            color = Bone,
            style = androidx.compose.material3.MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = "Lowercase letters, digits, dots, and underscores only.",
            color = CoolGray,
            style = androidx.compose.material3.MaterialTheme.typography.bodySmall
        )
        OutlinedTextField(
            value = username,
            onValueChange = { username = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("Username") },
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Ascii,
                imeAction = ImeAction.Done
            ),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = SunsetGold,
                unfocusedBorderColor = GlassBorder,
                focusedTextColor = MistWhite,
                unfocusedTextColor = MistWhite,
                focusedLabelColor = SunsetGold,
                unfocusedLabelColor = CoolGray,
                cursorColor = SunsetGold
            )
        )
        uiState.error?.let {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.ErrorOutline, contentDescription = null, tint = EmberRed)
                Text(
                    text = it,
                    color = EmberRed,
                    style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(start = 8.dp)
                )
            }
        }
        uiState.successMessage?.let {
            Text(text = it, color = SunsetGold)
        }
        Button(
            onClick = { onSubmit(username) },
            enabled = username.isNotBlank() && !uiState.saving,
            modifier = Modifier.fillMaxWidth().height(50.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = SunsetGold,
                contentColor = DeepMidnight
            ),
            shape = RoundedCornerShape(18.dp)
        ) {
            if (uiState.saving) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    color = DeepMidnight,
                    strokeWidth = 2.dp
                )
            } else {
                Text(text = submitLabel, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
fun SessionLoadingScreen() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(color = SunsetGold)
    }
}

@Composable
fun SessionErrorScreen(message: String, onRetry: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text("Couldn't load your account", color = Bone, fontWeight = FontWeight.Bold)
        Text(
            message,
            color = CoolGray,
            style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(vertical = 12.dp)
        )
        GhostPillButton(text = "Retry", onClick = onRetry)
    }
}

@Composable
fun GuestLockedScreen() {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(Icons.Filled.Settings, contentDescription = null, tint = SunsetGold, modifier = Modifier.size(42.dp))
        Text("Sign in to unlock your library", color = Bone, fontWeight = FontWeight.Bold)
        Text(
            "Playlists and liked songs are available after you create a Harmix account.",
            color = CoolGray,
            style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 8.dp)
        )
    }
}