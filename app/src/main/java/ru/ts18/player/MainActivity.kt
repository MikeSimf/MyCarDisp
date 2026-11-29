package ru.ts18.player

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.media.MediaMetadata
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.Settings
import android.widget.SeekBar
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import ru.ts18.player.databinding.ActivityMainBinding
import java.io.File
import java.util.Locale

/**
 * Один экран с двумя источниками:
 *  - LOCAL — своё воспроизведение файлов с флешки (ExoPlayer);
 *  - BT    — пульт к системному Bluetooth-плееру через MediaSession.
 */
class MainActivity : AppCompatActivity() {

    private enum class Mode { LOCAL, BT }

    private data class Track(val uri: Uri, val title: String, val artist: String)

    private lateinit var binding: ActivityMainBinding
    private lateinit var player: ExoPlayer
    private lateinit var bt: BtSource

    private val tracks = ArrayList<Track>()
    private var mode = Mode.LOCAL
    private var userSeeking = false
    private var artHash = 0

    private val handler = Handler(Looper.getMainLooper())

    /** Раз в полсекунды обновляет полосу перемотки, состояние для телефона и команды. */
    private val ticker = object : Runnable {
        override fun run() {
            updateProgress()
            publishState()
            handleRemoteCommands()
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        player = ExoPlayer.Builder(this).build()
        player.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .build(),
            true // ExoPlayer сам управляет аудиофокусом
        )

        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                artHash = 0
                updateLocalUi()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                updateLocalUi()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                updateLocalUi()
            }
        })

        // Колбэк прилетает из фонового потока — переключаемся на UI-поток.
        bt = BtSource(this) { runOnUiThread { updateBtUi() } }

        setupUi()
        requestPermissionsIfNeeded()
        loadTracks()
    }

    // ---------------------------------------------------------------- UI

    private fun setupUi() {
        binding.toggleGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (isChecked) {
                setMode(if (checkedId == R.id.tabLocal) Mode.LOCAL else Mode.BT)
            }
        }
        binding.toggleGroup.check(R.id.tabLocal)

        binding.btnPlay.setOnClickListener { togglePlay() }
        binding.btnNext.setOnClickListener { nextTrack() }
        binding.btnPrev.setOnClickListener { previousTrack() }

        binding.seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser && mode == Mode.LOCAL) {
                    val duration = player.duration
                    if (duration > 0) {
                        binding.tvPosition.text = formatTime(duration * progress / 1000)
                    }
                }
            }

            override fun onStartTrackingTouch(bar: SeekBar?) {
                userSeeking = true
            }

            override fun onStopTrackingTouch(bar: SeekBar?) {
                userSeeking = false
                if (mode == Mode.LOCAL) {
                    val duration = player.duration
                    if (duration > 0) {
                        player.seekTo(duration * (bar?.progress ?: 0) / 1000)
                    }
                }
            }
        })

        // Подсказка про доступ к уведомлениям — по нажатию открываем настройки.
        binding.tvStatus.setOnClickListener { openNotificationAccess() }
    }

    private fun setMode(newMode: Mode) {
        mode = newMode

        if (newMode == Mode.LOCAL) {
            binding.seekBar.isEnabled = true
            updateLocalUi()
            return
        }

        // Уходим в Bluetooth: своё воспроизведение обязательно останавливаем,
        // иначе два источника будут играть одновременно.
        player.pause()
        binding.seekBar.isEnabled = false
        bt.start()

        binding.tvStatus.text =
            if (bt.hasAccess()) "" else getString(R.string.need_notification_access)

        updateBtUi()
    }

    // ------------------------------------------------------------ команды

    private fun togglePlay() {
        if (mode == Mode.LOCAL) {
            if (tracks.isEmpty()) return
            if (player.isPlaying) player.pause() else player.play()
            return
        }

        val controller = bt.controller
        if (controller == null) {
            binding.tvStatus.text = getString(R.string.no_bt_source)
            bt.refresh()
            return
        }

        if (controller.playbackState?.state == PlaybackState.STATE_PLAYING) {
            controller.transportControls.pause()
        } else {
            controller.transportControls.play()
        }
    }

    private fun nextTrack() {
        if (mode == Mode.LOCAL) {
            if (tracks.isNotEmpty()) player.seekToNextMediaItem()
        } else {
            bt.controller?.transportControls?.skipToNext()
        }
    }

    private fun previousTrack() {
        if (mode == Mode.LOCAL) {
            if (tracks.isNotEmpty()) player.seekToPreviousMediaItem()
        } else {
            bt.controller?.transportControls?.skipToPrevious()
        }
    }

    // --------------------------------------------------------- отрисовка

    private fun updateLocalUi() {
        if (mode != Mode.LOCAL) return

        val metadata = player.mediaMetadata
        val fallback = tracks.getOrNull(player.currentMediaItemIndex)

        binding.tvTitle.text = metadata.title?.toString()
            ?: fallback?.title
            ?: getString(R.string.no_tracks)
        binding.tvArtist.text = metadata.artist?.toString() ?: fallback?.artist ?: ""

        binding.btnPlay.setImageResource(
            if (player.isPlaying) R.drawable.ic_pause else R.drawable.ic_play
        )
        binding.tvSource.text = getString(R.string.source_usb)

        // Обложку декодируем только когда она реально сменилась.
        val artwork = metadata.artworkData
        val hash = artwork?.contentHashCode() ?: 0
        if (hash != artHash) {
            artHash = hash
            val bitmap = artwork?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
            if (bitmap != null) {
                binding.ivArt.setImageBitmap(bitmap)
            } else {
                binding.ivArt.setImageResource(R.drawable.ic_launcher)
            }
        }
    }

    private fun updateBtUi() {
        if (mode != Mode.BT) return

        if (!bt.hasAccess()) {
            binding.tvStatus.text = getString(R.string.need_notification_access)
            binding.tvTitle.text = getString(R.string.no_bt_source)
            binding.tvArtist.text = ""
            binding.btnPlay.setImageResource(R.drawable.ic_play)
            return
        }

        val controller = bt.controller
        if (controller == null) {
            binding.tvTitle.text = getString(R.string.no_bt_source)
            binding.tvArtist.text = ""
            binding.tvSource.text = ""
            binding.tvStatus.text = ""
            binding.btnPlay.setImageResource(R.drawable.ic_play)
            binding.ivArt.setImageResource(R.drawable.ic_launcher)
            return
        }

        val metadata = controller.metadata

        binding.tvTitle.text = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: getString(R.string.unknown_track)

        val artist = metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)
        val album = metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM)
        binding.tvArtist.text = listOfNotNull(artist, album).joinToString(" · ")

        binding.tvSource.text = controller.packageName
        binding.tvStatus.text = ""

        binding.btnPlay.setImageResource(
            if (controller.playbackState?.state == PlaybackState.STATE_PLAYING) {
                R.drawable.ic_pause
            } else {
                R.drawable.ic_play
            }
        )

        val artwork = metadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_ART)

        if (artwork != null) {
            binding.ivArt.setImageBitmap(artwork)
        } else {
            binding.ivArt.setImageResource(R.drawable.ic_launcher)
        }
    }

    private fun updateProgress() {
        if (mode == Mode.LOCAL) {
            val duration = player.duration.coerceAtLeast(0L)
            val position = player.currentPosition.coerceAtLeast(0L)

            if (!userSeeking) {
                binding.seekBar.progress =
                    if (duration > 0) {
                        (position * 1000 / duration).toInt().coerceIn(0, 1000)
                    } else {
                        0
                    }
                binding.tvPosition.text = formatTime(position)
            }
            binding.tvDuration.text = formatTime(duration)
            return
        }

        val controller = bt.controller ?: return
        val position = controller.playbackState?.position ?: 0L
        val duration = controller.metadata
            ?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L

        if (!userSeeking && duration > 0) {
            binding.seekBar.progress =
                (position * 1000 / duration).toInt().coerceIn(0, 1000)
        }
        binding.tvPosition.text = formatTime(position)
        binding.tvDuration.text = formatTime(duration)
    }

    private fun formatTime(milliseconds: Long): String {
        val totalSeconds = (milliseconds / 1000).coerceAtLeast(0L)
        val minutes = totalSeconds / 60
        val seconds = totalSeconds % 60
        return String.format(Locale.ROOT, "%02d:%02d", minutes, seconds)
    }

    // ------------------------------------------------------------- музыка

    private fun loadTracks() {
        binding.tvStatus.text = getString(R.string.scanning)

        Thread {
            // Ключ — адрес файла: так медиатека и обход папок не дают дублей.
            val found = LinkedHashMap<String, Track>()

            // 1. Медиатека: только музыка, без системных мелодий.
            var fromMediaStore = 0
            try {
                val projection = arrayOf(
                    MediaStore.Audio.Media._ID,
                    MediaStore.Audio.Media.TITLE,
                    MediaStore.Audio.Media.ARTIST,
                    MediaStore.Audio.Media.DATA
                )
                contentResolver.query(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    projection,
                    "${MediaStore.Audio.Media.IS_MUSIC} != 0",
                    null,
                    MediaStore.Audio.Media.TITLE + " ASC"
                )?.use { cursor ->
                    while (cursor.moveToNext()) {
                        val path = cursor.getString(3) ?: ""
                        if (isSystemSound(path)) continue

                        val id = cursor.getLong(0)
                        val uri = ContentUris.withAppendedId(
                            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                            id
                        )
                        found[uri.toString()] = Track(
                            uri,
                            cursor.getString(1) ?: "—",
                            cursor.getString(2) ?: ""
                        )
                        fromMediaStore++
                    }
                }
            } catch (e: Exception) {
                Logs.add("tracks", "MediaStore failed: ${e.message}")
            }

            // 2. Всегда обходим флешку руками: медиатека её часто не видит.
            val walked = walkStorage()
            for (track in walked) {
                found.putIfAbsent(track.uri.toString(), track)
            }

            val result = found.values.sortedBy { it.title.lowercase(Locale.ROOT) }
            Logs.add(
                "tracks",
                "found=${result.size} mediaStore=$fromMediaStore walk=${walked.size}"
            )

            runOnUiThread {
                tracks.clear()
                tracks.addAll(result)

                player.clearMediaItems()
                if (tracks.isNotEmpty()) {
                    player.setMediaItems(tracks.map { MediaItem.fromUri(it.uri) })
                    player.prepare()
                }

                binding.tvStatus.text = resources.getQuantityString(
                    R.plurals.tracks_found,
                    tracks.size,
                    tracks.size
                )
                updateLocalUi()
            }
        }.start()
    }

    /** Системные мелодии и звуки уведомлений в плеере не нужны. */
    private fun isSystemSound(path: String): Boolean {
        if (path.isEmpty()) return false

        val lower = path.lowercase(Locale.ROOT)
        return lower.contains("/ringtones/") ||
            lower.contains("/notifications/") ||
            lower.contains("/alarms/") ||
            lower.contains("/ui/") ||
            lower.startsWith("/system/")
    }

    /**
     * Резервный путь: обходим папки в /storage. Нужен, если медиатека не
     * проиндексировала флешку (на магнитолах это бывает часто).
     */
    private fun walkStorage(): List<Track> {
        val extensions = setOf("mp3", "flac", "wav", "m4a", "aac", "ogg", "opus", "wma")

        val roots = File("/storage").listFiles()
            ?.filter { it.isDirectory && it.name != "emulated" && it.name != "self" }
            ?: return emptyList()

        val result = ArrayList<Track>()

        for (root in roots) {
            if (result.size >= 5000) break

            val walk = root.walkTopDown()
                .maxDepth(7)
                .onEnter { it.name != "Android" && !it.name.startsWith(".") }

            for (file in walk) {
                if (result.size >= 5000) break
                if (file.isFile && file.extension.lowercase(Locale.ROOT) in extensions) {
                    result.add(
                        Track(
                            Uri.fromFile(file),
                            file.nameWithoutExtension,
                            file.parentFile?.name ?: ""
                        )
                    )
                }
            }
        }

        result.sortBy { it.title.lowercase(Locale.ROOT) }
        Logs.add("tracks", "walk roots=${roots.joinToString { it.name }} files=${result.size}")
        return result
    }

    // --------------------------------------------------------- разрешения

    private fun requestPermissionsIfNeeded() {
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.READ_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED

        if (!granted) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                ),
                1
            )
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1) {
            loadTracks()
        }
    }

    private fun openNotificationAccess() {
        try {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        } catch (_: ActivityNotFoundException) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    // ------------------------------------------------------------ жизненный цикл

    override fun onStart() {
        super.onStart()
        handler.post(ticker)
    }

    /** Отдаём состояние телефону: что играет и где позиция. */
    private fun publishState() {
        Bridge.mode = if (mode == Mode.LOCAL) "local" else "bt"

        if (mode == Mode.LOCAL) {
            val metadata = player.mediaMetadata
            val fallback = tracks.getOrNull(player.currentMediaItemIndex)

            Bridge.title = metadata.title?.toString() ?: fallback?.title ?: ""
            Bridge.artist = metadata.artist?.toString() ?: fallback?.artist ?: ""
            Bridge.isPlaying = player.isPlaying
            Bridge.positionMs = player.currentPosition
            Bridge.durationMs = player.duration.coerceAtLeast(0L)
            return
        }

        val controller = bt.controller
        Bridge.title = controller?.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: ""
        Bridge.artist = controller?.metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: ""
        Bridge.isPlaying = controller?.playbackState?.state == PlaybackState.STATE_PLAYING
        Bridge.positionMs = controller?.playbackState?.position ?: 0L
        Bridge.durationMs = controller?.metadata
            ?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
    }

    /** Забираем команды от телефонного приложения. */
    private fun handleRemoteCommands() {
        while (true) {
            val action = Bridge.poll() ?: return
            when (action) {
                "playpause" -> togglePlay()
                "next" -> nextTrack()
                "prev" -> previousTrack()
                "local" -> binding.toggleGroup.check(R.id.tabLocal)
                "bt" -> binding.toggleGroup.check(R.id.tabBt)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        Bridge.alive = true
        // Пользователь мог вернуться из настроек, где только что выдал доступ.
        if (mode == Mode.BT) {
            bt.start()
            updateBtUi()
        }
    }

    override fun onStop() {
        super.onStop()
        Bridge.alive = false
        handler.removeCallbacks(ticker)
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        bt.stop()
        player.release()
    }
}
