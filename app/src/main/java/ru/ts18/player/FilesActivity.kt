package ru.ts18.player

import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import ru.ts18.player.databinding.ActivityFilesBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Экран подключения: адрес сервера, код доступа и время с телефона.
 * Сам сервер уже запущен приложением и работает всегда.
 */
class FilesActivity : AppCompatActivity() {

    private lateinit var binding: ActivityFilesBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityFilesBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnRefresh.setOnClickListener { refresh() }
        binding.btnSetTime.setOnClickListener { applyPhoneTime() }
        binding.btnSendLog.setOnClickListener { sendLog() }

        refresh()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        binding.tvRoot.text = getString(R.string.files_root, AppServer.rootPath)
        binding.tvUrl.text = AppServer.url()

        val milliseconds = PhoneTime.milliseconds
        if (milliseconds == null) {
            binding.tvPhoneTime.text = getString(R.string.files_no_phone_time)
            binding.btnSetTime.isEnabled = false
            return
        }

        val formatter = SimpleDateFormat("HH:mm:ss", Locale.ROOT)
        binding.tvPhoneTime.text =
            getString(R.string.files_phone_time, formatter.format(Date(milliseconds)))
        binding.btnSetTime.isEnabled = true
    }

    private fun sendLog() {
        Toast.makeText(this, R.string.log_sending, Toast.LENGTH_SHORT).show()
        Updater.sendLog(Logs.text()) { ok ->
            runOnUiThread {
                Toast.makeText(
                    this,
                    if (ok) R.string.log_sent else R.string.log_failed,
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun applyPhoneTime() {
        val milliseconds = PhoneTime.milliseconds ?: return

        if (setTimeWithRoot(milliseconds, PhoneTime.timeZoneMinutes)) {
            Toast.makeText(this, getString(R.string.files_time_ok), Toast.LENGTH_LONG).show()
        } else {
            Toast.makeText(this, getString(R.string.files_time_no_root), Toast.LENGTH_LONG).show()
        }
    }

    /**
     * Системное время можно менять только с root: обычному приложению Android
     * этого не разрешает. Если root нет — вернём false, экран покажет текст.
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
}
