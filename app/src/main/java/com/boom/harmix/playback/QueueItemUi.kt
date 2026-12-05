package com.boom.harmix.playback

import com.boom.harmix.extractor.StreamItem

data class QueueItemUi(
    val index: Int,
    val title: String,
    val artist: String = "",
    val url: String = "",
    val thumbnailUrl: String?,
    val isCurrent: Boolean
) {
    fun toStreamItem(): StreamItem = StreamItem(
        title = title,
        url = url,
        thumbnailUrl = thumbnailUrl,
        uploader = artist
    )
}
