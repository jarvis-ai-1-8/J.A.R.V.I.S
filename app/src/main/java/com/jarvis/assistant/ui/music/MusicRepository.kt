package com.jarvis.assistant.ui.music

import android.content.Context
import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.reflect.TypeToken
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Music search/resolution repository.
 *
 * Primary resolver: NewPipeExtractor (GPL-3.0, TeamNewPipe/NewPipeExtractor v0.27.2).
 * Fallback resolver: Piped public API (only when NewPipeExtractor fails).
 *
 * No NewPipe/Metrolist source code was copied; this uses the NewPipeExtractor library as a dependency.
 */
class MusicRepository(context: Context) {
    private val prefs = context.getSharedPreferences("jarvis_music", Context.MODE_PRIVATE)
    private val gson = Gson()
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val piped = listOf(
        "https://pipedapi.kavin.rocks",
        "https://pipedapi.reallyaweso.me"
    )

    companion object {
        private const val TAG = "MusicRepository"

        @Volatile
        private var newPipeReady = false
        private val initLock = Any()

        private fun ensureNewPipe(client: OkHttpClient) {
            if (newPipeReady) return
            synchronized(initLock) {
                if (newPipeReady) return
                val downloader = object : Downloader() {
                    override fun execute(request: org.schabi.newpipe.extractor.downloader.Request): org.schabi.newpipe.extractor.downloader.Response {
                        val method = request.httpMethod()
                        val bodyBytes = request.dataToSend()
                        val requestBody = when {
                            bodyBytes == null -> if (method.equals("POST", true) || method.equals("PUT", true)) ByteArray(0).toRequestBody(null) else null
                            else -> bodyBytes.toRequestBody(null)
                        }
                        val reqBuilder = okhttp3.Request.Builder()
                            .url(request.url())
                            .method(method, requestBody)

                        for ((name, values) in request.headers()) {
                            for (value in values) {
                                reqBuilder.addHeader(name, value)
                            }
                        }
                        if (request.headers()["User-Agent"].isNullOrEmpty() && request.headers()["user-agent"].isNullOrEmpty()) {
                            reqBuilder.header("User-Agent", "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36")
                        }

                        client.newCall(reqBuilder.build()).execute().use { resp ->
                            val body = resp.body?.string().orEmpty()
                            val respHeaders = resp.headers.toMultimap()
                            val latestUrl = resp.request.url.toString()
                            return org.schabi.newpipe.extractor.downloader.Response(
                                resp.code,
                                resp.message,
                                respHeaders,
                                body,
                                latestUrl
                            )
                        }
                    }
                }
                NewPipe.init(downloader, Localization.DEFAULT)
                newPipeReady = true
                Log.i(TAG, "NewPipeExtractor initialized (v0.27.2)")
            }
        }
    }

    fun getFavorites(): MutableList<MusicTrack> = readList("favorites")
    fun getRecents(): MutableList<MusicTrack> = readList("recents")
    fun getPlaylists(): MutableList<MusicPlaylist> = readPlaylists()
    fun getQueue(): MutableList<MusicTrack> = readList("queue")
    fun saveQueue(list: List<MusicTrack>) = writeList("queue", list)

