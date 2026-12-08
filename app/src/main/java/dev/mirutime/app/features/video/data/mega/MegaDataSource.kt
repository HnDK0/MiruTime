package dev.mirutime.app.features.video.data.mega

import android.net.Uri
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import dev.mirutime.core.log.MiruLog
import java.io.EOFException
import java.io.IOException

/**
 * Decrypting [DataSource] for MEGA public files.
 *
 * The upstream storage server serves AES-128-CTR *ciphertext*; this data source
 * keeps the CTR keystream aligned to the requested byte offset, so media3 can
 * seek (re-open at `dataSpec.position`) without downloading from byte 0. MEGA
 * counters advance per 16-byte block, so [seek to a block][open] and drain the
 * remaining `position % 16` bytes before handing plaintext to the player.
 *
 * The storage URL is resolved through [MegaClient] and re-resolved once if it
 * expires (HTTP 403/410).
 */
@OptIn(UnstableApi::class)
internal class MegaDataSource(
    private val upstream: DataSource,
    private val client: MegaClient,
    private val link: MegaLink,
) : DataSource {

    private var ctr: MegaCtrCipher? = null
    private var currentUri: Uri? = null

    private companion object {
        val LENGTH_UNSET = C.LENGTH_UNSET.toLong()
    }

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val position = dataSpec.position
        val blockStart = position / MegaCtrCipher.BLOCK_SIZE * MegaCtrCipher.BLOCK_SIZE
        val within = (position % MegaCtrCipher.BLOCK_SIZE).toInt()
        val requested = dataSpec.length
        val upstreamLength = if (requested == LENGTH_UNSET) {
            LENGTH_UNSET
        } else {
            requested + within
        }

        var file = client.resolve(link)
        val opened = try {
            upstream.open(storageSpec(dataSpec, file, blockStart, upstreamLength))
        } catch (e: IOException) {
            if (!isExpired(e)) throw e
            MiruLog.w("video", "event=mega-url-expired handle=${link.handle}")
            file = client.resolve(link, refresh = true)
            upstream.open(storageSpec(dataSpec, file, blockStart, upstreamLength))
        }

        val cipher = MegaCtrCipher(link.cipherKey, link.nonce)
        cipher.startAtBlock(blockStart / MegaCtrCipher.BLOCK_SIZE)
        drain(cipher, within)

        ctr = cipher
        currentUri = dataSpec.uri
        MiruLog.d("video", "event=mega-open position=$position within=$within length=$upstreamLength")
        return if (opened == LENGTH_UNSET) {
            LENGTH_UNSET
        } else {
            opened - within
        }
    }

    override fun read(buffer: ByteArray, offset: Int, readLength: Int): Int {
        val read = upstream.read(buffer, offset, readLength)
        if (read <= 0) return read
        val active = ctr ?: throw IOException("MEGA CTR not initialised")
        val written = active.process(buffer, offset, read)
        if (written != read) {
            throw IOException("MEGA CTR wrote $written of $read bytes")
        }
        return read
    }

    override fun getUri(): Uri? = currentUri

    override fun close() {
        ctr = null
        currentUri = null
        upstream.close()
    }

    /** Aligns the keystream to `position`: the block start is already open, so drop `within` bytes. */
    private fun drain(cipher: MegaCtrCipher, within: Int) {
        if (within == 0) return
        val scratch = ByteArray(MegaCtrCipher.BLOCK_SIZE.toInt())
        var left = within
        while (left > 0) {
            val read = upstream.read(scratch, 0, minOf(left, scratch.size))
            if (read <= 0) throw EOFException("MEGA stream ended before block alignment")
            cipher.process(scratch, 0, read)
            left -= read
        }
    }

    private fun storageSpec(
        original: DataSpec,
        file: MegaFile,
        blockStart: Long,
        length: Long,
    ): DataSpec = original.buildUpon()
        .setUri(file.url.toUri())
        .setPosition(blockStart)
        .setLength(length)
        .build()

    private fun isExpired(error: IOException): Boolean {
        var current: Throwable? = error
        var steps = 0
        while (current != null && steps < 4) {
            if (current is HttpDataSource.InvalidResponseCodeException) {
                return current.responseCode == 403 ||
                    current.responseCode == 410 ||
                    current.responseCode == 509
            }
            current = current.cause
            steps++
        }
        return false
    }

    class Factory(
        private val upstream: DataSource.Factory,
        private val client: MegaClient,
        private val link: MegaLink,
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource =
            MegaDataSource(upstream.createDataSource(), client, link)
    }
}
