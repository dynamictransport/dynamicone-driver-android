package com.dynamictransport.dynamicone.domain.rules

import com.dynamictransport.dynamicone.domain.model.HelpVideoStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HelpVideoRulesTest {

    private val steps = listOf(HelpVideoStep(0, "a"), HelpVideoStep(11_600, "b"), HelpVideoStep(50_400, "c"))

    @Test
    fun `the step on screen is the last one that has begun`() {
        assertEquals(0, HelpVideoRules.stepIndexAt(steps, 0))
        assertEquals(0, HelpVideoRules.stepIndexAt(steps, 11_599))
        assertEquals(1, HelpVideoRules.stepIndexAt(steps, 11_600))
        assertEquals(2, HelpVideoRules.stepIndexAt(steps, 999_000))
    }

    @Test
    fun `before the first step begins the first step is shown, and a video without steps has none`() {
        assertEquals(0, HelpVideoRules.stepIndexAt(listOf(HelpVideoStep(3_000, "late start")), 500))
        assertEquals(-1, HelpVideoRules.stepIndexAt(emptyList(), 500))
    }

    @Test
    fun `previous and next jump to the start of a step that exists`() {
        assertEquals(11_600L, HelpVideoRules.stepStartMillis(steps, 1))
        assertNull(HelpVideoRules.stepStartMillis(steps, -1))
        assertNull(HelpVideoRules.stepStartMillis(steps, 3))
    }

    @Test
    fun `the videos are asked for in the app's own language, not in the phone's`() {
        assertEquals("tr", HelpVideoRules.requestLanguage(appLanguage = "tr", phoneLanguage = "en"))
        assertEquals("ru", HelpVideoRules.requestLanguage(appLanguage = "RU", phoneLanguage = "tr"))
    }

    @Test
    fun `without an app language the phone language is asked for, and English when there is none`() {
        assertEquals("de", HelpVideoRules.requestLanguage(appLanguage = null, phoneLanguage = "de"))
        assertEquals("pl", HelpVideoRules.requestLanguage(appLanguage = "", phoneLanguage = "pl"))
        assertEquals("en", HelpVideoRules.requestLanguage(appLanguage = null, phoneLanguage = ""))
        assertEquals("en", HelpVideoRules.requestLanguage(appLanguage = "t r", phoneLanguage = null))
    }

    @Test
    fun `only a 64 digit hex value is a SHA-256`() {
        assertTrue(HelpVideoRules.isSha256("A".repeat(64)))
        assertTrue(HelpVideoRules.isSha256("0123456789abcdef".repeat(4)))
        assertFalse(HelpVideoRules.isSha256("A".repeat(63)))
        assertFalse(HelpVideoRules.isSha256("G".repeat(64)))
        assertFalse(HelpVideoRules.isSha256(null))
    }

    @Test
    fun `a file larger than a screen recording needs is not downloaded`() {
        assertTrue(HelpVideoRules.isDownloadable(null))
        assertTrue(HelpVideoRules.isDownloadable(HelpVideoRules.MAX_VIDEO_BYTES))
        assertFalse(HelpVideoRules.isDownloadable(HelpVideoRules.MAX_VIDEO_BYTES + 1))
        assertFalse(HelpVideoRules.isDownloadable(0))
    }
}
