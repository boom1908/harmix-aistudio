package com.boom.harmix.ui.screens

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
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
import com.boom.harmix.innertube.ArtistSearchHit
import com.boom.harmix.innertube.YtMusicPlaylistCard
import com.boom.harmix.innertube.isUrlLiked
import com.boom.harmix.ui.components.Artwork
import com.boom.harmix.ui.components.EmptyState
import com.boom.harmix.ui.components.GhostPillButton
import com.boom.harmix.ui.components.GoldPillButton
import com.boom.harmix.ui.components.HarmixChip
import com.boom.harmix.ui.components.LocalBottomOverlayPadding
import com.boom.harmix.ui.components.PageHeader
import com.boom.harmix.ui.components.SunsetBrush
import com.boom.harmix.ui.components.TrackRow
import com.boom.harmix.ui.theme.Charcoal
import com.boom.harmix.ui.theme.EmberRed
import com.boom.harmix.ui.theme.GlassCardBrush
import com.boom.harmix.ui.theme.GlassSpecularBorder
import com.boom.harmix.ui.theme.Ivory
import com.boom.harmix.ui.theme.MidnightBlack
import com.boom.harmix.ui.theme.PureBlack
import com.boom.harmix.ui.theme.SoftGrey
import com.boom.harmix.ui.viewmodel.ArtistUi
import com.boom.harmix.ui.viewmodel.LibraryViewModel

