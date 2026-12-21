package com.jarvis.app
import android.content.Context
import android.content.Intent
class QRManager(context: Context) {
    private val appContext = context.applicationContext
    fun shareAsText(text: String) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        appContext.startActivity(Intent.createChooser(intent, "Share").apply { flags = Intent.FLAG_ACTIVITY_NEW_TASK })
    }
}
