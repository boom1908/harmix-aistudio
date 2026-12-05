package com.boom.harmix.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.NorthWest
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.boom.harmix.extractor.StreamItem
import com.boom.harmix.innertube.ArtistSearchHit
import com.boom.harmix.innertube.ExploreMoodCard
import com.boom.harmix.innertube.SearchSuggestionItem
import com.boom.harmix.innertube.YtLinkTarget
import com.boom.harmix.innertube.YtMusicPlaylistCard
import com.boom.harmix.ui.components.Artwork
import com.boom.harmix.ui.components.EmptyState
import com.boom.harmix.ui.components.ErrorRetryPanel
import com.boom.harmix.ui.components.LocalBottomOverlayPadding
import com.boom.harmix.ui.components.PageHeader
import com.boom.harmix.ui.components.TrackRow
import com.boom.harmix.ui.theme.Bone
import com.boom.harmix.ui.theme.Charcoal
import com.boom.harmix.ui.theme.GlassBorder
import com.boom.harmix.ui.theme.GlassCardBrush
import com.boom.harmix.ui.theme.GlassFill
import com.boom.harmix.ui.theme.GlassSpecularBorder
import com.boom.harmix.ui.theme.Ivory
import com.boom.harmix.ui.theme.PureBlack
import com.boom.harmix.ui.theme.Sand
import com.boom.harmix.ui.theme.SoftGrey
import com.boom.harmix.ui.theme.SunsetGold
import com.boom.harmix.ui.viewmodel.ArtistUi
import com.boom.harmix.ui.viewmodel.ExploreUiState
import com.boom.harmix.ui.viewmodel.SearchUiState
import com.boom.harmix.ui.viewmodel.SearchViewModel

