package com.boom.harmix.innertube

import com.boom.harmix.extractor.StreamItem
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Resilient recursive parsers for YouTube Music `WEB_REMIX` InnerTube JSON.
 */
object InnertubeParser {

    fun parseAccountMenu(root: JsonObject): YtMusicAccountProfile? {
        val header = findFirstObject(root, "activeAccountHeaderRenderer") ?: return null
        val name = extractRunsText(header["accountName"])?.takeIf { it.isNotBlank() } ?: return null
        val handle = extractRunsText(header["channelHandle"])?.takeIf { it.isNotBlank() }
        val email = extractRunsText(header["email"])?.takeIf { it.contains("@") }
        val avatar = extractBestThumbnail(header["accountPhoto"])
        return YtMusicAccountProfile(
            name = name,
            handle = handle,
            email = email,
            avatarUrl = upgradeThumbnailUrl(avatar, 256)
        )
    }

    /**
     * Extracts the credited artist channel `browseId` (`UC...`) linked directly on a
     * track's watch-queue entry (`next` endpoint). Because a track's watch entry links
     * the exact channel that released it, this avoids fuzzy name collisions (e.g., ARJN vs Arjan Dhillon).
     */
    fun parseTrackArtistLinks(nextRoot: JsonObject, targetVideoId: String): List<ArtistRef> {
        val renderers = findAllObjects(nextRoot, "playlistPanelVideoRenderer")
        val target = renderers.firstOrNull { renderer ->
            renderer["videoId"]?.jsonPrimitive?.contentOrNull == targetVideoId
        } ?: renderers.firstOrNull() ?: return emptyList()

        val result = mutableListOf<ArtistRef>()
        val bylineRuns = target["longBylineText"]?.jsonObject?.get("runs")?.jsonArray
            ?: target["shortBylineText"]?.jsonObject?.get("runs")?.jsonArray
            ?: return emptyList()

        for (runEl in bylineRuns) {
            val run = runEl as? JsonObject ?: continue
            val text = run["text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (text.isBlank() || text == "•" || text == "," || text == "&" || text.equals("and", true)) {
                continue
            }
            val browseEndpoint = run["navigationEndpoint"]?.jsonObject?.get("browseEndpoint")?.jsonObject
            val browseId = browseEndpoint?.get("browseId")?.jsonPrimitive?.contentOrNull
            val pageType = browseEndpoint?.get("browseEndpointContextSupportedConfigs")
                ?.jsonObject?.get("browseEndpointContextMusicConfig")
                ?.jsonObject?.get("pageType")?.jsonPrimitive?.contentOrNull

            if (browseId != null && (pageType == "MUSIC_PAGE_TYPE_ARTIST" || browseId.startsWith("UC"))) {
                result.add(ArtistRef(name = text, browseId = browseId))
            }
        }
        return result
    }

    /**
     * Parses artist search results from `search(query, ARTISTS)`.
     */
    fun parseArtistSearch(root: JsonObject): List<ArtistSearchHit> {
        val items = findAllObjects(root, "musicResponsiveListItemRenderer")
        val hits = mutableListOf<ArtistSearchHit>()
        val seen = HashSet<String>()

        for (item in items) {
            val browseEndpoint = item["navigationEndpoint"]?.jsonObject?.get("browseEndpoint")?.jsonObject
                ?: continue
            val browseId = browseEndpoint["browseId"]?.jsonPrimitive?.contentOrNull ?: continue
            val pageType = browseEndpoint["browseEndpointContextSupportedConfigs"]
                ?.jsonObject?.get("browseEndpointContextMusicConfig")
                ?.jsonObject?.get("pageType")?.jsonPrimitive?.contentOrNull

            if (pageType != "MUSIC_PAGE_TYPE_ARTIST" && !browseId.startsWith("UC")) continue
            if (!seen.add(browseId)) continue

            val flexCols = item["flexColumns"]?.jsonArray ?: continue
            val title = flexCols.getOrNull(0)?.jsonObject
                ?.get("musicResponsiveListItemFlexColumnRenderer")?.jsonObject
                ?.get("text")?.let(::extractRunsText)?.trim().orEmpty()
            if (title.isBlank()) continue

            val subtitle = flexCols.getOrNull(1)?.jsonObject
                ?.get("musicResponsiveListItemFlexColumnRenderer")?.jsonObject
                ?.get("text")?.let(::extractRunsText)?.trim().orEmpty()

            val avatar = extractBestThumbnail(item["thumbnail"])
            hits.add(
                ArtistSearchHit(
                    browseId = browseId,
                    name = title,
                    avatarUrl = upgradeThumbnailUrl(avatar, 512),
                    subtitle = subtitle
                )
            )
        }
        return hits
    }

