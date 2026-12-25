package com.music.bitchord

import com.music.bitchord.data.model.Song
import com.music.bitchord.playback.groupAutoplayVersions
import org.junit.Assert.assertEquals
import org.junit.Test

class AutoplayVersionsTest {
    private fun song(title: String, artist: String = "Radiohead", video: Boolean = false) =
        Song(
            videoId = "$title-$artist-$video",
            title = title,
            artist = artist,
            thumbnailUrl = null,
            isVideo = video,
        )

    @Test
    fun groupsRecognizedAlternateCutsAndKeepsOriginalPosition() {
        val candidates = listOf(
            song("Creep (Live)"),
            song("No Surprises"),
            song("Creep (Acoustic)"),
            song("Creep"),
        )
        assertEquals(
            listOf("Creep", "No Surprises"),
            groupAutoplayVersions(emptyList(), candidates).map { it.title },
        )
    }

    @Test
    fun doesNotGroupTitlesThatOnlyShareAWordPrefix() {
        val candidates = listOf(song("Love"), song("Love Story"), song("Lover"))
        assertEquals(
            listOf("Love", "Love Story", "Lover"),
            groupAutoplayVersions(emptyList(), candidates).map { it.title },
        )
    }

    @Test
    fun remixAndCoverRemainDistinctRecordings() {
        val candidates = listOf(song("Creep"), song("Creep (Remix)"), song("Creep (Cover)"))
        assertEquals(
            listOf("Creep", "Creep (Remix)", "Creep (Cover)"),
            groupAutoplayVersions(emptyList(), candidates).map { it.title },
        )
    }

    @Test
    fun doesNotGroupSameTitleFromDifferentArtists() {
        val candidates = listOf(song("Perfect", "Ed Sheeran"), song("Perfect", "One Direction"))
        assertEquals(2, groupAutoplayVersions(emptyList(), candidates).size)
    }

    @Test
    fun queuedSongBlocksItsAlternateWithoutChangingTheQueue() {
        val queued = song("Creep")
        val existing = mutableListOf(queued)
        val result = groupAutoplayVersions(
            existing = existing,
            candidates = listOf(song("Creep (Live)"), song("No Surprises")),
        )
        assertEquals(listOf("Creep"), existing.map { it.title })
        assertEquals(listOf("No Surprises"), result.map { it.title })
    }

    @Test
    fun prefersAudioAndBaseTitleOverAnEarlierVideoAlternate() {
        val result = groupAutoplayVersions(
            existing = emptyList(),
            candidates = listOf(song("Creep (Live)", video = true), song("Creep")),
        )
        assertEquals(listOf("Creep"), result.map { it.title })
        assertEquals(false, result.single().isVideo)
    }

    @Test
    fun groupsKnownDashedSuffixButPreservesOtherDashTitles() {
        val candidates = listOf(
            song("No Surprises - Live"),
            song("No Surprises"),
            song("New - York"),
        )
        assertEquals(
            listOf("No Surprises", "New - York"),
            groupAutoplayVersions(emptyList(), candidates).map { it.title },
        )
    }

    @Test
    fun groupsPlainTrailingVersionLabelWithoutTreatingTitlePrefixesAsVersions() {
        val candidates = listOf(song("Creep Live"), song("Creep"), song("Love Story"))
        assertEquals(
            listOf("Creep", "Love Story"),
            groupAutoplayVersions(emptyList(), candidates).map { it.title },
        )
    }

    @Test
    fun preservesVideoPreferenceForMusicVideoRadio() {
        val result = groupAutoplayVersions(
            existing = emptyList(),
            candidates = listOf(song("Creep (Live)"), song("Creep (Official Video)", video = true)),
            preferVideos = true,
        )
        assertEquals(1, result.size)
        assertEquals(true, result.single().isVideo)
    }
}
