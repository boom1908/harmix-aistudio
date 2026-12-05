package com.boom.harmix.ui.screens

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
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Refresh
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.boom.harmix.data.local.PlaylistUi
import com.boom.harmix.extractor.StreamItem
import com.boom.harmix.innertube.YtMusicPlaylistCard
import com.boom.harmix.ui.components.Artwork
import com.boom.harmix.ui.components.EmptyState
import com.boom.harmix.ui.components.GoldPillButton
import com.boom.harmix.ui.components.HarmixChip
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
import com.boom.harmix.ui.viewmodel.LibraryViewModel

@Composable
fun LibraryScreen(
    viewModel: LibraryViewModel = hiltViewModel(),
    onPlayQueue: (List<StreamItem>, Int) -> Unit,
    onOpenPlaylist: (Long) -> Unit,
    onOpenRemotePlaylist: (browseId: String, title: String, thumb: String?) -> Unit = { _, _, _ -> },
    onOpenYtMusicLogin: () -> Unit = {}
) {
    val playlists by viewModel.playlists.collectAsStateWithLifecycle()
    val savedSongs by viewModel.savedSongs.collectAsStateWithLifecycle()
    val likedSongs by viewModel.likedSongs.collectAsStateWithLifecycle()
    val isYtMusicConnected by viewModel.isYtMusicConnected.collectAsStateWithLifecycle()
    val ytMusicPlaylists by viewModel.ytMusicPlaylists.collectAsStateWithLifecycle()
    val ytMusicLikedPreview by viewModel.ytMusicLikedPreview.collectAsStateWithLifecycle()
    val ytMusicLikedCount by viewModel.ytMusicLikedCount.collectAsStateWithLifecycle()
    val isRefreshingYtMusic by viewModel.isRefreshingYtMusic.collectAsStateWithLifecycle()
    val ytMusicError by viewModel.ytMusicError.collectAsStateWithLifecycle()

    var showCreateDialog by remember { mutableStateOf(false) }
    var tab by rememberSaveable { mutableStateOf("Playlists") }

    val totalPlaylistCount = playlists.size + ytMusicPlaylists.size

    Column(modifier = Modifier.fillMaxSize()) {
        PageHeader(
            title = "Your Library",
            subtitle = if (isYtMusicConnected) {
                "$totalPlaylistCount playlists · ${savedSongs.size} saved"
            } else {
                "${playlists.size} playlists · ${savedSongs.size} songs"
            },
            trailing = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (tab == "YT Music" && isYtMusicConnected) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(GlassCardBrush)
                                .border(BorderStroke(1.dp, GlassSpecularBorder), CircleShape)
                                .clickable(enabled = !isRefreshingYtMusic) { viewModel.refreshYtMusic(force = true) }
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
                    }
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(SunsetBrush)
                            .clickable { showCreateDialog = true }
                            .testTag("library_create_playlist"),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = "Create playlist", tint = MidnightBlack)
                    }
                }
            }
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf("Playlists", "YT Music", "Liked", "Songs").forEach { label ->
                HarmixChip(text = label, selected = tab == label) {
                    tab = label
                    if (label == "YT Music" && isYtMusicConnected && ytMusicPlaylists.isEmpty()) {
                        viewModel.refreshYtMusic(force = false)
                    }
                }
            }
        }

        when (tab) {
            "YT Music" -> {
                if (!isYtMusicConnected) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            EmptyState(
                                title = "Connect YouTube Music",
                                detail = "View your Liked Music and playlists live with instant caching — no slow syncing."
                            )
                            Spacer(Modifier.height(14.dp))
                            GoldPillButton(
                                text = "Connect YouTube Music",
                                modifier = Modifier.testTag("library_connect_ytm_button")
                            ) {
                                onOpenYtMusicLogin()
                            }
                        }
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(2),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        if (!ytMusicError.isNullOrBlank()) {
                            item(span = { GridItemSpan(2) }) {
                                Text(
                                    text = ytMusicError.orEmpty(),
                                    color = SoftGrey,
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.padding(bottom = 4.dp)
                                )
                            }
                        }

                        // Hero Liked Music (VLLM) card
                        item(span = { GridItemSpan(2) }) {
                            YtMusicLikedHeroCard(
                                trackCount = ytMusicLikedCount,
                                previewThumb = ytMusicLikedPreview.firstOrNull()?.thumbnailUrl,
                                onClick = {
                                    onOpenRemotePlaylist(
                                        "VLLM",
                                        "Liked Music",
                                        ytMusicLikedPreview.firstOrNull()?.thumbnailUrl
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
                                    title = "No YouTube Music playlists yet",
                                    detail = "Tap refresh above to reload your playlists."
                                )
                            }
                        } else {
                            items(ytMusicPlaylists, key = { it.playlistId }) { card ->
                                YtMusicPlaylistGridCard(card) {
                                    onOpenRemotePlaylist(card.browseId, card.title, card.thumbnailUrl)
                                }
                            }
                        }
                    }
                }
            }

            "Playlists" -> {
                if (playlists.isEmpty() && ytMusicPlaylists.isEmpty()) {
                    EmptyState(
                        title = "No playlists yet",
                        detail = "Tap the + button to create one, or switch to YT Music to browse your synced library."
                    )
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(2),
                        contentPadding = PaddingValues(20.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        if (playlists.isNotEmpty()) {
                            items(playlists, key = { "local_${it.id}" }) { playlist ->
                                PlaylistCard(playlist) { onOpenPlaylist(playlist.id) }
                            }
                        }
                        if (isYtMusicConnected && ytMusicPlaylists.isNotEmpty()) {
                            item(span = { GridItemSpan(2) }) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = if (playlists.isEmpty()) 0.dp else 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "YouTube Music",
                                        color = Ivory,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = "See all",
                                        color = SoftGrey,
                                        style = MaterialTheme.typography.labelMedium,
                                        modifier = Modifier
                                            .clickable { tab = "YT Music" }
                                            .padding(4.dp)
                                    )
                                }
                            }
                            items(ytMusicPlaylists.take(6), key = { "ytm_${it.playlistId}" }) { card ->
                                YtMusicPlaylistGridCard(card) {
                                    onOpenRemotePlaylist(card.browseId, card.title, card.thumbnailUrl)
                                }
                            }
                        }
                    }
                }
            }

            else -> {
                val songs = if (tab == "Liked") likedSongs else savedSongs
                if (songs.isEmpty()) {
                    EmptyState(
                        title = if (tab == "Liked") "Nothing liked yet" else "No saved songs",
                        detail = "Tap the heart in the player to add songs here."
                    )
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                    ) {
                        items(songs, key = { it.url }) { song ->
                            TrackRow(
                                title = song.title,
                                subtitle = song.uploader,
                                artworkUrl = song.thumbnailUrl,
                                onClick = { onPlayQueue(songs, songs.indexOf(song)) }
                            )
                        }
                    }
                }
            }
        }
    }

    if (showCreateDialog) {
        CreatePlaylistDialog(
            onDismiss = { showCreateDialog = false },
            onCreate = { name ->
                viewModel.createPlaylist(name)
                showCreateDialog = false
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
private fun PlaylistCard(playlist: PlaylistUi, onClick: () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    val firstArtwork = playlist.songs.firstOrNull()?.thumbnailUrl
    Column(
        modifier = Modifier
            .clip(shape)
            .background(GlassCardBrush)
            .border(BorderStroke(1.dp, GlassSpecularBorder), shape)
            .clickable(onClick = onClick)
            .padding(12.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(16.dp))
                .background(
                    Brush.verticalGradient(
                        listOf(
                            Ivory.copy(alpha = 0.22f),
                            Charcoal.copy(alpha = 0.85f),
                            PureBlack
                        )
                    )
                )
                .border(BorderStroke(1.dp, GlassSpecularBorder), RoundedCornerShape(16.dp)),
            contentAlignment = Alignment.Center
        ) {
            if (!firstArtwork.isNullOrBlank()) {
                Artwork(
                    url = firstArtwork,
                    contentDescription = playlist.name,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    Icons.Filled.LibraryMusic,
                    contentDescription = playlist.name,
                    tint = Ivory,
                    modifier = Modifier.size(36.dp)
                )
            }
        }
        Text(
            text = playlist.name,
            color = Ivory,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 10.dp)
        )
        Text(
            text = "${playlist.songs.size} songs",
            color = SoftGrey,
            style = MaterialTheme.typography.bodySmall
        )
    }
}
