package com.jarvis.assistant.ui.music

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Media3/ExoPlayer playback service for Jarvis music.
 *
 * Uses a foreground MediaSessionService so playback continues when the screen is off
 * and system/media-notification controls work.
 */
class MusicPlaybackService : MediaSessionService() {

    companion object {
        private val _currentTrack = MutableStateFlow<MusicTrack?>(null)
        val currentTrack: StateFlow<MusicTrack?> = _currentTrack
        private val _isPlaying = MutableStateFlow(false)
        val isPlaying: StateFlow<Boolean> = _isPlaying
        private val _queue = MutableStateFlow<List<MusicTrack>>(emptyList())
        val queue: StateFlow<List<MusicTrack>> = _queue
        private val _index = MutableStateFlow(-1)
        val index: StateFlow<Int> = _index
        private val _positionMs = MutableStateFlow(0)
        val positionMs: StateFlow<Int> = _positionMs
        private val _durationMs = MutableStateFlow(0)
        val durationMs: StateFlow<Int> = _durationMs
        private val _error = MutableStateFlow<String?>(null)
        val error: StateFlow<String?> = _error

        var shuffle = false
        var repeatMode = RepeatMode.OFF
        var volume = 1.0f

        /**
         * Sets the player volume (0..100 percent). Applies immediately if the
         * service instance is running.
         */
        fun setVolume(context: Context, percent: Int) {
            volume = percent.coerceIn(0, 100) / 100.0f
            instance?.applyVolume()
        }

        @Volatile
        private var instance: MusicPlaybackService? = null

        fun playTrack(context: Context, track: MusicTrack, queue: List<MusicTrack> = listOf(track), index: Int = 0) {
            val i = Intent(context, MusicPlaybackService::class.java).apply {
                action = ACTION_PLAY
                putExtra("videoId", track.videoId)
                putExtra("title", track.title)
                putExtra("artist", track.artist)
                putExtra("thumb", track.thumbnail)
                putExtra("duration", track.durationSec)
                putExtra("index", index)
                putExtra("queue", com.google.gson.Gson().toJson(queue))
            }
            context.startForegroundService(i)
        }

        fun toggle(context: Context) {
            context.startService(Intent(context, MusicPlaybackService::class.java).setAction(ACTION_PLAY_PAUSE))
        }

        fun next(context: Context) {
            context.startService(Intent(context, MusicPlaybackService::class.java).setAction(ACTION_NEXT))
        }

        fun prev(context: Context) {
            context.startService(Intent(context, MusicPlaybackService::class.java).setAction(ACTION_PREV))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, MusicPlaybackService::class.java).setAction(ACTION_STOP))
        }

        fun seekTo(ms: Int) {
            instance?.seekToInternal(ms)
        }

        fun isActive(): Boolean = instance != null

        const val ACTION_PLAY = "com.jarvis.assistant.music.PLAY"
        const val ACTION_PLAY_PAUSE = "com.jarvis.assistant.music.PLAY_PAUSE"
        const val ACTION_NEXT = "com.jarvis.assistant.music.NEXT"
        const val ACTION_PREV = "com.jarvis.assistant.music.PREV"
        const val ACTION_STOP = "com.jarvis.assistant.music.STOP"
    }

    private var player: ExoPlayer? = null
    private var mediaSession: MediaSession? = null
    private lateinit var repo: MusicRepository
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var progressJob: Job? = null
    private var resolveJob: Job? = null

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        instance = this
        repo = MusicRepository(applicationContext)

        val audioAttrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        val exo = ExoPlayer.Builder(this)
            .setAudioAttributes(audioAttrs, true)
            .setHandleAudioBecomingNoisy(true)
            .build()

        exo.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                _isPlaying.value = isPlaying
                val t = _currentTrack.value
                if (t != null) {
                    repo.savePlaybackState(t.videoId, exo.currentPosition.toInt(), _index.value, shuffle, repeatMode.name)
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    _durationMs.value = exo.duration.coerceAtLeast(0L).toInt()
                }
                if (playbackState == Player.STATE_ENDED) {
                    handleEnded()
                }
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                _error.value = "Playback error: ${error.errorCodeName}"
                _isPlaying.value = false
            }
        })

        player = exo
        applyVolume()

        val sessionActivity = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MusicActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        mediaSession = MediaSession.Builder(this, exo)
            .setSessionActivity(sessionActivity)
            .build()

        startProgressLoop()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_PLAY -> {
                val track = MusicTrack(
                    videoId = intent.getStringExtra("videoId").orEmpty(),
                    title = intent.getStringExtra("title").orEmpty(),
                    artist = intent.getStringExtra("artist").orEmpty(),
                    thumbnail = intent.getStringExtra("thumb").orEmpty(),
                    durationSec = intent.getLongExtra("duration", 0L)
                )
                val qJson = intent.getStringExtra("queue")
                val q: List<MusicTrack> = try {
                    val type = object : com.google.gson.reflect.TypeToken<List<MusicTrack>>() {}.type
                    com.google.gson.Gson().fromJson(qJson, type) ?: listOf(track)
                } catch (_: Exception) {
                    listOf(track)
                }
                val idx = intent.getIntExtra("index", 0).coerceIn(0, (q.size - 1).coerceAtLeast(0))
                _queue.value = q
                _index.value = idx
                startTrack(track)
            }
            ACTION_PLAY_PAUSE -> togglePlayPause()
            ACTION_NEXT -> playNext()
            ACTION_PREV -> playPrev()
            ACTION_STOP -> stopAndClear()
        }
        return START_STICKY
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    private fun applyVolume() {
        val p = player
        if (p != null) {
            try {
                p.volume = volume
            } catch (_: Exception) {
            }
        }
    }

    private fun startTrack(track: MusicTrack) {
        if (track.videoId.isBlank()) return
        _error.value = null
        _currentTrack.value = track
        repo.addRecent(track)

        resolveJob?.cancel()
        resolveJob = scope.launch {
            val local = withContext(Dispatchers.IO) { repo.getDownload(track.videoId)?.localPath }
            val url = local?.takeIf { java.io.File(it).exists() }
                ?: withContext(Dispatchers.IO) { repo.resolveStream(track.videoId) }

            if (url.isNullOrBlank()) {
                _isPlaying.value = false
                _error.value = "Could not resolve stream URL. Check network / endpoint availability."
                return@launch
            }

            val meta = MediaMetadata.Builder()
                .setTitle(track.title)
                .setArtist(track.artist.ifBlank { "Jarvis Music" })
                .setArtworkUri(track.thumbnail.takeIf { it.isNotBlank() }?.let { android.net.Uri.parse(it) })
                .build()

            val item = MediaItem.Builder()
                .setMediaId(track.videoId)
                .setUri(url)
                .setMediaMetadata(meta)
                .build()

            val exo = player ?: return@launch
            exo.setMediaItem(item)
            exo.prepare()
            exo.playWhenReady = true
        }
    }

    private fun handleEnded() {
        when (repeatMode) {
            RepeatMode.ONE -> {
                val t = _currentTrack.value ?: return
                startTrack(t)
            }
            else -> playNext(auto = true)
        }
    }

    private fun togglePlayPause() {
        val exo = player ?: return
        if (exo.isPlaying) {
            exo.pause()
        } else {
            if (exo.playbackState == Player.STATE_IDLE && _currentTrack.value != null) {
                val t = _currentTrack.value ?: return
                startTrack(t)
            } else {
                exo.play()
            }
        }
    }

    private fun playNext(auto: Boolean = false) {
        val q = _queue.value
        if (q.isEmpty()) return
        val nextIndex = when {
            shuffle -> q.indices.random()
            _index.value + 1 < q.size -> _index.value + 1
            repeatMode == RepeatMode.ALL || !auto -> 0
            else -> {
                stopAndClear()
                return
            }
        }
        _index.value = nextIndex
        startTrack(q[nextIndex])
    }

    private fun playPrev() {
        val q = _queue.value
        if (q.isEmpty()) return
        val exo = player
        if (exo != null && exo.currentPosition > 3000) {
            exo.seekTo(0)
            return
        }
        val prev = if (_index.value - 1 >= 0) _index.value - 1 else q.lastIndex
        _index.value = prev
        startTrack(q[prev])
    }

    private fun seekToInternal(ms: Int) {
        try {
            player?.seekTo(ms.toLong())
            _positionMs.value = ms
        } catch (_: Exception) {
        }
    }

    private fun startProgressLoop() {
        progressJob?.cancel()
        progressJob = scope.launch {
            while (isActive) {
                val exo = player
                if (exo != null) {
                    try {
                        _positionMs.value = exo.currentPosition.coerceAtLeast(0L).toInt()
                        val dur = exo.duration
                        if (dur > 0) _durationMs.value = dur.toInt()
                        val t = _currentTrack.value
                        if (t != null && exo.isPlaying) {
                            repo.savePlaybackState(t.videoId, _positionMs.value, _index.value, shuffle, repeatMode.name)
                        }
                    } catch (_: Exception) {
                    }
                }
                delay(1000)
            }
        }
    }

    private fun stopAndClear() {
        _isPlaying.value = false
        resolveJob?.cancel()
        try {
            player?.stop()
            player?.clearMediaItems()
        } catch (_: Exception) {
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val exo = player
        if (exo == null || !exo.isPlaying) {
            stopSelf()
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        resolveJob?.cancel()
        progressJob?.cancel()
        scope.cancel()
        mediaSession?.run {
            player.release()
            release()
            mediaSession = null
        }
        player = null
        if (instance === this) instance = null
        super.onDestroy()
    }
}
