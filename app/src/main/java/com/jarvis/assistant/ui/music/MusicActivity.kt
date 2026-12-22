package com.jarvis.assistant.ui.music

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.jarvis.assistant.R
import com.jarvis.assistant.databinding.ActivityMusicBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URL

class MusicActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMusicBinding
    private lateinit var repo: MusicRepository
    private val adapter = MusicAdapter(
        onClick = { index -> playFromCurrentList(index) },
        onLongClick = { showTrackMenu(it) }
    )

    private var currentList: List<MusicTrack> = emptyList()
    private var currentIndex: Int = -1
    private var selectedTab = TAB_TRENDING
    private var lyrics: List<LyricLine> = emptyList()
    private var lyricsTrackId: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMusicBinding.inflate(layoutInflater)
        setContentView(binding.root)
        repo = MusicRepository(this)

        binding.btnBack.setOnClickListener { finish() }
        binding.rvResults.layoutManager = LinearLayoutManager(this)
        binding.rvResults.adapter = adapter

        binding.btnSearch.setOnClickListener { doSearch() }
        binding.etSearch.setOnEditorActionListener { _, actionId, _ -> if (actionId == EditorInfo.IME_ACTION_SEARCH) { doSearch(); true } else false }

        binding.tabForYou.setOnClickListener { selectTab(TAB_FORYOU) }
        binding.tabTrending.setOnClickListener { selectTab(TAB_TRENDING) }
        binding.tabFavorites.setOnClickListener { selectTab(TAB_FAVORITES) }
        binding.tabRecents.setOnClickListener { selectTab(TAB_RECENTS) }
        binding.tabPlaylists.setOnClickListener { selectTab(TAB_PLAYLISTS) }
        binding.tabDownloads.setOnClickListener { selectTab(TAB_DOWNLOADS) }

        binding.btnPlayPause.setOnClickListener { MusicPlaybackService.toggle(this) }
        binding.btnNext.setOnClickListener { MusicPlaybackService.next(this) }
        binding.btnPrev.setOnClickListener { MusicPlaybackService.prev(this) }
        binding.btnFavorite.setOnClickListener { currentTrack()?.let { toggleFavorite(it) } }
        binding.btnOpenPlayer.setOnClickListener { showFullPlayer(true) }
        binding.btnClosePlayer.setOnClickListener { showFullPlayer(false) }
        binding.btnPlayerPlayPause.setOnClickListener { MusicPlaybackService.toggle(this) }
        binding.btnPlayerNext.setOnClickListener { MusicPlaybackService.next(this) }
        binding.btnPlayerPrev.setOnClickListener { MusicPlaybackService.prev(this) }
        binding.btnPlayerFavorite.setOnClickListener { currentTrack()?.let { toggleFavorite(it) } }
        binding.btnShuffle.setOnClickListener { MusicPlaybackService.shuffle = !MusicPlaybackService.shuffle; updateShuffleRepeatUi(); toast(if (MusicPlaybackService.shuffle) "Shuffle on" else "Shuffle off") }
        binding.btnRepeat.setOnClickListener {
            MusicPlaybackService.repeatMode = when (MusicPlaybackService.repeatMode) { RepeatMode.OFF -> RepeatMode.ALL; RepeatMode.ALL -> RepeatMode.ONE; RepeatMode.ONE -> RepeatMode.OFF }
            updateShuffleRepeatUi(); toast("Repeat: ${MusicPlaybackService.repeatMode.name.lowercase()}")
        }
        binding.btnDownload.setOnClickListener { currentTrack()?.let { downloadTrack(it) } }
        binding.btnAddPlaylist.setOnClickListener { currentTrack()?.let { showAddToPlaylistDialog(it) } }
        binding.btnImportExport.setOnClickListener { showImportExportDialog() }

        binding.seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) { if (fromUser) binding.tvPos.text = formatDuration((progress/1000).toLong()) }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) { seekBar?.let { MusicPlaybackService.seekTo(it.progress) } }
        })

        observePlayback()
        restoreStateIfAny()

        val initialQuery = intent.getStringExtra(EXTRA_QUERY)?.trim().orEmpty()
        if (initialQuery.isNotBlank()) { binding.etSearch.setText(initialQuery); doSearch() } else selectTab(TAB_FORYOU)
    }

    private fun observePlayback() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { MusicPlaybackService.currentTrack.collect { track -> if (track != null) bindTrack(track) } }
                launch { MusicPlaybackService.isPlaying.collect { playing ->
                    val icon = if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
                    binding.btnPlayPause.setImageResource(icon)
                    binding.btnPlayerPlayPause.setImageResource(icon)
                } }
                launch { MusicPlaybackService.positionMs.collect { pos ->
                    binding.seekBar.progress = pos
                    binding.tvPos.text = formatDuration((pos/1000).toLong())
                    updateLyricsHighlight(pos.toLong())
                } }
                launch { MusicPlaybackService.durationMs.collect { dur -> if (dur > 0) { binding.seekBar.max = dur; binding.tvDur.text = formatDuration((dur/1000).toLong()) } } }
            }
        }
    }

    private fun bindTrack(track: MusicTrack) {
        binding.nowPlayingBar.visibility = View.VISIBLE
        binding.tvNowPlaying.text = track.title
        binding.tvNowPlayingSub.text = track.subtitle().ifBlank { "Playing" }
        binding.tvPlayerTitle.text = track.title
        binding.tvPlayerArtist.text = track.artist
        updateFavoriteButton(track.videoId)
        if (lyricsTrackId != track.videoId) loadLyrics(track)
    }

    private fun selectTab(tab: Int) {
        selectedTab = tab
        updateTabUi()
        when (tab) {
            TAB_FORYOU -> loadForYou()
            TAB_TRENDING -> loadTrending()
            TAB_FAVORITES -> showLocal(repo.getFavorites(), "No favorites yet. Long-press a track to add it.")
            TAB_RECENTS -> showLocal(repo.getRecents(), "No recent plays yet.")
            TAB_PLAYLISTS -> showPlaylists()
            TAB_DOWNLOADS -> showDownloads()
        }
    }

    private fun updateTabUi() {
        fun a(v: TextView, on: Boolean) { v.alpha = if (on) 1f else 0.5f }
        a(binding.tabForYou, selectedTab==TAB_FORYOU); a(binding.tabTrending, selectedTab==TAB_TRENDING); a(binding.tabFavorites, selectedTab==TAB_FAVORITES)
        a(binding.tabRecents, selectedTab==TAB_RECENTS); a(binding.tabPlaylists, selectedTab==TAB_PLAYLISTS); a(binding.tabDownloads, selectedTab==TAB_DOWNLOADS)
    }

    private fun doSearch() {
        val query = binding.etSearch.text?.toString()?.trim().orEmpty()
        if (query.isBlank()) { toast("Enter a song or artist name."); return }
        selectedTab = TAB_SEARCH; updateTabUi()
        binding.progress.visibility = View.VISIBLE; binding.tvStatus.text = "Searching for \"$query\"..."
        lifecycleScope.launch {
            val results = withContext(Dispatchers.IO) { repo.search(query) }
            binding.progress.visibility = View.GONE
            currentList = results; adapter.submit(results)
            binding.tvStatus.text = if (results.isEmpty()) "No results found." else "${results.size} results"
        }
    }

    private fun loadTrending() {
        binding.progress.visibility = View.VISIBLE; binding.tvStatus.text = "Loading trending music..."
        lifecycleScope.launch {
            val results = withContext(Dispatchers.IO) { repo.trending() }
            binding.progress.visibility = View.GONE
            currentList = results; adapter.submit(results)
            binding.tvStatus.text = if (results.isEmpty()) "Couldn't load trending. Check connection." else "Trending now (${results.size})"
        }
    }

    private fun showLocal(list: List<MusicTrack>, emptyMsg: String) { currentList = list; adapter.submit(list); binding.tvStatus.text = if (list.isEmpty()) emptyMsg else "${list.size} tracks" }

    private fun showPlaylists() {
        val playlists = repo.getPlaylists()
        if (playlists.isEmpty()) { currentList = emptyList(); adapter.submit(emptyList()); binding.tvStatus.text = "No playlists. Tap + on a track or use menu to create one."; showCreatePlaylistDialog(); return }
        val names = playlists.map { "${it.name} (${it.tracks.size})" }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Playlists").setItems(names) { _, which ->
            val p = playlists[which]
            val actions = arrayOf("Open", "Rename", "Delete")
            AlertDialog.Builder(this).setTitle(p.name).setItems(actions) { _, a ->
                when (a) {
                    0 -> { currentList = p.tracks.toList(); adapter.submit(currentList); binding.tvStatus.text = "Playlist: ${p.name} (${p.tracks.size})" }
                    1 -> { val input = EditText(this); input.setText(p.name)
                        AlertDialog.Builder(this).setTitle("Rename playlist").setView(input).setPositiveButton("Save") { _, _ ->
                            val name = input.text.toString().trim(); if (name.isNotBlank()) { repo.renamePlaylist(p.id, name); toast("Renamed"); showPlaylists() }
                        }.setNegativeButton("Cancel", null).show() }
                    2 -> { AlertDialog.Builder(this).setTitle("Delete playlist?").setMessage("Delete \"${p.name}\"? This cannot be undone.").setPositiveButton("Delete") { _, _ -> repo.deletePlaylist(p.id); toast("Deleted"); showPlaylists() }.setNegativeButton("Cancel", null).show() }
                }
            }.show()
        }.setPositiveButton("New playlist") { _, _ -> showCreatePlaylistDialog() }.setNegativeButton("Close", null).show()
    }

    private fun showDownloads() {
        val downloads = repo.getDownloads()
        val tracks = downloads.map { it.track }
        currentList = tracks; adapter.submit(tracks)
        binding.tvStatus.text = if (tracks.isEmpty()) "No downloaded music yet." else "Downloaded (${tracks.size})"
    }

    private fun playFromCurrentList(index: Int) {
        if (index !in currentList.indices) return
        currentIndex = index
        val track = currentList[index]
        MusicPlaybackService.playTrack(this, track, currentList, index)
        bindTrack(track)
        binding.tvNowPlayingSub.text = "Starting playback..."
        repo.saveQueue(currentList)
    }

    private fun toggleFavorite(track: MusicTrack) {
        val nowFav = repo.toggleFavorite(track)
        toast(if (nowFav) "Added to favorites" else "Removed from favorites")
        updateFavoriteButton(track.videoId)
        if (selectedTab == TAB_FAVORITES) showLocal(repo.getFavorites(), "No favorites yet. Long-press a track to add it.")
    }

    private fun updateFavoriteButton(videoId: String) {
        val fav = repo.isFavorite(videoId)
        val icon = if (fav) android.R.drawable.btn_star_big_on else android.R.drawable.btn_star_big_off
        binding.btnFavorite.setImageResource(icon); binding.btnPlayerFavorite.setImageResource(icon)
    }

    private fun currentTrack(): MusicTrack? = MusicPlaybackService.currentTrack.value ?: currentList.getOrNull(currentIndex)

    private fun showTrackMenu(track: MusicTrack) {
        val opts = arrayOf("Play", "Add to favorites", "Add to playlist", "Download", "Open artist")
        AlertDialog.Builder(this).setTitle(track.title).setItems(opts) { _, which ->
            when (which) { 0 -> { val idx = currentList.indexOfFirst { it.videoId == track.videoId }; if (idx>=0) playFromCurrentList(idx) else MusicPlaybackService.playTrack(this, track, listOf(track), 0) }
                1 -> toggleFavorite(track)
                2 -> showAddToPlaylistDialog(track)
                3 -> downloadTrack(track)
                4 -> showArtistPage(track.artist) }
        }.show()
    }

    private fun showAddToPlaylistDialog(track: MusicTrack) {
        val pls = repo.getPlaylists()
        val names = (listOf("+ Create new playlist") + pls.map { it.name }).toTypedArray()
        AlertDialog.Builder(this).setTitle("Add to playlist").setItems(names) { _, which ->
            if (which == 0) {
                val input = EditText(this); input.hint = "Playlist name"
                AlertDialog.Builder(this).setTitle("New playlist").setView(input).setPositiveButton("Create") { _, _ ->
                    val name = input.text.toString().trim().ifBlank { "My Playlist" }
                    val p = repo.createPlaylist(name); repo.addToPlaylist(p.id, track); toast("Added to ${p.name}")
                }.setNegativeButton("Cancel", null).show()
            } else { val p = pls[which-1]; repo.addToPlaylist(p.id, track); toast("Added to ${p.name}") }
        }.show()
    }

    private fun showCreatePlaylistDialog() {
        val input = EditText(this); input.hint = "Playlist name"
        AlertDialog.Builder(this).setTitle("New playlist").setView(input).setPositiveButton("Create") { _, _ ->
            val name = input.text.toString().trim().ifBlank { "My Playlist" }; repo.createPlaylist(name); toast("Playlist created"); if (selectedTab==TAB_PLAYLISTS) showPlaylists()
        }.setNegativeButton("Cancel", null).show()
    }

    private fun showImportExportDialog() {
        val opts = arrayOf("Export library JSON", "Import library JSON")
        AlertDialog.Builder(this).setTitle("Library").setItems(opts) { _, which ->
            if (which == 0) {
                val json = repo.exportLibrary()
                val file = File(getExternalFilesDir(null), "jarvis-music-library.json")
                file.writeText(json)
                toast("Exported: ${file.absolutePath}")
            } else {
                val file = File(getExternalFilesDir(null), "jarvis-music-library.json")
                if (!file.exists()) { toast("No import file at ${file.absolutePath}"); return@setItems }
                val ok = repo.importLibrary(file.readText())
                toast(if (ok) "Library imported" else "Import failed")
                selectTab(selectedTab)
            }
        }.show()
    }

    private fun downloadTrack(track: MusicTrack) {
        if (repo.isDownloaded(track.videoId)) { toast("Already downloaded"); return }
        toast("Downloading ${track.title}...")
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                try {
                    val url = repo.resolveStream(track.videoId) ?: return@withContext false
                    val dir = File(getExternalFilesDir("music") ?: filesDir, "music")
                    dir.mkdirs()
                    val out = File(dir, "${track.videoId}.m4a")
                    URL(url).openStream().use { input -> out.outputStream().use { output -> input.copyTo(output) } }
                    repo.addDownload(DownloadedTrack(track, out.absolutePath))
                    true
                } catch (_: Exception) { false }
            }
            toast(if (ok) "Downloaded" else "Download failed")
            if (selectedTab == TAB_DOWNLOADS) showDownloads()
        }
    }

    private fun loadLyrics(track: MusicTrack) {
        lyricsTrackId = track.videoId
        lyrics = emptyList()
        binding.tvLyrics.text = ""; binding.tvLyricsStatus.text = "Loading lyrics..."
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) { repo.fetchLyrics(track.artist, track.title) }
            if (lyricsTrackId != track.videoId) return@launch
            lyrics = res
            if (res.isEmpty()) { binding.tvLyricsStatus.text = "No lyrics found."; binding.tvLyrics.text = "" }
            else {
                binding.tvLyricsStatus.text = if (res.any { it.timeMs >= 0 }) "Synced lyrics" else "Lyrics"
                binding.tvLyrics.text = res.joinToString("\n") { it.text }
            }
        }
    }

    private fun updateLyricsHighlight(posMs: Long) {
        if (lyrics.isEmpty() || lyrics.none { it.timeMs >= 0 }) return
        val idx = lyrics.indexOfLast { it.timeMs >= 0 && it.timeMs <= posMs }
        if (idx < 0) return
        val current = lyrics.getOrNull(idx)?.text ?: return
        binding.tvLyricsStatus.text = "♪ $current"
    }

    private fun showFullPlayer(show: Boolean) {
        binding.fullPlayerView.visibility = if (show) View.VISIBLE else View.GONE
        binding.libraryView.visibility = if (show) View.GONE else View.VISIBLE
    }

    private fun updateShuffleRepeatUi() {
        binding.btnShuffle.alpha = if (MusicPlaybackService.shuffle) 1f else 0.4f
        binding.btnRepeat.alpha = if (MusicPlaybackService.repeatMode != RepeatMode.OFF) 1f else 0.4f
    }

    private fun restoreStateIfAny() {
        val state = repo.lastState()
        val queue = repo.getQueue()
        if (state.videoId != null && queue.isNotEmpty()) {
            val idx = state.index.takeIf { it in queue.indices } ?: queue.indexOfFirst { it.videoId == state.videoId }.takeIf { it >= 0 } ?: 0
            currentList = queue; currentIndex = idx; adapter.submit(queue)
            binding.tvStatus.text = "Restored last queue (${queue.size})"
        }
        updateShuffleRepeatUi()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private class MusicAdapter(
        private val onClick: (Int) -> Unit,
        private val onLongClick: (MusicTrack) -> Unit
    ) : RecyclerView.Adapter<MusicAdapter.VH>() {
        private val items = mutableListOf<MusicTrack>()
        fun submit(list: List<MusicTrack>) { items.clear(); items.addAll(list); notifyDataSetChanged() }
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_music_result, parent, false)
            return VH(view)
        }
        override fun getItemCount(): Int = items.size
        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.title.text = item.title
            holder.subtitle.text = item.subtitle().ifBlank { "Tap to play" }
            holder.thumb.setImageResource(R.drawable.ic_music_note)
            holder.itemView.setOnClickListener { onClick(holder.bindingAdapterPosition) }
            holder.itemView.setOnLongClickListener { onLongClick(item); true }
        }
        class VH(view: View) : RecyclerView.ViewHolder(view) {
            val thumb: ImageView = view.findViewById(R.id.ivThumb)
            val title: TextView = view.findViewById(R.id.tvTitle)
            val subtitle: TextView = view.findViewById(R.id.tvSubtitle)
        }
    }

    private fun loadForYou() {
        binding.progress.visibility = View.VISIBLE; binding.tvStatus.text = "Building recommendations..."
        lifecycleScope.launch {
            val results = withContext(Dispatchers.IO) {
                val seeds = (repo.getFavorites().take(3) + repo.getRecents().take(3)).distinctBy { it.videoId }
                val related = seeds.firstOrNull()?.let { repo.related(it.videoId) }.orEmpty()
                val q = seeds.firstOrNull()?.artist?.takeIf { it.isNotBlank() } ?: seeds.firstOrNull()?.title
                val search = if (related.size < 10 && !q.isNullOrBlank()) repo.search(q) else emptyList()
                (related + search + repo.trending()).distinctBy { it.videoId }.take(30)
            }
            binding.progress.visibility = View.GONE
            currentList = results; adapter.submit(results)
            binding.tvStatus.text = if (results.isEmpty()) "Listen to a few songs to get recommendations." else "Recommended for you (${results.size})"
        }
    }

    private fun showArtistPage(artist: String) {
        if (artist.isBlank()) return
        selectedTab = TAB_SEARCH; updateTabUi()
        binding.etSearch.setText(artist)
        binding.progress.visibility = View.VISIBLE; binding.tvStatus.text = "Loading artist: $artist"
        lifecycleScope.launch {
            val results = withContext(Dispatchers.IO) { repo.search(artist) }
            binding.progress.visibility = View.GONE
            currentList = results; adapter.submit(results)
            binding.tvStatus.text = if (results.isEmpty()) "No results for $artist" else "Artist: $artist (${results.size})"
        }
    }

    companion object {
        const val EXTRA_QUERY = "query"
        private const val TAB_FORYOU = 0
        private const val TAB_TRENDING = 1
        private const val TAB_SEARCH = 2
        private const val TAB_FAVORITES = 3
        private const val TAB_RECENTS = 4
        private const val TAB_PLAYLISTS = 5
        private const val TAB_DOWNLOADS = 6
    }
}
