package com.jarvis.app

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

data class Note(val id: Long = System.currentTimeMillis(), val title: String, val content: String, val timestamp: Long = System.currentTimeMillis())

class NotesManager(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("jarvis_notes", Context.MODE_PRIVATE)
    private val gson = Gson()

    fun addNote(title: String, content: String) {
        val notes = getNotes().toMutableList()
        notes.add(Note(title = title, content = content))
        prefs.edit().putString("notes", gson.toJson(notes)).apply()
    }

    fun getNotes(): List<Note> {
        val json = prefs.getString("notes", null) ?: return emptyList()
        val type = object : TypeToken<List<Note>>() {}.type
        return gson.fromJson(json, type) ?: emptyList()
    }

    fun deleteNote(id: Long) {
        val notes = getNotes().filter { it.id != id }
        prefs.edit().putString("notes", gson.toJson(notes)).apply()
    }
}
