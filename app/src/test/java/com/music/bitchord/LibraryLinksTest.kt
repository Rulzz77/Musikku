package com.music.bitchord

import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.smb.SmbConfig
import com.music.bitchord.data.webdav.WebDavConfig
import com.music.bitchord.ui.screens.CACHE_FOLDER_BROWSE_ID
import com.music.bitchord.ui.screens.SPOTIFY_BROWSE_ID
import com.music.bitchord.ui.screens.deviceFolderIcon
import com.music.bitchord.ui.screens.libraryLinkIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class LibraryLinksTest {
    private fun ids(
        signedIn: Boolean = false,
        cache: Boolean = false,
        webdav: Boolean = false,
        smb: Boolean = false,
        spotify: Boolean = false,
    ) = libraryLinkIds(signedIn, cache, webdav, smb, spotify)

    @Test
    fun signedInLibraryShowsSavedSongsFirst() {
        assertEquals(
            listOf(YtMusicRepository.LIBRARY_SONGS, "local:downloads", "local:all"),
            ids(signedIn = true),
        )
    }

    @Test
    fun signedOutLibraryKeepsDeviceFoldersWithoutAccountRows() {
        assertEquals(listOf("local:downloads", "local:all"), ids())
    }

    @Test
    fun optionalLibraryRowsKeepTheirExistingVisibilityRules() {
        assertEquals(
            listOf(
                YtMusicRepository.LIBRARY_SONGS,
                "local:downloads",
                "local:all",
                CACHE_FOLDER_BROWSE_ID,
                WebDavConfig.BROWSE_ID,
                SmbConfig.BROWSE_ID,
                SPOTIFY_BROWSE_ID,
            ),
            ids(signedIn = true, cache = true, webdav = true, smb = true, spotify = true),
        )
    }

    @Test
    fun savedSongsFolderHasAnIcon() {
        assertNotNull(deviceFolderIcon(YtMusicRepository.LIBRARY_SONGS))
    }
}
