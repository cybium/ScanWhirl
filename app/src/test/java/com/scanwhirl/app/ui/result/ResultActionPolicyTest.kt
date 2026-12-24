package com.scanwhirl.app.ui.result

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResultActionPolicyTest {

    @Test
    fun belowMinWithAdjustPromotesAdjustPrimary() {
        val d = ResultActionPolicy.decide(ResultActionPolicy.Outcome.BELOW_MIN, hasAdjustIntent = true)
        assertTrue(d.adjustIsPrimary)
        assertTrue(d.shareIsSecondaryWarning)
        assertTrue(d.showFailureBanner)
    }

    @Test
    fun targetMissedWithAdjustPromotesAdjustPrimary() {
        val d = ResultActionPolicy.decide(ResultActionPolicy.Outcome.TARGET_MISSED, hasAdjustIntent = true)
        assertTrue(d.adjustIsPrimary)
        assertTrue(d.shareIsSecondaryWarning)
        assertTrue(d.showFailureBanner)
    }

    @Test
    fun belowMinWithoutAdjustKeepsShareAccessibleAsWarning() {
        val d = ResultActionPolicy.decide(ResultActionPolicy.Outcome.BELOW_MIN, hasAdjustIntent = false)
        assertFalse(d.adjustIsPrimary)
        assertTrue(d.shareIsSecondaryWarning)
        assertTrue(d.showFailureBanner)
    }

    @Test
    fun passKeepsSharePrimaryWithNoFailureBanner() {
        val d = ResultActionPolicy.decide(ResultActionPolicy.Outcome.PASS, hasAdjustIntent = true)
        assertFalse(d.adjustIsPrimary)
        assertFalse(d.shareIsSecondaryWarning)
        assertFalse(d.showFailureBanner)
    }
}
