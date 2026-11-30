package ru.ts18.phone

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.view.View
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import org.json.JSONObject
import ru.ts18.phone.databinding.ActivityPhoneBinding
import java.io.File
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Телефонная сторона: подключение к магнитоле по Wi-Fi.
 *
 *  - Файлы: выбор тома (флешка или внутренняя память), папки, скачивание, загрузка;
 *  - Плеер: что играет и кнопки управления;
 *  - Машина: координаты с GPS магнитолы, «запомнить» и «в картах»;
 *  - Логи: журнал магнитолы, отправка себе.
 */
class PhoneActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPhoneBinding

    private val handler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()

    private var dirPath = ""
    private var volume = 0
    private var lastLat: Double? = null
    private var lastLon: Double? = null
    private var connecting = false

    private val poller = object : Runnable {
        override fun run() {
            if (Api.base.isNotEmpty()) refreshPlayer()
            handler.postDelayed(this, 2000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPhoneBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val prefs = getSharedPreferences("app", Context.MODE_PRIVATE)
        binding.etIp.setText(prefs.getString("ip", "192.168.43.1"))
        binding.etLogUrl.setText(prefs.getString("log_url", Updater.LOG_URL))

        binding.btnDiscover.setOnClickListener { discover() }
        binding.btnConnect.setOnClickListener { connectManually() }

        binding.btnTabFiles.setOnClickListener { showSection(0) }
        binding.btnTabPlayer.setOnClickListener { showSection(1) }
        binding.btnTabCar.setOnClickListener { showSection(2) }
        binding.btnTabLogs.setOnClickListener {
            showSection(3)
            refreshLog()
        }

        binding.btnUp.setOnClickListener { loadFiles(parentOf(dirPath)) }
        binding.btnUpload.setOnClickListener { pickFile() }

        binding.btnPrev.setOnClickListener { control("prev") }
        binding.btnPlay.setOnClickListener { control("playpause") }
        binding.btnNext.setOnClickListener { control("next") }

        binding.btnRemember.setOnClickListener { remember() }
        binding.btnOpenMap.setOnClickListener { openMap() }

        binding.btnLogRefresh.setOnClickListener { refreshLog() }
        binding.btnLogShare.setOnClickListener { shareLog() }
        binding.btnLogSend.setOnClickListener { sendLog() }

        binding.btnRemember.isEnabled = false
        binding.btnOpenMap.isEnabled = false

        val savedLat = prefs.getString("car_lat", null)
        val savedLon = prefs.getString("car_lon", null)
        if (savedLat != null && savedLon != null) {
            binding.tvSaved.text = getString(R.string.saved, "$savedLat, $savedLon")
            binding.btnOpenMap.isEnabled = true
        }

        showSection(0)
        checkForUpdates()

        if (prefs.contains("token")) {
            // Адрес мог смениться — сначала пробуем сохранённый, потом ищем.
            binding.tvStatus.text = getString(R.string.searching)
            executor.execute { restoreConnection(prefs) }
        }
    }

    // ------------------------------------------------------------ подключение

    private fun restoreConnection(prefs: android.content.SharedPreferences) {
        val ip = prefs.getString("ip", null)
        val token = prefs.getString("token", null)
        val port = prefs.getInt("port", 8080)

        if (ip != null && token != null) {
            try {
                val info = Api.info(ip, port)
                val fresh = info.getString("token")
                runOnUiThread { connectTo(ip, info.optInt("port", port), fresh) }
                return
            } catch (_: Exception) {
                // Магнитола недоступна по старому адресу — ищем заново.
            }
        }

        val found = Api.discover()
        runOnUiThread {
            if (found == null) {
                binding.tvStatus.text = getString(R.string.not_connected)
            } else {
                binding.etIp.setText(found.ip)
                connectTo(found.ip, found.port, found.token)
            }
        }
    }

    private fun discover() {
        if (connecting) return
        connecting = true
        binding.tvStatus.text = getString(R.string.searching)

        executor.execute {
            val found = Api.discover()
            runOnUiThread {
                connecting = false
                if (found == null) {
                    binding.tvStatus.text = getString(R.string.not_found)
                    return@runOnUiThread
                }
                binding.etIp.setText(found.ip)
                connectTo(found.ip, found.port, found.token)
            }
        }
    }

    private fun connectManually() {
        val ip = binding.etIp.text.toString().trim()
        if (ip.isEmpty()) return
        binding.tvStatus.text = getString(R.string.searching)

        executor.execute {
            try {
                val info = Api.info(ip)
                val token = info.getString("token")
                val port = info.optInt("port", 8080)
                runOnUiThread { connectTo(ip, port, token) }
            } catch (_: Exception) {
                runOnUiThread { binding.tvStatus.text = getString(R.string.not_found) }
            }
        }
    }

    private fun connectTo(ip: String, port: Int, token: String) {
        Api.base = "http://$ip:$port"
        Api.token = token

        getSharedPreferences("app", Context.MODE_PRIVATE).edit()
            .putString("ip", ip)
            .putInt("port", port)
            .putString("token", token)
            .apply()

        binding.tvStatus.text = getString(R.string.connected, ip)
        volume = 0
        loadRoots()
        loadFiles("")
        refreshPlayer()
        loadLocation()
    }

    private fun checkForUpdates() {
        Updater.check(this, "phone") { info ->
            if (info != null && info.versionCode > Updater.skipped(this)) {
                runOnUiThread { showUpdateDialog(info) }
            }
        }
    }

    private fun showUpdateDialog(info: Updater.Info) {
        val message = info.notes + "\n\nУстановлено: " +
            Updater.currentName(this) + " · Доступно: " + info.versionName

        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(getString(R.string.update_title, info.versionName))
            .setMessage(message)
            .setPositiveButton(R.string.update_now) { _, _ ->
                Updater.downloadAndInstall(this, info)
            }
            .setNegativeButton(R.string.update_later) { _, _ ->
                Updater.skip(this, info.versionCode)
            }
            .show()
    }

    private fun showSection(index: Int) {
        binding.filesSection.visibility = if (index == 0) View.VISIBLE else View.GONE
        binding.playerSection.visibility = if (index == 1) View.VISIBLE else View.GONE
        binding.carSection.visibility = if (index == 2) View.VISIBLE else View.GONE
        binding.logsSection.visibility = if (index == 3) View.VISIBLE else View.GONE
    }

    // ------------------------------------------------------------------ файлы

    private fun loadRoots() {
        if (Api.base.isEmpty()) return

        executor.execute {
            try {
                val json = JSONObject(Api.request("/api/roots"))
                val roots = json.getJSONArray("roots")

                val list = ArrayList<Pair<Int, String>>()
                for (index in 0 until roots.length()) {
                    val item = roots.getJSONObject(index)
                    list.add(item.optInt("id", index) to item.optString("name", "Том"))
                }

                runOnUiThread { renderRoots(list) }
            } catch (_: Exception) {
            }
        }
    }

    private fun renderRoots(roots: List<Pair<Int, String>>) {
        binding.volumeRow.removeAllViews()

        for ((id, name) in roots) {
            val button = Button(this)
            button.text = name
            button.textSize = 13f
            button.isAllCaps = false
            button.setPadding(12, 0, 12, 0)
            button.setOnClickListener {
                volume = id
                loadFiles("")
            }
            binding.volumeRow.addView(button)
        }
    }

    private fun loadFiles(path: String) {
        if (Api.base.isEmpty()) return

        executor.execute {
            try {
                val encoded = URLEncoder.encode(path, "UTF-8")
                val json = JSONObject(Api.request("/api/files?v=$volume&p=$encoded"))
                runOnUiThread { renderFiles(json) }
            } catch (_: Exception) {
                runOnUiThread {
                    Toast.makeText(this, R.string.not_found, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun renderFiles(json: JSONObject) {
        dirPath = json.optString("path")
        binding.tvPath.text = "/" + dirPath

        binding.filesList.removeAllViews()
        val entries = json.optJSONArray("entries") ?: return

        for (index in 0 until entries.length()) {
            val item = entries.getJSONObject(index)
            val name = item.optString("name")
            val isDir = item.optBoolean("dir")
            val size = item.optLong("size")

            val row = TextView(this)
            row.text = if (isDir) "[папка] $name" else "$name   ${humanSize(size)}"
            row.textSize = 16f
            row.setTextColor(
                ContextCompat.getColor(this, if (isDir) R.color.accent else R.color.text)
            )
            row.setPadding(8, 28, 8, 28)

            row.setOnClickListener {
                val path = joinPath(dirPath, name)
                if (isDir) loadFiles(path) else download(path)
            }

            binding.filesList.addView(row)
        }
    }

    private fun joinPath(directory: String, name: String): String =
        if (directory.isEmpty()) name else "$directory/$name"

    private fun parentOf(path: String): String {
        if (path.isEmpty()) return ""
        val index = path.lastIndexOf('/')
        return if (index <= 0) "" else path.substring(0, index)
    }

    private fun download(path: String) {
        val url = Api.base + "/download?t=" + Api.token + "&v=" + volume +
            "&p=" + URLEncoder.encode(path, "UTF-8")

        val request = DownloadManager.Request(Uri.parse(url))
        request.setNotificationVisibility(
            DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
        )
        request.setDestinationInExternalPublicDir(
            Environment.DIRECTORY_DOWNLOADS,
            File(path).name
        )
        request.setTitle(File(path).name)

        val manager = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        manager.enqueue(request)

        Toast.makeText(this, R.string.download_started, Toast.LENGTH_SHORT).show()
    }

    private fun pickFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        startActivityForResult(intent, PICK_FILE)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != PICK_FILE || resultCode != RESULT_OK) return

        val uri = data?.data ?: return
        upload(uri)
    }

    private fun upload(uri: Uri) {
        val name = queryName(uri) ?: "upload.bin"
        val directory = dirPath
        val targetVolume = volume

        executor.execute {
            var ok = false

            try {
                val temp = File(cacheDir, "upload.tmp")
                contentResolver.openInputStream(uri)?.use { input ->
                    temp.outputStream().use { output -> input.copyTo(output, 64 * 1024) }
                }

                if (temp.exists() && temp.length() > 0) {
                    ok = Api.upload(
                        targetVolume,
                        directory,
                        name,
                        temp.inputStream(),
                        temp.length()
                    )
                }
                temp.delete()
            } catch (_: Exception) {
            }

            val result = ok
            runOnUiThread {
                Toast.makeText(
                    this,
                    if (result) R.string.uploaded else R.string.upload_failed,
                    Toast.LENGTH_LONG
                ).show()
                loadFiles(directory)
            }
        }
    }

    private fun queryName(uri: Uri): String? {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) return cursor.getString(0)
            }
        return null
    }

    // ------------------------------------------------------------------ плеер

    private fun refreshPlayer() {
        executor.execute {
            try {
                val json = JSONObject(Api.request("/api/state"))
                runOnUiThread { renderPlayer(json) }
            } catch (_: Exception) {
            }
        }
    }

    private fun renderPlayer(json: JSONObject) {
        if (!json.optBoolean("alive")) {
            binding.tvPlayerTitle.text = getString(R.string.player_closed)
            binding.tvPlayerArtist.text = ""
            binding.tvPlayerSource.text = ""
            return
        }

        binding.tvPlayerTitle.text = json.optString("title", "")
        binding.tvPlayerArtist.text = json.optString("artist", "")
        binding.tvPlayerSource.text =
            if (json.optString("mode") == "bt") getString(R.string.source_bt)
            else getString(R.string.source_usb)
        binding.btnPlay.text = if (json.optBoolean("playing")) "II" else ">"
    }

    private fun control(action: String) {
        executor.execute {
            try {
                Api.request("/api/control?action=$action", "POST")
            } catch (_: Exception) {
            }
            refreshPlayer()
        }
    }

    // ------------------------------------------------------------------ машина

    private fun loadLocation() {
        executor.execute {
            try {
                val json = JSONObject(Api.request("/api/location"))
                runOnUiThread {
                    if (!json.optBoolean("ok")) {
                        binding.tvCoords.text = getString(R.string.no_gps)
                        return@runOnUiThread
                    }

                    val lat = json.getDouble("lat")
                    val lon = json.getDouble("lon")
                    lastLat = lat
                    lastLon = lon

                    binding.tvCoords.text = String.format(Locale.ROOT, "%.6f, %.6f", lat, lon)
                    binding.btnRemember.isEnabled = true
                    binding.btnOpenMap.isEnabled = true
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun remember() {
        val lat = lastLat ?: return
        val lon = lastLon ?: return

        getSharedPreferences("app", Context.MODE_PRIVATE).edit()
            .putString("car_lat", lat.toString())
            .putString("car_lon", lon.toString())
            .apply()

        binding.tvSaved.text = getString(
            R.string.saved,
            String.format(Locale.ROOT, "%.6f, %.6f", lat, lon)
        )
    }

    private fun openMap() {
        val prefs = getSharedPreferences("app", Context.MODE_PRIVATE)

        val lat = lastLat ?: prefs.getString("car_lat", null)?.toDoubleOrNull() ?: return
        val lon = lastLon ?: prefs.getString("car_lon", null)?.toDoubleOrNull() ?: return

        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:$lat,$lon?q=$lat,$lon")))
        } catch (_: Exception) {
            Toast.makeText(this, R.string.no_maps, Toast.LENGTH_LONG).show()
        }
    }

    // -------------------------------------------------------------------- логи

    private fun refreshLog() {
        if (Api.base.isEmpty()) return

        executor.execute {
            try {
                val text = Api.request("/api/log")
                runOnUiThread { binding.tvLog.text = text }
            } catch (_: Exception) {
                runOnUiThread { binding.tvLog.text = getString(R.string.log_failed) }
            }
        }
    }

    private fun shareLog() {
        val text = binding.tvLog.text.toString()
        if (text.isEmpty()) {
            Toast.makeText(this, R.string.log_empty, Toast.LENGTH_SHORT).show()
            return
        }

        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "TS18 log")
            putExtra(Intent.EXTRA_TEXT, text)
        }

        startActivity(Intent.createChooser(intent, getString(R.string.log_share)))
    }

    private fun sendLog() {
        val url = binding.etLogUrl.text.toString().trim()
        if (url.isEmpty()) {
            Toast.makeText(this, R.string.log_need_url, Toast.LENGTH_LONG).show()
            return
        }

        getSharedPreferences("app", Context.MODE_PRIVATE).edit()
            .putString("log_url", url)
            .apply()

        val text = binding.tvLog.text.toString()
        if (text.isEmpty()) {
            Toast.makeText(this, R.string.log_empty, Toast.LENGTH_SHORT).show()
            return
        }

        executor.execute {
            val ok = Api.postText(url, text)
            runOnUiThread {
                Toast.makeText(
                    this,
                    if (ok) R.string.log_sent else R.string.log_send_failed,
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    // ------------------------------------------------------------- служебное

    private fun humanSize(bytes: Long): String {
        val kilobyte = 1024.0
        return when {
            bytes < 1024 -> "$bytes Б"
            bytes < 1024 * 1024 -> String.format(Locale.ROOT, "%.0f КБ", bytes / kilobyte)
            bytes < 1024L * 1024 * 1024 ->
                String.format(Locale.ROOT, "%.1f МБ", bytes / kilobyte / kilobyte)
            else ->
                String.format(Locale.ROOT, "%.1f ГБ", bytes / kilobyte / kilobyte / kilobyte)
        }
    }

    override fun onStart() {
        super.onStart()
        handler.post(poller)
    }

    override fun onStop() {
        super.onStop()
        handler.removeCallbacks(poller)
    }

    override fun onDestroy() {
        super.onDestroy()
        executor.shutdown()
    }

    companion object {
        private const val PICK_FILE = 100
    }
}
