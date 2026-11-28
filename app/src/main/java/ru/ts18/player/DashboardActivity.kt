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
            openFirstMatching(
                listOf("tpms", "tire", "tyre"),
                getString(R.string.no_tpms_app)
            )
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

    /** Универсальный поиск установленного приложения по слову в имени пакета. */
    private fun openFirstMatching(keywords: List<String>, errorText: String) {
        val packages = packageManager.getInstalledPackages(0)

        for (info in packages) {
            val name = info.packageName.lowercase()
            if (keywords.any { name.contains(it) }) {
                val intent = packageManager.getLaunchIntentForPackage(info.packageName)
                if (intent != null) {
                    startActivity(intent)
                    return
                }
            }
        }

        Toast.makeText(this, errorText, Toast.LENGTH_LONG).show()
    }
}
