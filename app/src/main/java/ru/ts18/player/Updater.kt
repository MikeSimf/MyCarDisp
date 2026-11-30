package ru.ts18.player

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Обновления с сервера и отправка журнала.
 *
 * Сервер: /ts18/version.json — версии, /ts18/app-debug.apk и phone-debug.apk — файлы, /ts18/log — приём журналов.
 */
object Updater {

    const val BASE = "https://kalina.imikea.ru"
    private const val LOG_KEY = "t7f3k9q2"

    data class Info(
        val versionCode: Int,
        val versionName: String,
        val url: String,
        val notes: String
    )

    fun currentVersion(context: Context): Int {
        return try {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0).versionCode
        } catch (_: Exception) {
            0
        }
    }


    fun currentName(context: Context): String {
        return try {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?"
        } catch (_: Exception) {
            "?"
        }
    }

    /** Версия, которую пользователь попросил больше не предлагать. */
    fun skipped(context: Context): Int =
        context.getSharedPreferences("updates", Context.MODE_PRIVATE).getInt("skip", 0)

    fun skip(context: Context, versionCode: Int) {
        context.getSharedPreferences("updates", Context.MODE_PRIVATE)
            .edit().putInt("skip", versionCode).apply()
    }

    /** Спрашивает сервер. Ответ приходит из фонового потока. */
    fun check(context: Context, key: String, onResult: (Info?) -> Unit) {
        Thread {
            val result = try {
                val connection =
                    URL("$BASE/version.json").openConnection() as HttpURLConnection
                connection.connectTimeout = 5000
                connection.readTimeout = 8000

                val text = connection.inputStream.bufferedReader().use { it.readText() }
                val node = JSONObject(text).optJSONObject(key)

                node?.let {
                    val info = Info(
                        it.optInt("versionCode", 0),
                        it.optString("versionName", ""),
                        it.optString("url", ""),
                        it.optString("notes", "")
                    )
                    if (info.versionCode > 0 &&
                        info.url.isNotEmpty() &&
                        info.versionCode > currentVersion(context)
                    ) {
                        info
                    } else {
                        null
                    }
                }
            } catch (_: Exception) {
                null
            }

            onResult(result)
        }.start()
    }

    /** Качает APK и открывает системный установщик. */
    fun downloadAndInstall(context: Context, info: Info) {
        Thread {
            try {
                val directory = File(context.cacheDir, "updates")
                directory.mkdirs()
                val target = File(directory, "update.apk")

                val connection = URL(info.url).openConnection() as HttpURLConnection
                connection.connectTimeout = 8000
                connection.readTimeout = 120000

                connection.inputStream.use { input ->
                    target.outputStream().use { output ->
                        input.copyTo(output, 64 * 1024)
                    }
                }

                val uri = FileProvider.getUriForFile(
                    context,
                    context.packageName + ".updates",
                    target
                )

                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }

                context.startActivity(intent)
                Logs.add("update", "installer opened for ${info.versionName}")
            } catch (e: Exception) {
                Logs.add("update", "failed: ${e.message}")
            }
        }.start()
    }

    fun sendLog(text: String, onResult: (Boolean) -> Unit) {
        Thread {
            val ok = try {
                val bytes = text.toByteArray(Charsets.UTF_8)
                val connection =
                    URL("$BASE/log?k=$LOG_KEY").openConnection() as HttpURLConnection

                connection.requestMethod = "POST"
                connection.connectTimeout = 8000
                connection.readTimeout = 20000
                connection.setRequestProperty("Content-Type", "text/plain; charset=utf-8")
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }

                connection.responseCode in 200..299
            } catch (_: Exception) {
                false
            }

            onResult(ok)
        }.start()
    }
}
