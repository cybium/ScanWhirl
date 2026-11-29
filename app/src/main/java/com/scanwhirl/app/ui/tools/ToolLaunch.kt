package com.scanwhirl.app.ui.tools

import android.app.Activity
import android.content.Context
import android.content.Intent
import com.scanwhirl.app.ui.kit.ToolHost
import com.scanwhirl.app.ui.kit.ToolRegistry

/**
 * v2 UI: 03_tools_hub — the one place a tool tile's tap becomes a screen.
 *
 * The registry's launch lambdas call this, so the Tools hub, the Home quick row and the
 * Library create cards all reach the same setup screen. A tool host that is not a Context
 * (the registry's recording test host) falls back to the honest Coming soon sheet.
 */
object ToolLaunch {

    fun start(host: ToolHost, toolId: String) {
        val context = host as? Context
        if (context == null) {
            ToolRegistry.byId(toolId)?.let { host.comingSoon(it) }
            return
        }
        start(context, toolId)
    }

    /** The same launch from a screen that is only a Context (the Text screen). */
    fun start(context: Context, toolId: String) {
        val intent = when (toolId) {
            // Passport is merged into Form photo (lead, 29 Nov). The legacy screen stays dormant
            // like batch rename; the one route is the form screen with its passport preset.
            "passport" -> com.scanwhirl.app.ui.tools.form.FormReadyActivity.intent(context)
                .putExtra(
                    com.scanwhirl.app.ui.tools.form.FormReadyActivity.EXTRA_PRESET,
                    com.scanwhirl.app.ui.tools.form.FormReadyActivity.PRESET_PASSPORT
                )
            "id_card" -> IdCardActivity.intent(context)
            "business_card" -> BusinessCardActivity.intent(context)
            "batch_tools" -> BatchActivity.intent(context, emptyList())
            "form_ready" -> com.scanwhirl.app.ui.tools.form.FormReadyActivity.intent(context)
            else -> ToolSetupActivity.intent(context, toolId)
        }
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }
}
