package com.music.bitchord

import com.music.bitchord.download.Downloader
import com.music.bitchord.download.ResumeRejectedException
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream

class DownloaderResumeTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `probe records only a strong ETag from a ranged file response`() = runBlocking {
        val bytes = ByteArray(512)
        "fLaC".toByteArray(Charsets.ISO_8859_1).copyInto(bytes)
        server.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Range", "bytes 0-511/1024")
                .setHeader("Content-Type", "audio/flac")
                .setHeader("ETag", "\"asset-v1\"")
                .setBody(Buffer().write(bytes)),
        )

        val probe = Downloader.probe(server.url("/stream").toString(), emptyMap(), "flac")
        val file = probe as Downloader.Probe.File

        assertEquals(1_024L, file.totalBytes)
        assertEquals("\"asset-v1\"", file.resumeValidator)
        assertEquals("bytes=0-511", server.takeRequest().getHeader("Range"))
    }

    @Test
    fun `weak ETags are not accepted as resumable identities`() {
        assertNull(Downloader.strongEtag("W/\"asset-v1\""))
        assertNull(Downloader.strongEtag("asset-v1"))
        assertEquals("\"asset-v1\"", Downloader.strongEtag(" \"asset-v1\" "))
    }

    @Test
    fun `a resumed direct stream appends only the requested matching range`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Range", "bytes 5-9/10")
                .setHeader("ETag", "\"asset-v1\"")
                .setBody("fghij"),
        )
        val output = ByteArrayOutputStream().apply { write("abcde".toByteArray()) }
        val progress = mutableListOf<Pair<Long, Long>>()
        var totalKnown = 0L

        val written = Downloader.fetchDirectResumable(
            url = server.url("/stream").toString(),
            headers = mapOf("X-Source" to "addon"),
            sink = output,
            resumeValidator = "\"asset-v1\"",
            startPosition = 5L,
            expectedTotal = 10L,
            onProgress = { current, total -> progress += current to total },
            onTotalKnown = { totalKnown = it },
        )

        assertEquals(10L, written)
        assertEquals("abcdefghij", output.toString(Charsets.UTF_8.name()))
        assertEquals(10L, totalKnown)
        assertEquals(listOf(10L to 10L), progress)
        val request = server.takeRequest()
        assertEquals("bytes=5-", request.getHeader("Range"))
        assertEquals("\"asset-v1\"", request.getHeader("If-Range"))
        assertEquals("addon", request.getHeader("X-Source"))
    }

    @Test
    fun `a server that ignores the saved range forces a clean restart`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("ETag", "\"asset-v1\"")
                .setBody("abcdefghij"),
        )
        val error = assertThrows(ResumeRejectedException::class.java) {
            runBlocking {
                Downloader.fetchDirectResumable(
                    url = server.url("/stream").toString(),
                    headers = emptyMap(),
                    sink = ByteArrayOutputStream(),
                    resumeValidator = "\"asset-v1\"",
                    startPosition = 5L,
                    expectedTotal = 10L,
                    onProgress = { _, _ -> },
                    onTotalKnown = {},
                )
            }
        }
        assertTrue(error.message.orEmpty().contains("range"))
        assertEquals("bytes=5-", server.takeRequest().getHeader("Range"))
    }

    @Test
    fun `clean restart adopts the new strong ETag and reports it before writing`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("ETag", "\"asset-v2\"")
                .setBody("abcdefghij"),
        )
        val output = ByteArrayOutputStream()
        var adopted: Pair<String, Long>? = null

        val written = Downloader.fetchDirectResumable(
            url = server.url("/stream").toString(),
            headers = emptyMap(),
            sink = output,
            resumeValidator = "\"asset-v1\"",
            startPosition = 0L,
            expectedTotal = null,
            onProgress = { _, _ -> },
            onTotalKnown = {},
            onResumeValidatorChanged = { validator, total -> adopted = validator to total },
        )

        assertEquals(10L, written)
        assertEquals("abcdefghij", output.toString(Charsets.UTF_8.name()))
        assertEquals("\"asset-v2\"" to 10L, adopted)
        assertEquals("bytes=0-", server.takeRequest().getHeader("Range"))
    }

    @Test
    fun `a changed ETag never appends bytes from a different source file`() {\n        runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Range", "bytes 5-9/10")
                .setHeader("ETag", "\"asset-v2\"")
                .setBody("12345"),
        )
        assertThrows(ResumeRejectedException::class.java) {
            runBlocking {
                Downloader.fetchDirectResumable(
                    url = server.url("/stream").toString(),
                    headers = emptyMap(),
                    sink = ByteArrayOutputStream(),
                    resumeValidator = "\"asset-v1\"",
                    startPosition = 5L,
                    expectedTotal = 10L,
                    onProgress = { _, _ -> },
                    onTotalKnown = {},
                )
            }
        }
    }
}
