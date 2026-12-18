package com.music.bitchord

import com.music.bitchord.ui.components.SongRowSwipeAction
import com.music.bitchord.ui.components.songRowSwipeAction
import kotlin.test.Test
import kotlin.test.assertEquals

class PlaylistSwipeActionTest {

    @Test
    fun `left swipe removes only when current row is editable`() {
        assertEquals(SongRowSwipeAction.REMOVE, songRowSwipeAction(-240f, canRemove = true))
        assertEquals(SongRowSwipeAction.QUEUE, songRowSwipeAction(-240f, canRemove = false))
    }

    @Test
    fun `right swipe always keeps its queue action`() {
        assertEquals(SongRowSwipeAction.QUEUE, songRowSwipeAction(240f, canRemove = true))
        assertEquals(SongRowSwipeAction.QUEUE, songRowSwipeAction(240f, canRemove = false))
    }

    @Test
    fun `zero offset does not request playlist removal`() {
        assertEquals(SongRowSwipeAction.QUEUE, songRowSwipeAction(0f, canRemove = true))
    }
}
