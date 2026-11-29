package com.music.bitchord

import com.music.bitchord.data.webdav.update
import coil3.network.NetworkHeaders
import com.music.bitchord.data.webdav.WebDavAuth
import com.music.bitchord.data.webdav.WebDavClient
import com.music.bitchord.data.webdav.WebDavCoilAuth
import com.music.bitchord.data.webdav.WebDavConfig
import com.music.bitchord.data.webdav.WebDavRepository
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebDavTest {

    @Test
    fun normalizesUrl() {
        assertEquals("", WebDavConfig.normalizeUrl("  "))
        assertEquals(
            "https://cloud.example.com/remote.php/dav/files/user/Music",
            WebDavConfig.normalizeUrl("cloud.example.com/remote.php/dav/files/user/Music/"),
        )
        assertEquals(
            "http://192.168.1.10:8080/music",
            WebDavConfig.normalizeUrl("http://192.168.1.10:8080/music"),
        )
    }

    @Test
    fun detectsConfiguration() {
        assertFalse(WebDavConfig.isConfigured(""))
        assertFalse(WebDavConfig.isConfigured("not a url"))
        assertTrue(WebDavConfig.isConfigured("https://cloud.example.com/music"))
    }

    @Test
    fun buildsBasicAuthHeader() {
        assertNull(WebDavConfig.basicAuthHeader("", ""))
        assertEquals("Basic dXNlcjpwYXNz", WebDavConfig.basicAuthHeader("user", "pass"))
    }

    @Test
    fun detectsAudioFiles() {
        assertTrue(WebDavConfig.isAudioFile("song.mp3"))
        assertTrue(WebDavConfig.isAudioFile("Song.FLAC"))
        assertTrue(WebDavConfig.isAudioFile("take.opus"))
        assertFalse(WebDavConfig.isAudioFile("cover.jpg"))
        assertFalse(WebDavConfig.isAudioFile("notes.txt"))
    }

    @Test
    fun mapsFilenameToSong() {
        val song = WebDavConfig.songFor("https://cloud.example.com/Music/Artist%20-%20Title.mp3", "Album")
        assertTrue(song.videoId.startsWith("webdav:"))
        assertEquals("https://cloud.example.com/Music/Artist%20-%20Title.mp3", song.localUri)
        assertEquals(WebDavConfig.BROWSE_ID, song.playbackSourceId)
    }

    @Test
    fun parsesMultistatus() {
        val xml = """<?xml version="1.0" encoding="utf-8"?>
<d:multistatus xmlns:d="DAV:">
  <d:response>
    <d:href>/remote.php/dav/files/user/Music/</d:href>
    <d:propstat><d:prop>
      <d:displayname>Music</d:displayname>
      <d:resourcetype><d:collection/></d:resourcetype>
    </d:prop></d:propstat>
  </d:response>
  <d:response>
    <d:href>/remote.php/dav/files/user/Music/Artist%20-%20Title.mp3</d:href>
    <d:propstat><d:prop>
      <d:displayname>Artist - Title.mp3</d:displayname>
      <d:resourcetype/>
      <d:getcontenttype>audio/mpeg</d:getcontenttype>
    </d:prop></d:propstat>
  </d:response>
  <d:response>
    <d:href>/remote.php/dav/files/user/Music/cover.jpg</d:href>
    <d:propstat><d:prop>
      <d:displayname>cover.jpg</d:displayname>
      <d:resourcetype/>
      <d:getcontenttype>image/jpeg</d:getcontenttype>
    </d:prop></d:propstat>
  </d:response>
  <d:response>
    <d:href>/remote.php/dav/files/user/Music/Live/</d:href>
    <d:propstat><d:prop>
      <d:displayname>Live</d:displayname>
      <d:resourcetype><d:collection/></d:resourcetype>
    </d:prop></d:propstat>
  </d:response>
</d:multistatus>
""".trimIndent()
        val entries = WebDavClient.parseMultistatus(xml, "https://cloud.example.com/remote.php/dav/files/user/Music")
        // The directory itself is dropped.
        assertEquals(3, entries.size)
        val audio = entries.first { it.displayName == "Artist - Title.mp3" }
        assertFalse(audio.isCollection)
        assertEquals("audio/mpeg", audio.contentType)
        assertTrue(audio.url.endsWith("Artist%20-%20Title.mp3"))
        val folder = entries.first { it.displayName == "Live" }
        assertTrue(folder.isCollection)
    }

    @Test
    fun rejectsWebDavServersThatReturnExternalEntityXml() {
        val xml = """<?xml version="1.0"?>
<!DOCTYPE d:multistatus [
  <!ENTITY xxe SYSTEM "file:///etc/passwd">
]>
<d:multistatus xmlns:d="DAV:">
  <d:response>
    <d:href>&xxe;</d:href>
    <d:propstat><d:prop>
      <d:displayname>leak.txt</d:displayname>
      <d:resourcetype/>
    </d:prop></d:propstat>
  </d:response>
</d:multistatus>
"""
        assertTrue(
            WebDavClient.parseMultistatus(xml, "https://cloud.example.com/Music").isEmpty(),
        )
    }

    @Test
    fun parseMultistatusSkipsCrossOriginHrefsButKeepsValidEntries() {
        val xml = """<?xml version="1.0"?>
<d:multistatus xmlns:d="DAV:">
  <d:response>
    <d:href>https://attacker.example/steal.mp3</d:href>
    <d:propstat><d:prop>
      <d:displayname>steal.mp3</d:displayname>
      <d:resourcetype/>
    </d:prop></d:propstat>
  </d:response>
  <d:response>
    <d:href>/Music/song.mp3</d:href>
    <d:propstat><d:prop>
      <d:displayname>song.mp3</d:displayname>
      <d:resourcetype/>
    </d:prop></d:propstat>
  </d:response>
</d:multistatus>
"""
        val entries = WebDavClient.parseMultistatus(xml, "https://cloud.example.com/Music")
        assertEquals(1, entries.size)
        assertEquals("https://cloud.example.com/Music/song.mp3", entries.single().url)
    }

    @Test
    fun rejectsWebDavUrlsWithUserInfoOrMalformedAuthority() {
        assertFalse(WebDavConfig.isConfigured("https://user:pass@cloud.example.com/Music"))
        assertFalse(WebDavConfig.isConfigured("https://cloud.example.com:99999/Music"))
        assertFalse(WebDavConfig.isConfigured("javascript:alert(1)"))
        assertFalse(WebDavConfig.isConfigured("https://cloud.example.com/Music?token=abc"))
        assertFalse(WebDavConfig.isConfigured("https://cloud.example.com/Music#fragment"))
        assertTrue(WebDavConfig.isConfigured("https://cloud.example.com:8443/Music"))
    }

    @Test
    fun resolvesRelativeHrefsOnlyWithinTheConfiguredOrigin() {
        assertEquals(
            "https://cloud.example.com/remote.php/dav/files/user/Music/a.mp3",
            WebDavClient.resolveHref(
                "https://cloud.example.com/remote.php/dav/files/user/Music",
                "/remote.php/dav/files/user/Music/a.mp3",
            ),
        )
        assertEquals(
            "https://cloud.example.com/remote.php/dav/files/user/Music/a.mp3",
            WebDavClient.resolveHref(
                "https://cloud.example.com/remote.php/dav/files/user/Music",
                "a.mp3",
            ),
        )
        assertEquals(
            "https://cloud.example.com/music/Album/cover.jpg",
            WebDavClient.resolveHref(
                "https://cloud.example.com/music",
                "https://cloud.example.com/music/Album/cover.jpg",
            ),
        )
    }

    @Test
    fun rejectsEncodedPathTraversalAndEscapedFolderBoundaries() {
        listOf(
            "https://cloud.example.com/api/private.mp3",
            "https://cloud.example.com/music/%2e%2e/api/private.mp3",
            "https://cloud.example.com/music/%2E%2E%2Fapi/private.mp3",
            "https://cloud.example.com/music/%2f%2fattacker/private.mp3",
            "https://cloud.example.com/music/%5c%5cattacker/private.mp3",
            "https://cloud.example.com/music/%00/private.mp3",
        ).forEach { href ->
            try {
                WebDavClient.resolveHref("https://cloud.example.com/music", href)
                throw AssertionError("Path outside the configured WebDAV root was accepted: $href")
            } catch (_: IllegalArgumentException) {
                // Expected: credentials are bound to the decoded root path.
            }
        }
    }

    @Test
    fun webDavAuthDoesNotAuthorizeEncodedTraversalWithinSameOrigin() {
        WebDavAuth.update("https://cloud.example.com/music", "user", "pass")
        try {
            assertEquals(
                "Basic dXNlcjpwYXNz",
                WebDavAuth.authHeader,
            )
            assertFalse(WebDavAuth.shouldAuthorize("https://cloud.example.com/music/%2e%2e/admin"))
            assertFalse(WebDavAuth.shouldAuthorize("https://cloud.example.com/music/%2F%2Fadmin"))
            assertFalse(WebDavAuth.shouldAuthorize("https://cloud.example.com/music/%5c%5cadmin"))
            assertTrue(WebDavAuth.shouldAuthorize("https://cloud.example.com/music/Album/song.mp3"))
        } finally {
            WebDavAuth.update("", "", "")
        }
    }

    @Test
    fun rejectsCrossOriginCredentialsAndDowngradeHrefs() {
        listOf(
            "https://other.example.com/a.mp3",
            "https://cloud.example.com:8443/a.mp3",
            "http://cloud.example.com/a.mp3",
            "//other.example.com/a.mp3",
            "https://user:pass@cloud.example.com/a.mp3",
            "javascript:alert(1)",
        ).forEach { href ->
            try {
                WebDavClient.resolveHref("https://cloud.example.com/music", href)
                throw AssertionError("Unsafe WebDAV href was accepted: $href")
            } catch (_: IllegalArgumentException) {
                // Expected: server-provided resources must stay on the configured origin.
            }
        }
    }

    @Test
    fun coilAuth_attachesCredentialOnlyForTheServer() {
        WebDavAuth.update("https://cloud.example.com/music", "user", "pass")
        try {
            assertEquals(
                "Basic dXNlcjpwYXNz",
                WebDavCoilAuth.authHeaderFor("https://cloud.example.com/music/Album/cover.jpg"),
            )
            // Anything else passes through untouched.
            assertNull(WebDavCoilAuth.authHeaderFor("https://other.example.com/cover.jpg"))
            assertNull(WebDavCoilAuth.authHeaderFor("https://cloud.example.com:8443/cover.jpg"))
            assertNull(WebDavCoilAuth.authHeaderFor("http://cloud.example.com/cover.jpg"))
            assertNull(WebDavCoilAuth.authHeaderFor("not a url"))
            assertNull(WebDavCoilAuth.authHeaderFor(null))
            assertNull(WebDavCoilAuth.authHeaderFor(42))
            // A request carrying its own credential is never overridden.
            assertNull(
                WebDavCoilAuth.authHeaderFor(
                    "https://cloud.example.com/music/Album/cover.jpg",
                    NetworkHeaders.Builder().set("Authorization", "Bearer x").build(),
                ),
            )
        } finally {
            WebDavAuth.update("", "", "")
        }
    }

    @Test
    fun coilAuth_staysQuietWhenUnconfigured() {
        WebDavAuth.update("", "", "")
        assertNull(WebDavCoilAuth.authHeaderFor("https://cloud.example.com/music/Album/cover.jpg"))
    }

    @Test
    fun authorizesOnlyTheConfiguredOrigin() {
        WebDavAuth.update("https://cloud.example.com/music", "user", "pass")
        assertTrue(WebDavAuth.shouldAuthorize("https://cloud.example.com/music/a.mp3"))
        assertTrue(WebDavAuth.shouldAuthorize("https://cloud.example.com:443/music/a.mp3"))
        assertFalse(WebDavAuth.shouldAuthorize("http://cloud.example.com/Music/a.mp3"))
        assertFalse(WebDavAuth.shouldAuthorize("https://cloud.example.com:8443/Music/a.mp3"))
        assertFalse(WebDavAuth.shouldAuthorize("https://other.example.com/Music/a.mp3"))
        assertNotNull(WebDavAuth.authHeader)
        WebDavAuth.update("", "", "")
        assertFalse(WebDavAuth.shouldAuthorize("https://cloud.example.com/music/a.mp3"))
    }

    @Test
    fun derivesParentFolder() {
        assertEquals(
            "Album",
            WebDavRepository.parentFolderName("https://cloud.example.com/Music/Artist/Album/song.mp3"),
        )
    }

    @Test
    fun uploadFileName_prefersArtistTitle() {
        assertEquals(
            "Artist - Title.mp3",
            WebDavClient.uploadFileName("Title", "Artist", "mp3"),
        )
    }

    @Test
    fun uploadFileName_dropsUnknownArtistAndSanitizes() {
        assertEquals(
            "Title _ Live.flac",
            WebDavClient.uploadFileName("Title / Live", "Unknown Artist", "FLAC"),
        )
    }

    @Test
    fun uploadFileName_blankFallsBack() {
        assertEquals("track.mp3", WebDavClient.uploadFileName("  ", "", ""))
    }

    @Test
    fun resolveNumberedName_incrementsCaseInsensitively() {
        assertEquals(
            "Title.mp3",
            WebDavClient.resolveNumberedName("Title", "mp3", emptySet()),
        )
        assertEquals(
            "Title (2).mp3",
            WebDavClient.resolveNumberedName(
                "Title", "mp3", setOf("title.MP3", "Title (1).mp3"),
            ),
        )
    }

    @Test
    fun joinUrl_encodesSegments() {
        assertEquals(
            "https://cloud.example.com/Music/Artist%20-%20Title.mp3",
            WebDavClient.joinUrl("https://cloud.example.com/Music/", "Artist - Title.mp3"),
        )
    }

    @Test
    fun `exists maps 200 and 404, put honors If-None-Match`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val base = server.url("/Music").toString().trimEnd('/')
            val target = "$base/Artist%20-%20Title.mp3"

            server.enqueue(MockResponse().setResponseCode(404))
            assertEquals(false, WebDavClient.exists(target, "", "").getOrThrow())

            server.enqueue(MockResponse().setResponseCode(201))
            var progress = -1L
            assertEquals(
                WebDavClient.PutResult.Uploaded,
                WebDavClient.putFile(
                    fileUrl = target,
                    stream = "hello".byteInputStream(),
                    contentLength = 5,
                    mimeType = "audio/mpeg",
                    username = "", password = "",
                    overwrite = false,
                    onProgress = { progress = it },
                ).getOrThrow(),
            )
            assertEquals(5L, progress)
            server.takeRequest() // HEAD from exists() above
            val put = server.takeRequest() // the PUT itself
            assertEquals("PUT", put.method)
            assertEquals("*", put.getHeader("If-None-Match"))

            server.enqueue(MockResponse().setResponseCode(412))
            assertEquals(
                WebDavClient.PutResult.AlreadyExists,
                WebDavClient.putFile(
                    fileUrl = target,
                    stream = "hello".byteInputStream(),
                    contentLength = 5,
                    mimeType = "audio/mpeg",
                    username = "", password = "",
                    overwrite = false,
                ).getOrThrow(),
            )
            server.takeRequest() // the refused PUT

            server.enqueue(MockResponse().setResponseCode(204))
            assertEquals(
                WebDavClient.PutResult.Uploaded,
                WebDavClient.putFile(
                    fileUrl = target,
                    stream = "hello".byteInputStream(),
                    contentLength = 5,
                    mimeType = "audio/mpeg",
                    username = "", password = "",
                    overwrite = true,
                ).getOrThrow(),
            )
            assertNull(server.takeRequest().getHeader("If-None-Match"))
        }
    }

    @Test
    fun detectsImageFiles() {
        assertTrue(WebDavClient.isImageFile("cover.jpg"))
        assertTrue(WebDavClient.isImageFile("Folder.PNG"))
        assertTrue(WebDavClient.isImageFile("art.webp"))
        assertFalse(WebDavClient.isImageFile("song.mp3"))
        assertFalse(WebDavClient.isImageFile("notes.txt"))
    }

    @Test
    fun artworkFor_prefersConventionalCovers() {
        fun img(name: String) = WebDavClient.Entry(
            url = "https://cloud.example.com/Music/Album/$name",
            displayName = name,
            isCollection = false,
            contentType = "image/jpeg",
        )
        val siblings = listOf(img("IMG_1234.jpg"), img("cover.jpg"), img("back.jpg"))
        assertEquals(
            // WebDAV paths can be case-sensitive; keep the exact folder case
            // supplied by the server rather than lowercasing "Music".
            "https://cloud.example.com/Music/Album/cover.jpg",
            WebDavRepository.artworkFor("https://cloud.example.com/Music/Album/song.mp3", siblings),
        )
    }

    @Test
    fun artworkFor_fallsBackToFirstAlphabetical() {
        fun img(name: String) = WebDavClient.Entry(
            url = "https://cloud.example.com/Music/Album/$name",
            displayName = name,
            isCollection = false,
            contentType = "image/jpeg",
        )
        assertEquals(
            "https://cloud.example.com/Music/Album/a.jpg",
            WebDavRepository.artworkFor(
                "https://cloud.example.com/Music/Album/song.mp3",
                listOf(img("z.jpg"), img("a.jpg")),
            ),
        )
        assertNull(
            WebDavRepository.artworkFor("https://cloud.example.com/Music/Album/song.mp3", emptyList()),
        )
    }

    @Test
    fun `listLibrary collects audio and sibling images`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val rootXml = multistatus(
                collection("Music"),
                file("Music/song.mp3", "audio/mpeg"),
                file("Music/cover.jpg", "image/jpeg"),
                collection("Music/Live"),
            )
            val liveXml = multistatus(file("Music/Live/take.flac", "audio/flac"))
            server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest) =
                    MockResponse().setResponseCode(207).setBody(
                        if (request.path?.contains("Live") == true) liveXml else rootXml,
                    )
            }
            val rootEntries = WebDavClient.parseMultistatus(rootXml, server.url("/Music").toString())
            assertTrue(
                "The PROPFIND parser must retain the child folder: $rootEntries",
                rootEntries.any { it.isCollection && it.displayName == "Live" },
            )
            val listing = WebDavClient.listLibrary(server.url("/Music").toString(), "", "").getOrThrow()
            val requestedPaths = (0 until server.requestCount).map { server.takeRequest()?.path }
            assertEquals(
                "WebDAV traversal should include the Live folder; requests=$requestedPaths",
                2,
                listing.audio.size,
            )
            assertEquals(1, listing.images.size)
            assertEquals("cover.jpg", listing.images.single().displayName)
        }
    }

    private fun multistatus(vararg rows: String): String = """<?xml version="1.0" encoding="utf-8"?>
<d:multistatus xmlns:d="DAV:">
${rows.joinToString("\n")}
</d:multistatus>
""".trimIndent()

    private fun collection(href: String): String = """
  <d:response>
    <d:href>/$href/</d:href>
    <d:propstat><d:prop>
      <d:displayname>${href.substringAfterLast('/')}</d:displayname>
      <d:resourcetype><d:collection/></d:resourcetype>
    </d:prop></d:propstat>
  </d:response>""".trimIndent()

    private fun file(href: String, mime: String): String = """
  <d:response>
    <d:href>/$href</d:href>
    <d:propstat><d:prop>
      <d:displayname>${href.substringAfterLast('/')}</d:displayname>
      <d:resourcetype/>
      <d:getcontenttype>$mime</d:getcontenttype>
    </d:prop></d:propstat>
  </d:response>""".trimIndent()

    @Test
    fun `ensureCollection tolerates an existing folder`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val dir = server.url("/Music").toString()
            server.enqueue(MockResponse().setResponseCode(405))
            WebDavClient.ensureCollection(dir, "", "").getOrThrow()
            assertEquals("MKCOL", server.takeRequest().method)
        }
    }
}
