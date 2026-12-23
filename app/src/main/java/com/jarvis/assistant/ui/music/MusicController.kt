package com.jarvis.assistant.ui.music

import android.content.Context
import kotlinx.coroutines.delay

/**
 * Typed controller for the internal JARVIS Music Center playback engine.
 *
 * This is a thin façade over the existing [MusicPlaybackService] (single ExoPlayer
 * instance, MediaSession, notification) and [MusicRepository] (search + stream
 * resolution). Normal music requests must go through this controller; explicit
 * YouTube requests stay on the YouTube path (see CommandParser.isExplicitYouTubeRequest).
 *
 * The controller never launches YouTube, Chrome or any external music app for
 * internal requests, and it reports failure honestly (search empty, service not
 * active, playback error) instead of claiming success.
 */
object MusicController {

    private const val PLAYBACK_START_TIMEOUT_MS: Long = 8000L

    private var context: Context? = null
    private var repository: MusicRepository? = null

    /** Configure with the application context (called from JarvisApp.onCreate). */
    fun configure(context: Context) {
        this.context = context
        repository = null
    }

    private fun requireContext(): Context? = context

    private fun repo(): MusicRepository? {
        val ctx = requireContext() ?: return null
        return repository ?: MusicRepository(ctx).also { repository = it }
    }

    // --- Search ---

    /** Searches the internal music providers (NewPipeExtractor primary, Piped fallback). */
    fun search(query: String): List<MusicTrack> {
        val repo = repo() ?: return emptyList()
        return repo.search(query)
    }

    // --- Play / resolve ---

    /**
     * Searches for the query and plays the first match through the internal
     * Music Center service (single player, MediaSession, notification).
     * Returns a human-readable result message, or null on success.
     */
    suspend fun playQuery(query: String): String? {
        val repo = repo() ?: return "MusicController is not configured (app context missing)."
        val q = query.trim()
        // "play my playlist" -> play the first playlist from the internal library.
        if (q.equals("my playlist", ignoreCase = true) || q.equals("playlist", ignoreCase = true)) {
            val pls = repo.getPlaylists()
            val playlist = pls.firstOrNull() ?: return "No playlist found in the internal library."
            if (playlist.tracks.isEmpty()) {
                return "Playlist \"${playlist.name}\" has no tracks."
            }
            val track = playlist.tracks.first()
            val ok = playTrack(track, playlist.tracks)
            if (ok != null) return ok
            // Do not report success before the track is actually playing.
            if (!waitForPlayback(track, timeoutMs = PLAYBACK_START_TIMEOUT_MS)) {
                return statusMessage()
            }
            return "Playing \"${track.title}\" from playlist \"${playlist.name}\" via the internal Music Center."
        }
        val tracks = repo.search(q)
        if (tracks.isEmpty()) {
            // The search found nothing online; fall back to a track already known
            // locally (queue/favorites/recents) so "play another song" can still
            // resolve an existing known track.
            val known = findKnownTrack(q)
            if (known == null) {
                return "No matching songs found in the internal music sources for \"$q\"."
            }
            val ok = playTrack(known, listOf(known))
            if (ok != null) return ok
            if (!waitForPlayback(known, timeoutMs = PLAYBACK_START_TIMEOUT_MS)) {
                return statusMessage()
            }
            return "Playing \"${known.title}\" via the internal Music Center."
        }
        val track = tracks.first()
        val ok = playTrack(track, tracks)
        if (ok != null) return ok
        // Do not report success before the track is actually playing.
        if (!waitForPlayback(track, timeoutMs = PLAYBACK_START_TIMEOUT_MS)) {
            return statusMessage()
        }
        return "Playing \"$track.title\" via the internal Music Center."
    }

    /** Looks for a known track (queue/favorites/recents) matching the query. */
    private fun findKnownTrack(query: String): MusicTrack? {
        val q = query.trim().lowercase()
        if (q.isBlank()) return null
        val sources = listOf(repo()?.getQueue() ?: emptyList(), repo()?.getFavorites() ?: emptyList(), repo()?.getRecents() ?: emptyList())
        for (src in sources) {
            val match = src.firstOrNull {
                it.videoId.equals(q, ignoreCase = true) || it.title.contains(q, ignoreCase = true) || it.artist.contains(q, ignoreCase = true)
            }
            if (match != null) return match
        }
        return null
    }