@Composable
fun SearchScreen(
    viewModel: SearchViewModel = hiltViewModel(),
    isGuest: Boolean,
    onItemClick: (StreamItem) -> Unit,
    onPlayQueue: (List<StreamItem>, Int) -> Unit = { list, idx ->
        list.getOrNull(idx)?.let(onItemClick)
    },
    onPlayNext: (StreamItem) -> Unit,
    onAddToQueue: (StreamItem) -> Unit,
    onAddToPlaylistRequest: (StreamItem) -> Unit,
    likedUrls: Set<String>,
    onToggleLike: (StreamItem) -> Unit,
    onOpenArtist: (ArtistUi) -> Unit = {},
    onOpenRemotePlaylist: (browseId: String, title: String, thumb: String?) -> Unit = { _, _, _ -> }
) {
    val query by viewModel.query.collectAsStateWithLifecycle()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val exploreState by viewModel.exploreState.collectAsStateWithLifecycle()
    val searchHistory by viewModel.history.collectAsStateWithLifecycle()
    val suggestions by viewModel.suggestions.collectAsStateWithLifecycle()
    val remoteRecentSearches by viewModel.remoteRecentSearches.collectAsStateWithLifecycle()
    val detectedLink by viewModel.detectedLink.collectAsStateWithLifecycle()
    val isResolvingLink by viewModel.isResolvingLink.collectAsStateWithLifecycle()
    val focusManager = LocalFocusManager.current
    val bottomOverlayPadding = LocalBottomOverlayPadding.current
    var optionsSheetTarget by remember { mutableStateOf<StreamItem?>(null) }

    val mergedRecentSearches = remember(remoteRecentSearches, searchHistory) {
        val seen = LinkedHashSet<String>()
        val result = ArrayList<String>()
        remoteRecentSearches.forEach {
            val key = it.query.trim().lowercase()
            if (key.isNotEmpty() && seen.add(key)) result += it.query.trim()
        }
        searchHistory.forEach {
            val key = it.trim().lowercase()
            if (key.isNotEmpty() && seen.add(key)) result += it.trim()
        }
        result.take(10)
    }

    fun openDetectedLink(link: YtLinkTarget) {
        focusManager.clearFocus()
        when (link) {
            is YtLinkTarget.Track -> {
                viewModel.resolveTrackLink(link.videoId) { resolved ->
                    onItemClick(resolved)
                    viewModel.clearQuery()
                }
            }
            is YtLinkTarget.Playlist -> {
                val browseId = if (link.playlistId.startsWith("VL")) link.playlistId else "VL${link.playlistId}"
                viewModel.clearQuery()
                onOpenRemotePlaylist(browseId, "YouTube Playlist", null)
            }
            is YtLinkTarget.Artist -> {
                viewModel.clearQuery()
                onOpenArtist(ArtistUi(name = "Artist", browseId = link.channelId))
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        PageHeader(title = "Search", subtitle = "Find songs, artists, mixes or paste a YouTube link")

        OutlinedTextField(
            value = query,
            onValueChange = viewModel::onQueryChanged,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .clip(CircleShape)
                .background(GlassFill)
                .border(1.dp, GlassBorder, CircleShape)
                .testTag("search_input_field"),
            placeholder = { Text("Search or paste YouTube / YT Music link...", color = Sand) },
            leadingIcon = {
                Icon(
                    imageVector = if (detectedLink != null) Icons.Filled.Link else Icons.Filled.Search,
                    contentDescription = "Search",
                    tint = if (detectedLink != null) Ivory else Sand
                )
            },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(
                        onClick = {
                            viewModel.clearQuery()
                            focusManager.clearFocus()
                        },
                        modifier = Modifier.testTag("search_clear_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Clear search",
                            tint = Ivory
                        )
                    }
                }
            },
            singleLine = true,
            shape = CircleShape,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Text,
                imeAction = ImeAction.Search
            ),
            keyboardActions = KeyboardActions(
                onSearch = {
                    val link = detectedLink
                    if (link != null) {
                        openDetectedLink(link)
                    } else {
                        focusManager.clearFocus()
                        viewModel.runSearch()
                    }
                }
            ),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = Color.Transparent,
                unfocusedBorderColor = Color.Transparent,
                focusedTextColor = Bone,
                unfocusedTextColor = Bone,
                cursorColor = SunsetGold,
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent
            )
        )

        // Detected YouTube / YouTube Music URL quick-open banner
        detectedLink?.let { link ->
            Spacer(Modifier.height(10.dp))
            DetectedLinkActionCard(
                link = link,
                isResolving = isResolvingLink,
                onClick = { openDetectedLink(link) }
            )
        }

        // Live autocomplete & synced YouTube Music history suggestions
        if (suggestions.isNotEmpty() && query.isNotBlank() && detectedLink == null) {
            Spacer(Modifier.height(8.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(GlassCardBrush)
                    .border(BorderStroke(1.dp, GlassSpecularBorder), RoundedCornerShape(20.dp))
                    .padding(vertical = 4.dp)
                    .testTag("search_suggestions_panel")
            ) {
                suggestions.forEach { suggestion ->
                    SearchSuggestionRow(
                        item = suggestion,
                        onSelect = {
                            focusManager.clearFocus()
                            viewModel.runSearch(suggestion.query)
                        },
                        onFill = { viewModel.onQueryChanged(suggestion.query) },
                        onRemove = if (suggestion.isHistory) {
                            { viewModel.removeSuggestionHistory(suggestion) }
                        } else null
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        when (val state = uiState) {
            is SearchUiState.Idle -> {
                ExploreUnderSearchContent(
                    exploreState = exploreState,
                    searchHistory = mergedRecentSearches,
                    isGuest = isGuest,
                    likedUrls = likedUrls,
                    bottomPadding = bottomOverlayPadding + 24.dp,
                    onSelectHistory = { term ->
                        focusManager.clearFocus()
                        viewModel.selectHistory(term)
                    },
                    onRemoveHistory = viewModel::removeHistory,
                    onClearHistory = viewModel::clearHistory,
                    onSelectMood = { mood ->
                        focusManager.clearFocus()
                        viewModel.runSearch(mood.query)
                    },
                    onRefreshExplore = { viewModel.loadExplore(forceRefresh = true) },
                    onOpenRemotePlaylist = onOpenRemotePlaylist,
                    onPlayQueue = onPlayQueue,
                    onToggleLike = onToggleLike,
                    onMoreTrack = { optionsSheetTarget = it }
                )
            }

            is SearchUiState.Loading -> {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = Ivory)
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = "Searching YouTube Music...",
                            color = SoftGrey,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            }

            is SearchUiState.Error -> {
                ErrorRetryPanel(
                    message = state.message,
                    isOffline = state.offline,
                    onRetry = { viewModel.runSearch() }
                )
            }

            is SearchUiState.Success -> {
                if (state.items.isEmpty() && state.artists.isEmpty() && state.playlists.isEmpty()) {
                    EmptyState(title = "No results", detail = "Try a different spelling or artist name.")
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(bottom = bottomOverlayPadding + 24.dp)
                    ) {
                        if (state.artists.isNotEmpty()) {
                            item {
                                Text(
                                    text = "Artists",
                                    color = Ivory,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                                )
                                LazyRow(
                                    contentPadding = PaddingValues(horizontal = 20.dp),
                                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                                ) {
                                    items(state.artists, key = { it.browseId }) { artist ->
                                        SearchArtistBubble(artist) {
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
                                Spacer(Modifier.height(10.dp))
                            }
                        }

                        if (state.playlists.isNotEmpty()) {
                            item {
                                Text(
                                    text = "Playlists & Mixes",
                                    color = Ivory,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                                )
                                LazyRow(
                                    contentPadding = PaddingValues(horizontal = 20.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    items(state.playlists, key = { it.playlistId }) { pl ->
                                        ExplorePlaylistCard(pl) {
                                            onOpenRemotePlaylist(pl.browseId, pl.title, pl.thumbnailUrl)
                                        }
                                    }
                                }
                                Spacer(Modifier.height(10.dp))
                            }
                        }

                        if (state.items.isNotEmpty()) {
                            item {
                                Text(
                                    text = "Songs",
                                    color = Ivory,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                                )
                            }
                            items(state.items, key = { it.url }) { item ->
                                TrackRow(
                                    title = item.title,
                                    subtitle = item.uploader,
                                    artworkUrl = item.thumbnailUrl,
                                    onClick = { onItemClick(item) },
                                    onMoreClick = { optionsSheetTarget = item },
                                    isLiked = item.url in likedUrls,
                                    onLikeClick = if (!isGuest) ({ onToggleLike(item) }) else null
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    optionsSheetTarget?.let { target ->
        SongOptionsBottomSheet(
            item = target,
            isGuest = isGuest,
            onDismiss = { optionsSheetTarget = null },
            onPlayNext = onPlayNext,
            onAddToQueue = onAddToQueue,
            onAddToPlaylistRequest = onAddToPlaylistRequest
        )
    }
}

@Composable
private fun DetectedLinkActionCard(
    link: YtLinkTarget,
    isResolving: Boolean,
    onClick: () -> Unit
) {
    val (title, subtitle, icon) = when (link) {
        is YtLinkTarget.Track -> Triple(
            "Play YouTube Song in Harmix",
            "Video ID: ${link.videoId}",
            Icons.Filled.PlayArrow
        )
        is YtLinkTarget.Playlist -> Triple(
            "Open YouTube Playlist in Harmix",
            "Browse & stream tracks directly",
            Icons.Filled.LibraryMusic
        )
        is YtLinkTarget.Artist -> Triple(
            "Open Artist Channel in Harmix",
            "View top songs & subscribe",
            Icons.Filled.Person
        )
    }
    val shape = RoundedCornerShape(20.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .clip(shape)
            .background(GlassCardBrush)
            .border(BorderStroke(1.dp, Ivory.copy(alpha = 0.35f)), shape)
            .clickable(enabled = !isResolving, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .testTag("search_detected_link_card"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(Ivory),
            contentAlignment = Alignment.Center
        ) {
            if (isResolving) {
                CircularProgressIndicator(
                    color = PureBlack,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(18.dp)
                )
            } else {
                Icon(icon, contentDescription = null, tint = PureBlack, modifier = Modifier.size(20.dp))
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = Ivory,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                color = SoftGrey,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun SearchSuggestionRow(
    item: SearchSuggestionItem,
    onSelect: () -> Unit,
    onFill: () -> Unit,
    onRemove: (() -> Unit)?
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onSelect)
            .padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = if (item.isHistory) Icons.Filled.History else Icons.Filled.Search,
            contentDescription = null,
            tint = if (item.isHistory) Ivory else SoftGrey,
            modifier = Modifier.size(18.dp)
        )
        Spacer(Modifier.width(12.dp))
        Text(
            text = item.query,
            color = Bone,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (onRemove != null) {
            IconButton(
                onClick = onRemove,
                modifier = Modifier.size(34.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "Remove from history",
                    tint = SoftGrey,
                    modifier = Modifier.size(16.dp)
                )
            }
        } else {
            IconButton(
                onClick = onFill,
                modifier = Modifier.size(34.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.NorthWest,
                    contentDescription = "Insert suggestion",
                    tint = SoftGrey,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@Composable
private fun ExploreUnderSearchContent(
    exploreState: ExploreUiState,
    searchHistory: List<String>,
    isGuest: Boolean,
    likedUrls: Set<String>,
    bottomPadding: Dp,
    onSelectHistory: (String) -> Unit,
    onRemoveHistory: (String) -> Unit,
    onClearHistory: () -> Unit,
    onSelectMood: (ExploreMoodCard) -> Unit,
    onRefreshExplore: () -> Unit,
    onOpenRemotePlaylist: (browseId: String, title: String, thumb: String?) -> Unit,
    onPlayQueue: (List<StreamItem>, Int) -> Unit,
    onToggleLike: (StreamItem) -> Unit,
    onMoreTrack: (StreamItem) -> Unit
) {
    val feed = exploreState.feed
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = bottomPadding)
    ) {
        // Compact recent searches strip above Explore (if any exist)
        if (searchHistory.isNotEmpty()) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Recent searches",
                        color = SoftGrey,
                        style = MaterialTheme.typography.labelLarge
                    )
                    Text(
                        text = "Clear",
                        color = SunsetGold,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable(onClick = onClearHistory)
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(searchHistory.take(8), key = { it }) { term ->
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(GlassFill)
                                .border(BorderStroke(1.dp, GlassSpecularBorder), CircleShape)
                                .clickable { onSelectHistory(term) }
                                .padding(start = 12.dp, end = 6.dp, top = 7.dp, bottom = 7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Filled.History,
                                contentDescription = null,
                                tint = SoftGrey,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = term,
                                color = Bone,
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1
                            )
                            Spacer(Modifier.width(4.dp))
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "Remove $term",
                                tint = SoftGrey,
                                modifier = Modifier
                                    .size(16.dp)
                                    .clip(CircleShape)
                                    .clickable { onRemoveHistory(term) }
                                    .padding(1.dp)
                            )
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
        }

        // Main "Explore" section heading
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "Explore",
                        color = Ivory,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Black
                    )
                    Text(
                        text = "Moods, new drops & curated mixes",
                        color = SoftGrey,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(GlassCardBrush)
                        .border(BorderStroke(1.dp, GlassSpecularBorder), CircleShape)
                        .clickable(enabled = !exploreState.isLoading, onClick = onRefreshExplore)
                        .testTag("explore_refresh_button"),
                    contentAlignment = Alignment.Center
                ) {
                    if (exploreState.isLoading) {
                        CircularProgressIndicator(
                            color = Ivory,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(16.dp)
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = "Refresh Explore",
                            tint = Ivory,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }

        // 2-column Moods & Genres card grid (chunked inside LazyColumn for smooth single scroll)
        val moodRows = feed.moodCards.chunked(2)
        items(moodRows, key = { row -> row.joinToString("_") { it.id } }) { pair ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                pair.forEach { mood ->
                    ExploreMoodTile(
                        card = mood,
                        modifier = Modifier.weight(1f),
                        onClick = { onSelectMood(mood) }
                    )
                }
                if (pair.size == 1) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }

        // Featured Mixes & Playlists horizontal carousel
        if (feed.featuredPlaylists.isNotEmpty()) {
            item {
                Spacer(Modifier.height(16.dp))
                Text(
                    text = "Featured Mixes & Playlists",
                    color = Ivory,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                )
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    items(feed.featuredPlaylists, key = { it.playlistId }) { pl ->
                        ExplorePlaylistCard(pl) {
                            onOpenRemotePlaylist(pl.browseId, pl.title, pl.thumbnailUrl)
                        }
                    }
                }
            }
        }

        // Fresh Releases horizontal track shelf
        if (feed.newReleases.isNotEmpty()) {
            item {
                Spacer(Modifier.height(18.dp))
                Text(
                    text = "Fresh Releases",
                    color = Ivory,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                )
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(feed.newReleases, key = { "rel_${it.url}" }) { track ->
                        ExploreReleaseCard(track) {
                            val idx = feed.newReleases.indexOf(track).coerceAtLeast(0)
                            onPlayQueue(feed.newReleases, idx)
                        }
                    }
                }
            }
        }

        // Top Picks vertical shelf
        if (feed.topTracks.isNotEmpty()) {
            item {
                Spacer(Modifier.height(18.dp))
                Text(
                    text = "Charts & Top Picks",
                    color = Ivory,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                )
            }
            items(feed.topTracks, key = { "top_${it.url}" }) { track ->
                TrackRow(
                    title = track.title,
                    subtitle = track.uploader,
                    artworkUrl = track.thumbnailUrl,
                    onClick = {
                        val idx = feed.topTracks.indexOf(track).coerceAtLeast(0)
                        onPlayQueue(feed.topTracks, idx)
                    },
                    onMoreClick = { onMoreTrack(track) },
                    isLiked = track.url in likedUrls,
                    onLikeClick = if (!isGuest) ({ onToggleLike(track) }) else null
                )
            }
        } else if (!exploreState.error.isNullOrBlank()) {
            item {
                Spacer(Modifier.height(16.dp))
                EmptyState(
                    title = "Explore unavailable",
                    detail = exploreState.error.orEmpty()
                )
            }
        }
    }
}

@Composable
private fun ExploreMoodTile(
    card: ExploreMoodCard,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val palette = moodAccentGradient(card.accentIndex)
    val shape = RoundedCornerShape(18.dp)
    Box(
        modifier = modifier
            .height(78.dp)
            .clip(shape)
            .background(Brush.linearGradient(palette))
            .border(BorderStroke(1.dp, GlassSpecularBorder), shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .testTag("explore_mood_${card.id}"),
        contentAlignment = Alignment.CenterStart
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = card.title,
                color = Ivory,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = card.subtitle,
                color = Bone.copy(alpha = 0.78f),
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun ExplorePlaylistCard(
    card: YtMusicPlaylistCard,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier = Modifier
            .width(146.dp)
            .clip(shape)
            .background(GlassCardBrush)
            .border(BorderStroke(1.dp, GlassSpecularBorder), shape)
            .clickable(onClick = onClick)
            .padding(10.dp)
            .testTag("explore_playlist_${card.playlistId}")
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(126.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(
                    Brush.verticalGradient(
                        listOf(Ivory.copy(alpha = 0.18f), Charcoal.copy(alpha = 0.85f), PureBlack)
                    )
                ),
            contentAlignment = Alignment.Center
        ) {
            if (!card.thumbnailUrl.isNullOrBlank()) {
                Artwork(
                    url = card.thumbnailUrl,
                    contentDescription = card.title,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    imageVector = Icons.Filled.LibraryMusic,
                    contentDescription = card.title,
                    tint = Ivory,
                    modifier = Modifier.size(34.dp)
                )
            }
        }
        Text(
            text = card.title,
            color = Ivory,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 8.dp)
        )
        Text(
            text = card.subtitle.ifBlank { "Playlist" },
            color = SoftGrey,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun ExploreReleaseCard(
    track: StreamItem,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier = Modifier
            .width(136.dp)
            .clip(shape)
            .background(GlassCardBrush)
            .border(BorderStroke(1.dp, GlassSpecularBorder), shape)
            .clickable(onClick = onClick)
            .padding(9.dp)
            .testTag("explore_release_${track.url.hashCode()}")
    ) {
        Artwork(
            url = track.thumbnailUrl,
            contentDescription = track.title,
            shape = RoundedCornerShape(13.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(118.dp)
        )
        Text(
            text = track.title,
            color = Ivory,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 8.dp)
        )
        Text(
            text = track.uploader.ifBlank { "Single" },
            color = SoftGrey,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun SearchArtistBubble(
    artist: ArtistSearchHit,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .width(84.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp)
            .testTag("search_artist_${artist.browseId}"),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Artwork(
            url = artist.avatarUrl,
            contentDescription = artist.name,
            shape = CircleShape,
            modifier = Modifier
                .size(68.dp)
                .border(BorderStroke(1.dp, GlassSpecularBorder), CircleShape)
        )
        Text(
            text = artist.name,
            color = Ivory,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 6.dp)
        )
    }
}

private fun moodAccentGradient(index: Int): List<Color> = when (index % 10) {
    0 -> listOf(Color(0xFF7B2B3F), Color(0xFF26121A)) // Ruby Crimson
    1 -> listOf(Color(0xFF1F5E5B), Color(0xFF102424)) // Deep Emerald Teal
    2 -> listOf(Color(0xFF7C4D1E), Color(0xFF24180D)) // Warm Amber Gold
    3 -> listOf(Color(0xFF3E3473), Color(0xFF171329)) // Royal Indigo
    4 -> listOf(Color(0xFF214E7A), Color(0xFF0E1D2D)) // Ocean Cobalt
    5 -> listOf(Color(0xFF2E5B45), Color(0xFF12231B)) // Sage Pine
    6 -> listOf(Color(0xFF4E2A63), Color(0xFF1A1024)) // Midnight Plum
    7 -> listOf(Color(0xFF833827), Color(0xFF27130F)) // Ember Terracotta
    8 -> listOf(Color(0xFF2B4A62), Color(0xFF111C25)) // Slate Steel
    else -> listOf(Color(0xFF6B5326), Color(0xFF211A0E)) // Burnished Ochre
}