    /**
     * Parses a real YouTube Music artist channel page (`browse("UC...")`).
     * Extracts the artist's real portrait/avatar, subscriber count, top songs,
     * and the `moreSongsBrowseId` playlist ID (`VLOLAK...` / `VL...`) for fetching
     * the artist's full Top Songs list.
     */
    fun parseArtistPage(browseId: String, root: JsonObject): ArtistPageData {
        val header = findFirstObject(root, "musicImmersiveHeaderRenderer")
            ?: findFirstObject(root, "musicVisualHeaderRenderer")
            ?: findFirstObject(root, "musicHeaderRenderer")

        val name = header?.get("title")?.let(::extractRunsText)?.takeIf { it.isNotBlank() } ?: "Artist"
        val avatar = upgradeThumbnailUrl(
            extractBestThumbnail(header?.get("thumbnail"))
                ?: extractBestThumbnail(header?.get("foregroundThumbnail")),
            sizePx = 544
        )
        val subRenderer = header?.get("subscriptionButton")
            ?.jsonObject?.get("subscribeButtonRenderer")?.jsonObject
        val subscribers = subRenderer?.get("subscriberCountText")?.let(::extractRunsText)
            ?: subRenderer?.get("shortSubscriberCountText")?.let(::extractRunsText)
        val isSubscribed = subRenderer?.get("subscribed")?.jsonPrimitive?.contentOrNull == "true"

        var moreSongsBrowseId: String? = null
        val topSongs = mutableListOf<StreamItem>()

        val shelves = findAllObjects(root, "musicShelfRenderer")
        for (shelf in shelves) {
            val shelfTitle = extractRunsText(shelf["title"])?.lowercase().orEmpty()
            val isSongsShelf = shelfTitle.contains("song") || topSongs.isEmpty()
            if (!isSongsShelf) continue

            val bottomEndpoint = shelf["bottomEndpoint"]?.jsonObject?.get("browseEndpoint")?.jsonObject
                ?: shelf["title"]?.jsonObject?.get("runs")?.jsonArray?.firstOrNull()?.jsonObject
                    ?.get("navigationEndpoint")?.jsonObject?.get("browseEndpoint")?.jsonObject
            val moreId = bottomEndpoint?.get("browseId")?.jsonPrimitive?.contentOrNull
            if (!moreId.isNullOrBlank() && moreSongsBrowseId == null) {
                moreSongsBrowseId = moreId
            }

            val contents = shelf["contents"]?.jsonArray ?: continue
            for (el in contents) {
                val renderer = (el as? JsonObject)?.get("musicResponsiveListItemRenderer") as? JsonObject
                    ?: continue
                parseResponsiveTrack(renderer, fallbackArtist = name)?.let(topSongs::add)
            }
            if (topSongs.isNotEmpty()) break
        }

        return ArtistPageData(
            browseId = browseId,
            name = name,
            avatarUrl = avatar,
            subscribers = subscribers,
            isSubscribed = isSubscribed,
            topSongs = topSongs.distinctBy { it.url },
            moreSongsBrowseId = moreSongsBrowseId
        )
    }

    /**
     * Parses song search results from `search(query, SONGS/ALL)` with music-first ranking
     * that pushes official audio above slowed/reverb/cover/karaoke uploads.
     */
    fun parseSongSearch(root: JsonObject): List<StreamItem> {
        val raw = mutableListOf<StreamItem>()
        val seen = HashSet<String>()
        for (renderer in findAllObjects(root, "musicResponsiveListItemRenderer")) {
            val item = parseResponsiveTrack(renderer) ?: continue
            if (seen.add(item.url)) {
                raw.add(item)
            }
        }
        return raw.sortedByDescending { scoreSearchTrack(it) }
    }

    private fun scoreSearchTrack(item: StreamItem): Int {
        val title = item.title.lowercase()
        var score = 0
        if (item.uploader.isNotBlank()) score += 10
        if ((item.durationSeconds ?: 0) in 90..540) score += 8
        if (title.contains("slowed") || title.contains("reverb") || title.contains("8d audio")) score -= 25
        if (title.contains("karaoke") || title.contains("instrumental") || title.contains("cover")) score -= 20
        if (title.contains("status") || title.contains("ringtone") || title.contains("#shorts")) score -= 35
        return score
    }

