package com.scanwhirl.app.ui.result

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResultActionPolicyTest {

    @Test
    fun passLeadsWithShareAndNoOverride() {
        val d = ResultActionPolicy.decide(
            outcome = ResultActionPolicy.Outcome.PASS,
            hasAdjustIntent = true,
            hasValidFile = true
        )
        assertEquals(ResultActionPolicy.PrimaryAction.SHARE, d.primary)
        assertFalse(d.showShareAsIsOverride)
        assertTrue(d.shareEnabled)
        assertFalse(d.warnTone)
    }

    @Test
    fun belowMinWithAdjustLeadsWithAdjustAndShowsOverride() {
        val d = ResultActionPolicy.decide(
            outcome = ResultActionPolicy.Outcome.BELOW_MIN,
            hasAdjustIntent = true,
            hasValidFile = true
        )
        assertEquals(ResultActionPolicy.PrimaryAction.ADJUST_AND_RECHECK, d.primary)
        assertTrue(d.showShareAsIsOverride)
        assertTrue(d.shareEnabled)
        assertTrue(d.warnTone)
    }

    @Test
    fun targetMissedWithAdjustLeadsWithAdjust() {
        val d = ResultActionPolicy.decide(
            outcome = ResultActionPolicy.Outcome.TARGET_MISSED,
            hasAdjustIntent = true,
            hasValidFile = true
        )
        assertEquals(ResultActionPolicy.PrimaryAction.ADJUST_AND_RECHECK, d.primary)
        assertTrue(d.showShareAsIsOverride)
        assertTrue(d.warnTone)
    }

    @Test
    fun aboveMaxWithoutAdjustFallsBackToShareWithWarning() {
        val d = ResultActionPolicy.decide(
            outcome = ResultActionPolicy.Outcome.ABOVE_MAX,
            hasAdjustIntent = false,
            hasValidFile = true
        )
        assertEquals(ResultActionPolicy.PrimaryAction.SHARE, d.primary)
        assertTrue(d.showShareAsIsOverride)
        assertTrue(d.warnTone)
    }

    @Test
    fun noFileOrAlreadyCompactNeverShowsShare() {
        val compact = ResultActionPolicy.decide(
            outcome = ResultActionPolicy.Outcome.ALREADY_COMPACT,
            hasAdjustIntent = true,
            hasValidFile = false
        )
        assertEquals(ResultActionPolicy.PrimaryAction.DONE, compact.primary)
        assertFalse(compact.shareEnabled)
        assertFalse(compact.showShareAsIsOverride)

        val missing = ResultActionPolicy.decide(
            outcome = ResultActionPolicy.Outcome.BELOW_MIN,
            hasAdjustIntent = true,
            hasValidFile = false
        )
        assertEquals(ResultActionPolicy.PrimaryAction.DONE, missing.primary)
        assertFalse(missing.shareEnabled)
    }
}
