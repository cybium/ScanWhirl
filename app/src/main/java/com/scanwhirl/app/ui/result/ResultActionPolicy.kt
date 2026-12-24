package com.scanwhirl.app.ui.result

/**
 * Outcome-aware action hierarchy policy for ToolResultActivity.
 * Unit-tested in ResultActionPolicyTest.
 *
 * When a file misses a hard requirement (e.g. below minimum KB or missed target cap)
 * and an Adjust route exists, Adjust & recheck becomes the primary CTA and Share is
 * demoted to a clearly labeled secondary warning override.
 */
object ResultActionPolicy {

    enum class Outcome {
        PASS,
        NOT_SMALLER,
        TARGET_MISSED,
        BELOW_MIN
    }

    data class Decision(
        val adjustIsPrimary: Boolean,
        val shareIsSecondaryWarning: Boolean,
        val showFailureBanner: Boolean
    )

    fun decide(outcome: Outcome, hasAdjustIntent: Boolean): Decision {
        val failedTarget = outcome == Outcome.BELOW_MIN || outcome == Outcome.TARGET_MISSED
        val adjustPrimary = failedTarget && hasAdjustIntent
        return Decision(
            adjustIsPrimary = adjustPrimary,
            shareIsSecondaryWarning = failedTarget,
            showFailureBanner = failedTarget
        )
    }
}
