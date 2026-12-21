package com.jarvis.app
import android.content.Context
import java.io.File
class FileExplorer(context: Context) {
    private val appContext = context.applicationContext
    fun listFiles(path: String): List<String> {
        val dir = File(path)
        return if (dir.exists() && dir.isDirectory) dir.list()?.toList() ?: emptyList() else emptyList()
    }
    fun readFile(path: String): String {
        return try { File(path).readText() } catch (e: Exception) { "Error: ${e.message}" }
    }
}