    /**
     * Parses playlist search results from `search(query, PLAYLISTS)`.
     */
    fun parsePlaylistSearch(root: JsonObject): List<YtMusicPlaylistCard> {
        val cards = mutableListOf<YtMusicPlaylistCard>()
        val seen = HashSet<String>()

        for (item in findAllObjects(root, "musicResponsiveListItemRenderer")) {
            val browseId = item["navigationEndpoint"]?.jsonObject
                ?.get("browseEndpoint")?.jsonObject
                ?.get("browseId")?.jsonPrimitive?.contentOrNull
                ?: continue
            if (!browseId.startsWith("VL") && !browseId.startsWith("PL") && !browseId.startsWith("RD")) {
                continue
            }
            val playlistId = browseId.removePrefix("VL")
            if (playlistId == "LM" || playlistId == "SE" || !seen.add(playlistId)) continue

            val flexCols = item["flexColumns"]?.jsonArray ?: continue
            val title = flexCols.getOrNull(0)?.jsonObject
                ?.get("musicResponsiveListItemFlexColumnRenderer")?.jsonObject
                ?.get("text")?.let(::extractRunsText)?.trim().orEmpty()
            if (title.isBlank()) continue

            val subtitle = flexCols.getOrNull(1)?.jsonObject
                ?.get("musicResponsiveListItemFlexColumnRenderer")?.jsonObject
                ?.get("text")?.let(::extractRunsText)?.trim().orEmpty()
            val thumb = upgradeThumbnailUrl(extractBestThumbnail(item["thumbnail"]), 512)

            cards.add(
                YtMusicPlaylistCard(
                    browseId = if (browseId.startsWith("VL")) browseId else "VL$browseId",
                    playlistId = playlistId,
                    title = title,
                    subtitle = subtitle,
                    thumbnailUrl = thumb
                )
            )
        }

        for (card in parseLibraryPlaylists(root)) {
            if (seen.add(card.playlistId)) cards.add(card)
        }
        return cards
    }

