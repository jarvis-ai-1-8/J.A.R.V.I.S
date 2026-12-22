package com.jarvis.assistant.ui.music

data class MusicTrack(
    val videoId: String,
    val title: String,
    val artist: String,
    val thumbnail: String,
    val durationSec: Long = 0L,
    val streamUrl: String? = null
) {
    fun subtitle(): String = listOf(artist, formatDuration(durationSec)).filter { it.isNotBlank() }.joinToString(" • ")
}

data class MusicPlaylist(
    val id: String,
    var name: String,
    val tracks: MutableList<MusicTrack> = mutableListOf()
)

data class DownloadedTrack(
    val track: MusicTrack,
    val localPath: String,
    val downloadedAt: Long = System.currentTimeMillis()
)

data class LyricLine(val timeMs: Long, val text: String)

enum class RepeatMode { OFF, ALL, ONE }

fun formatDuration(seconds: Long): String {
    if (seconds <= 0) return ""
    val m = seconds / 60
    val s = seconds % 60
    val h = m / 60
    return if (h > 0) "%d:%02d:%02d".format(h, m % 60, s) else "%d:%02d".format(m, s)
}
