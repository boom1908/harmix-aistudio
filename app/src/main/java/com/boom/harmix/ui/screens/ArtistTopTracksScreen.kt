package com.boom.harmix.ui.screens

import android.widget.Toast
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Shuffle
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.boom.harmix.extractor.StreamItem
import com.boom.harmix.ui.components.Artwork
import com.boom.harmix.ui.components.ErrorRetryPanel
import com.boom.harmix.ui.components.GhostPillButton
import com.boom.harmix.ui.components.GoldPillButton
import com.boom.harmix.ui.components.LocalBottomOverlayPadding
import com.boom.harmix.ui.components.PlaylistShareDialog
import com.boom.harmix.ui.components.TrackRow
import com.boom.harmix.ui.theme.Charcoal
import com.boom.harmix.ui.theme.GlassSpecularBorder
import com.boom.harmix.ui.theme.Ivory
import com.boom.harmix.ui.theme.PureBlack
import com.boom.harmix.ui.theme.Sand
import com.boom.harmix.ui.viewmodel.ArtistUiState
import com.boom.harmix.ui.viewmodel.ArtistViewModel

@Composable
fun ArtistTopTracksScreen(
    artistName: String,
    browseId: String? = null,
    seedVideoId: String? = null,
    initialAvatarUrl: String? = null,
    likedUrls: Set<String> = emptySet(),
    isGuest: Boolean = false,
    onToggleLike: (StreamItem) -> Unit = {},
    onBack: () -> Unit,
    onPlayQueue: (List<StreamItem>, Int) -> Unit,
    onPlayNext: (StreamItem) -> Unit = {},
    onAddToQueue: (StreamItem) -> Unit,
    onAddToPlaylistRequest: (StreamItem) -> Unit = {},
    viewModel: ArtistViewModel = hiltViewModel()
) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val bottomOverlayPadding = LocalBottomOverlayPadding.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val isSaving by viewModel.isSaving.collectAsStateWithLifecycle()
    val isTogglingSub by viewModel.isTogglingSub.collectAsStateWithLifecycle()
    var showShare by remember { mutableStateOf(false) }
    var optionsTarget by remember { mutableStateOf<StreamItem?>(null) }

    LaunchedEffect(artistName, browseId, seedVideoId) {
        viewModel.loadArtist(
            artistName = artistName,
            browseId = browseId,
            seedVideoId = seedVideoId,
            initialAvatarUrl = initialAvatarUrl
        )
    }

    val currentSongs = (uiState as? ArtistUiState.Success)?.songs.orEmpty()
    val resolvedName = (uiState as? ArtistUiState.Success)?.artistName ?: artistName

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(PureBlack)
    ) {
        // Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.testTag("artist_back_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = Ivory
                )
            }
            Text(
                text = resolvedName,
                style = MaterialTheme.typography.titleLarge,
                color = Ivory,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(start = 6.dp)
            )
            if (currentSongs.isNotEmpty()) {
                IconButton(
                    onClick = { showShare = true },
                    modifier = Modifier.testTag("artist_share_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Share,
                        contentDescription = "Share or download playlist",
                        tint = Ivory
                    )
                }
                if (!isGuest) {
                    IconButton(
                        enabled = !isSaving,
                        onClick = {
                            viewModel.saveArtistPlaylist(
                                playlistName = "$resolvedName · Top Tracks",
                                songs = currentSongs
                            ) { _, msg ->
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier.testTag("artist_save_playlist_button")
                    ) {
                        if (isSaving) {
                            CircularProgressIndicator(
                                color = Ivory,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(18.dp)
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Filled.BookmarkAdd,
                                contentDescription = "Save to Playlist",
                                tint = Ivory
                            )
                        }
                    }
                }
            }
        }

        when (val state = uiState) {
            is ArtistUiState.Loading -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = Ivory)
                }
            }

            is ArtistUiState.Error -> {
                ErrorRetryPanel(
                    message = state.message,
                    isOffline = state.offline,
                    onRetry = {
                        viewModel.loadArtist(
                            artistName = artistName,
                            browseId = browseId,
                            seedVideoId = seedVideoId,
                            initialAvatarUrl = initialAvatarUrl,
                            forceReload = true
                        )
                    }
                )
            }

            is ArtistUiState.Success -> {
                if (state.songs.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(text = "No tracks found for ${state.artistName}", color = Sand)
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = 16.dp,
                            end = 16.dp,
                            top = 8.dp,
                            bottom = bottomOverlayPadding + 24.dp
                        ),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        // Artist Hero Avatar + Title + Subscribe + Play/Shuffle
                        item {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 12.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(116.dp)
                                        .clip(CircleShape)
                                        .background(Charcoal)
                                        .border(BorderStroke(1.5.dp, GlassSpecularBorder), CircleShape)
                                ) {
                                    Artwork(
                                        url = state.avatarUrl,
                                        contentDescription = state.artistName,
                                        shape = CircleShape,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                }
                                Spacer(Modifier.height(14.dp))
                                Text(
                                    text = state.artistName,
                                    style = MaterialTheme.typography.headlineSmall,
                                    color = Ivory,
                                    fontWeight = FontWeight.ExtraBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val subtitle = buildString {
                                    if (!state.subscribers.isNullOrBlank()) {
                                        append(state.subscribers)
                                        append(" • ")
                                    }
                                    append("Top Tracks • ${state.songs.size} songs")
                                }
                                Text(
                                    text = subtitle,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Sand
                                )

                                if (!isGuest && state.browseId?.startsWith("UC") == true && viewModel.isYtMusicSignedIn) {
                                    Spacer(Modifier.height(12.dp))
                                    if (state.isSubscribed) {
                                        GhostPillButton(
                                            text = if (isTogglingSub) "Updating..." else "Subscribed",
                                            icon = Icons.Filled.Check,
                                            modifier = Modifier.testTag("artist_subscribe_button"),
                                            onClick = {
                                                viewModel.toggleSubscribe { _, msg ->
                                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                                }
                                            }
                                        )
                                    } else {
                                        GoldPillButton(
                                            text = if (isTogglingSub) "Updating..." else "Subscribe",
                                            icon = Icons.Filled.PersonAdd,
                                            modifier = Modifier.testTag("artist_subscribe_button"),
                                            onClick = {
                                                viewModel.toggleSubscribe { _, msg ->
                                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                                }
                                            }
                                        )
                                    }
                                }

                                Spacer(Modifier.height(14.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)
                                ) {
                                    GoldPillButton(
                                        text = "Play All",
                                        icon = Icons.Filled.PlayArrow,
                                        modifier = Modifier.weight(1f).testTag("artist_play_all_button"),
                                        onClick = { onPlayQueue(state.songs, 0) }
                                    )
                                    GhostPillButton(
                                        text = "Shuffle",
                                        icon = Icons.Filled.Shuffle,
                                        modifier = Modifier.weight(1f).testTag("artist_shuffle_button"),
                                        onClick = { onPlayQueue(state.songs.shuffled(), 0) }
                                    )
                                }
                            }
                        }

                        itemsIndexed(state.songs, key = { idx, s -> "${s.url}-$idx" }) { index, song ->
                            TrackRow(
                                title = song.title,
                                subtitle = song.uploader,
                                artworkUrl = song.thumbnailUrl,
                                onClick = { onPlayQueue(state.songs, index) },
                                onMoreClick = { optionsTarget = song },
                                isLiked = song.url in likedUrls,
                                onLikeClick = if (!isGuest) ({ onToggleLike(song) }) else null
                            )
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
            onAddToPlaylistRequest = onAddToPlaylistRequest
        )
    }

    if (showShare && currentSongs.isNotEmpty()) {
        PlaylistShareDialog(
            playlistName = "$resolvedName Top Tracks",
            songs = currentSongs,
            onDismiss = { showShare = false }
        )
    }
}
