package com.music.bitchord

import com.music.bitchord.data.AppUpdateChecker
import com.music.bitchord.data.update.ReleaseChannel
import com.music.bitchord.data.update.UpdateFeed
import com.music.bitchord.ui.screens.UpdateStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateFeedTest {

    private val document = """
        {
          "enabled": true,
          "version": "1.7",
          "channel": "Stable",
          "isNightly": false,
          "forceUpdate": true,
          "downloadUrl": "https://github.com/howeudhx/bitchord-beta/releases/download/v1.7/Loerka-Music-1.7-arm64-v8a.apk",
          "title": "Test",
          "notes": "Test Anagin"
        }
    """.trimIndent()

    @Test
    fun readsEveryFieldOfTheDocument() {
        val release = UpdateFeed.document(document)?.release
        assertNotNull(release)
        release!!
        assertEquals("1.7", release.version)
        assertEquals("Stable", release.channel)
        assertFalse(release.isNightly)
        assertTrue(release.forceUpdate)
        assertTrue(release.downloadUrl.endsWith(".apk"))
        assertEquals("Test", release.title)
        assertEquals("Test Anagin", release.notes)
        assertEquals(ReleaseChannel.STABLE, release.releaseChannel)
    }

    @Test
    fun disabledSwitchesEveryNoticeOff() {
        val off = document.replace("\"enabled\": true", "\"enabled\": false")
        assertNull(UpdateFeed.decide(UpdateFeed.document(off), "1.5.5"))
    }

    @Test
    fun offersOnlyAVersionNewerThanTheBuildRunning() {
        val doc = UpdateFeed.document(document)
        assertNotNull(UpdateFeed.decide(doc, "1.5.5"))
        assertNull(UpdateFeed.decide(doc, "1.7"))
        assertNull(UpdateFeed.decide(doc, "1.8"))
        assertNull(UpdateFeed.decide(doc, "1.7.1"))
    }

    @Test
    fun aBuildAheadOfTheDocumentIsNeverOfferedItsOwnPast() {
        // The document is a version behind a test build: nothing to install.
        assertNull(UpdateFeed.decide(UpdateFeed.document(document), "2"))
    }

    @Test
    fun theDocumentDecidesForceAndChannel() {
        val nightly = document
            .replace("\"channel\": \"Stable\"", "\"channel\": \"nightly\"")
            .replace("\"forceUpdate\": true", "\"forceUpdate\": false")
        val release = UpdateFeed.decide(UpdateFeed.document(nightly), "1.5.5")
        assertNotNull(release)
        assertFalse(release!!.forceUpdate)
        assertEquals(ReleaseChannel.NIGHTLY, release.releaseChannel)
    }

    @Test
    fun isNightlySaysNightlyWhateverTheChannelStringIs() {
        val release = UpdateFeed.decide(
            UpdateFeed.document(document.replace("\"isNightly\": false", "\"isNightly\": true")),
            "1.5.5",
        )
        assertEquals(ReleaseChannel.NIGHTLY, release!!.releaseChannel)
    }

    @Test
    fun readsStringsWhereBooleansAndNumbersWereDescribed() {
        val loose = document
            .replace("\"enabled\": true", "\"enabled\": \"true\"")
            .replace("\"version\": \"1.7\"", "\"version\": 2")
            .replace("\"forceUpdate\": true", "\"forceUpdate\": \"false\"")
        val parsed = UpdateFeed.document(loose)
        assertNotNull(parsed)
        assertTrue(parsed!!.enabled)
        assertEquals("2", parsed.release?.version)
        assertFalse(parsed.release!!.forceUpdate)
    }

    @Test
    fun unknownKeysAreIgnored() {
        val extra = document.replace("\"title\": \"Test\",", "\"title\": \"Test\", \"rollout\": 42, \"tags\": [\"a\"],")
        assertEquals("Test", UpdateFeed.document(extra)?.release?.title)
    }

    @Test
    fun theLiveDocumentWithItsChannelListIsReadWhole() {
        // The shape the live file is written in: the channel list is a key of
        // its own, and notes can be written as one line per change.
        val live = """
            {
              "enabled": true,
              "version": "1.7",
              "channel": "",
              "_channelOptions": ["Update", "Stable", "Beta", "Nightly"],
              "isNightly": false,
              "forceUpdate": false,
              "downloadUrl": "https://github.com/howeudhx/bitchord-beta/releases/download/v1.7/app.apk",
              "title": "1.7",
              "notes": ["Faster glass", "Update check on every entry"]
            }
        """.trimIndent()
        val parsed = UpdateFeed.document(live)
        assertNotNull(parsed)
        assertEquals(listOf("Update", "Stable", "Beta", "Nightly"), parsed!!.channelOptions)
        // No channel named, so the first one it declared is the one it is on.
        assertEquals("Update", parsed.release?.channel)
        assertEquals(ReleaseChannel.STABLE, parsed.release?.releaseChannel)
        assertEquals(listOf("Faster glass", "Update check on every entry"), parsed.release?.noteLines)
    }

    @Test
    fun aChannelListThatIsNotAListIsIgnored() {
        val odd = document.replace("\"title\": \"Test\",", "\"title\": \"Test\", \"_channelOptions\": {\"a\": 1},")
        assertEquals("Stable", UpdateFeed.document(odd)?.release?.channel)
        assertEquals(emptyList<String>(), UpdateFeed.document(odd)?.channelOptions)
    }

    @Test
    fun aReleaseWithoutADownloadLinkIsNotOffered() {
        val noLink = document.replace(Regex("\"downloadUrl\": \"[^\"]*\""), "\"downloadUrl\": \"\"")
        assertNull(UpdateFeed.decide(UpdateFeed.document(noLink), "1.5.5"))
    }

    @Test
    fun aReleaseWithADownloadLinkKeepsItsOwnUrl() {
        val release = UpdateFeed.decide(UpdateFeed.document(document), "1.5.5")!!
        assertTrue(release.hasDownload)
        assertEquals(release.downloadUrl, release.pageUrl)
    }

    @Test
    fun aBlankLinkIsStillOfferedFromTheAppsOwnReleaseFiles() {
        val noLink = document.replace(Regex("\"downloadUrl\": \"[^\"]*\""), "\"downloadUrl\": \"\"")
        // The rule for `decide` stands: a file with no link is not installable.
        assertNull(UpdateFeed.decide(UpdateFeed.document(noLink), "1.5.5"))
        // `offered` is what the app uses: the version it named is looked up in
        // the app's own releases, so a document written without a link shows the
        // update instead of nothing.
        assertEquals(
            "https://github.com/howeudhx/bitchord-beta/releases/download/v1.7/Loerka-Music-1.7-arm64-v8a.apk",
            UpdateFeed.offered(UpdateFeed.document(noLink), "1.5.5")?.downloadUrl,
        )
        // Nothing is offered to a build that is already ahead of the document.
        assertNull(UpdateFeed.offered(UpdateFeed.document(noLink), "1.8"))
        assertNull(UpdateFeed.offered(UpdateFeed.document(noLink.replace("\"enabled\": true", "\"enabled\": false")), "1.5.5"))
    }

    @Test
    fun anUnreadableDocumentIsNoUpdate() {
        assertNull(UpdateFeed.document("not json at all"))
        assertNull(UpdateFeed.document(""))
        assertNull(UpdateFeed.decide(UpdateFeed.document("{}"), "1.5.5"))
        assertNull(UpdateFeed.decide(null, "1.5.5"))
    }

    @Test
    fun notesArriveOneLinePerChange() {
        val notes = "- Faster library\n• Fixed lyrics\n\n* New cache"
        assertEquals(listOf("Faster library", "Fixed lyrics", "New cache"), UpdateFeed.noteLines(notes))
        assertEquals(emptyList<String>(), UpdateFeed.noteLines("   "))
    }

    @Test
    fun theChannelPicksTheScreenNotTheVersion() {
        val stable = UpdateFeed.document(document)!!.release!!
        val beta = UpdateFeed.document(document.replace("\"channel\": \"Stable\"", "\"channel\": \"Beta\""))!!.release!!
        val nightly = UpdateFeed.document(document.replace("\"channel\": \"Stable\"", "\"channel\": \"Nightly\""))!!.release!!

        assertEquals(UpdateStage.AURORA, UpdateStage.of(stable.releaseChannel))
        assertEquals(UpdateStage.ORBIT, UpdateStage.of(beta.releaseChannel))
        assertEquals(UpdateStage.TAPE, UpdateStage.of(nightly.releaseChannel))

        // The next release on the same channel lands on the same screen.
        val next = UpdateFeed.document(document.replace("\"version\": \"1.7\"", "\"version\": \"1.8\""))!!.release!!
        assertEquals(UpdateStage.of(stable.releaseChannel), UpdateStage.of(next.releaseChannel))
    }
}
