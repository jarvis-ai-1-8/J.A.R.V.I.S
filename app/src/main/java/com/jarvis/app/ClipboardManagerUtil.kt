package com.jarvis.app

import android.content.ClipboardManager
import android.content.Context

class ClipboardManagerUtil(context: Context) {
    private val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    fun copy(text: String) {
        val clip = android.content.ClipData.newPlainText("jarvis", text)
        clipboard.setPrimaryClip(clip)
    }

    fun paste(): String {
        val clip = clipboard.primaryClip
        return if (clip != null && clip.itemCount > 0) {
            clip.getItemAt(0).text.toString()
        } else ""
    }
}
