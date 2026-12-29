package com.flyboybyte.pitchpipe

import com.flyboybyte.shared.Updater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class UpdaterTest {
    @Test
    fun installAnswerReachesTheReceiver() {
        val app = RuntimeEnvironment.getApplication()
        val found = app.packageManager.queryBroadcastReceivers(Updater.statusIntent(app), 0)
        assertEquals(1, found.size)
        assertEquals("com.flyboybyte.shared.UpdateReceiver", found[0].activityInfo.name)
    }

    @Test
    fun versionsCompareByNumber() {
        assertTrue(Updater.isNewer("1.10.0", "1.9.2"))
        assertFalse(Updater.isNewer("1.0.0", "1.0.0"))
        assertFalse(Updater.isNewer("1.0.0", "1.0.1"))
    }

    @Test
    fun picksTheNewestFullReleaseOfThisApp() {
        fun rel(tag: String, pre: Boolean = false) = """{"tag_name":"$tag","draft":false,"prerelease":$pre,"body":"## What's new\n- x","assets":[
          {"name":"A.apk","size":10,"browser_download_url":"https://github.com/o/r/releases/download/$tag/A.apk"},
          {"name":"A.apk.sha256","size":5,"browser_download_url":"https://github.com/o/r/releases/download/$tag/A.apk.sha256"}]}"""
        val json = "[" + listOf(rel("pitchpipe-v1.1.1"), rel("voicestudio-v9.0.0"), rel("pitchpipe-v2.0.0", pre = true), rel("pitchpipe-v1.0.0")).joinToString(",") + "]"
        assertEquals("1.1.1", Updater.newest(json, "pitchpipe-v")!!.version)
        assertEquals("9.0.0", Updater.newest(json, "voicestudio-v")!!.version)
    }
}