    /**
     * Waits (bounded) for [track] to become the current track and for the player
     * to actually be playing it. Returns true only when playback has started.
     */
    private suspend fun waitForPlayback(track: MusicTrack?, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val t = currentTrack()
            if (t != null && track != null && t.videoId == track.videoId && isPlaying()) {
                return true
            }
            delay(250)
        }
        val t = currentTrack()
        return t != null && track != null && t.videoId == track.videoId && isPlaying()
    }

    /**
     * Plays the given track with the given queue (queue[0] is the given track).
     * Returns null on success or an error message.
     */
    fun playTrack(track: MusicTrack, queue: List<MusicTrack> = listOf(track)): String? {
        val ctx = requireContext() ?: return "MusicController is not configured (app context missing)."
        if (track.videoId.isBlank()) return "Cannot play a track without a video id."
        if (queue.isEmpty()) return "Cannot play a track without a queue."
        MusicPlaybackService.playTrack(ctx, track, queue, queue.indexOf(track).coerceAtLeast(0))
        return null
    }

    // --- Playback status (read from the single service instance) ---

    fun isActive(): Boolean = MusicPlaybackService.isActive()

    fun isPlaying(): Boolean = MusicPlaybackService.isActive() && MusicPlaybackService.isPlaying.value

    fun currentTrack(): MusicTrack? = MusicPlaybackService.currentTrack.value

    fun positionMs(): Int = MusicPlaybackService.positionMs.value

    fun durationMs(): Int = MusicPlaybackService.durationMs.value

    fun error(): String? = MusicPlaybackService.error.value

    fun statusMessage(): String {
        val track = currentTrack()
        val err = error()
        if (track == null && err == null) {
            return "No song is loaded in the internal Music Center."
        }
        if (err != null) {
            return "The internal player reported an error: $err"
        }
        if (track == null) {
            return "No song is loaded in the internal Music Center."
        }
        if (!isPlaying()) {
            val duration = if (durationMs() > 0) " Duration: ${durationMs() / 1000}s." else ""
            return "Stopped on \"${track.title}\".$duration"
        }
        return "Playing \"${track.title}\" by ${track.artist.ifBlank { "Unknown artist" }} at ${formatPosition(positionMs())}."
    }

    private fun formatPosition(ms: Int): String {
        val total = if (durationMs() > 0) durationMs() else ms.coerceAtLeast(0)
        val shown = ms.coerceIn(0, total.coerceAtLeast(0))
        return "${shown / 1000}s / ${total / 1000}s"
    }

    // --- Transport controls (same single player instance) ---

    fun toggle(): String? {
        val ctx = requireContext() ?: return "MusicController is not configured (app context missing)."
        if (!MusicPlaybackService.isActive()) return "No internal music playback is active."
        MusicPlaybackService.toggle(ctx)
        return if (isPlaying()) "Playing \"${currentTrack()?.title ?: "unknown"}\"." else "Paused."
    }

    fun next(): String? {
        val ctx = requireContext() ?: return "MusicController is not configured (app context missing)."
        if (!MusicPlaybackService.isActive()) return "No internal music playback is active."
        MusicPlaybackService.next(ctx)
        return "Next track."
    }

    fun prev(): String? {
        val ctx = requireContext() ?: return "MusicController is not configured (app context missing)."
        if (!MusicPlaybackService.isActive()) return "No internal music playback is active."
        MusicPlaybackService.prev(ctx)
        return "Previous track."
    }

    fun stop(): String? {
        val ctx = requireContext() ?: return "MusicController is not configured (app context missing)."
        if (!MusicPlaybackService.isActive()) return "No internal music playback is active."
        MusicPlaybackService.stop(ctx)
        return "Stopped."
    }

    fun seekTo(ms: Int): String? {
        if (ms < 0) return "Cannot seek to a negative position."
        MusicPlaybackService.seekTo(ms)
        return "Seeked to ${ms}ms."
    }

    fun seekForward(steps: Int = 10): String? {
        if (steps <= 0) return "Seek step must be positive."
        val current = positionMs()
        val target = (current + steps * 1000).coerceAtLeast(0)
        seekTo(target)
        return "Seeked forward by ${steps}s (to ${target}ms)."
    }

    fun seekBackward(steps: Int = 10): String? {
        if (steps <= 0) return "Seek step must be positive."
        val current = positionMs()
        val target = (current - steps * 1000).coerceAtLeast(0)
        seekTo(target)
        return "Seeked backward by ${steps}s (to ${target}ms)."
    }

    // Volume (0..100 percent), applied to the single player instance.
    fun setVolume(percent: Int) {
        val ctx = requireContext() ?: return
        MusicPlaybackService.setVolume(ctx, percent)
    }

    // Shuffle / repeat (service-side state; same player instance).
    fun setShuffle(shuffle: Boolean) {
        MusicPlaybackService.shuffle = shuffle
    }

    fun setRepeatMode(mode: RepeatMode) {
        MusicPlaybackService.repeatMode = mode
    }
}
