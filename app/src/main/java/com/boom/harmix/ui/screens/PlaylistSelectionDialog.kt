package com.boom.harmix.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.boom.harmix.data.local.PlaylistUi
import com.boom.harmix.innertube.YtMusicPlaylistCard
import com.boom.harmix.ui.components.Artwork
import com.boom.harmix.ui.theme.Charcoal
import com.boom.harmix.ui.theme.GlassBorder
import com.boom.harmix.ui.theme.GlassFill
import com.boom.harmix.ui.theme.Ivory
import com.boom.harmix.ui.theme.PureBlack
import com.boom.harmix.ui.theme.Slate
import com.boom.harmix.ui.theme.SoftGrey

@Composable
fun PlaylistSelectionDialog(
    isGuest: Boolean = false,
    isYtMusicConnected: Boolean = false,
    playlists: List<PlaylistUi>,
    ytMusicPlaylists: List<YtMusicPlaylistCard> = emptyList(),
    onDismiss: () -> Unit,
    onSelectPlaylist: (playlistId: Long) -> Unit,
    onCreateAndSelect: (name: String) -> Unit,
    onSelectYtPlaylist: (playlistId: String) -> Unit = {},
    onCreateYtAndSelect: (name: String) -> Unit = {},
    onConnectYtMusic: () -> Unit = {}
) {
    val useYtMusic = !isGuest
    val availableYt = remember(ytMusicPlaylists) {
        ytMusicPlaylists.filterNot { it.browseId == "VLLM" || it.playlistId == "LM" }
    }
    var showCreateRow by remember(useYtMusic, availableYt.size, playlists.size) {
        mutableStateOf(
            if (useYtMusic) isYtMusicConnected && availableYt.isEmpty()
            else playlists.isEmpty()
        )
    }
    var newPlaylistName by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Charcoal,
        title = {
            Text(
                text = if (useYtMusic) "Add to YouTube Music Playlist" else "Add to Playlist",
                color = Ivory,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            if (useYtMusic && !isYtMusicConnected) {
                Column {
                    Text(
                        text = "Connect YouTube Music to save tracks directly into your playlists.",
                        color = SoftGrey,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            } else {
                Column {
                    if (useYtMusic && availableYt.isNotEmpty()) {
                        LazyColumn(modifier = Modifier.heightIn(max = 260.dp)) {
                            itemsIndexed(
                                availableYt,
                                key = { idx, playlist -> "${playlist.browseId}_$idx" }
                            ) { _, playlist ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(GlassFill)
                                        .clickable { onSelectYtPlaylist(playlist.playlistId) }
                                        .padding(10.dp)
                                        .testTag("picker_yt_playlist_${playlist.playlistId}"),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Artwork(
                                        url = playlist.thumbnailUrl,
                                        contentDescription = playlist.title,
                                        modifier = Modifier.size(42.dp),
                                        shape = RoundedCornerShape(10.dp)
                                    )
                                    Column(modifier = Modifier.padding(start = 12.dp)) {
                                        Text(
                                            text = playlist.title,
                                            color = Ivory,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = playlist.subtitle.ifBlank { "YouTube Music playlist" },
                                            color = Slate,
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.padding(top = 8.dp))
                            }
                        }
                    } else if (!useYtMusic && playlists.isNotEmpty()) {
                        LazyColumn(modifier = Modifier.heightIn(max = 240.dp)) {
                            items(playlists) { playlist ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(GlassFill)
                                        .clickable { onSelectPlaylist(playlist.id) }
                                        .padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.LibraryMusic,
                                        contentDescription = null,
                                        tint = Ivory
                                    )
                                    Column(modifier = Modifier.padding(start = 12.dp)) {
                                        Text(
                                            text = playlist.name,
                                            color = Ivory,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(
                                            text = "${playlist.songs.size} songs",
                                            color = Slate,
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.padding(top = 8.dp))
                            }
                        }
                    }

                    if (showCreateRow) {
                        OutlinedTextField(
                            value = newPlaylistName,
                            onValueChange = { newPlaylistName = it },
                            placeholder = { Text("New playlist name", color = Slate) },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 12.dp)
                                .testTag("picker_new_playlist_input"),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = Ivory,
                                unfocusedBorderColor = GlassBorder,
                                focusedTextColor = Ivory,
                                unfocusedTextColor = Ivory,
                                cursorColor = Ivory
                            )
                        )
                    } else {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { showCreateRow = true }
                                .padding(top = 12.dp, bottom = 4.dp)
                                .testTag("picker_show_create_button"),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(imageVector = Icons.Filled.Add, contentDescription = null, tint = Ivory)
                            Text(
                                text = "Create new playlist",
                                color = Ivory,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(start = 8.dp)
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (useYtMusic && !isYtMusicConnected) {
                Button(
                    onClick = onConnectYtMusic,
                    colors = ButtonDefaults.buttonColors(containerColor = Ivory, contentColor = PureBlack),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.testTag("picker_connect_ytm_button")
                ) {
                    Text("Connect", fontWeight = FontWeight.Bold)
                }
            } else if (showCreateRow) {
                Button(
                    onClick = {
                        val trimmed = newPlaylistName.trim()
                        if (trimmed.isNotEmpty()) {
                            if (useYtMusic) onCreateYtAndSelect(trimmed) else onCreateAndSelect(trimmed)
                        }
                    },
                    enabled = newPlaylistName.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(containerColor = Ivory, contentColor = PureBlack),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.testTag("picker_create_and_add_button")
                ) {
                    Text("Create & Add", fontWeight = FontWeight.Bold)
                }
            }
        },
        dismissButton = {
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(containerColor = GlassFill, contentColor = Ivory),
                shape = RoundedCornerShape(16.dp)
            ) {
                Text("Cancel")
            }
        }
    )
}

@Composable
fun CreatePlaylistDialog(
    onDismiss: () -> Unit,
    onCreate: (String) -> Unit
) {
    var playlistName by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Charcoal,
        title = { Text(text = "New YouTube Music Playlist", color = Ivory, fontWeight = FontWeight.Bold) },
        text = {
            OutlinedTextField(
                value = playlistName,
                onValueChange = { playlistName = it },
                placeholder = { Text("Playlist name", color = Slate) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("create_playlist_name_input"),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Ivory,
                    unfocusedBorderColor = GlassBorder,
                    focusedTextColor = Ivory,
                    unfocusedTextColor = Ivory,
                    cursorColor = Ivory
                )
            )
        },
        confirmButton = {
            Button(
                onClick = {
                    val trimmed = playlistName.trim()
                    if (trimmed.isNotEmpty()) onCreate(trimmed)
                },
                enabled = playlistName.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = Ivory, contentColor = PureBlack),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.testTag("create_playlist_confirm_button")
            ) {
                Text("Create", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(containerColor = GlassFill, contentColor = Ivory),
                shape = RoundedCornerShape(16.dp)
            ) {
                Text("Cancel")
            }
        }
    )
}
