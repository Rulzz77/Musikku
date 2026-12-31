package com.music.bitchord.ui.screens

import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.SongSort
import org.junit.Assert.assertEquals
import org.junit.Test

class SongSortTest {
    private fun song(id:String,title:String,artist:String,album:String?,duration:String?)=Song(
        videoId=id,title=title,artist=artist,thumbnailUrl=null,albumName=album,durationText=duration,
    )
    private val songs=listOf(
        song("1","Long Song","Zed","Zulu","5:00"),
        song("2","Short Song","Ada","Alpha","2:00"),
        song("3","Middle Song","Mira","Beta","3:30"),
        song("4","Unknown","Ada",null,null),
    )
    @Test fun artistSortIsCaseInsensitive() {
        assertEquals(listOf("2","4","3","1"),songs.sortedForDetail(SongSort.ARTIST_ASC).map{it.videoId})
        assertEquals(listOf("1","3","2","4"),songs.sortedForDetail(SongSort.ARTIST_DESC).map{it.videoId})
    }
    @Test fun albumSortKeepsUnknownAlbumsLast() {
        assertEquals(listOf("2","3","1","4"),songs.sortedForDetail(SongSort.ALBUM_ASC).map{it.videoId})
        assertEquals(listOf("1","3","2","4"),songs.sortedForDetail(SongSort.ALBUM_DESC).map{it.videoId})
    }
    @Test fun durationSortKeepsUnknownDurationsLast() {
        assertEquals(listOf("2","3","1","4"),songs.sortedForDetail(SongSort.DURATION_ASC).map{it.videoId})
        assertEquals(listOf("1","3","2","4"),songs.sortedForDetail(SongSort.DURATION_DESC).map{it.videoId})
    }
    @Test fun defaultAndTitleOrdersStayUnchanged() {
        assertEquals(songs,songs.sortedForDetail(SongSort.DEFAULT))
        assertEquals(listOf("1","3","2","4"),songs.sortedForDetail(SongSort.TITLE_ASC).map{it.videoId})
        assertEquals(listOf("4","2","3","1"),songs.sortedForDetail(SongSort.TITLE_DESC).map{it.videoId})
    }
}