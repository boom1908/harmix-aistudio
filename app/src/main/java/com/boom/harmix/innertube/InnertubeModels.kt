package com.boom.harmix.innertube

import android.net.Uri
import com.boom.harmix.extractor.StreamItem

data class ArtistRef(
    val name: String,
    val browseId: String? = null
)

data class ArtistSearchHit(
    val browseId: String,
    val name: String,
    val avatarUrl: String? = null,
    val subtitle: String = ""
)

data class ArtistPageData(
    val browseId: String,
    val name: String,
    val avatarUrl: String? = null,
    val subscribers: String? = null,
    val isSubscribed: Boolean = false,
    val topSongs: List<StreamItem> = emptyList(),
    val moreSongsBrowseId: String? = null
)

data class YtMusicPlaylistCard(
    val browseId: String,
    val playlistId: String,
    val title: String,
    val subtitle: String = "",
    val thumbnailUrl: String? = null,
    val isEditable: Boolean = false
)

data class PagedTracks(
    val tracks: List<StreamItem>,
    val continuation: String? = null,
    val setVideoIds: Map<String, String> = emptyMap()
)

data class YtMusicAccountProfile(
    val name: String,
    val handle: String? = null,
    val email: String? = null,
    val avatarUrl: String? = null
)

data class YtMusicHomeData(
    val quickPicks: List<StreamItem> = emptyList(),
    val mixPlaylists: List<YtMusicPlaylistCard> = emptyList(),
    val artists: List<ArtistSearchHit> = emptyList()
)

data class SearchSuggestionItem(
    val query: String,
    val isHistory: Boolean = false,
    val feedbackToken: String? = null
)

data class ExploreMoodCard(
    val id: String,
    val title: String,
    val subtitle: String,
    val query: String,
    val accentIndex: Int = 0,
    val browseId: String? = null,
    val params: String? = null,
    val playlistBrowseId: String? = null
)

data class ExploreFeedData(
    val moodCards: List<ExploreMoodCard> = emptyList(),
    val featuredPlaylists: List<YtMusicPlaylistCard> = emptyList(),
    val newReleases: List<StreamItem> = emptyList(),
    val topTracks: List<StreamItem> = emptyList(),
    val cachedAtMs: Long = 0L
)

data class RemotePlaylistPage(
    val browseId: String,
    val title: String,
    val thumbnailUrl: String? = null,
    val tracks: List<StreamItem> = emptyList(),
    val continuation: String? = null,
    val setVideoIds: Map<String, String> = emptyMap(),
    val isEditable: Boolean = false,
    val fromCache: Boolean = false,
    val cachedAtMs: Long = 0L
)

sealed class YtLinkTarget {
    data class Track(val videoId: String, val playlistId: String? = null) : YtLinkTarget()
    data class Playlist(val playlistId: String) : YtLinkTarget()
    data class Artist(val channelId: String) : YtLinkTarget()
}

/**
 * Parses pasted YouTube or YouTube Music URLs (tracks, playlists, channels/artists)
 * so pasting any link in the Search bar opens it directly inside Harmix.
 */
