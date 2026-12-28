package com.bydmate.app.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckerVersionTest {

    @Test
    fun `letter-suffixed release is newer than the same plain version`() {
        assertTrue(UpdateChecker.isNewerVersion("0.6.8c", "0.6.8"))
        assertTrue(UpdateChecker.isNewerVersion("0.6.8a", "0.6.8"))
        assertFalse(UpdateChecker.isNewerVersion("0.6.8", "0.6.8c"))
        assertFalse(UpdateChecker.isNewerVersion("0.6.8c", "0.6.8c"))
    }

    @Test
    fun `letter-suffixed versions compare alphabetically and do not poison the numeric parts`() {
        assertTrue(UpdateChecker.isNewerVersion("0.6.8b", "0.6.8a"))
        assertTrue(UpdateChecker.isNewerVersion("0.6.8d", "0.6.8c"))
        assertFalse(UpdateChecker.isNewerVersion("0.6.8a", "0.6.8b"))
        // Regression: "8c".toIntOrNull() used to drop the whole third component, so 0.6.6
        // and 0.6.8 users were told 0.6.8c was not newer and saw no update.
        assertTrue(UpdateChecker.isNewerVersion("0.6.8c", "0.6.6"))
        assertTrue(UpdateChecker.isNewerVersion("0.6.8c", "0.6.7"))
        assertTrue(UpdateChecker.isNewerVersion("0.6.8c", "0.6.8a"))
    }

    @Test
    fun `numeric four-part release is newer than suffix and suffix releases`() {
        assertTrue(UpdateChecker.isNewerVersion("0.6.8.1", "0.6.8"))
        assertTrue(UpdateChecker.isNewerVersion("0.6.8.1", "0.6.8c"))
        assertTrue(UpdateChecker.isNewerVersion("0.6.8.1", "0.6.6"))
        assertFalse(UpdateChecker.isNewerVersion("0.6.8c", "0.6.8.1"))
        assertTrue(UpdateChecker.isNewerVersion("0.6.9", "0.6.8c"))
        assertFalse(UpdateChecker.isNewerVersion("0.6.8c", "0.6.9"))
    }

    @Test
    fun `tags with v prefix are accepted`() {
        assertTrue(UpdateChecker.isNewerVersion("v0.6.8c", "0.6.8"))
        assertFalse(UpdateChecker.isNewerVersion("v0.6.8c", "0.6.8c"))
    }
}
