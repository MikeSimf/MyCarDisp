package ru.ts18.player

import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import ru.ts18.player.databinding.ActivityFilesBinding
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Экран передачи файлов и времени.
 *
 * При открытии поднимает файловый сервер на порту 8080 и показывает адрес
 * с четырёхзначным кодом. Телефон в той же Wi-Fi-сети открывает адрес в
 * браузере: можно скачать файлы, загрузить свои и передать своё время.
 */
class FilesActivity : AppCompatActivity() {

    private lateinit var binding: ActivityFilesBinding

    private var server: FileServer? = null
    private lateinit var token: String
    private lateinit var root: File

    private var phoneTimeMs: Long? = null
    private var phoneTimeZoneMinutes: Int = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityFilesBinding.inflate(layoutInflater)
        setContentView(binding.root)

        token = (1000..9999).random().toString()
        root = pickRoot()

        binding.tvRoot.text = root.absolutePath
        binding.btnToggle.setOnClickListener { toggleServer() }
        binding.btnSetTime.setOnClickListener { applyPhoneTime() }
        binding.btnSetTime.isEnabled = false

        startServer()
    }

    /** Для файлов берём флешку, если она есть, иначе внутреннюю память. */
    private fun pickRoot(): File {
        val candidates = File("/storage").listFiles()
            ?.filter { it.isDirectory && it.name != "emulated" && it.name != "self" }
            ?: emptyList()

        return candidates.firstOrNull { it.canWrite() } ?: File("/storage/emulated/0")
    }

    private fun startServer() {
        binding.tvUrl.text = "http://${ipAddress()}:8080/?t=$token"

        val created = FileServer(
            root = root,
            token = token,
            onLog = { message -> runOnUiThread { appendLog(message) } },
            onPhoneTime = { milliseconds, minutes ->
                runOnUiThread { onPhoneTime(milliseconds, minutes) }
            }
        )

        if (created.start()) {
            server = created
            binding.btnToggle.text = getString(R.string.files_stop)
            appendLog(getString(R.string.files_started))
        } else {
            appendLog(getString(R.string.files_port_busy))
        }
    }

    private fun toggleServer() {
        val current = server
        if (current == null) {
            startServer()
            return
        }

        current.stop()
        server = null
        binding.btnToggle.text = getString(R.string.files_start)
        appendLog(getString(R.string.files_stopped))
    }

    private fun appendLog(message: String) {
        binding.tvLog.append(message + "\n")
        binding.logScroll.post { binding.logScroll.fullScroll(android.view.View.FOCUS_DOWN) }
    }

    private fun onPhoneTime(milliseconds: Long, minutes: Int) {
        phoneTimeMs = milliseconds
        phoneTimeZoneMinutes = minutes

        val formatter = SimpleDateFormat("HH:mm:ss", Locale.ROOT)
        binding.tvPhoneTime.text =
            getString(R.string.files_phone_time, formatter.format(Date(milliseconds)))
        binding.btnSetTime.isEnabled = true
        appendLog(getString(R.string.files_time_received))
    }

    private fun applyPhoneTime() {
        val milliseconds = phoneTimeMs ?: return

        if (setTimeWithRoot(milliseconds, phoneTimeZoneMinutes)) {
            Toast.makeText(this, getString(R.string.files_time_ok), Toast.LENGTH_LONG).show()
            appendLog(getString(R.string.files_time_ok))
        } else {
            Toast.makeText(this, getString(R.string.files_time_no_root), Toast.LENGTH_LONG).show()
            appendLog(getString(R.string.files_time_no_root))
        }
    }

    /**
     * Системное время можно менять только с root: обычному приложению Android
     * этого не разрешает. Если root нет — вернём false, вызывающий покажет текст.
     */
    private fun setTimeWithRoot(epochMillis: Long, timeZoneMinutes: Int): Boolean {
        return try {
            val zone = TimeZone.getTimeZone("GMT")
            zone.setRawOffset(-timeZoneMinutes * 60_000)

            val formatter = SimpleDateFormat("MMddHHmmyyyy.ss", Locale.US)
            formatter.timeZone = zone
            val value = formatter.format(Date(epochMillis))

            val process = Runtime.getRuntime().exec(arrayOf("su", "-c", "date $value"))
            process.waitFor() == 0
        } catch (_: Exception) {
            false
        }
    }

    private fun ipAddress(): String {
        return try {
            NetworkInterface.getNetworkInterfaces().toList()
                .flatMap { it.inetAddresses.toList() }
                .firstOrNull { !it.isLoopbackAddress && it is Inet4Address }
                ?.hostAddress
                ?: getString(R.string.files_no_ip)
        } catch (_: Exception) {
            getString(R.string.files_no_ip)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        server?.stop()
        server = null
    }
}
