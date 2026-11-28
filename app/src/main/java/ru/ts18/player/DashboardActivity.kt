package ru.ts18.player

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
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
