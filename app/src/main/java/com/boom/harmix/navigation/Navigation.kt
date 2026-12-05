package com.boom.harmix.navigation

import android.net.Uri
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.boom.harmix.extractor.StreamItem
import com.boom.harmix.ui.screens.AccountScreen
import com.boom.harmix.ui.screens.ArtistTopTracksScreen
import com.boom.harmix.ui.screens.GuestLockedScreen
import com.boom.harmix.ui.screens.HomeScreen
import com.boom.harmix.ui.screens.LibraryScreen
import com.boom.harmix.ui.screens.ListeningHistoryScreen
import com.boom.harmix.ui.screens.PlaylistDetailScreen
import com.boom.harmix.ui.screens.SearchScreen
import com.boom.harmix.ui.screens.SettingsScreen
import com.boom.harmix.ui.screens.YtMusicLoginScreen
import com.boom.harmix.ui.viewmodel.AccountViewModel

sealed class HarmixDestination(val route: String, val label: String, val icon: ImageVector) {
    data object Home : HarmixDestination("home", "Home", Icons.Filled.Home)
    data object Search : HarmixDestination("search", "Search", Icons.Filled.Search)
    data object Library : HarmixDestination("library", "Library", Icons.Filled.List)
    data object Account : HarmixDestination("account", "Account", Icons.Filled.AccountCircle)
}

@Suppress("UNUSED_PARAMETER")
fun bottomNavItemsFor(isGuest: Boolean): List<HarmixDestination> =
    if (isGuest) {
        listOf(HarmixDestination.Home, HarmixDestination.Search, HarmixDestination.Account)
    } else {
        listOf(
            HarmixDestination.Home,
            HarmixDestination.Search,
            HarmixDestination.Library,
            HarmixDestination.Account
        )
    }

