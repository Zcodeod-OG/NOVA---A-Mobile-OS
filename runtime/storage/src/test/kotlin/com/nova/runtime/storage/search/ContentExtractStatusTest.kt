package com.nova.runtime.storage.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContentExtractStatusTest {

    @Test
    fun needsForceExtraction_retriesFailedEmptyAndHtmlBodies() {
        assertTrue(
            ContentExtractStatus.needsForceExtraction(ContentExtractStatus.FAILED, ""),
        )
        assertTrue(
            ContentExtractStatus.needsForceExtraction(ContentExtractStatus.EMPTY, ""),
        )
        assertTrue(
            ContentExtractStatus.needsForceExtraction(ContentExtractStatus.NOT_TRIED, null),
        )
        assertTrue(
            ContentExtractStatus.needsForceExtraction(
                ContentExtractStatus.SUCCESS,
                "<html><body>menu</body></html>",
            ),
        )
        assertFalse(
            ContentExtractStatus.needsForceExtraction(
                ContentExtractStatus.SUCCESS,
                "WEEKLY MESS MENU\nMonday lunch",
            ),
        )
    }

    @Test
    fun debugLabel_surfacesFilenameUsefulExtractStatus() {
        assertEquals(
            "128 chars extracted",
            ContentExtractStatus.debugLabel(ContentExtractStatus.SUCCESS, 128),
        )
        assertEquals(
            "0 chars extracted",
            ContentExtractStatus.debugLabel(ContentExtractStatus.EMPTY, 0),
        )
        assertEquals(
            "extract failed — will retry",
            ContentExtractStatus.debugLabel(ContentExtractStatus.FAILED, 0),
        )
        assertEquals(
            "extract pending",
            ContentExtractStatus.debugLabel(ContentExtractStatus.NOT_TRIED, 0),
        )
        assertNull(ContentExtractStatus.debugLabel(null, 0))
    }

    @Test
    fun emptyRetryCoolsDown_butFailedNeverDoes() {
        val now = 100_000_000L
        val recent = now - 1_000L
        val old = now - ContentExtractStatus.EMPTY_RETRY_COOLDOWN_MS

        assertTrue(ContentExtractStatus.isEmptyRetryCoolingDown(ContentExtractStatus.EMPTY, recent, now))
        assertFalse(ContentExtractStatus.isEmptyRetryCoolingDown(ContentExtractStatus.EMPTY, old, now))
        assertFalse(ContentExtractStatus.isEmptyRetryCoolingDown(ContentExtractStatus.EMPTY, null, now))
        assertFalse(ContentExtractStatus.isEmptyRetryCoolingDown(ContentExtractStatus.FAILED, recent, now))
    }
}
