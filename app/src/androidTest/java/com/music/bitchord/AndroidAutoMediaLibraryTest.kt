package com.music.bitchord

import android.content.ComponentName
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaBrowser
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.util.concurrent.ListenableFuture
import com.music.bitchord.playback.PlaybackService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class AndroidAutoMediaLibraryTest {

    private lateinit var mediaBrowser: MediaBrowser

    @Volatile
    private var pendingSearchResultLatch: CountDownLatch? = null

    @Volatile
    private var latestSearchResultCount = -1

    private val mediaBrowserListener = object : MediaBrowser.Listener {
        override fun onSearchResultChanged(
            browser: MediaBrowser,
            query: String,
            itemCount: Int,
            params: androidx.media3.session.MediaLibraryService.LibraryParams?,
        ) {
            if (query == "Adele") {
                latestSearchResultCount = itemCount
                pendingSearchResultLatch?.countDown()
            }
        }
    }

    @Before
    fun setup() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val latch = CountDownLatch(1)
        var browserInstance: MediaBrowser? = null

        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val future = MediaBrowser.Builder(context, token)
                .setListener(mediaBrowserListener)
                .buildAsync()
            future.addListener(
                {
                    browserInstance = future.get()
                    latch.countDown()
                },
                { command -> command.run() },
            )
        }

        assertTrue("MediaBrowser connection timed out", latch.await(10, TimeUnit.SECONDS))
        assertNotNull("MediaBrowser instance must not be null", browserInstance)
        mediaBrowser = browserInstance!!
    }

    @After
    fun tearDown() {
        pendingSearchResultLatch = null
        if (::mediaBrowser.isInitialized) {
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                mediaBrowser.release()
            }
        }
    }

    /**
     * Create MediaBrowser requests on its application looper, but await their
     * futures off the main thread so the service can deliver callbacks.
     */
    private suspend fun <T> awaitBrowserRequest(request: () -> ListenableFuture<T>): T {
        val future = withContext(Dispatchers.Main) { request() }
        return withContext(Dispatchers.IO) {
            future.get(20, TimeUnit.SECONDS)
        }
    }

    @Test
    fun testGetLibraryRoot() = runBlocking {
        val rootResult = awaitBrowserRequest {
            mediaBrowser.getLibraryRoot(/* params = */ null)
        }
        assertNotNull("Library root result must not be null", rootResult)
        assertNotNull("Library root item must not be null", rootResult.value)
        assertEquals("root", rootResult.value?.mediaId)
        assertTrue("Root must be browsable", rootResult.value?.mediaMetadata?.isBrowsable == true)
    }

    @Test
    fun testGetTopLevelChildren() = runBlocking {
        val childrenResult = awaitBrowserRequest {
            mediaBrowser.getChildren("root", /* page = */ 0, /* pageSize = */ 20, /* params = */ null)
        }
        assertNotNull("Children result must not be null", childrenResult)
        val items = childrenResult.value
        assertNotNull("Children list must not be null", items)
        assertTrue("Top-level children must not be empty", items!!.isNotEmpty())

        val expectedRootOrder = listOf("quick_picks", "recents", "playlists", "liked", "more")
        assertEquals("Root must expose the pinned Android Auto folders", expectedRootOrder, items.map { it.mediaId })
        items.forEach {
            assertTrue("Root child ${it.mediaId} must be browsable", it.mediaMetadata.isBrowsable == true)
        }
    }

    @Test
    fun testGetItem() = runBlocking {
        for (id in listOf("quick_picks", "recents", "playlists", "liked", "more")) {
            val itemResult = awaitBrowserRequest { mediaBrowser.getItem(id) }
            assertNotNull("Item result for $id must not be null", itemResult)
            assertNotNull("Item for $id must not be null", itemResult.value)
            assertEquals(id, itemResult.value?.mediaId)
        }
    }

    @Test
    fun testPaginationBoundaries() = runBlocking {
        val firstPage = awaitBrowserRequest {
            mediaBrowser.getChildren("root", 0, 2, null)
        }
        assertNotNull(firstPage.value)
        assertTrue(firstPage.value!!.size <= 2)

        val outOfRange = awaitBrowserRequest {
            mediaBrowser.getChildren("root", 99, 20, null)
        }
        assertNotNull(outOfRange.value)
        assertTrue(outOfRange.value!!.isEmpty())

        val overflowAttempt = awaitBrowserRequest {
            mediaBrowser.getChildren("root", Int.MAX_VALUE, 50, null)
        }
        assertNotNull(overflowAttempt.value)
        assertTrue(overflowAttempt.value!!.isEmpty())
    }

    @Test
    fun testSearchAndGetSearchResult() = runBlocking {
        val searchLatch = CountDownLatch(1)
        latestSearchResultCount = -1
        pendingSearchResultLatch = searchLatch

        try {
            val searchResponse = awaitBrowserRequest {
                mediaBrowser.search("Adele", null)
            }
            assertNotNull("Search request result must not be null", searchResponse)
            assertTrue(
                "MediaBrowser did not receive onSearchResultChanged for Adele",
                searchLatch.await(30, TimeUnit.SECONDS),
            )
            assertTrue(
                "Search result count must be reported, including an empty result",
                latestSearchResultCount >= 0,
            )

            val results = awaitBrowserRequest {
                mediaBrowser.getSearchResult("Adele", 0, 10, null)
            }
            assertNotNull("Search result should not be null", results)
            assertNotNull("Search result items should not be null", results.value)
        } finally {
            pendingSearchResultLatch = null
        }
    }
}
