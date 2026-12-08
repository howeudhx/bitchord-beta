package com.music.bitchord

import com.music.bitchord.data.CertificateStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The lapse is what decides how bad the app gets and when it stops playing:
 * the ladder may climb a fixed number of steps per day of the lapse, and the
 * fifth day ends listening. These are the numbers the rest of the app is only
 * allowed to display, so they are pinned here.
 */
class CertificateSlowdownTest {

    private val day = CertificateStore.DAY_MS

    @Test
    fun aValidCertificateHasNoLapseToCount() {
        assertEquals(0L, CertificateStore.daysBetween(null, 5 * day))
        assertFalse(CertificateStore.lockReached(null, 5 * day))
    }

    @Test
    fun theLapseIsCountedInWholeDays() {
        val since = 1_000L
        assertEquals(0L, CertificateStore.daysBetween(since, since))
        assertEquals(0L, CertificateStore.daysBetween(since, since + day - 1))
        assertEquals(1L, CertificateStore.daysBetween(since, since + day))
        assertEquals(3L, CertificateStore.daysBetween(since, since + 3 * day))
    }

    @Test
    fun aClockThatWentBackwardsDoesNotAgeTheLapse() {
        assertEquals(0L, CertificateStore.daysBetween(10 * day, 0L))
    }

    @Test
    fun theLadderClimbsOneStepPerDay() {
        assertEquals(3, CertificateStore.ceilingForDaysExpired(0))
        assertEquals(4, CertificateStore.ceilingForDaysExpired(1))
        assertEquals(5, CertificateStore.ceilingForDaysExpired(2))
    }

    @Test
    fun theLadderStopsAtTheTopStep() {
        assertEquals(
            CertificateStore.MAX_PENALTY,
            CertificateStore.ceilingForDaysExpired(30),
        )
    }

    @Test
    fun listeningEndsOnTheFifthDayOfTheLapse() {
        val since = 1_000L
        assertFalse(CertificateStore.lockReached(since, since + 4 * day))
        assertFalse(CertificateStore.lockReached(since, since + 5 * day - 1))
        assertTrue(CertificateStore.lockReached(since, since + 5 * day))
        assertTrue(CertificateStore.lockReached(since, since + 9 * day))
    }

    @Test
    fun theLockAndTheLadderDisagreeOnlyAtTheEnd() {
        // Everything the ladder can do is used up before listening stops, so
        // the last days of the grace are not a second, quieter kind of slow.
        val lastSlowDay = CertificateStore.LISTENING_LOCK_DAYS - 1
        assertEquals(
            CertificateStore.MAX_PENALTY,
            CertificateStore.ceilingForDaysExpired(lastSlowDay),
        )
    }

    @Test
    fun everyStepCostsMoreThanTheLast() {
        val steps = (1..CertificateStore.MAX_PENALTY).toList()
        val taxes = steps.map { CertificateStore.frameTaxNanos(it) }
        val hitches = steps.map { CertificateStore.hitchNanos(it) }
        val drain = steps.map { CertificateStore.coreDrainNanos(it) }
        val gaps = steps.map { CertificateStore.hitchEveryFrames(it) }
        assertEquals(taxes.sorted(), taxes)
        assertEquals(hitches.sorted(), hitches)
        assertEquals(drain.sorted(), drain)
        assertEquals(gaps.sortedDescending(), gaps)
    }

    @Test
    fun theTopStepDropsFramesRatherThanOnlyLagging() {
        val step = CertificateStore.MAX_PENALTY
        // 60 fps leaves 16.7 ms a frame; anything at or over that is a dropped
        // frame, which is the whole point of the tax.
        assertTrue(CertificateStore.frameTaxNanos(step) >= 16_666_667L)
        assertTrue(CertificateStore.hitchNanos(step) >= 100_000_000L)
        assertTrue(CertificateStore.hitchEveryFrames(step) >= CertificateStore.HITCH_MIN_FRAMES)
        assertTrue(CertificateStore.coreDrainNanos(step) > 0L)
    }
}