@Composable
fun HarmixNavHost(
    navController: NavHostController,
    playTrack: (StreamItem) -> Unit,
    onPlayQueue: (List<StreamItem>, Int) -> Unit,
    isGuest: Boolean,
    username: String?,
    onSignIn: () -> Unit,
    onSignOut: () -> Unit,
    onPlayNext: (StreamItem) -> Unit,
    onAddToQueue: (StreamItem) -> Unit,
    onAddToPlaylistRequest: (StreamItem) -> Unit,
    likedUrls: Set<String>,
    onToggleLike: (StreamItem) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenListeningHistory: () -> Unit,
    onOpenYtMusicLogin: () -> Unit = {},
    metadataRepository: com.boom.harmix.metadata.MetadataRepository? = null,
    modifier: Modifier = Modifier
) {
    NavHost(
        navController = navController,
        startDestination = HarmixDestination.Home.route,
        enterTransition = { fadeIn(animationSpec = tween(220)) },
        exitTransition = { fadeOut(animationSpec = tween(180)) },
        popEnterTransition = { fadeIn(animationSpec = tween(220)) },
        popExitTransition = { fadeOut(animationSpec = tween(180)) },
        modifier = modifier
    ) {
        composable(HarmixDestination.Home.route) {
            HomeScreen(
                isGuest = isGuest,
                username = username,
                onItemClick = playTrack,
                onPlayQueue = onPlayQueue,
                onPlayNext = onPlayNext,
                onAddToQueue = onAddToQueue,
                onAddToPlaylistRequest = onAddToPlaylistRequest,
                likedUrls = likedUrls,
                onToggleLike = onToggleLike,
                onOpenPlaylist = { playlistId ->
                    if (playlistId > 0) navController.navigate("playlist/$playlistId")
                    else navController.navigate(HarmixDestination.Library.route)
                },
                onOpenArtist = { artist ->
                    val route = buildString {
                        append("artist?name=${Uri.encode(artist.name)}")
                        if (!artist.browseId.isNullOrBlank()) {
                            append("&browseId=${Uri.encode(artist.browseId)}")
                        }
                        if (!artist.seedVideoId.isNullOrBlank()) {
                            append("&seedVideoId=${Uri.encode(artist.seedVideoId)}")
                        }
                        if (!artist.avatarUrl.isNullOrBlank()) {
                            append("&avatarUrl=${Uri.encode(artist.avatarUrl)}")
                        }
                    }
                    navController.navigate(route)
                }
            )
        }
        composable(HarmixDestination.Search.route) {
            SearchScreen(
                isGuest = isGuest,
                onItemClick = playTrack,
                onPlayQueue = onPlayQueue,
                onPlayNext = onPlayNext,
                onAddToQueue = onAddToQueue,
                onAddToPlaylistRequest = onAddToPlaylistRequest,
                likedUrls = likedUrls,
                onToggleLike = onToggleLike,
                onOpenArtist = { artist ->
                    val route = buildString {
                        append("artist?name=${Uri.encode(artist.name)}")
                        if (!artist.browseId.isNullOrBlank()) {
                            append("&browseId=${Uri.encode(artist.browseId)}")
                        }
                        if (!artist.seedVideoId.isNullOrBlank()) {
                            append("&seedVideoId=${Uri.encode(artist.seedVideoId)}")
                        }
                        if (!artist.avatarUrl.isNullOrBlank()) {
                            append("&avatarUrl=${Uri.encode(artist.avatarUrl)}")
                        }
                    }
                    navController.navigate(route)
                },
                onOpenRemotePlaylist = { browseId, title, thumb ->
                    val route = buildString {
                        append("ytplaylist?browseId=${Uri.encode(browseId)}&title=${Uri.encode(title)}")
                        if (!thumb.isNullOrBlank()) append("&thumb=${Uri.encode(thumb)}")
                    }
                    navController.navigate(route)
                }
            )
        }
        composable(HarmixDestination.Library.route) {
            if (isGuest) GuestLockedScreen()
            else {
                LibraryScreen(
                    onPlayQueue = onPlayQueue,
                    onOpenPlaylist = { playlistId -> navController.navigate("playlist/$playlistId") },
                    onOpenRemotePlaylist = { browseId, title, thumb ->
                        val route = buildString {
                            append("ytplaylist?browseId=${Uri.encode(browseId)}&title=${Uri.encode(title)}")
                            if (!thumb.isNullOrBlank()) append("&thumb=${Uri.encode(thumb)}")
                        }
                        navController.navigate(route)
                    },
                    onOpenYtMusicLogin = onOpenYtMusicLogin
                )
            }
        }
        composable(
            route = "ytplaylist?browseId={browseId}&title={title}&thumb={thumb}",
            arguments = listOf(
                navArgument("browseId") { type = NavType.StringType; defaultValue = "" },
                navArgument("title") { type = NavType.StringType; defaultValue = "" },
                navArgument("thumb") { type = NavType.StringType; nullable = true; defaultValue = null }
            )
        ) { backStackEntry ->
            val args = backStackEntry.arguments
            val browseId = args?.getString("browseId").orEmpty()
            val title = args?.getString("title").orEmpty()
            val thumb = args?.getString("thumb")?.takeIf { it.isNotBlank() }

            com.boom.harmix.ui.screens.RemotePlaylistScreen(
                browseId = browseId,
                initialTitle = title,
                initialThumb = thumb,
                isGuest = isGuest,
                likedUrls = likedUrls,
                onToggleLike = onToggleLike,
                onBack = { navController.popBackStack() },
                onPlayQueue = onPlayQueue,
                onPlayNext = onPlayNext,
                onAddToQueue = onAddToQueue,
                onAddToPlaylistRequest = onAddToPlaylistRequest
            )
        }
        composable(
            route = "playlist/{playlistId}",
            arguments = listOf(navArgument("playlistId") { type = NavType.StringType })
        ) {
            if (isGuest) GuestLockedScreen()
            else {
                PlaylistDetailScreen(
                    onBack = { navController.popBackStack() },
                    onPlayQueue = onPlayQueue,
                    onAddToQueue = onAddToQueue
                )
            }
        }
        composable(
            route = "artist?name={name}&browseId={browseId}&seedVideoId={seedVideoId}&avatarUrl={avatarUrl}",
            arguments = listOf(
                navArgument("name") { type = NavType.StringType; defaultValue = "" },
                navArgument("browseId") { type = NavType.StringType; nullable = true; defaultValue = null },
                navArgument("seedVideoId") { type = NavType.StringType; nullable = true; defaultValue = null },
                navArgument("avatarUrl") { type = NavType.StringType; nullable = true; defaultValue = null }
            )
        ) { backStackEntry ->
            val args = backStackEntry.arguments
            val name = args?.getString("name").orEmpty()
            val browseId = args?.getString("browseId")?.takeIf { it.isNotBlank() }
            val seedVideoId = args?.getString("seedVideoId")?.takeIf { it.isNotBlank() }
            val avatarUrl = args?.getString("avatarUrl")?.takeIf { it.isNotBlank() }

            ArtistTopTracksScreen(
                artistName = name,
                browseId = browseId,
                seedVideoId = seedVideoId,
                initialAvatarUrl = avatarUrl,
                likedUrls = likedUrls,
                isGuest = isGuest,
                onToggleLike = onToggleLike,
                onBack = { navController.popBackStack() },
                onPlayQueue = onPlayQueue,
                onPlayNext = onPlayNext,
                onAddToQueue = onAddToQueue,
                onAddToPlaylistRequest = onAddToPlaylistRequest
            )
        }
        composable(HarmixDestination.Account.route) {
            AccountScreen(
                onOpenSettings = onOpenSettings,
                onOpenListeningHistory = onOpenListeningHistory,
                onOpenYtMusicLogin = onOpenYtMusicLogin
            )
        }
        composable("ytmusic-login") { backStackEntry ->
            // Scope AccountViewModel to the Account destination backstack entry so sync status
            // updates live on AccountScreen the instant the user confirms YouTube Music login.
            val parentEntry = remember(backStackEntry) {
                runCatching { navController.getBackStackEntry(HarmixDestination.Account.route) }
                    .getOrDefault(backStackEntry)
            }
            val accountViewModel: AccountViewModel = hiltViewModel(parentEntry)
            YtMusicLoginScreen(
                onCaptured = { session ->
                    accountViewModel.onYtMusicSessionCaptured(session)
                    navController.popBackStack()
                },
                onBack = { navController.popBackStack() }
            )
        }
        composable("listening-history") {
            if (isGuest) GuestLockedScreen()
            else {
                ListeningHistoryScreen(
                    onBack = { navController.popBackStack() },
                    onItemClick = playTrack,
                    likedUrls = likedUrls,
                    onToggleLike = onToggleLike
                )
            }
        }
        composable("settings") {
            if (isGuest) GuestLockedScreen()
            else SettingsScreen(onBack = { navController.popBackStack() })
        }
    }
}