    fun getDownloads(): MutableList<DownloadedTrack> {
        val raw = prefs.getString("downloads", null) ?: return mutableListOf()
        return try {
            gson.fromJson(raw, object : TypeToken<MutableList<DownloadedTrack>>() {}.type) ?: mutableListOf()
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    fun saveDownloads(list: List<DownloadedTrack>) {
        prefs.edit().putString("downloads", gson.toJson(list)).apply()
    }

    fun addDownload(d: DownloadedTrack) {
        val list = getDownloads()
        list.removeAll { it.track.videoId == d.track.videoId }
        list.add(0, d)
        saveDownloads(list)
    }

    fun removeDownload(videoId: String) {
        val list = getDownloads()
        list.removeAll { it.track.videoId == videoId }
        saveDownloads(list)
    }

    fun isDownloaded(videoId: String): Boolean = getDownloads().any { it.track.videoId == videoId }
    fun getDownload(videoId: String): DownloadedTrack? = getDownloads().find { it.track.videoId == videoId }

    fun renamePlaylist(playlistId: String, name: String) {
        val pls = getPlaylists()
        pls.find { it.id == playlistId }?.name = name
        writePlaylists(pls)
    }

    fun moveInPlaylist(playlistId: String, from: Int, to: Int) {
        val pls = getPlaylists()
        val p = pls.find { it.id == playlistId } ?: return
        if (from !in p.tracks.indices || to !in p.tracks.indices) return
        val item = p.tracks.removeAt(from)
        p.tracks.add(to, item)
        writePlaylists(pls)
    }

    fun exportLibrary(): String {
        val map = mapOf(
            "favorites" to getFavorites(),
            "recents" to getRecents(),
            "playlists" to getPlaylists(),
            "queue" to getQueue()
        )
        return gson.toJson(map)
    }

    fun importLibrary(json: String): Boolean {
        return try {
            val root = gson.fromJson(json, JsonObject::class.java)
            if (root.has("favorites")) writeList("favorites", gson.fromJson(root.get("favorites"), object : TypeToken<List<MusicTrack>>() {}.type))
            if (root.has("recents")) writeList("recents", gson.fromJson(root.get("recents"), object : TypeToken<List<MusicTrack>>() {}.type))
            if (root.has("queue")) writeList("queue", gson.fromJson(root.get("queue"), object : TypeToken<List<MusicTrack>>() {}.type))
            if (root.has("playlists")) prefs.edit().putString("playlists", gson.toJson(root.get("playlists"))).apply()
            true
        } catch (_: Exception) {
            false
        }
    }

    fun toggleFavorite(track: MusicTrack): Boolean {
        val list = getFavorites()
        val exists = list.any { it.videoId == track.videoId }
        if (exists) list.removeAll { it.videoId == track.videoId } else list.add(0, track)
        writeList("favorites", list.take(300))
        return !exists
    }

    fun isFavorite(videoId: String): Boolean = getFavorites().any { it.videoId == videoId }

    fun addRecent(track: MusicTrack) {
        val list = getRecents()
        list.removeAll { it.videoId == track.videoId }
        list.add(0, track)
        writeList("recents", list.take(100))
    }

    fun createPlaylist(name: String): MusicPlaylist {
        val pls = getPlaylists()
        val p = MusicPlaylist(id = System.currentTimeMillis().toString(), name = name)
        pls.add(0, p)
        writePlaylists(pls)
        return p
    }

    fun addToPlaylist(playlistId: String, track: MusicTrack) {
        val pls = getPlaylists()
        val p = pls.find { it.id == playlistId } ?: return
        if (p.tracks.none { it.videoId == track.videoId }) p.tracks.add(track)
        writePlaylists(pls)
    }

    fun removeFromPlaylist(playlistId: String, videoId: String) {
        val pls = getPlaylists()
        pls.find { it.id == playlistId }?.tracks?.removeAll { it.videoId == videoId }
        writePlaylists(pls)
    }

    fun deletePlaylist(playlistId: String) {
        val pls = getPlaylists()
        pls.removeAll { it.id == playlistId }
        writePlaylists(pls)
    }

    fun savePlaybackState(videoId: String, positionMs: Int, queueIndex: Int, shuffle: Boolean, repeat: String) {
        prefs.edit()
            .putString("last_video", videoId)
            .putInt("last_pos", positionMs)
            .putInt("last_index", queueIndex)
            .putBoolean("last_shuffle", shuffle)
            .putString("last_repeat", repeat)
            .apply()
    }

    fun lastState(): PlaybackState = PlaybackState(
        videoId = prefs.getString("last_video", null),
        positionMs = prefs.getInt("last_pos", 0),
        index = prefs.getInt("last_index", -1),
        shuffle = prefs.getBoolean("last_shuffle", false),
        repeat = prefs.getString("last_repeat", RepeatMode.OFF.name) ?: RepeatMode.OFF.name
    )

    data class PlaybackState(val videoId: String?, val positionMs: Int, val index: Int, val shuffle: Boolean, val repeat: String)

    fun search(query: String): List<MusicTrack> {
        // 1) NewPipeExtractor search (PRIMARY).
        try {
            ensureNewPipe(client)
            val search = ServiceList.YouTube.searchQHFactory
                .fromQuery(query, listOf("music_songs"), null)
            val info = SearchInfo.getInfo(ServiceList.YouTube, search)
            val tracks = info.relatedItems.mapNotNull { item ->
                val s = item as? StreamInfoItem ?: return@mapNotNull null
                val videoId = extractVideoId(s.url) ?: return@mapNotNull null
                MusicTrack(
                    videoId = videoId,
                    title = s.name ?: return@mapNotNull null,
                    artist = s.uploaderName.orEmpty().replace(" - Topic", ""),
                    thumbnail = s.thumbnails.lastOrNull()?.url.orEmpty(),
                    durationSec = s.duration
                )
            }
            if (tracks.isNotEmpty()) return tracks.take(30)
            Log.w(TAG, "NewPipe search returned empty for query='$query', trying Piped fallback")
        } catch (e: Exception) {
            Log.w(TAG, "NewPipe search failed for query='$query': ${e.message}", e)
        }

        // 2) Piped fallback (secondary only).
        val enc = URLEncoder.encode(query, "UTF-8")
        return fetchTracks(listOf(
            "${piped[0]}/search?q=$enc&filter=music_songs",
            "${piped[1]}/search?q=$enc&filter=music_songs",
            "${piped[0]}/search?q=$enc&filter=videos"
        ), true)
    }

    fun trending(): List<MusicTrack> {
        // 1) NewPipeExtractor trending (PRIMARY).
        try {
            ensureNewPipe(client)
            val kiosk = ServiceList.YouTube.kioskList.getExtractorById("Trending", null as org.schabi.newpipe.extractor.Page?)
            kiosk.fetchPage()
            val tracks = kiosk.initialPage.items.mapNotNull { item ->
                val s = item as? StreamInfoItem ?: return@mapNotNull null
                val videoId = extractVideoId(s.url) ?: return@mapNotNull null
                MusicTrack(
                    videoId = videoId,
                    title = s.name ?: return@mapNotNull null,
                    artist = s.uploaderName.orEmpty().replace(" - Topic", ""),
                    thumbnail = s.thumbnails.lastOrNull()?.url.orEmpty(),
                    durationSec = s.duration
                )
            }
            if (tracks.isNotEmpty()) return tracks.take(30)
            Log.w(TAG, "NewPipe trending returned empty, trying Piped fallback")
        } catch (e: Exception) {
            Log.w(TAG, "NewPipe trending failed: ${e.message}", e)
        }

        // 2) Piped fallback (secondary only).
        return fetchTracks(listOf(
            "${piped[0]}/trending?region=IN",
            "${piped[1]}/trending?region=IN",
            "${piped[0]}/trending?region=US"
        ), false)
    }

    fun related(videoId: String): List<MusicTrack> {
        // 1) NewPipeExtractor related (PRIMARY).
        try {
            ensureNewPipe(client)
            val info = StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$videoId")
            val tracks = info.relatedItems.mapNotNull { item ->
                val s = item as? StreamInfoItem ?: return@mapNotNull null
                val id = extractVideoId(s.url) ?: return@mapNotNull null
                MusicTrack(
                    videoId = id,
                    title = s.name ?: return@mapNotNull null,
                    artist = s.uploaderName.orEmpty().replace(" - Topic", ""),
                    thumbnail = s.thumbnails.lastOrNull()?.url.orEmpty(),
                    durationSec = s.duration
                )
            }
            if (tracks.isNotEmpty()) return tracks.take(30)
        } catch (e: Exception) {
            Log.w(TAG, "NewPipe related failed for $videoId: ${e.message}", e)
        }

        // 2) Piped fallback.
        val body = getJson("${piped[0]}/streams/$videoId") ?: getJson("${piped[1]}/streams/$videoId") ?: return emptyList()
        return try {
            val root = gson.fromJson(body, JsonObject::class.java)
            parseArray(root.getAsJsonArray("relatedStreams") ?: JsonArray(), false)
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun resolveStream(videoId: String): String? {
        // 1) NewPipeExtractor (PRIMARY - handles YouTube extraction/cipher changes).
        try {
            ensureNewPipe(client)
            val info = StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$videoId")
            val best = info.audioStreams
                .filter { !it.content.isNullOrBlank() }
                .maxByOrNull { it.averageBitrate }
                ?: info.audioStreams.firstOrNull { !it.content.isNullOrBlank() }
            val url = best?.content
            if (!url.isNullOrBlank()) return url
            Log.w(TAG, "NewPipe resolved no audio stream for $videoId, trying Piped fallback")
        } catch (e: Exception) {
            Log.w(TAG, "NewPipe resolve failed for $videoId: ${e.message}", e)
        }

        // 2) Piped fallback (secondary only).
        for (base in piped) {
            val body = getJson("$base/streams/$videoId") ?: continue
            try {
                val root = gson.fromJson(body, JsonObject::class.java)
                val audio = root.getAsJsonArray("audioStreams") ?: continue
                var bestUrl: String? = null
                var bestBitrate = -1
                for (el in audio) {
                    val obj = el.asJsonObject
                    val mime = obj.get("mimeType")?.asString.orEmpty()
                    if (!mime.contains("audio")) continue
                    val url = obj.get("url")?.asString.orEmpty()
                    if (url.isBlank()) continue
                    val br = obj.get("bitrate")?.asInt ?: 0
                    if (br > bestBitrate) {
                        bestBitrate = br
                        bestUrl = url
                    } else if (bestUrl == null) {
                        bestUrl = url
                    }
                }
                if (!bestUrl.isNullOrBlank()) return bestUrl
            } catch (_: Exception) {
            }
        }
        return null
    }

    fun fetchLyrics(artist: String, title: String): List<LyricLine> {
        val a = URLEncoder.encode(artist, "UTF-8")
        val t = URLEncoder.encode(title, "UTF-8")
        val body = getJson("https://lrclib.net/api/get?artist_name=$a&track_name=$t")
            ?: getJson("https://lrclib.net/api/search?q=${URLEncoder.encode("$artist $title", "UTF-8")}")
            ?: return emptyList()
        return try {
            val el = gson.fromJson(body, com.google.gson.JsonElement::class.java)
            val obj = when {
                el.isJsonObject -> el.asJsonObject
                el.isJsonArray && el.asJsonArray.size() > 0 && el.asJsonArray[0].isJsonObject -> el.asJsonArray[0].asJsonObject
                else -> return emptyList()
            }
            val synced = obj.get("syncedLyrics")?.asString.orEmpty()
            if (synced.isNotBlank()) {
                parseLrc(synced)
            } else {
                val plain = obj.get("plainLyrics")?.asString.orEmpty()
                plain.lines().filter { it.isNotBlank() }.map { LyricLine(-1, it) }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun parseLrc(lrc: String): List<LyricLine> {
        val re = Regex("\\[(\\d{1,2}):(\\d{2})(?:\\.(\\d{1,3}))?](.*)")
        return lrc.lines().mapNotNull { line ->
            val m = re.find(line) ?: return@mapNotNull null
            val min = m.groupValues[1].toLongOrNull() ?: 0
            val sec = m.groupValues[2].toLongOrNull() ?: 0
            val msRaw = m.groupValues[3]
            val ms = when (msRaw.length) {
                3 -> msRaw.toLongOrNull() ?: 0
                2 -> (msRaw.toLongOrNull() ?: 0) * 10
                1 -> (msRaw.toLongOrNull() ?: 0) * 100
                else -> 0
            }
            val text = m.groupValues[4].trim()
            if (text.isBlank()) null else LyricLine(min * 60000 + sec * 1000 + ms, text)
        }
    }

    private fun extractVideoId(url: String?): String? {
        // Search result items can carry a null URL (hostile/odd provider payloads);
        // never dereference it (would crash the search/play path).
        if (url.isNullOrBlank()) return null
        val fromWatch = Regex("[?&]v=([a-zA-Z0-9_-]{6,})").find(url)?.groupValues?.get(1)
        if (!fromWatch.isNullOrBlank()) return fromWatch
        val short = url.substringAfter("/watch?v=", "").substringBefore("&")
        if (short.length >= 6 && !short.contains('/')) return short
        val last = url.substringAfterLast('/').substringBefore('?').substringBefore('&')
        return last.takeIf { it.length >= 6 && !it.contains('=') }
    }

    private fun fetchTracks(urls: List<String>, isSearch: Boolean): List<MusicTrack> {
        for (url in urls) {
            val body = getJson(url) ?: continue
            val parsed = try {
                if (isSearch) {
                    val root = gson.fromJson(body, JsonObject::class.java)
                    parseArray(root.getAsJsonArray("items") ?: JsonArray(), true)
                } else {
                    val el = gson.fromJson(body, com.google.gson.JsonElement::class.java)
                    if (el.isJsonArray) parseArray(el.asJsonArray, false) else emptyList()
                }
            } catch (_: Exception) {
                emptyList()
            }
            if (parsed.isNotEmpty()) return parsed
        }
        return emptyList()
    }

    private fun parseArray(items: JsonArray, isSearch: Boolean): List<MusicTrack> {
        return items.mapNotNull { el ->
            if (!el.isJsonObject) return@mapNotNull null
            val obj = el.asJsonObject
            val type = obj.get("type")?.asString.orEmpty()
            if (isSearch && type.isNotBlank() && type != "stream") return@mapNotNull null
            val title = obj.get("title")?.asString?.trim().orEmpty().ifBlank { return@mapNotNull null }
            val url = obj.get("url")?.asString.orEmpty()
            val videoId = Regex("[?&]v=([a-zA-Z0-9_-]{6,})").find(url)?.groupValues?.get(1)
                ?: url.substringAfter("/watch?v=", "").substringBefore("&").takeIf { it.length >= 6 }
                ?: return@mapNotNull null
            val uploader = obj.get("uploaderName")?.asString?.trim().orEmpty().replace(" - Topic", "")
            val durationSec = obj.get("duration")?.let {
                when {
                    it.isJsonPrimitive && it.asJsonPrimitive.isNumber -> it.asLong
                    else -> 0L
                }
            } ?: 0L
            val thumb = obj.get("thumbnail")?.asString.orEmpty()
            MusicTrack(videoId = videoId, title = title, artist = uploader, thumbnail = thumb, durationSec = durationSec)
        }.take(30)
    }

    private fun getJson(url: String): String? {
        return try {
            val req = okhttp3.Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) null else resp.body?.string()
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun readList(key: String): MutableList<MusicTrack> {
        val raw = prefs.getString(key, null) ?: return mutableListOf()
        return try {
            gson.fromJson(raw, object : TypeToken<MutableList<MusicTrack>>() {}.type) ?: mutableListOf()
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    private fun writeList(key: String, list: List<MusicTrack>) {
        prefs.edit().putString(key, gson.toJson(list)).apply()
    }

    private fun readPlaylists(): MutableList<MusicPlaylist> {
        val raw = prefs.getString("playlists", null) ?: return mutableListOf()
        return try {
            gson.fromJson(raw, object : TypeToken<MutableList<MusicPlaylist>>() {}.type) ?: mutableListOf()
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    private fun writePlaylists(list: List<MusicPlaylist>) {
        prefs.edit().putString("playlists", gson.toJson(list)).apply()
    }
}
