@file:OptIn(UnstableApi::class)

package com.boom.harmix.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import java.io.IOException
import java.util.Locale

/**
 * Fetches progressive YouTube (`googlevideo.com`) streams in bounded HTTP byte ranges
 * (512 KB – 1 MB per chunk) instead of one unbounded GET.
 *
 * YouTube throttles single open-ended GET requests down to ~15 KB/s (barely playback speed),
 * whereas bounded ranges are served at full line speed (5+ MB/s) for instant buffering and
 * smooth seeking. Non-googlevideo or HLS streams pass through untouched.
 *
 * Also supports transparent inline recovery when a googlevideo URL expires or returns
 * HTTP 403/410: if [onHttpErrorRefresh] supplies a fresh URL for the same track (at byte 0
 * or with matching `clen` mid-stream), the chunk is reopened seamlessly without throwing to
 * ExoPlayer, preventing pauses and background foreground-service drops.
 */
class ChunkedDataSource(
    private val upstream: DataSource,
    private val maxChunkBytes: Long = DEFAULT_CHUNK_BYTES,
    private val onHttpErrorRefresh: ((failedSpec: DataSpec, responseCode: Int) -> DataSpec?)? = null
) : DataSource {

    private var baseSpec: DataSpec? = null
    private var position = 0L
    private var bytesRemaining = 0L
    private var chunkRemaining = 0L
    private var chunkOpen = false
    private var rangeBytes = maxChunkBytes
    private var passthrough = false
    private var refreshAttempts = 0

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        baseSpec = dataSpec
        position = dataSpec.position
        refreshAttempts = 0
        val host = dataSpec.uri.host?.lowercase(Locale.ROOT).orEmpty()
        val isGoogleVideo = host.endsWith("googlevideo.com")
        val total = if (isGoogleVideo) dataSpec.uri.getQueryParameter("clen")?.toLongOrNull() else null

        if (total == null || total <= 0L) {
            passthrough = true
            return openPassthrough(dataSpec)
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

    private fun openPassthrough(dataSpec: DataSpec): Long {
        return try {
            chunkOpen = true
            upstream.open(dataSpec)
        } catch (e: IOException) {
            chunkOpen = false
            val code = findForbiddenOrGoneCode(e)
            val refreshed = if (code != null && position == 0L && refreshAttempts < MAX_REFRESH_ATTEMPTS) {
                refreshAttempts++
                onHttpErrorRefresh?.invoke(dataSpec, code)
            } else {
                null
            }
            if (refreshed != null) {
                baseSpec = refreshed
                chunkOpen = true
                upstream.open(refreshed)
            } else {
                throw e
            }
        }
    }

    private fun openChunk() {
        val currentBase = requireNotNull(baseSpec)
        val length = minOf(rangeBytes, bytesRemaining)
        val spec = currentBase.buildUpon()
            .setPosition(position)
            .setLength(length)
            .build()
        try {
            upstream.open(spec)
            chunkRemaining = length
            chunkOpen = true
        } catch (e: IOException) {
            val code = findForbiddenOrGoneCode(e)
            val refreshed = if (code != null && refreshAttempts < MAX_REFRESH_ATTEMPTS) {
                refreshAttempts++
                onHttpErrorRefresh?.invoke(currentBase, code)
            } else {
                null
            }

            if (refreshed != null) {
                val oldClen = currentBase.uri.getQueryParameter("clen")?.toLongOrNull()
                val newClen = refreshed.uri.getQueryParameter("clen")?.toLongOrNull()
                val canSwapInPlace = position == 0L || (oldClen != null && newClen != null && oldClen == newClen)
                if (canSwapInPlace) {
                    closeChunk()
                    baseSpec = refreshed
                    if (position == 0L && newClen != null && newClen > 0L) {
                        val end = if (refreshed.length == C.LENGTH_UNSET.toLong()) {
                            newClen
                        } else {
                            minOf(newClen, position + refreshed.length)
                        }
                        bytesRemaining = (end - position).coerceAtLeast(0L)
                    }
                    val retryLength = minOf(rangeBytes, bytesRemaining)
                    if (retryLength <= 0L) {
                        chunkRemaining = 0L
                        chunkOpen = false
                        return
                    }
                    val retrySpec = refreshed.buildUpon()
                        .setPosition(position)
                        .setLength(retryLength)
                        .build()
                    upstream.open(retrySpec)
                    chunkRemaining = retryLength
                    chunkOpen = true
                    return
                }
            }
            throw e
        }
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
            runCatching { upstream.close() }
            chunkOpen = false
        }
    }

    private fun findForbiddenOrGoneCode(error: Throwable?): Int? {
        var cur: Throwable? = error
        while (cur != null) {
            if (cur is HttpDataSource.InvalidResponseCodeException) {
                val code = cur.responseCode
                if (code == 403 || code == 410) return code
            }
            cur = cur.cause
        }
        return null
    }

    override fun getUri(): Uri? = upstream.uri ?: baseSpec?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() {
        closeChunk()
        baseSpec = null
        bytesRemaining = 0L
        chunkRemaining = 0L
        refreshAttempts = 0
    }

    class Factory(
        private val upstream: DataSource.Factory,
        private val maxChunkBytes: Long = DEFAULT_CHUNK_BYTES,
        private val onHttpErrorRefresh: ((failedSpec: DataSpec, responseCode: Int) -> DataSpec?)? = null
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource =
            ChunkedDataSource(upstream.createDataSource(), maxChunkBytes, onHttpErrorRefresh)
    }

    private companion object {
        const val DEFAULT_CHUNK_BYTES = 1024L * 1024L // 1 MB bounded chunks (fast & unthrottled)
        const val MAX_EMPTY_RANGES = 3
        const val MAX_REFRESH_ATTEMPTS = 2

        fun rangeBytesFor(@Suppress("UNUSED_PARAMETER") uri: Uri): Long = DEFAULT_CHUNK_BYTES
    }
}
