package com.boom.harmix.ui.screens

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.boom.harmix.extractor.StreamItem
import com.boom.harmix.innertube.isUrlLiked
import com.boom.harmix.ui.components.Artwork
import com.boom.harmix.ui.components.EmptyState
import com.boom.harmix.ui.components.GhostPillButton
import com.boom.harmix.ui.components.GoldPillButton
import com.boom.harmix.ui.components.LocalBottomOverlayPadding
import com.boom.harmix.ui.components.PlaylistShareDialog
import com.boom.harmix.ui.components.TrackRow
import com.boom.harmix.ui.theme.Bone
import com.boom.harmix.ui.theme.Charcoal
import com.boom.harmix.ui.theme.EmberRed
import com.boom.harmix.ui.theme.GlassBorder
import com.boom.harmix.ui.theme.GlassSpecularBorder
import com.boom.harmix.ui.theme.Ivory
import com.boom.harmix.ui.theme.PureBlack
import com.boom.harmix.ui.theme.Sand
import com.boom.harmix.ui.theme.SoftGrey
import com.boom.harmix.ui.viewmodel.RemotePlaylistUiState
import com.boom.harmix.ui.viewmodel.RemotePlaylistViewModel

@Composable
fun RemotePlaylistScreen(
    browseId: String,
    initialTitle: String,
    initialThumb: String?,
    isGuest: Boolean,
    likedUrls: Set<String>,
    onToggleLike: (StreamItem) -> Unit,
    onBack: () -> Unit,
    onPlayQueue: (List<StreamItem>, Int) -> Unit,
    onPlayNext: (StreamItem) -> Unit,
    onAddToQueue: (StreamItem) -> Unit,
    onAddToPlaylistRequest: (StreamItem) -> Unit,
    viewModel: RemotePlaylistViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val isSavingCopy by viewModel.isSavingCopy.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val bottomOverlayPadding = LocalBottomOverlayPadding.current
    var showShare by remember { mutableStateOf(false) }
    var showRename by remember { mutableStateOf(false) }
    var showDelete by remember { mutableStateOf(false) }
    var optionsTarget by remember { mutableStateOf<StreamItem?>(null) }

    LaunchedEffect(browseId) {
        viewModel.load(browseId = browseId, fallbackTitle = initialTitle, fallbackThumb = initialThumb)
    }

    val contentState = uiState as? RemotePlaylistUiState.Content
    val page = contentState?.page
    val songs = page?.tracks.orEmpty()
    val displayTitle = page?.title?.takeIf { it.isNotBlank() } ?: initialTitle.ifBlank { "Playlist" }
    val heroThumb = page?.thumbnailUrl ?: initialThumb ?: songs.firstOrNull()?.thumbnailUrl
    val isLikedMusic = browseId.equals("VLLM", ignoreCase = true) || browseId.equals("LM", ignoreCase = true)
    val isEditable = !isGuest && !isLikedMusic && (page?.isEditable == true) && viewModel.isYtMusicSignedIn

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.testTag("remote_playlist_back")
            ) {
                Icon(Icons.Filled.ArrowBack, contentDescription = "Back", tint = Bone)
            }
            Spacer(Modifier.weight(1f))

            if (isEditable) {
                IconButton(
                    onClick = { showRename = true },
                    modifier = Modifier.testTag("remote_playlist_rename")
                ) {
                    Icon(Icons.Filled.Edit, contentDescription = "Rename playlist", tint = Ivory)
                }
                IconButton(
                    onClick = { showDelete = true },
                    modifier = Modifier.testTag("remote_playlist_delete")
                ) {
                    Icon(Icons.Filled.Delete, contentDescription = "Delete playlist", tint = EmberRed)
                }
            }

            if (songs.isNotEmpty()) {
                IconButton(
                    onClick = { showShare = true },
                    modifier = Modifier.testTag("remote_playlist_share")
                ) {
                    Icon(Icons.Filled.Share, contentDescription = "Share or download playlist", tint = Ivory)
                }
                if (!isGuest && !isEditable && !isLikedMusic) {
                    IconButton(
                        enabled = !isSavingCopy,
                        onClick = {
                            viewModel.saveCopyToYtMusic(displayTitle, songs) { _, msg ->
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier.testTag("remote_playlist_save_copy")
                    ) {
                        if (isSavingCopy) {
                            CircularProgressIndicator(
                                color = Ivory,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(20.dp)
                            )
                        } else {
                            Icon(
                                Icons.Filled.BookmarkAdd,
                                contentDescription = "Save copy to YouTube Music",
                                tint = Ivory
                            )
                        }
                    }
                }
            }
            IconButton(
                onClick = {
                    viewModel.load(
                        browseId = browseId,
                        fallbackTitle = initialTitle,
                        fallbackThumb = initialThumb,
                        forceRefresh = true
                    )
                },
                modifier = Modifier.testTag("remote_playlist_refresh")
            ) {
                Icon(Icons.Filled.Refresh, contentDescription = "Refresh playlist", tint = Bone)
            }
        }

        when (val state = uiState) {
            RemotePlaylistUiState.Loading -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = Ivory)
                }
            }

            is RemotePlaylistUiState.Error -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        EmptyState(
                            title = if (state.offline) "You're offline" else "Couldn't load playlist",
                            detail = state.message
                        )
                        Spacer(Modifier.height(14.dp))
                        GoldPillButton(text = "Retry") {
                            viewModel.load(browseId, initialTitle, initialThumb, forceRefresh = true)
                        }
                    }
                }
            }

            is RemotePlaylistUiState.Content -> {
                LazyColumn(contentPadding = PaddingValues(bottom = bottomOverlayPadding + 24.dp)) {
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(176.dp)
                                    .clip(RoundedCornerShape(26.dp))
                                    .background(
                                        if (isLikedMusic) {
                                            Brush.linearGradient(
                                                listOf(EmberRed.copy(alpha = 0.72f), Charcoal, PureBlack)
                                            )
                                        } else {
                                            Brush.verticalGradient(
                                                listOf(Ivory.copy(alpha = 0.24f), Charcoal.copy(alpha = 0.85f), PureBlack)
                                            )
                                        }
                                    )
                                    .border(BorderStroke(1.dp, GlassSpecularBorder), RoundedCornerShape(26.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                if (!heroThumb.isNullOrBlank() && !isLikedMusic) {
                                    Artwork(
                                        url = heroThumb,
                                        contentDescription = displayTitle,
                                        shape = RoundedCornerShape(26.dp),
                                        modifier = Modifier.fillMaxSize()
                                    )
                                } else {
                                    Icon(
                                        imageVector = if (isLikedMusic) Icons.Filled.Favorite else Icons.Filled.LibraryMusic,
                                        contentDescription = displayTitle,
                                        tint = Ivory,
                                        modifier = Modifier.size(56.dp)
                                    )
                                }
                            }

                            Text(
                                text = displayTitle,
                                color = Ivory,
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Black,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 16.dp)
                            )

                            val metaLine = buildString {
                                append("${songs.size} songs")
                                if (isEditable) append(" · 2-way synced")
                                when {
                                    state.isRefreshing -> append(" · Updating...")
                                    state.isLoadingMore -> append(" · Loading all...")
                                    !state.errorBanner.isNullOrBlank() -> append(" · ${state.errorBanner}")
                                }
                            }
                            Text(
                                text = metaLine,
                                color = SoftGrey,
                                style = MaterialTheme.typography.bodySmall,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(top = 4.dp)
                            )

                            Row(
                                modifier = Modifier.padding(top = 16.dp, bottom = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                GoldPillButton(
                                    text = "Play All",
                                    icon = Icons.Filled.PlayArrow,
                                    modifier = Modifier.testTag("remote_playlist_play_all")
                                ) {
                                    if (songs.isNotEmpty()) onPlayQueue(songs, 0)
                                }
                                GhostPillButton(
                                    text = "Shuffle",
                                    icon = Icons.Filled.Shuffle,
                                    modifier = Modifier.testTag("remote_playlist_shuffle")
                                ) {
                                    if (songs.isNotEmpty()) onPlayQueue(songs.shuffled(), 0)
                                }
                            }
                        }
                    }

                    if (songs.isEmpty()) {
                        item {
                            Spacer(Modifier.height(12.dp))
                            EmptyState(
                                title = "No playable tracks found",
                                detail = if (isEditable) "Add songs to this playlist from Search, Home, or the player."
                                else "Try refreshing or check your YouTube Music account connection."
                            )
                        }
                    } else {
                        itemsIndexed(songs, key = { idx, item -> "${item.url}_$idx" }) { index, song ->
                            TrackRow(
                                title = song.title,
                                subtitle = song.uploader,
                                artworkUrl = song.thumbnailUrl,
                                index = index,
                                isLiked = isUrlLiked(song.url, likedUrls),
                                onLikeClick = if (isGuest) null else ({ onToggleLike(song) }),
                                onClick = { onPlayQueue(songs, index) },
                                onMoreClick = { optionsTarget = song }
                            )
                        }

                        if (state.isLoadingMore || !state.page.continuation.isNullOrBlank()) {
                            item {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 18.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (state.isLoadingMore) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                                        ) {
                                            CircularProgressIndicator(
                                                color = Ivory,
                                                strokeWidth = 2.dp,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Text(
                                                text = "Loading remaining songs...",
                                                color = SoftGrey,
                                                style = MaterialTheme.typography.bodySmall
                                            )
                                        }
                                    } else {
                                        GhostPillButton(
                                            text = "Retry loading remaining tracks",
                                            modifier = Modifier.testTag("remote_playlist_load_more")
                                        ) {
                                            viewModel.loadMore()
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    optionsTarget?.let { song ->
        SongOptionsBottomSheet(
            item = song,
            isGuest = isGuest,
            onDismiss = { optionsTarget = null },
            onPlayNext = onPlayNext,
            onAddToQueue = onAddToQueue,
            onAddToPlaylistRequest = onAddToPlaylistRequest,
            onRemoveFromPlaylist = if (isEditable) {
                {
                    viewModel.removeTrack(song) { _, msg ->
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    }
                }
            } else null
        )
    }

    if (showRename) {
        var newName by remember(displayTitle) { mutableStateOf(displayTitle) }
        AlertDialog(
            onDismissRequest = { showRename = false },
            containerColor = Charcoal,
            title = { Text("Rename Playlist", color = Ivory, fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Ivory,
                        unfocusedBorderColor = GlassBorder,
                        focusedTextColor = Ivory,
                        unfocusedTextColor = Ivory,
                        cursorColor = Ivory
                    ),
                    modifier = Modifier.fillMaxWidth().testTag("remote_playlist_rename_input")
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRename = false
                        viewModel.renamePlaylist(newName) { _, msg ->
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        }
                    }
                ) { Text("Save", color = Ivory, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showRename = false }) { Text("Cancel", color = Sand) }
            }
        )
    }

    if (showDelete) {
        AlertDialog(
            onDismissRequest = { showDelete = false },
            containerColor = Charcoal,
            title = { Text("Delete Playlist?", color = Ivory, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "This permanently deletes \"$displayTitle\" from your YouTube Music account.",
                    color = SoftGrey
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDelete = false
                        viewModel.deletePlaylist { ok, msg ->
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            if (ok) onBack()
                        }
                    }
                ) { Text("Delete", color = EmberRed, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showDelete = false }) { Text("Cancel", color = Sand) }
            }
        )
    }

    if (showShare) {
        PlaylistShareDialog(
            playlistName = displayTitle,
            songs = songs,
            onDismiss = { showShare = false }
        )
    }
}
