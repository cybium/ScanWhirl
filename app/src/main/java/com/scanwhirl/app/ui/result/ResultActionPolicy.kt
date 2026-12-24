package com.scanwhirl.app.ui.result

/**
 * ScanWhirl Cybium — Outcome-aware result action contract.
 *
 * A failed hard constraint (e.g. 18.7 KB below a form's 20 KB minimum, or a missed
 * PDF target cap) must NEVER advertise "Share" as the easiest primary action.
 * Instead, recovery ("Adjust & recheck") leads when available, and deliberate
 * override ("Share as-is...") remains clearly labeled and accessible.
 */
object ResultActionPolicy {

    enum class Outcome {
        PASS,
        BELOW_MIN,
        ABOVE_MAX,
        TARGET_MISSED,
        ALREADY_COMPACT,
        NO_FILE
    }

    enum class PrimaryAction {
        SHARE,
        ADJUST_AND_RECHECK,
        DONE
    }

    data class Decision(
        val primary: PrimaryAction,
        val showShareAsIsOverride: Boolean,
        val shareEnabled: Boolean,
        val warnTone: Boolean
    )

    fun decide(
        outcome: Outcome,
        hasAdjustIntent: Boolean,
        hasValidFile: Boolean
    ): Decision {
        if (!hasValidFile || outcome == Outcome.NO_FILE || outcome == Outcome.ALREADY_COMPACT) {
            return Decision(
                primary = PrimaryAction.DONE,
                showShareAsIsOverride = false,
                shareEnabled = false,
                warnTone = false
            )
        }
        return when (outcome) {
            Outcome.BELOW_MIN, Outcome.ABOVE_MAX, Outcome.TARGET_MISSED -> {
                if (hasAdjustIntent) {
                    Decision(
                        primary = PrimaryAction.ADJUST_AND_RECHECK,
                        showShareAsIsOverride = true,
                        shareEnabled = true,
                        warnTone = true
                    )
                } else {
                    Decision(
                        primary = PrimaryAction.SHARE,
                        showShareAsIsOverride = true,
                        shareEnabled = true,
                        warnTone = true
                    )
                }
            }
            Outcome.PASS -> Decision(
                primary = PrimaryAction.SHARE,
                showShareAsIsOverride = false,
                shareEnabled = true,
                warnTone = false
            )
            Outcome.ALREADY_COMPACT, Outcome.NO_FILE -> Decision(
                primary = PrimaryAction.DONE,
                showShareAsIsOverride = false,
                shareEnabled = false,
                warnTone = false
            )
        }
    }
}
