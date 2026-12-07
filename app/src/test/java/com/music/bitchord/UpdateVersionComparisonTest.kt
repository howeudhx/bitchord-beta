package com.music.bitchord

import com.music.bitchord.data.AppUpdateChecker
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateVersionComparisonTest {

    @Test
    fun `a beta is not offered the release it is a build of`() {
        assertFalse(AppUpdateChecker.isNewer("1.10.1", "1.10.1-beta2"))
        assertFalse(AppUpdateChecker.isNewer("v1.10.1", "1.10.1-beta2"))
        assertFalse(AppUpdateChecker.isNewer("1.10.1", "1.10.1"))
    }

    @Test
    fun `numbers compare as numbers, not as strings`() {
        assertTrue(AppUpdateChecker.isNewer("1.10", "1.9"))
        assertTrue(AppUpdateChecker.isNewer("1.10.2", "1.10.1-beta4"))
        assertFalse(AppUpdateChecker.isNewer("1.9.9", "1.10"))
    }

    @Test
    fun `a missing part counts as zero`() {
        assertFalse(AppUpdateChecker.isNewer("1.10", "1.10.0"))
        assertTrue(AppUpdateChecker.isNewer("1.10.1", "1.10"))
    }
}
