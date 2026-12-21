package com.jarvis.app

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

data class Task(
    val id: Long = System.currentTimeMillis(),
    val title: String,
    val description: String,
    var isCompleted: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
)

class TaskManager(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("jarvis_tasks", Context.MODE_PRIVATE)
    private val gson = Gson()

    fun addTask(title: String, description: String) {
        val tasks = getTasks().toMutableList()
        tasks.add(Task(title = title, description = description))
        saveTasks(tasks)
    }

    fun getTasks(): List<Task> {
        val json = prefs.getString("tasks", null) ?: return emptyList()
        val type = object : TypeToken<List<Task>>() {}.type
        return gson.fromJson(json, type) ?: emptyList()
    }

    fun toggleTask(id: Long) {
        val tasks = getTasks().toMutableList()
        val index = tasks.indexOfFirst { it.id == id }
        if (index >= 0) {
            tasks[index].isCompleted = !tasks[index].isCompleted
            saveTasks(tasks)
        }
    }

    fun deleteTask(id: Long) {
        val tasks = getTasks().filter { it.id != id }
        saveTasks(tasks)
    }

    private fun saveTasks(tasks: List<Task>) {
        val json = gson.toJson(tasks)
        prefs.edit().putString("tasks", json).apply()
    }
}
