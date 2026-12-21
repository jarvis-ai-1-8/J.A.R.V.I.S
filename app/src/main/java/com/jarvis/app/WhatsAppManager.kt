package com.jarvis.app

import android.content.Context
import android.content.Intent
import android.net.Uri

class WhatsAppManager(context: Context) {
    fun sendMessageToWhatsApp(context: Context, phoneNumber: String, message: String) {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            val url = "https://api.whatsapp.com/send?phone=$phoneNumber&text=${Uri.encode(message)}"
            data = Uri.parse(url)
            setPackage("com.whatsapp")
        }
        try {
            context.startActivity(intent)
        } catch (e: Exception) {
            val intent2 = Intent(Intent.ACTION_VIEW).apply {
                data = Uri.parse("https://api.whatsapp.com/send?phone=$phoneNumber&text=${Uri.encode(message)}")
            }
            context.startActivity(intent2)
        }
    }

    fun sendToAnyWhatsApp(context: Context, message: String) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, message)
            setPackage("com.whatsapp")
        }
        try {
            context.startActivity(intent)
        } catch (e: Exception) {
            val intent2 = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, message)
            }
            context.startActivity(Intent.createChooser(intent2, "Share via"))
        }
    }

    fun shareInfoViaWhatsApp(context: Context, info: String) {
        val fullMessage = "Jarvis Report:\n\n$info\n\nSent from Jarvis AI Assistant"
        sendToAnyWhatsApp(context, fullMessage)
    }
}
