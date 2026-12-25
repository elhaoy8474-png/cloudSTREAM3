package com.kodastream.app.downloads

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import java.nio.file.Files

class HlsSegmentFetcherTest {
    @Test
    fun fetchToFileRequestsAndWritesOnlyTheDeclaredByteRange() {
        val server = MockWebServer()
        val target = Files.createTempFile("hls-range", ".part").toFile()
        try {
            server.enqueue(
                MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Range", "bytes 10-13/100")
                    .setHeader("Content-Type", "video/mp2t")
                    .setBody("DATA"),
            )
            server.start()
            val client = OkHttpClient()
            val fetcher = HlsSegmentFetcher(
                fetchResourceBytes = { _, _ -> error("No encryption key expected") },
                requestFor = { url, range ->
                    Request.Builder().url(url).apply {
                        range?.let { header("Range", it.httpHeader) }
                    }.build()
                },
                execute = { request, consume -> client.newCall(request).execute().use(consume) },
                httpFailure = { IOException("HTTP $it") },
            )

            fetcher.fetchToFile(
                HlsDownloadSegment(server.url("/media.ts").toString(), null, HlsByteRange(4, 10)),
                index = 0,
                mediaSequence = 0,
                keyCache = mutableMapOf(),
                file = target,
            )

            assertEquals("bytes=10-13", server.takeRequest().getHeader("Range"))
            assertEquals("DATA", target.readText())
        } finally {
            server.shutdown()
            target.delete()
        }
    }

    @Test
    fun fetchToFileRejectsAContentRangeThatStartsAtTheWrongOffset() {
        val server = MockWebServer()
        val target = Files.createTempFile("hls-range-invalid", ".part").toFile()
        try {
            server.enqueue(
                MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Range", "bytes 11-14/100")
                    .setHeader("Content-Type", "video/mp2t")
                    .setBody("DATA"),
            )
            server.start()
            val client = OkHttpClient()
            val fetcher = HlsSegmentFetcher(
                fetchResourceBytes = { _, _ -> error("No encryption key expected") },
                requestFor = { url, range ->
                    Request.Builder().url(url).apply {
                        range?.let { header("Range", it.httpHeader) }
                    }.build()
                },
                execute = { request, consume -> client.newCall(request).execute().use(consume) },
                httpFailure = { IOException("HTTP $it") },
            )

            assertThrows(IOException::class.java) {
                fetcher.fetchToFile(
                    HlsDownloadSegment(server.url("/media.ts").toString(), null, HlsByteRange(4, 10)),
                    index = 0,
                    mediaSequence = 0,
                    keyCache = mutableMapOf(),
                    file = target,
                )
            }
            assertEquals("bytes=10-13", server.takeRequest().getHeader("Range"))
        } finally {
            server.shutdown()
            target.delete()
        }
    }
}
