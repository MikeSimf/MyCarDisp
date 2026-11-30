package ru.ts18.player

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import ru.ts18.player.databinding.ActivityDashboardBinding

/**
 * Стартовый экран: часы и четыре плитки.
 * Отсюда открывается плеер, файлы, навигация и приложение колёс.
 */
class DashboardActivity : AppCompatActivity() {

    private lateinit var binding: ActivityDashboardBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDashboardBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.tilePlayer.setOnClickListener {
            startActivity(Intent(this, MainActivity::class.java))
        }

        binding.tileFiles.setOnClickListener {
            startActivity(Intent(this, FilesActivity::class.java))
        }

        binding.tileTpms.setOnClickListener {
            startActivity(Intent(this, TpmsActivity::class.java))
        }

        binding.tileNav.setOnClickListener { openNavigation() }

        requestLocationPermission()
        checkForUpdates()
    }

    private fun checkForUpdates() {
        Updater.check(this, "car") { info ->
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

    /** Нужно для «поиска машины»: телефон спрашивает у магнитолы координаты. */
    private fun requestLocationPermission() {
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        if (!granted) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION),
                2
            )
        }
    }

    /** Ищем навигатор по известным пакетам — от Яндекс.Навигатора до Organic Maps. */
    private fun openNavigation() {
        val known = listOf(
            "ru.yandex.yandexnavi",
            "ru.yandex.yandexmaps",
            "ru.dublgis.dgismobile",
            "app.organicmaps",
            "com.google.android.apps.maps"
        )

        for (packageName in known) {
            val intent = packageManager.getLaunchIntentForPackage(packageName)
            if (intent != null) {
                startActivity(intent)
                return
            }
        }

        Toast.makeText(this, getString(R.string.no_nav_app), Toast.LENGTH_LONG).show()
    }
}