    /**
     * Parses YouTube Music's real Moods & Genres hub (`browse("FEmusic_moods_and_genres")`)
     * into clickable category cards backed by `FEmusic_moods_and_genres_category` endpoints.
     */
    fun parseMoodsAndGenres(root: JsonObject): List<ExploreMoodCard> {
        val cards = mutableListOf<ExploreMoodCard>()
        val seen = HashSet<String>()
        val buttons = findAllObjects(root, "musicNavigationButtonRenderer")

        buttons.forEachIndexed { idx, btn ->
            val title = extractRunsText(btn["buttonText"])?.trim().orEmpty()
            if (title.isBlank()) return@forEachIndexed
            val browseEndpoint = btn["clickCommand"]?.jsonObject?.get("browseEndpoint")?.jsonObject
                ?: return@forEachIndexed
            val browseId = browseEndpoint["browseId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: return@forEachIndexed
            val params = browseEndpoint["params"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            val normalized = title.lowercase().replace(Regex("""[^a-z0-9]+"""), "_")
            if (!seen.add(normalized)) return@forEachIndexed

            cards.add(
                ExploreMoodCard(
                    id = "ytm_${normalized}_${idx}",
                    title = title,
                    subtitle = "Curated Playlist",
                    query = "$title playlist",
                    accentIndex = idx % 10,
                    browseId = browseId,
                    params = params
                )
            )
        }
        return cards
    }

    /**
     * Parses curated playlists from a YouTube Music Mood/Genre category page
     * (`browse("FEmusic_moods_and_genres_category", params)`).
     */
    fun parseCategoryPlaylists(root: JsonObject): List<YtMusicPlaylistCard> {
        val cards = mutableListOf<YtMusicPlaylistCard>()
        val seen = HashSet<String>()

        for (item in findAllObjects(root, "musicTwoRowItemRenderer")) {
            val browseId = item["navigationEndpoint"]?.jsonObject
                ?.get("browseEndpoint")?.jsonObject
                ?.get("browseId")?.jsonPrimitive?.contentOrNull
                ?: continue
            if (!browseId.startsWith("VL") && !browseId.startsWith("PL") && !browseId.startsWith("RD")) {
                continue
            }
            val playlistId = browseId.removePrefix("VL")
            if (playlistId == "LM" || playlistId == "SE" || !seen.add(playlistId)) continue
            val title = extractRunsText(item["title"])?.trim().orEmpty()
            if (title.isBlank()) continue
            val subtitle = extractRunsText(item["subtitle"])?.trim().orEmpty()
            val thumb = upgradeThumbnailUrl(
                extractBestThumbnail(item["thumbnailRenderer"]) ?: extractBestThumbnail(item["thumbnail"]),
                512
            )
            cards.add(
                YtMusicPlaylistCard(
                    browseId = if (browseId.startsWith("VL")) browseId else "VL$browseId",
                    playlistId = playlistId,
                    title = title,
                    subtitle = subtitle,
                    thumbnailUrl = thumb
                )
            )
        }

        for (card in parsePlaylistSearch(root)) {
            if (seen.add(card.playlistId)) cards.add(card)
        }
        return cards
    }

    /**
     * Extracts playlist title, artwork, and whether the playlist is user-editable from a browse header.
     */
    fun parsePlaylistHeader(root: JsonObject): Triple<String?, String?, Boolean> {
        val editableHeader = findFirstObject(root, "musicEditablePlaylistDetailHeaderRenderer")
        val header = editableHeader?.get("header")?.jsonObject?.let { h ->
            h["musicResponsiveHeaderRenderer"]?.jsonObject
                ?: h["musicDetailHeaderRenderer"]?.jsonObject
        } ?: findFirstObject(root, "musicResponsiveHeaderRenderer")
            ?: findFirstObject(root, "musicDetailHeaderRenderer")
        val title = header?.get("title")?.let(::extractRunsText)?.trim()?.takeIf { it.isNotBlank() }
        val thumb = upgradeThumbnailUrl(extractBestThumbnail(header?.get("thumbnail")), 544)
        return Triple(title, thumb, editableHeader != null)
    }

    /**
     * Parses a playlist, Liked Music (`VLLM`), History (`FEmusic_history`), or artist Top Songs page,
     * including each track's `setVideoId` so tracks can be removed from owned YT Music playlists.
     *
     * Scopes extraction to the playlist shelf or continuation payload when present so unrelated
     * "Suggested / Related" shelves and outer `sectionListRenderer` continuations are never mixed in.
     */
    fun parsePlaylistTracks(root: JsonObject, fallbackArtist: String = ""): PagedTracks {
        val tracks = mutableListOf<StreamItem>()
        val setVideoIds = LinkedHashMap<String, String>()
        val seen = HashSet<String>()

        // 1. Continuation response (modern `onResponseReceivedActions` -> `appendContinuationItemsAction`)
        val appendActions = (root["onResponseReceivedActions"] as? JsonArray)
            ?.mapNotNull { (it as? JsonObject)?.get("appendContinuationItemsAction") as? JsonObject }
            .orEmpty()
        // 2. Continuation response (classic `continuationContents`)
        val contContents = root["continuationContents"] as? JsonObject
        val playlistContinuation = contContents?.get("musicPlaylistShelfContinuation") as? JsonObject
            ?: contContents?.get("musicShelfContinuation") as? JsonObject
            ?: contContents?.get("sectionListContinuation") as? JsonObject
        // 3. Initial browse response (`musicPlaylistShelfRenderer` holds real playlist items, separate
        //    from outer `sectionListRenderer` "Related / Suggested songs" continuations!)
        val playlistShelf = if (appendActions.isEmpty() && playlistContinuation == null) {
            findFirstObject(root, "musicPlaylistShelfRenderer")
        } else {
            null
        }

        val renderers: List<JsonObject>
        val continuation: String?

        when {
            appendActions.isNotEmpty() -> {
                val collected = mutableListOf<JsonObject>()
                var nextToken: String? = null
                for (action in appendActions) {
                    val items = action["continuationItems"] as? JsonArray ?: continue
                    findAllObjects(items, "musicResponsiveListItemRenderer", collected)
                    extractContinuationItemToken(items)?.let { nextToken = it }
                }
                renderers = collected
                continuation = nextToken
            }

            playlistContinuation != null -> {
                renderers = findAllObjects(playlistContinuation, "musicResponsiveListItemRenderer")
                continuation = extractShelfContinuationToken(playlistContinuation)
            }

            playlistShelf != null -> {
                renderers = findAllObjects(playlistShelf, "musicResponsiveListItemRenderer")
                // Strictly read continuation from inside `musicPlaylistShelfRenderer` ONLY —
                // never fall back to outer `sectionListRenderer.continuations` (which loads
                // 3-4 "Suggested songs" instead of the playlist's remaining tracks!).
                continuation = extractShelfContinuationToken(playlistShelf)
            }

            else -> {
                // Non-playlist pages like FEmusic_history or albums without musicPlaylistShelfRenderer
                renderers = findAllObjects(root, "musicResponsiveListItemRenderer")
                continuation = extractContinuationToken(root)
            }
        }

        for (renderer in renderers) {
            val item = parseResponsiveTrack(renderer, fallbackArtist = fallbackArtist) ?: continue
            val videoId = extractVideoIdFromUrl(item.url)
            if (videoId != null) {
                extractSetVideoId(renderer)?.let { setId -> setVideoIds[videoId] = setId }
            }
            if (seen.add(item.url)) {
                tracks.add(item)
            }
        }

        return PagedTracks(tracks = tracks, continuation = continuation, setVideoIds = setVideoIds)
    }

    /**
     * Inspects a YouTube Music write/mutation response (`like/like`, `like/removelike`, etc.)
     * to detect silent session expiry (`loggedOut == true`) and capture any toast message.
     */
    data class MutationResponseInfo(
        val loggedOut: Boolean,
        val actionCount: Int,
        val toastText: String?
    )

    fun parseMutationResponse(root: JsonObject): MutationResponseInfo {
        val loggedOut = (root["responseContext"] as? JsonObject)
            ?.get("mainAppWebResponseContext")?.let { it as? JsonObject }
            ?.get("loggedOut")?.jsonPrimitive?.contentOrNull?.equals("true", ignoreCase = true)
            ?: false
        val actions = root["actions"] as? JsonArray
        val toast = findFirstObject(root, "notificationTextRenderer")
            ?.let { renderer ->
                extractRunsText(renderer["successResponseText"])
                    ?: extractRunsText(renderer["text"])
            }
            ?: findFirstObject(root, "notificationActionRenderer")
                ?.let { extractRunsText(it["responseText"]) }
        return MutationResponseInfo(
            loggedOut = loggedOut,
            actionCount = actions?.size ?: 0,
            toastText = toast
        )
    }

    /**
     * Parses live autocomplete and synced YT Music search history suggestions from
     * `music/get_search_suggestions`.
     */
    fun parseSearchSuggestions(root: JsonObject): List<SearchSuggestionItem> {
        val out = mutableListOf<SearchSuggestionItem>()
        val seen = HashSet<String>()

        for (hist in findAllObjects(root, "historySuggestionRenderer")) {
            val query = extractRunsText(hist["suggestion"])?.trim()
                ?: hist["navigationEndpoint"]?.jsonObject?.get("searchEndpoint")?.jsonObject
                    ?.get("query")?.jsonPrimitive?.contentOrNull?.trim()
                ?: continue
            if (query.isBlank() || !seen.add(query.lowercase())) continue
            val token = findFirstObject(hist, "feedbackEndpoint")
                ?.get("feedbackToken")?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.isNotBlank() }
            out.add(SearchSuggestionItem(query = query, isHistory = true, feedbackToken = token))
        }

        for (sug in findAllObjects(root, "searchSuggestionRenderer")) {
            val query = extractRunsText(sug["suggestion"])?.trim()
                ?: sug["navigationEndpoint"]?.jsonObject?.get("searchEndpoint")?.jsonObject
                    ?.get("query")?.jsonPrimitive?.contentOrNull?.trim()
                ?: continue
            if (query.isBlank() || !seen.add(query.lowercase())) continue
            out.add(SearchSuggestionItem(query = query, isHistory = false))
        }

        return out
    }

    fun parseTrackFromWatchNext(nextRoot: JsonObject, targetVideoId: String): StreamItem? {
        val queue = parseWatchQueue(nextRoot)
        return queue.firstOrNull { extractVideoIdFromUrl(it.url) == targetVideoId }
            ?: queue.firstOrNull()
    }

    private fun extractSetVideoId(renderer: JsonObject): String? {
        renderer["playlistItemData"]?.jsonObject?.get("playlistSetVideoId")?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.isNotBlank() }?.let { return it }
        // Fallback: read from remove-from-playlist menu action
        val editEndpoints = findAllObjects(renderer, "playlistEditEndpoint")
        for (ep in editEndpoints) {
            val actions = ep["actions"] as? JsonArray ?: continue
            for (act in actions) {
                val obj = act as? JsonObject ?: continue
                val setId = obj["setVideoId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                if (setId != null) return setId
            }
        }
        return null
    }

    /**
     * Parses playlists from `FEmusic_liked_playlists` (both user-created AND saved YT Music playlists).
     */
    fun parseLibraryPlaylists(root: JsonObject): List<YtMusicPlaylistCard> {
        val cards = mutableListOf<YtMusicPlaylistCard>()
        val seen = HashSet<String>()

        val twoRowItems = findAllObjects(root, "musicTwoRowItemRenderer")
        for (item in twoRowItems) {
            val browseId = item["navigationEndpoint"]?.jsonObject
                ?.get("browseEndpoint")?.jsonObject
                ?.get("browseId")?.jsonPrimitive?.contentOrNull
                ?: continue

            if (!browseId.startsWith("VL") && !browseId.startsWith("PL") && !browseId.startsWith("RD")) {
                continue
            }
            val playlistId = browseId.removePrefix("VL")
            // Skip synthetic auto-entries like "LM" (handled separately) or "SE" (Episodes for Later)
            if (playlistId == "LM" || playlistId == "SE") continue
            if (!seen.add(playlistId)) continue

            val title = extractRunsText(item["title"])?.trim().orEmpty()
            if (title.isBlank()) continue
            val subtitle = extractRunsText(item["subtitle"])?.trim().orEmpty()
            val thumb = upgradeThumbnailUrl(extractBestThumbnail(item["thumbnailRenderer"]), 512)

            cards.add(
                YtMusicPlaylistCard(
                    browseId = if (browseId.startsWith("VL")) browseId else "VL$browseId",
                    playlistId = playlistId,
                    title = title,
                    subtitle = subtitle,
                    thumbnailUrl = thumb
                )
            )
        }
        return cards
    }

    /**
     * Parses subscribed / library artists from `FEmusic_library_corpus_artists` or `FEmusic_library_corpus_track_artists`.
     */
    fun parseLibraryArtists(root: JsonObject): List<ArtistSearchHit> {
        val result = mutableListOf<ArtistSearchHit>()
        val seen = HashSet<String>()

        for (item in findAllObjects(root, "musicTwoRowItemRenderer")) {
            val browseId = item["navigationEndpoint"]?.jsonObject
                ?.get("browseEndpoint")?.jsonObject
                ?.get("browseId")?.jsonPrimitive?.contentOrNull
                ?: continue
            if (!browseId.startsWith("UC") && !browseId.startsWith("MPLA")) continue
            val cleanBrowseId = browseId.removePrefix("MPLA")
            if (!cleanBrowseId.startsWith("UC") || !seen.add(cleanBrowseId)) continue
            val title = extractRunsText(item["title"])?.trim().orEmpty()
            if (title.isBlank()) continue
            val thumb = upgradeThumbnailUrl(extractBestThumbnail(item["thumbnailRenderer"]), 512)
            result.add(ArtistSearchHit(browseId = cleanBrowseId, name = title, avatarUrl = thumb))
        }

        // Also support responsive list items (some accounts get list layout)
        for (hit in parseArtistSearch(root)) {
            if (seen.add(hit.browseId)) result.add(hit)
        }
        return result
    }

    /**
     * Parses `FEmusic_home` or `FEmusic_mixed_for_you` for Quick Picks tracks and Mix playlists.
     */
    fun parseHomeFeed(root: JsonObject): YtMusicHomeData {
        val quickPicks = mutableListOf<StreamItem>()
        val seenTrackUrls = HashSet<String>()
        val mixes = mutableListOf<YtMusicPlaylistCard>()
        val seenMixIds = HashSet<String>()

        for (renderer in findAllObjects(root, "musicResponsiveListItemRenderer")) {
            val song = parseResponsiveTrack(renderer) ?: continue
            if (seenTrackUrls.add(song.url)) {
                quickPicks.add(song)
            }
        }

        for (item in findAllObjects(root, "musicTwoRowItemRenderer")) {
            val nav = item["navigationEndpoint"]?.jsonObject ?: continue
            val watchPlaylistId = nav["watchPlaylistEndpoint"]?.jsonObject
                ?.get("playlistId")?.jsonPrimitive?.contentOrNull
            val watchVideoId = nav["watchEndpoint"]?.jsonObject
                ?.get("videoId")?.jsonPrimitive?.contentOrNull
            val watchEndpointPlaylistId = nav["watchEndpoint"]?.jsonObject
                ?.get("playlistId")?.jsonPrimitive?.contentOrNull
            val browseId = nav["browseEndpoint"]?.jsonObject
                ?.get("browseId")?.jsonPrimitive?.contentOrNull

            val title = extractRunsText(item["title"])?.trim().orEmpty()
            val subtitle = extractRunsText(item["subtitle"])?.trim().orEmpty()
            val thumb = upgradeThumbnailUrl(extractBestThumbnail(item["thumbnailRenderer"]), 512)

            if (watchVideoId != null && watchEndpointPlaylistId == null && title.isNotBlank()) {
                val url = "https://www.youtube.com/watch?v=$watchVideoId"
                if (seenTrackUrls.add(url)) {
                    quickPicks.add(
                        StreamItem(
                            title = title,
                            url = url,
                            thumbnailUrl = thumb,
                            uploader = subtitle.substringBefore("•").trim()
                        )
                    )
                }
            } else {
                val plId = watchPlaylistId ?: watchEndpointPlaylistId ?: browseId?.removePrefix("VL")
                if (!plId.isNullOrBlank() && title.isNotBlank() && (plId.startsWith("RD") || plId.startsWith("PL") || plId.startsWith("OLAK"))) {
                    if (seenMixIds.add(plId)) {
                        mixes.add(
                            YtMusicPlaylistCard(
                                browseId = browseId ?: "VL$plId",
                                playlistId = plId,
                                title = title,
                                subtitle = subtitle,
                                thumbnailUrl = thumb
                            )
                        )
                    }
                }
            }
        }

        return YtMusicHomeData(
            quickPicks = quickPicks,
            mixPlaylists = mixes
        )
    }

    /**
     * Parses a watch queue (`nextPlaylist` or `next`) into `StreamItem`s.
     */
    fun parseWatchQueue(nextRoot: JsonObject): List<StreamItem> {
        val tracks = mutableListOf<StreamItem>()
        val seen = HashSet<String>()
        for (renderer in findAllObjects(nextRoot, "playlistPanelVideoRenderer")) {
            val videoId = renderer["videoId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: continue
            val url = "https://www.youtube.com/watch?v=$videoId"
            if (!seen.add(url)) continue
            val title = extractRunsText(renderer["title"])?.trim().orEmpty()
            if (title.isBlank()) continue

            val bylineRuns = renderer["longBylineText"]?.jsonObject?.get("runs")?.jsonArray
                ?: renderer["shortBylineText"]?.jsonObject?.get("runs")?.jsonArray
            val artist = bylineRuns?.firstOrNull()?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull
                ?.trim()
                ?: extractRunsText(renderer["shortBylineText"])?.substringBefore("•")?.trim().orEmpty()

            val lengthText = extractRunsText(renderer["lengthText"])
            val durationSeconds = parseDurationToSeconds(lengthText)
            val thumb = upgradeThumbnailUrl(extractBestThumbnail(renderer["thumbnail"]), 512)

            tracks.add(
                StreamItem(
                    title = title,
                    url = url,
                    thumbnailUrl = thumb,
                    uploader = artist,
                    durationSeconds = durationSeconds
                )
            )
        }
        return tracks
    }

    /**
     * Extracts the Lyrics tab `browseId` (`MPLYt...`) from a `next(videoId)` response.
     */
    fun parseLyricsBrowseId(nextRoot: JsonObject): String? {
        val tabs = findAllObjects(nextRoot, "tabRenderer")
        for (tab in tabs) {
            val browseId = tab["endpoint"]?.jsonObject
                ?.get("browseEndpoint")?.jsonObject
                ?.get("browseId")?.jsonPrimitive?.contentOrNull
                ?: continue
            if (browseId.startsWith("MPLY")) return browseId
        }
        return null
    }

    /**
     * Extracts plain lyrics text from `browse("MPLYt...")`.
     */
    fun parseYtMusicLyrics(browseRoot: JsonObject): String? {
        val shelf = findFirstObject(browseRoot, "musicDescriptionShelfRenderer") ?: return null
        val text = extractRunsText(shelf["description"])?.trim()
        return text?.takeIf { it.length > 10 }
    }

    private fun parseResponsiveTrack(
        renderer: JsonObject,
        fallbackArtist: String = ""
    ): StreamItem? {
        val videoId = extractVideoIdFromRenderer(renderer) ?: return null
        val flexCols = renderer["flexColumns"]?.jsonArray ?: return null

        val title = flexCols.getOrNull(0)?.jsonObject
            ?.get("musicResponsiveListItemFlexColumnRenderer")?.jsonObject
            ?.get("text")?.let(::extractRunsText)?.trim().orEmpty()
        if (title.isBlank()) return null

        val subtitleRuns = flexCols.getOrNull(1)?.jsonObject
            ?.get("musicResponsiveListItemFlexColumnRenderer")?.jsonObject
            ?.get("text")?.jsonObject?.get("runs")?.jsonArray

        val artist = extractArtistFromRuns(subtitleRuns)
            .ifBlank { fallbackArtist }

        val durationText = renderer["fixedColumns"]?.jsonArray?.firstOrNull()?.jsonObject
            ?.get("musicResponsiveListItemFixedColumnRenderer")?.jsonObject
            ?.get("text")?.let(::extractRunsText)
            ?: subtitleRuns?.lastOrNull()?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull

        val durationSeconds = parseDurationToSeconds(durationText)
        val thumb = upgradeThumbnailUrl(extractBestThumbnail(renderer["thumbnail"]), 512)

        return StreamItem(
            title = title,
            url = "https://www.youtube.com/watch?v=$videoId",
            thumbnailUrl = thumb,
            uploader = artist,
            durationSeconds = durationSeconds
        )
    }

    private fun extractVideoIdFromRenderer(renderer: JsonObject): String? {
        // 1. Direct playlistItemData.videoId
        renderer["playlistItemData"]?.jsonObject?.get("videoId")?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.isNotBlank() }?.let { return it }

        // 2. Overlay play button watchEndpoint.videoId
        findFirstObject(renderer, "watchEndpoint")?.get("videoId")?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.isNotBlank() }?.let { return it }

        return null
    }

