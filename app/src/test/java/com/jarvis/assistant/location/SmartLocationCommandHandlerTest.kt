package com.jarvis.assistant.location

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartLocationCommandHandlerTest {

    @Test
    fun detectsLocationQueries() {
        assertTrue(SmartLocationCommandHandler.isLocationCommand("JARVIS, naa location nunchi Hyderabad entha distance?"))
        assertTrue(SmartLocationCommandHandler.isLocationCommand("Nearest petrol bunk ekkada?"))
        assertTrue(SmartLocationCommandHandler.isLocationCommand("Naa current location cheppu."))
        assertTrue(SmartLocationCommandHandler.isLocationCommand("Hyderabad ki road distance entha?"))
        assertTrue(SmartLocationCommandHandler.isLocationCommand("Railway station daggariki vachinappudu remind cheyyi."))
    }

    @Test
    fun doesNotHijackNormalMessages() {
        assertFalse(SmartLocationCommandHandler.isLocationCommand("play a song"))
        assertFalse(SmartLocationCommandHandler.isLocationCommand("remind me to call mom tomorrow"))
        assertFalse(SmartLocationCommandHandler.isLocationCommand("open YouTube"))
    }
}
