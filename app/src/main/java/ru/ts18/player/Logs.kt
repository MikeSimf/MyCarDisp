package ru.ts18.player

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Журнал приложения: кольцевой буфер в памяти плюс файл на диске.
 *
 * Нужен, чтобы разбирать проблемы на машине, не подключаясь к ней отладчиком.
 * Отдаётся телефону по /api/log.
 */
object Logs {

    private const val MAX_LINES = 600
    private const val MAX_FILE_BYTES = 512 * 1024

    private val lines = ArrayDeque<String>()

    @Volatile
    private var file: File? = null

    fun init(context: Context) {
        file = File(context.filesDir, "ts18.log")
    }

    fun add(tag: String, message: String) {
        val line = "${timestamp()} [$tag] $message"

        synchronized(lines) {
            lines.addLast(line)
            while (lines.size > MAX_LINES) lines.removeFirst()
        }

        try {
            val target = file ?: return
            if (target.length() > MAX_FILE_BYTES) target.delete()
            target.appendText(line + "\n")
        } catch (_: Exception) {
        }
    }

    fun text(): String = synchronized(lines) { lines.joinToString("\n") }

    fun clear() {
        synchronized(lines) { lines.clear() }
        try {
            file?.delete()
        } catch (_: Exception) {
        }
    }

    private fun timestamp(): String =
        SimpleDateFormat("dd.MM HH:mm:ss.SSS", Locale.ROOT).format(Date())
}
