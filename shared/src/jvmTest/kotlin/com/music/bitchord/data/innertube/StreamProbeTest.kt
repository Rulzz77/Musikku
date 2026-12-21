package com.music.bitchord.data.innertube

import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.Test

class StreamProbeTest {

    @Test
    fun acceptsAudioOnlyAfterTheRequiredBytesArriveAndSendsRealFetchHeaders() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(
                MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Type", "audio/mp4")
                    .setBody(Buffer().write(ByteArray(64))),
            )
            val probe = probe(
                server = server,
                rangeBytesFor = { 1024L },
            )

            val result = probe.execute(server.url("/media?clen=4096").toString())
            val request = server.takeRequest()

            assertEquals(StreamProbeVerdict.OK, result.verdict)
            assertEquals("bytes=1024-2047", result.range)
            assertEquals("bytes=1024-2047", request.getHeader("Range"))
            assertEquals("musikku-probe-test", request.getHeader("X-Player-Client"))
            assertEquals(206, result.responseCode)
        }
    }

    @Test
    fun unboundedRangeDoesNotOverflowWhenProbeStartsAfterAuthBoundary() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(
                MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Type", "audio/webm")
                    .setBody(Buffer().write(ByteArray(64))),
            )
            val probe = probe(
                server = server,
                rangeBytesFor = { Long.MAX_VALUE },
            )

            val result = probe.execute(server.url("/media?clen=4096").toString())

            assertEquals(StreamProbeVerdict.OK, result.verdict)
            assertEquals("bytes=1024-4095", result.range)
            assertEquals("bytes=1024-4095", server.takeRequest().getHeader("Range"))
        }
    }

    @Test
    fun treatsHttpRefusalAsRefusedRatherThanAPlayableStream() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setResponseCode(403).setBody("forbidden"))
            val result = probe(server).execute(server.url("/media").toString())

            assertEquals(StreamProbeVerdict.REFUSED, result.verdict)
            assertEquals(403, result.responseCode)
        }
    }

    @Test
    fun treatsHtmlInterstitialAsRefusedEvenWhenHttpStatusIsSuccessful() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "text/html")
                    .setBody("<html>consent required</html>"),
            )
            val result = probe(server).execute(server.url("/media").toString())

            assertEquals(StreamProbeVerdict.REFUSED, result.verdict)
            assertEquals(200, result.responseCode)
            assertEquals("text/html", result.contentType)
        }
    }

    @Test
    fun treatsStalledMediaBodyAsUnreachableWithinTheConfiguredCallTimeout() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(
                MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Type", "audio/mp4")
                    .setBodyDelay(2, TimeUnit.SECONDS)
                    .setBody(Buffer().write(ByteArray(64))),
            )
            val result = probe(
                server = server,
                client = OkHttpClient.Builder()
                    .callTimeout(150, TimeUnit.MILLISECONDS)
                    .build(),
            ).execute(server.url("/media").toString())

            assertEquals(StreamProbeVerdict.UNREACHABLE, result.verdict)
            assertNotNull(result.failure)
        }
    }

    @Test
    fun acceptsAudio416OnlyWhenItActuallyReturnsTheProbeBytes() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(
                MockResponse()
                    .setResponseCode(416)
                    .setHeader("Content-Type", "audio/mp4")
                    .setBody(Buffer().write(ByteArray(64))),
            )
            val result = probe(server).execute(server.url("/media").toString())

            assertEquals(StreamProbeVerdict.OK, result.verdict)
            assertTrue(result.responseCode == 416)
        }
    }

    @Test
    fun treatsSlowTricklingBodyAsUnreachableWhenTheProbeCannotFillItsRangeInTime() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(
                MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Type", "audio/mp4")
                    .setBody(Buffer().write(ByteArray(64 * 1024)))
                    .throttleBody(4 * 1024L, 100, TimeUnit.MILLISECONDS),
            )
            val result = probe(
                server = server,
                client = OkHttpClient.Builder()
                    .callTimeout(250, TimeUnit.MILLISECONDS)
                    .build(),
                bytesToRead = 64 * 1024L,
            ).execute(server.url("/media").toString())

            assertEquals(StreamProbeVerdict.UNREACHABLE, result.verdict)
            assertNotNull(result.failure)
        }
    }

    private fun probe(
        server: MockWebServer,
        client: OkHttpClient = OkHttpClient.Builder()
            .callTimeout(1, TimeUnit.SECONDS)
            .build(),
        rangeBytesFor: (String) -> Long = { Long.MAX_VALUE },
        bytesToRead: Long = 16L,
    ) = StreamProbe(
        client = client,
        rangeBytesFor = rangeBytesFor,
        mediaHeadersFor = { mapOf("X-Player-Client" to "musikku-probe-test") },
        authBoundaryBytes = 1024L,
        bytesToRead = bytesToRead,
    )
}