@Composable
fun LibraryScreen(
    viewModel: LibraryViewModel = hiltViewModel(),
    likedUrls: Set<String> = emptySet(),
    onToggleLike: (StreamItem) -> Unit = {},
    onPlayQueue: (List<StreamItem>, Int) -> Unit,
    onPlayNext: (StreamItem) -> Unit = {},
    onAddToQueue: (StreamItem) -> Unit = {},
    onAddToPlaylistRequest: (StreamItem) -> Unit = {},
    onOpenRemotePlaylist: (browseId: String, title: String, thumb: String?) -> Unit = { _, _, _ -> },
    onOpenArtist: (ArtistUi) -> Unit = {},
    onOpenYtMusicLogin: () -> Unit = {}
) {
    val isYtMusicConnected by viewModel.isYtMusicConnected.collectAsStateWithLifecycle()
    val ytMusicPlaylists by viewModel.ytMusicPlaylists.collectAsStateWithLifecycle()
    val ytMusicLikedSongs by viewModel.ytMusicLikedSongs.collectAsStateWithLifecycle()
    val ytMusicLikedCount by viewModel.ytMusicLikedCount.collectAsStateWithLifecycle()
    val subscribedArtists by viewModel.subscribedArtists.collectAsStateWithLifecycle()
    val isRefreshingYtMusic by viewModel.isRefreshingYtMusic.collectAsStateWithLifecycle()
    val isCreatingPlaylist by viewModel.isCreatingPlaylist.collectAsStateWithLifecycle()
    val ytMusicError by viewModel.ytMusicError.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val bottomOverlayPadding = LocalBottomOverlayPadding.current
    var showCreateDialog by remember { mutableStateOf(false) }
    var tab by rememberSaveable { mutableStateOf("Playlists") }
    var optionsTarget by remember { mutableStateOf<StreamItem?>(null) }

    Column(modifier = Modifier.fillMaxSize()) {
        PageHeader(
            title = "Your Library",
            subtitle = if (isYtMusicConnected) {
                "${ytMusicPlaylists.size} playlists · ${subscribedArtists.size} artists · synced"
            } else {
                "Connect YouTube Music for 2-way synced library"
            },
            trailing = {
                if (isYtMusicConnected) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(GlassCardBrush)
                                .border(BorderStroke(1.dp, GlassSpecularBorder), CircleShape)
                                .clickable(enabled = !isRefreshingYtMusic) {
                                    viewModel.refreshYtMusic(force = true)
                                }
                                .testTag("library_ytm_refresh"),
                            contentAlignment = Alignment.Center
                        ) {
                            if (isRefreshingYtMusic) {
                                CircularProgressIndicator(
                                    color = Ivory,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(18.dp)
                                )
                            } else {
                                Icon(
                                    Icons.Filled.Refresh,
                                    contentDescription = "Refresh YouTube Music library",
                                    tint = Ivory,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }

                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(SunsetBrush)
                                .clickable(enabled = !isCreatingPlaylist) { showCreateDialog = true }
                                .testTag("library_create_playlist"),
                            contentAlignment = Alignment.Center
                        ) {
                            if (isCreatingPlaylist) {
                                CircularProgressIndicator(
                                    color = MidnightBlack,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(18.dp)
                                )
                            } else {
                                Icon(
                                    Icons.Filled.Add,
                                    contentDescription = "Create YouTube Music playlist",
                                    tint = MidnightBlack
                                )
                            }
                        }
                    }
                }
            }
        )

        if (!isYtMusicConnected) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 24.dp, vertical = 20.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    EmptyState(
                        title = "Connect YouTube Music",
                        detail = "Your playlists, Liked Music, and subscribed artists sync 2-way with YouTube Music and stay cached locally for instant loading."
                    )
                    Spacer(Modifier.height(16.dp))
                    GoldPillButton(
                        text = "Connect YouTube Music",
                        modifier = Modifier.testTag("library_connect_ytm_button")
                    ) {
                        onOpenYtMusicLogin()
                    }
                }
            }
            return@Column
        }

        // Clean 3-tab selector: Playlists · Liked Music · Artists
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf("Playlists", "Liked Music", "Artists").forEach { label ->
                HarmixChip(text = label, selected = tab == label) {
                    tab = label
                }
            }
        }

        if (!ytMusicError.isNullOrBlank()) {
            Text(
                text = ytMusicError.orEmpty(),
                color = SoftGrey,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
            )
        }

        when (tab) {
            "Playlists" -> {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    contentPadding = PaddingValues(
                        start = 20.dp,
                        end = 20.dp,
                        top = 12.dp,
                        bottom = bottomOverlayPadding + 24.dp
                    ),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    item(span = { GridItemSpan(2) }) {
                        YtMusicLikedHeroCard(
                            trackCount = maxOf(ytMusicLikedCount, ytMusicLikedSongs.size),
                            previewThumb = ytMusicLikedSongs.firstOrNull()?.thumbnailUrl,
                            onClick = {
                                onOpenRemotePlaylist(
                                    "VLLM",
                                    "Liked Music",
                                    ytMusicLikedSongs.firstOrNull()?.thumbnailUrl
                                )
                            }
                        )
                    }

                    if (ytMusicPlaylists.isEmpty() && isRefreshingYtMusic) {
                        item(span = { GridItemSpan(2) }) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 36.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(color = Ivory)
                            }
                        }
                    } else if (ytMusicPlaylists.isEmpty()) {
                        item(span = { GridItemSpan(2) }) {
                            EmptyState(
                                title = "No playlists yet",
                                detail = "Tap + above to create a new playlist directly in YouTube Music."
                            )
                        }
                    } else {
                        itemsIndexed(
                            ytMusicPlaylists,
                            key = { idx, card -> "${card.browseId}_$idx" }
                        ) { _, card ->
                            YtMusicPlaylistGridCard(card) {
                                onOpenRemotePlaylist(card.browseId, card.title, card.thumbnailUrl)
                            }
                        }
                    }
                }
            }

            "Liked Music" -> {
                if (ytMusicLikedSongs.isEmpty() && isRefreshingYtMusic) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = Ivory)
                    }
                } else if (ytMusicLikedSongs.isEmpty()) {
                    EmptyState(
                        title = "No Liked Music cached yet",
                        detail = "Tap the heart on any song or open Liked Music to sync."
                    )
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(
                            start = 8.dp,
                            end = 8.dp,
                            top = 8.dp,
                            bottom = bottomOverlayPadding + 24.dp
                        )
                    ) {
                        item {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                GoldPillButton(
                                    text = "Play All",
                                    icon = Icons.Filled.PlayArrow,
                                    modifier = Modifier.weight(1f).testTag("library_liked_play_all")
                                ) {
                                    onPlayQueue(ytMusicLikedSongs, 0)
                                }
                                GhostPillButton(
                                    text = "Shuffle",
                                    icon = Icons.Filled.Shuffle,
                                    modifier = Modifier.weight(1f).testTag("library_liked_shuffle")
                                ) {
                                    onPlayQueue(ytMusicLikedSongs.shuffled(), 0)
                                }
                            }
                        }

                        itemsIndexed(ytMusicLikedSongs, key = { idx, s -> "${s.url}_$idx" }) { index, song ->
                            TrackRow(
                                title = song.title,
                                subtitle = song.uploader,
                                artworkUrl = song.thumbnailUrl,
                                isLiked = isUrlLiked(song.url, likedUrls),
                                onLikeClick = { onToggleLike(song) },
                                onClick = { onPlayQueue(ytMusicLikedSongs, index) },
                                onMoreClick = { optionsTarget = song }
                            )
                        }

                        item {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 14.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                GhostPillButton(
                                    text = "Open Full Liked Music",
                                    modifier = Modifier.testTag("library_open_full_liked")
                                ) {
                                    onOpenRemotePlaylist(
                                        "VLLM",
                                        "Liked Music",
                                        ytMusicLikedSongs.firstOrNull()?.thumbnailUrl
                                    )
                                }
                            }
                        }
                    }
                }
            }

            else -> {
                if (subscribedArtists.isEmpty() && isRefreshingYtMusic) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = Ivory)
                    }
                } else if (subscribedArtists.isEmpty()) {
                    EmptyState(
                        title = "No subscribed artists yet",
                        detail = "Open any artist page and tap Subscribe to follow them on YouTube Music."
                    )
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(2),
                        contentPadding = PaddingValues(
                            start = 20.dp,
                            end = 20.dp,
                            top = 12.dp,
                            bottom = bottomOverlayPadding + 24.dp
                        ),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        itemsIndexed(
                            subscribedArtists,
                            key = { idx, artist -> "${artist.browseId}_$idx" }
                        ) { _, artist ->
                            SubscribedArtistGridCard(artist) {
                                onOpenArtist(
                                    ArtistUi(
                                        name = artist.name,
                                        browseId = artist.browseId,
                                        avatarUrl = artist.avatarUrl
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    optionsTarget?.let { target ->
        SongOptionsBottomSheet(
            item = target,
            isGuest = false,
            onDismiss = { optionsTarget = null },
            onPlayNext = onPlayNext,
            onAddToQueue = onAddToQueue,
            onAddToPlaylistRequest = onAddToPlaylistRequest
        )
    }

    if (showCreateDialog) {
        CreatePlaylistDialog(
            onDismiss = { showCreateDialog = false },
            onCreate = { name ->
                showCreateDialog = false
                viewModel.createYtMusicPlaylist(name) { _, msg ->
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                }
            }
        )
    }
}

@Composable
private fun YtMusicLikedHeroCard(
    trackCount: Int,
    previewThumb: String?,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(22.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                Brush.horizontalGradient(
                    listOf(EmberRed.copy(alpha = 0.28f), Charcoal.copy(alpha = 0.90f))
                )
            )
            .border(BorderStroke(1.dp, GlassSpecularBorder), shape)
            .clickable(onClick = onClick)
            .padding(14.dp)
            .testTag("library_ytm_liked_card"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(60.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Brush.linearGradient(listOf(EmberRed.copy(alpha = 0.85f), Charcoal))),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                Icons.Filled.Favorite,
                contentDescription = "Liked Music",
                tint = Ivory,
                modifier = Modifier.size(28.dp)
            )
        }
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Liked Music",
                color = Ivory,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = if (trackCount > 0) "YouTube Music · $trackCount+ tracks cached" else "YouTube Music · Tap to open",
                color = SoftGrey,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (!previewThumb.isNullOrBlank()) {
            Artwork(
                url = previewThumb,
                contentDescription = null,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.size(40.dp)
            )
            Spacer(Modifier.width(6.dp))
        }
        Icon(
            Icons.Filled.ChevronRight,
            contentDescription = "Open Liked Music",
            tint = SoftGrey
        )
    }
}

@Composable
private fun YtMusicPlaylistGridCard(
    card: YtMusicPlaylistCard,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(20.dp)
    Column(
        modifier = Modifier
            .clip(shape)
            .background(GlassCardBrush)
            .border(BorderStroke(1.dp, GlassSpecularBorder), shape)
            .clickable(onClick = onClick)
            .padding(12.dp)
            .testTag("ytm_playlist_${card.playlistId}")
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(16.dp))
                .background(
                    Brush.verticalGradient(
                        listOf(Ivory.copy(alpha = 0.20f), Charcoal.copy(alpha = 0.85f), PureBlack)
                    )
                )
                .border(BorderStroke(1.dp, GlassSpecularBorder), RoundedCornerShape(16.dp)),
            contentAlignment = Alignment.Center
        ) {
            if (!card.thumbnailUrl.isNullOrBlank()) {
                Artwork(
                    url = card.thumbnailUrl,
                    contentDescription = card.title,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    Icons.Filled.LibraryMusic,
                    contentDescription = card.title,
                    tint = Ivory,
                    modifier = Modifier.size(36.dp)
                )
            }
        }
        Text(
            text = card.title,
            color = Ivory,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 10.dp)
        )
        Text(
            text = card.subtitle.ifBlank { "YouTube Music" },
            color = SoftGrey,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun SubscribedArtistGridCard(
    artist: ArtistSearchHit,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(22.dp)
    Column(
        modifier = Modifier
            .clip(shape)
            .background(GlassCardBrush)
            .border(BorderStroke(1.dp, GlassSpecularBorder), shape)
            .clickable(onClick = onClick)
            .padding(14.dp)
            .testTag("library_artist_${artist.browseId}"),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Artwork(
            url = artist.avatarUrl,
            contentDescription = artist.name,
            shape = CircleShape,
            modifier = Modifier
                .size(96.dp)
                .border(BorderStroke(1.dp, GlassSpecularBorder), CircleShape)
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = artist.name,
            color = Ivory,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
        Text(
            text = artist.subtitle.ifBlank { "Subscribed" },
            color = SoftGrey,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
    }
}
