package com.scalper.bot.data

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateReleaseTest {
    @Test
    fun readsTheBuildNumberFromReleaseTags() {
        assertEquals(1017L, AppUpdateManager.buildNumber("v1.1.1017"))
        assertEquals(-1L, AppUpdateManager.buildNumber("nightly"))
    }

    @Test
    fun picksTheHighestPublishedBuildWhateverTheListOrder() {
        val releases = JSONArray(
            """[{"tag_name":"v1.1.1015"},{"tag_name":"v1.1.1017"},{"tag_name":"v1.1.2000","draft":true},{"tag_name":"v1.1.992"}]"""
        )
        assertEquals("v1.1.1017", AppUpdateManager.newestRelease(releases)?.getString("tag_name"))
        assertNull(AppUpdateManager.newestRelease(JSONArray()))
    }

    @Test
    fun explainsHowToMoveAcrossAppIds() {
        val message = AppUpdateManager.packageMismatchMessage("com.scalper.bot", "com.jpsigmafx.app")
        assertTrue(message.contains("com.jpsigmafx.app"))
        assertTrue(message.contains("install the new APK once"))
    }
}
