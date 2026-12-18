package com.music.bitchord

import com.music.bitchord.ui.components.SongRowSwipeAction
import com.music.bitchord.ui.components.songRowSwipeAction
import kotlin.test.Test
import kotlin.test.assertEquals

class PlaylistSwipeActionTest {

    @Test
    fun `left swipe removes only after threshold on editable rows`() {
        assertEquals(SongRowSwipeAction.NONE, songRowSwipeAction(-449f, 1_000f, canRemove = true))
        assertEquals(SongRowSwipeAction.REMOVE, songRowSwipeAction(-450f, 1_000f, canRemove = true))
        assertEquals(SongRowSwipeAction.QUEUE, songRowSwipeAction(-450f, 1_000f, canRemove = false))
    }

    @Test
    fun `right swipe always keeps its queue action after threshold`() {
        assertEquals(SongRowSwipeAction.NONE, songRowSwipeAction(449f, 1_000f, canRemove = true))
        assertEquals(SongRowSwipeAction.QUEUE, songRowSwipeAction(450f, 1_000f, canRemove = true))
        assertEquals(SongRowSwipeAction.QUEUE, songRowSwipeAction(450f, 1_000f, canRemove = false))
    }

    @Test
    fun `zero offset and unmeasured rows never trigger an action`() {
        assertEquals(SongRowSwipeAction.NONE, songRowSwipeAction(0f, 1_000f, canRemove = true))
        assertEquals(SongRowSwipeAction.NONE, songRowSwipeAction(-500f, 0f, canRemove = true))
    }
}