    private fun extractArtistFromRuns(runs: JsonArray?): String {
        if (runs == null) return ""
        val linkedArtists = mutableListOf<String>()
        val plainParts = mutableListOf<String>()

        for (el in runs) {
            val obj = el as? JsonObject ?: continue
            val text = obj["text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (text.isBlank() || text == "•" || text == "," || text == "&") continue
            if (isMetaBadge(text)) continue

            val browseEndpoint = obj["navigationEndpoint"]?.jsonObject?.get("browseEndpoint")?.jsonObject
            val pageType = browseEndpoint?.get("browseEndpointContextSupportedConfigs")
                ?.jsonObject?.get("browseEndpointContextMusicConfig")
                ?.jsonObject?.get("pageType")?.jsonPrimitive?.contentOrNull
            val browseId = browseEndpoint?.get("browseId")?.jsonPrimitive?.contentOrNull

            if (pageType == "MUSIC_PAGE_TYPE_ARTIST" || (browseId != null && browseId.startsWith("UC"))) {
                linkedArtists.add(text)
            } else if (pageType != "MUSIC_PAGE_TYPE_ALBUM") {
                plainParts.add(text)
            }
        }

        if (linkedArtists.isNotEmpty()) return linkedArtists.joinToString(", ")
        return plainParts.firstOrNull().orEmpty()
    }

    private fun isMetaBadge(text: String): Boolean {
        val lower = text.lowercase()
        return lower == "song" || lower == "video" || lower == "episode" ||
            lower.endsWith("plays") || lower.endsWith("views") ||
            Regex("""^\d+:\d{2}(:\d{2})?$""").matches(lower)
    }

    private fun parseDurationToSeconds(text: String?): Int? {
        if (text.isNullOrBlank()) return null
        val parts = text.trim().split(":").mapNotNull { it.toIntOrNull() }
        return when (parts.size) {
            2 -> parts[0] * 60 + parts[1]
            3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
            else -> null
        }
    }

    private fun extractShelfContinuationToken(shelf: JsonObject): String? {
        // 1. Modern YouTube Music puts the real next-page token in a trailing `continuationItemRenderer`
        extractContinuationItemToken(shelf)?.let { return it }
        // 2. Classic shelf-level `continuations` array directly on this shelf
        val directContinuations = shelf["continuations"] as? JsonArray
        if (directContinuations != null) {
            extractNextDataToken(directContinuations)?.let { return it }
        }
        return null
    }

    private fun extractContinuationItemToken(root: JsonElement): String? {
        val items = findAllObjects(root, "continuationItemRenderer")
        for (item in items.asReversed()) {
            val ep = item["continuationEndpoint"] as? JsonObject
            val token = ep?.get("continuationCommand")?.let { it as? JsonObject }
                ?.get("token")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: ep?.get("continuation")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: findFirstObject(item, "continuationCommand")
                    ?.get("token")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            if (token != null) return token
        }
        return null
    }

    private fun extractNextDataToken(root: JsonElement): String? {
        val nextData = findFirstObject(root, "nextContinuationData")
            ?: findFirstObject(root, "nextRadioContinuationData")
        return nextData?.get("continuation")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
    }

    private fun extractContinuationToken(root: JsonObject): String? {
        extractContinuationItemToken(root)?.let { return it }
        extractNextDataToken(root)?.let { return it }
        val endpoint = findFirstObject(root, "continuationEndpoint")
        return endpoint?.get("continuationCommand")?.let { it as? JsonObject }
            ?.get("token")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: endpoint?.get("continuation")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
    }

    private fun extractRunsText(element: JsonElement?): String? {
        val obj = element as? JsonObject ?: return (element as? JsonPrimitive)?.contentOrNull
        obj["simpleText"]?.jsonPrimitive?.contentOrNull?.let { return it }
        val runs = obj["runs"] as? JsonArray ?: return null
        return runs.mapNotNull { (it as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull }
            .joinToString("")
            .takeIf { it.isNotBlank() }
    }

    private fun extractBestThumbnail(element: JsonElement?): String? {
        if (element == null) return null
        val thumbArrays = findAllArrays(element, "thumbnails")
        var bestUrl: String? = null
        var bestWidth = -1
        for (arr in thumbArrays) {
            for (item in arr) {
                val obj = item as? JsonObject ?: continue
                val url = obj["url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: continue
                val width = obj["width"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0
                if (width >= bestWidth) {
                    bestWidth = width
                    bestUrl = url
                }
            }
        }
        return bestUrl
    }

    private fun findFirstObject(root: JsonElement, key: String): JsonObject? {
        when (root) {
            is JsonObject -> {
                val direct = root[key] as? JsonObject
                if (direct != null) return direct
                for ((_, v) in root) {
                    val found = findFirstObject(v, key)
                    if (found != null) return found
                }
            }
            is JsonArray -> {
                for (el in root) {
                    val found = findFirstObject(el, key)
                    if (found != null) return found
                }
            }
            else -> Unit
        }
        return null
    }

    private fun findAllObjects(root: JsonElement, key: String, out: MutableList<JsonObject> = mutableListOf()): List<JsonObject> {
        when (root) {
            is JsonObject -> {
                for ((k, v) in root) {
                    if (k == key && v is JsonObject) {
                        out.add(v)
                    } else {
                        findAllObjects(v, key, out)
                    }
                }
            }
            is JsonArray -> {
                for (el in root) findAllObjects(el, key, out)
            }
            else -> Unit
        }
        return out
    }

    private fun findAllArrays(root: JsonElement, key: String, out: MutableList<JsonArray> = mutableListOf()): List<JsonArray> {
        when (root) {
            is JsonObject -> {
                for ((k, v) in root) {
                    if (k == key && v is JsonArray) {
                        out.add(v)
                    } else {
                        findAllArrays(v, key, out)
                    }
                }
            }
            is JsonArray -> {
                for (el in root) findAllArrays(el, key, out)
            }
            else -> Unit
        }
        return out
    }
}
