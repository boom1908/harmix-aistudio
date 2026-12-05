package com.boom.harmix.innertube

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
    val topSongs: List<StreamItem> = emptyList(),
    val moreSongsBrowseId: String? = null
)

data class YtMusicPlaylistCard(
    val browseId: String,
    val playlistId: String,
    val title: String,
    val subtitle: String = "",
    val thumbnailUrl: String? = null
)

data class PagedTracks(
    val tracks: List<StreamItem>,
    val continuation: String? = null
)

data class YtMusicAccountProfile(
    val name: String,
    val handle: String? = null,
    val avatarUrl: String? = null
)

data class YtMusicHomeData(
    val quickPicks: List<StreamItem> = emptyList(),
    val mixPlaylists: List<YtMusicPlaylistCard> = emptyList(),
    val artists: List<ArtistSearchHit> = emptyList()
)

data class ExploreMoodCard(
    val id: String,
    val title: String,
    val subtitle: String,
    val query: String,
    val accentIndex: Int = 0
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
    val fromCache: Boolean = false,
    val cachedAtMs: Long = 0L
)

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
