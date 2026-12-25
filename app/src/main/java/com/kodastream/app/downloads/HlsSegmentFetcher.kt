package com.kodastream.app.downloads

import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

internal data class HlsDownloadSegment(
    val url: String,
    val key: Pair<String, String>?,
    val byteRange: HlsByteRange? = null,
)

/**
 * Owns the network-to-cache step for one HLS segment. The service supplies the
 * tracked-call boundary so cancellation still closes the exact OkHttp call.
 */
internal class HlsSegmentFetcher(
    private val fetchResourceBytes: (url: String, byteRange: HlsByteRange?) -> ByteArray,
    private val requestFor: (url: String, byteRange: HlsByteRange?) -> Request,
    private val execute: (request: Request, consume: (Response) -> Unit) -> Unit,
    private val httpFailure: (Int) -> Throwable,
) {
    fun fetchBytes(
        segment: HlsDownloadSegment,
        index: Int,
        mediaSequence: Long,
        keyCache: MutableMap<String, ByteArray>,
    ): ByteArray {
        requireNotEncryptedRange(segment)
        val raw = fetchResourceBytes(segment.url, segment.byteRange)
        return decryptIfNeeded(raw, segment.key, index, mediaSequence, keyCache)
    }

    fun fetchToFile(
        segment: HlsDownloadSegment,
        index: Int,
        mediaSequence: Long,
        keyCache: MutableMap<String, ByteArray>,
        file: File,
    ) {
        requireNotEncryptedRange(segment)
        val cipher = createCipher(segment.key, index, mediaSequence, keyCache)
        var declaredLength = -1L
        execute(requestFor(segment.url, segment.byteRange)) { response ->
            val range = segment.byteRange
            if (range != null) {
                if (response.code != 206) {
                    throw IOException("HLS byte range was not honoured: HTTP ${response.code}")
                }
                val parsed = parseContentRange(response.header("Content-Range"))
                if (!isExpectedContentRange(parsed, range.offset, range.endInclusive)) {
                    throw IOException("HLS segment Content-Range does not match requested bytes")
                }
            } else if (!response.isSuccessful) {
                throw httpFailure(response.code)
            }
            val body = response.body ?: throw IOException("Empty body")
            declaredLength = body.contentLength()
            if (range != null && declaredLength >= 0L && declaredLength != range.length) {
                throw IOException("HLS segment Content-Length does not match BYTERANGE")
            }
            val mediaType = body.contentType()?.toString()?.lowercase().orEmpty()
            if (mediaType.startsWith("text/html") ||
                mediaType.startsWith("application/json") ||
                mediaType.startsWith("text/plain")
            ) {
                throw IOException("Not media: $mediaType")
            }
            body.byteStream().use { raw ->
                val input = if (cipher == null) raw else CipherInputStream(raw, cipher)
                try {
                    file.outputStream().use { output ->
                        val buffer = ByteArray(256 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                        }
                    }
                } finally {
                    if (input !== raw) input.close()
                }
            }
        }
        if (file.length() == 0L) throw IOException("Empty segment $index")
        if (segment.byteRange != null && file.length() != segment.byteRange.length) {
            throw IOException("Short HLS byte range $index: ${file.length()}/${segment.byteRange.length} bytes")
        }
        if (declaredLength >= 0L && file.length() != declaredLength) {
            throw IOException("Short segment $index: ${file.length()}/$declaredLength")
        }
    }

    private fun decryptIfNeeded(
        raw: ByteArray,
        key: Pair<String, String>?,
        index: Int,
        mediaSequence: Long,
        keyCache: MutableMap<String, ByteArray>,
    ): ByteArray {
        val cipher = createCipher(key, index, mediaSequence, keyCache) ?: return raw
        return cipher.doFinal(raw)
    }

    /**
     * A byte range inside an AES-128 segment needs the cipher state of everything before
     * it, which this downloader does not keep: decrypting the range alone with the
     * segment IV writes garbage that still looks like a finished file. Refuse it.
     */
    private fun requireNotEncryptedRange(segment: HlsDownloadSegment) {
        if (segment.byteRange != null && segment.key != null) {
            throw IOException("Encrypted HLS byte-range segments are not supported")
        }
    }

    private fun createCipher(
        key: Pair<String, String>?,
        index: Int,
        mediaSequence: Long,
        keyCache: MutableMap<String, ByteArray>,
    ): Cipher? {
        val (keyUrl, ivHex) = key ?: return null
        val keyBytes = synchronized(keyCache) {
            keyCache.getOrPut(keyUrl) { fetchResourceBytes(keyUrl, null) }
        }
        if (keyBytes.size != 16) throw IOException("Bad AES key length ${keyBytes.size}")
        return Cipher.getInstance("AES/CBC/NoPadding").apply {
            init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(keyBytes, "AES"),
                IvParameterSpec(hlsSegmentIv(ivHex, mediaSequence + index)),
            )
        }
    }
}

/** HLS AES-128 IV: the explicit playlist IV, or the media sequence as 128-bit big-endian. */
internal fun hlsSegmentIv(ivHex: String, sequence: Long): ByteArray =
    if (ivHex.isNotBlank()) {
        val normalized = ivHex.removePrefix("0x").removePrefix("0X").padStart(32, '0')
        require(normalized.length == 32 && normalized.all { it.digitToIntOrNull(16) != null }) {
            "Invalid HLS AES IV"
        }
        normalized.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    } else {
        ByteArray(16).also { buffer ->
            var n = sequence
            for (i in 15 downTo 0) {
                buffer[i] = (n and 0xFF).toByte()
                n = n shr 8
            }
        }
    }
