package com.jarvis.app

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

data class Bookmark(val id: Long = System.currentTimeMillis(), val title: String, val url: String)

class BookmarkManager(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("jarvis_bookmarks", Context.MODE_PRIVATE)
    private val gson = Gson()

    fun addBookmark(title: String, url: String) {
        val bookmarks = getBookmarks().toMutableList()
        bookmarks.add(Bookmark(title = title, url = url))
        prefs.edit().putString("bookmarks", gson.toJson(bookmarks)).apply()
    }

    fun getBookmarks(): List<Bookmark> {
        val json = prefs.getString("bookmarks", null) ?: return emptyList()
        val type = object : TypeToken<List<Bookmark>>() {}.type
        return gson.fromJson(json, type) ?: emptyList()
    }

    fun deleteBookmark(id: Long) {
        val bookmarks = getBookmarks().filter { it.id != id }
        prefs.edit().putString("bookmarks", gson.toJson(bookmarks)).apply()
    }
}
