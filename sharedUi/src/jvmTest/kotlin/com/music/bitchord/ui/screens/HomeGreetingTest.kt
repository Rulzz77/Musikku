package com.music.bitchord.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Test

class HomeGreetingTest {
    @Test
    fun `morning greeting starts at five and ends before eleven`() {
        assertEquals(HomeGreeting.NIGHT, homeGreetingForHour(4))
        assertEquals(HomeGreeting.MORNING, homeGreetingForHour(5))
        assertEquals(HomeGreeting.MORNING, homeGreetingForHour(10))
    }

    @Test
    fun `afternoon greeting covers eleven through fourteen`() {
        assertEquals(HomeGreeting.AFTERNOON, homeGreetingForHour(11))
        assertEquals(HomeGreeting.AFTERNOON, homeGreetingForHour(14))
    }

    @Test
    fun `evening greeting covers fifteen through seventeen`() {
        assertEquals(HomeGreeting.EVENING, homeGreetingForHour(15))
        assertEquals(HomeGreeting.EVENING, homeGreetingForHour(17))
    }

    @Test
    fun `night greeting covers eighteen through four including midnight`() {
        assertEquals(HomeGreeting.NIGHT, homeGreetingForHour(18))
        assertEquals(HomeGreeting.NIGHT, homeGreetingForHour(23))
        assertEquals(HomeGreeting.NIGHT, homeGreetingForHour(0))
        assertEquals(HomeGreeting.NIGHT, homeGreetingForHour(3))
    }
}
