package com.scanwhirl.app.util

import android.content.Context

/** Writes the old preference format only. Production code must ignore these values. */
object LegacyAccessPrefs {
    private fun edit(context: Context) = context.getSharedPreferences("scanwhirl_prefs", 0).edit()
    fun setPro(context: Context, unlocked: Boolean) {
        edit(context).putBoolean("pro_unlocked", unlocked).commit()
    }
    fun setTestOverride(context: Context, pro: Boolean?) {
        val editor = edit(context)
        if (pro == null) editor.remove("pro_test_override")
        else editor.putInt("pro_test_override", if (pro) 2 else 1)
        editor.commit()
    }
}
