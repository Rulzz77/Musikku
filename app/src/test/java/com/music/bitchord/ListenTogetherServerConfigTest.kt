package com.music.bitchord

import com.music.bitchord.data.listentogether.ListenTogether
import com.music.bitchord.data.listentogether.health
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ListenTogetherServerConfigTest {
    @Test
    fun `blank build default does not probe an upstream service`() = runBlocking {
        var defaultProbeCalled = false
        val (resolvedServer, state) = ListenTogether.resolveServerConnection(
            customServer = "",
            defaultServer = "",
            probeCustom = { error("A blank custom server must not be probed") },
            probeDefault = {
                defaultProbeCalled = true
                error("A blank default server must not be probed")
            },
        )

        assertEquals("", resolvedServer)
        assertEquals(ListenTogether.Health.OFFLINE, state.health)
        assertFalse(defaultProbeCalled)
    }
}
