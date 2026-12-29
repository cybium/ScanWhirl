package com.scanwhirl.app.ui.qr

import android.app.Activity

object QrToolLauncher {

    fun open(activity: Activity) {
        activity.startActivity(QrActivity.intent(activity))
    }
}
