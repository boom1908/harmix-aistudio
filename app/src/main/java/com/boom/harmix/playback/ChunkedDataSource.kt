@file:OptIn(UnstableApi::class)

package com.boom.harmix.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.util.Locale

/**
 * Fetches progressive YouTube (`googlevideo.com`) streams in bounded HTTP byte ranges
 * (512 KB – 1 MB per chunk) instead of one unbounded GET.
 *
 * YouTube throttles single open-ended GET requests down to ~15 KB/s (barely playback speed),
 * whereas bounded ranges are served at full line speed (5+ MB/s) for instant buffering and
 * smooth seeking. Non-googlevideo or HLS streams pass through untouched.
 */
class ChunkedDataSource(
    private val upstream: DataSource,
    private val maxChunkBytes: Long = DEFAULT_CHUNK_BYTES
) : DataSource {

    private var baseSpec: DataSpec? = null
    private var position = 0L
    private var bytesRemaining = 0L
    private var chunkRemaining = 0L
    private var chunkOpen = false
    private var rangeBytes = maxChunkBytes
    private var passthrough = false

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        baseSpec = dataSpec
        position = dataSpec.position
        val host = dataSpec.uri.host?.lowercase(Locale.ROOT).orEmpty()
        val isGoogleVideo = host.endsWith("googlevideo.com")
        val total = if (isGoogleVideo) dataSpec.uri.getQueryParameter("clen")?.toLongOrNull() else null

        if (total == null || total <= 0L) {
            passthrough = true
            chunkOpen = true
            return upstream.open(dataSpec)
        }

        passthrough = false
        if (position >= total) {
            bytesRemaining = 0L
            chunkRemaining = 0L
            chunkOpen = false
            return 0L
        }

        val end = if (dataSpec.length == C.LENGTH_UNSET.toLong()) {
            total
        } else {
            minOf(total, position + dataSpec.length)
        }
        bytesRemaining = (end - position).coerceAtLeast(0L)
        rangeBytes = minOf(maxChunkBytes, rangeBytesFor(dataSpec.uri))
        if (bytesRemaining > 0L) {
            openChunk()
        }
        return bytesRemaining
    }

    private fun openChunk() {
        val length = minOf(rangeBytes, bytesRemaining)
        val spec = requireNotNull(baseSpec).buildUpon()
            .setPosition(position)
            .setLength(length)
            .build()
        upstream.open(spec)
        chunkRemaining = length
        chunkOpen = true
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (passthrough) return upstream.read(buffer, offset, length)
        if (bytesRemaining <= 0L) return C.RESULT_END_OF_INPUT

        repeat(MAX_EMPTY_RANGES) {
            if (chunkRemaining <= 0L) {
                closeChunk()
                openChunk()
            }
            val toRead = minOf(length.toLong(), chunkRemaining).toInt()
            val read = upstream.read(buffer, offset, toRead)
            if (read != C.RESULT_END_OF_INPUT) {
                position += read
                chunkRemaining -= read
                bytesRemaining -= read
                return read
            }
            chunkRemaining = 0L
        }
        return C.RESULT_END_OF_INPUT
    }

    private fun closeChunk() {
        if (chunkOpen) {
            upstream.close()
            chunkOpen = false
        }
    }

    override fun getUri(): Uri? = upstream.uri ?: baseSpec?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() {
        closeChunk()
        baseSpec = null
        bytesRemaining = 0L
        chunkRemaining = 0L
    }

    class Factory(
        private val upstream: DataSource.Factory,
        private val maxChunkBytes: Long = DEFAULT_CHUNK_BYTES
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource =
            ChunkedDataSource(upstream.createDataSource(), maxChunkBytes)
    }

    private companion object {
        const val DEFAULT_CHUNK_BYTES = 1024L * 1024L // 1 MB
        const val NARROW_CHUNK_BYTES = 512L * 1024L   // 512 KB for VR clients
        const val MAX_EMPTY_RANGES = 3

        fun rangeBytesFor(uri: Uri): Long {
            val client = uri.getQueryParameter("c")?.uppercase(Locale.ROOT)
            return if (client == "ANDROID_VR" || client?.startsWith("TVHTML5_SIMPLY") == true) {
                NARROW_CHUNK_BYTES
            } else {
                DEFAULT_CHUNK_BYTES
            }
        }
    }
}