fun parseYouTubeLink(rawInput: String): YtLinkTarget? {
    val text = rawInput.trim()
    if (text.isBlank()) return null

    // Extract first URL token if the user pasted a share snippet like "Check this out https://..."
    val urlCandidate = Regex("""https?://\S+""", RegexOption.IGNORE_CASE).find(text)?.value
        ?: if (text.contains("youtube.com", ignoreCase = true) || text.contains("youtu.be/", ignoreCase = true)) {
            if (text.startsWith("http", ignoreCase = true)) text else "https://$text"
        } else {
            return null
        }

    val uri = runCatching { Uri.parse(urlCandidate) }.getOrNull() ?: return null
    val host = uri.host?.lowercase().orEmpty()
    val isYoutubeHost = host == "youtu.be" ||
        host.endsWith(".youtu.be") ||
        host == "youtube.com" ||
        host.endsWith(".youtube.com")
    if (!isYoutubeHost) return null

    val segments = uri.pathSegments.orEmpty()
    val listParam = uri.getQueryParameter("list")?.trim()?.takeIf { it.length >= 2 }
    val videoParam = uri.getQueryParameter("v")?.trim()?.takeIf { it.length >= 8 }

    // 1. Short link: https://youtu.be/<videoId>
    if (host.contains("youtu.be")) {
        val vid = segments.firstOrNull()?.takeIf { it.length >= 8 }
        if (vid != null) return YtLinkTarget.Track(videoId = vid, playlistId = listParam)
    }

    // 2. Explicit playlist URL: /playlist?list=...
    if (segments.firstOrNull().equals("playlist", ignoreCase = true) && listParam != null) {
        return YtLinkTarget.Playlist(listParam)
    }

    // 3. Watch URL: /watch?v=... (with optional list)
    if (videoParam != null) {
        return YtLinkTarget.Track(videoId = videoParam, playlistId = listParam)
    }

    // 4. Shorts / live / embed URL: /shorts/<id>
    if (segments.size >= 2 && segments[0].lowercase() in setOf("shorts", "live", "embed")) {
        val vid = segments[1].takeIf { it.length >= 8 }
        if (vid != null) return YtLinkTarget.Track(videoId = vid, playlistId = listParam)
    }

    // 5. Channel / Artist URL: /channel/UC...
    if (segments.size >= 2 && segments[0].equals("channel", ignoreCase = true)) {
        val cid = segments[1].takeIf { it.startsWith("UC") && it.length >= 10 }
        if (cid != null) return YtLinkTarget.Artist(cid)
    }

    // 6. Browse URL with playlist param
    if (listParam != null) {
        return YtLinkTarget.Playlist(listParam)
    }

    return null
}

enum class InnertubeSearchFilter(val params: String?) {
    ALL(null),
    SONGS("EgWKAQIIAWoMEAMQBBAJEAoQBRAV"),
    ARTISTS("EgWKAQIgAWoMEAMQBBAJEAoQBRAV"),
    PLAYLISTS("EgeKAQQoAEABagwQAxAEEAkQChAFEBU%3D")
}

/**
 * Normalizes an artist name for strict exact-match checks so that searching
 * for "ARJN" never falsely matches "Arjan Dhillon" or "Arjun".
 */
fun normalizeArtistName(raw: String): String =
    raw.lowercase()
        .replace(Regex("""\s*-\s*topic$"""), "")
        .replace(Regex("""[^\p{L}\p{N}]"""), "")
        .trim()

fun isExactArtistMatch(candidate: String, requested: String): Boolean {
    val a = normalizeArtistName(candidate)
    val b = normalizeArtistName(requested)
    return a.isNotEmpty() && a == b
}

fun extractVideoIdFromUrl(url: String): String? {
    val queryIdx = url.indexOf("v=")
    if (queryIdx >= 0) {
        val after = url.substring(queryIdx + 2)
        val end = after.indexOf('&').let { if (it < 0) after.length else it }
        return after.substring(0, end).takeIf { it.length >= 8 }
    }
    if (url.contains("youtu.be/")) {
        return url.substringAfter("youtu.be/").substringBefore("?").takeIf { it.length >= 8 }
    }
    return null
}

fun canonicalYouTubeUrl(url: String): String {
    val videoId = extractVideoIdFromUrl(url)
    return if (videoId != null) "https://www.youtube.com/watch?v=$videoId" else url.trim()
}

fun isUrlLiked(url: String, likedUrls: Set<String>): Boolean {
    if (url in likedUrls) return true
    val canonical = canonicalYouTubeUrl(url)
    return canonical != url && canonical in likedUrls
}

/**
 * Upgrades Google/YouTube thumbnail URLs (`lh3.googleusercontent.com` / `yt3.googleusercontent.com`)
 * to crisp square resolution suitable for hero artwork and circular avatars.
 */
fun upgradeThumbnailUrl(raw: String?, sizePx: Int = 544): String? {
    val url = raw?.trim()?.takeIf { it.isNotBlank() } ?: return null
    val normalized = if (url.startsWith("//")) "https:$url" else url
    return when {
        normalized.contains("googleusercontent.com") -> {
            normalized.replace(Regex("""=w\d+-h\d+[^&]*"""), "=w$sizePx-h$sizePx-l90-rj")
                .replace(Regex("""=s\d+[^&]*"""), "=s$sizePx-c-k-c0x00ffffff-no-rj")
        }
        else -> normalized
    }
}
