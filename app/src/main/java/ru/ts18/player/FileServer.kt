package ru.ts18.player

import android.content.Context
import android.location.LocationManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale

/**
 * HTTP-сервер: отдаёт файлы браузеру и API телефонному приложению.
 *
 * Без кода доступа:
 *   GET /api/info            — адрес, порт, код доступа, версия
 *
 * С кодом t:
 *   GET  /                   — страница со списком файлов
 *   GET  /api/roots          — тома: флешка, внутренняя память
 *   GET  /api/files?v=&p=    — список папки в JSON
 *   GET  /download?v=&p=     — скачать файл
 *   POST /upload?v=&n=&p=    — загрузить файл (тело = содержимое)
 *   GET  /api/state          — что играет сейчас
 *   POST /api/control?action=… — playpause | next | prev | local | bt
 *   GET  /api/location       — последние координаты GPS
 *   GET  /api/log            — журнал приложения
 *   POST /api/log/clear      — очистить журнал
 *   POST /time?ms=…&tz=…     — время телефона
 */
class FileServer(
    private val context: Context,
    private val token: String,
    private val onLog: (String) -> Unit
) {

    @Volatile
    private var running = false

    private var serverSocket: ServerSocket? = null

    fun start(port: Int = 8080): Boolean {
        if (running) return true

        return try {
            val socket = ServerSocket(port)
            serverSocket = socket
            running = true

            Thread {
                while (running) {
                    try {
                        val client = socket.accept()
                        Thread { handle(client) }.start()
                    } catch (e: Exception) {
                        if (running) onLog("accept: ${e.message}")
                    }
                }
            }.apply { isDaemon = true }.start()

            true
        } catch (e: Exception) {
            onLog("port busy: ${e.message}")
            false
        }
    }

    fun stop() {
        running = false
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
    }

    // ------------------------------------------------------------- запросы

    private fun handle(client: Socket) {
        try {
            client.use { socket ->
                socket.soTimeout = 20000

                val input = BufferedInputStream(socket.getInputStream())
                val output = BufferedOutputStream(socket.getOutputStream())

                val requestLine = readLine(input) ?: return
                val parts = requestLine.split(" ")
                if (parts.size < 2) return

                val method = parts[0].uppercase(Locale.ROOT)
                val target = parts[1]

                val headers = HashMap<String, String>()
                while (true) {
                    val line = readLine(input) ?: break
                    if (line.isEmpty()) break
                    val index = line.indexOf(':')
                    if (index > 0) {
                        headers[line.substring(0, index).trim().lowercase(Locale.ROOT)] =
                            line.substring(index + 1).trim()
                    }
                }

                val queryIndex = target.indexOf('?')
                val path = if (queryIndex >= 0) target.substring(0, queryIndex) else target
                val query = if (queryIndex >= 0) target.substring(queryIndex + 1) else ""
                val params = parseQuery(query)

                if (method == "GET" && path == "/api/info") {
                    respondJson(output, infoJson())
                    return
                }

                if (params["t"] != token) {
                    onLog("403 $method $path")
                    respondText(output, "403 Forbidden", "Неверный код доступа")
                    return
                }

                when {
                    method == "GET" && (path == "/" || path.isEmpty()) ->
                        respondHtml(output, htmlPage())

                    method == "GET" && path == "/api/roots" ->
                        respondJson(output, rootsJson())

                    method == "GET" && path == "/api/files" ->
                        respondJson(output, filesJson(params["v"], params["p"]))

                    method == "GET" && path == "/download" ->
                        download(output, params["v"], params["p"])

                    method == "POST" && path == "/upload" ->
                        upload(input, output, headers, params)

                    method == "POST" && path == "/time" -> {
                        val milliseconds = params["ms"]?.toLongOrNull()
                        if (milliseconds == null) {
                            respondText(output, "400 Bad Request", "bad time")
                        } else {
                            PhoneTime.set(milliseconds, params["tz"]?.toIntOrNull() ?: 0)
                            respondText(output, "200 OK", "ok")
                        }
                    }

                    method == "GET" && path == "/api/state" -> respondJson(output, stateJson())
                    method == "GET" && path == "/api/location" -> respondJson(output, locationJson())
                    method == "GET" && path == "/api/log" -> respondText(output, "200 OK", Logs.text())
                    method == "POST" && path == "/api/log/clear" -> {
                        Logs.clear()
                        respondText(output, "200 OK", "ok")
                    }

                    method == "POST" && path == "/api/control" -> control(output, params["action"])

                    else -> {
                        onLog("404 $method $path")
                        respondText(output, "404 Not Found", "not found")
                    }
                }
            }
        } catch (e: Exception) {
            onLog("request failed: ${e.message}")
        }
    }

    private fun readLine(input: InputStream): String? {
        val builder = StringBuilder()

        while (true) {
            val value = input.read()
            if (value == -1) {
                return if (builder.isEmpty()) null else builder.toString()
            }
            if (value == '\n'.code) {
                if (builder.isNotEmpty() && builder.last() == '\r') {
                    builder.setLength(builder.length - 1)
                }
                return builder.toString()
            }
            builder.append(value.toChar())
        }
    }

    private fun parseQuery(query: String): Map<String, String> {
        if (query.isEmpty()) return emptyMap()

        val result = HashMap<String, String>()
        for (pair in query.split("&")) {
            if (pair.isEmpty()) continue
            val index = pair.indexOf('=')
            val key = if (index >= 0) pair.substring(0, index) else pair
            val value = if (index >= 0) pair.substring(index + 1) else ""
            result[decode(key)] = decode(value)
        }
        return result
    }

    private fun decode(value: String): String = try {
        URLDecoder.decode(value, "UTF-8")
    } catch (_: Exception) {
        value
    }

    // ------------------------------------------------------------------ API

    private fun infoJson(): String = JSONObject()
        .put("name", "TS18 Player")
        .put("ip", AppServer.ipAddress())
        .put("port", AppServer.PORT)
        .put("token", token)
        .put("version", AppServer.VERSION)
        .toString()

    private fun rootsJson(): String {
        val array = JSONArray()
        AppServer.volumes().forEachIndexed { index, volume ->
            array.put(
                JSONObject()
                    .put("id", index)
                    .put("name", volume.name)
                    .put("path", volume.dir.absolutePath)
            )
        }
        return JSONObject().put("roots", array).toString()
    }

    private fun stateJson(): String = JSONObject()
        .put("alive", Bridge.alive)
        .put("mode", Bridge.mode)
        .put("title", Bridge.title)
        .put("artist", Bridge.artist)
        .put("playing", Bridge.isPlaying)
        .put("position", Bridge.positionMs)
        .put("duration", Bridge.durationMs)
        .toString()

    private fun control(output: OutputStream, action: String?) {
        if (action.isNullOrBlank()) {
            respondJson(output, "{\"ok\":false}")
            return
        }

        Bridge.command(action)
        onLog("control: $action")
        respondJson(output, "{\"ok\":true}")
    }

    private fun filesJson(volumeParam: String?, relative: String?): String {
        val volume = volumeParam?.toIntOrNull() ?: 0
        val base = AppServer.volumes().getOrNull(volume)?.dir
            ?: return JSONObject()
                .put("volume", 0)
                .put("path", "")
                .put("entries", JSONArray())
                .toString()

        val dir = if (relative.isNullOrBlank()) base else (resolve(volume, relative) ?: base)

        val entries = JSONArray()
        dir.listFiles()
            ?.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase(Locale.ROOT) }))
            ?.take(500)
            ?.forEach { file ->
                entries.put(
                    JSONObject()
                        .put("name", file.name)
                        .put("dir", file.isDirectory)
                        .put("size", file.length())
                )
            }

        return JSONObject()
            .put("volume", volume)
            .put("path", relative ?: "")
            .put("entries", entries)
            .toString()
    }

    private fun locationJson(): String {
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager

        var location: android.location.Location? = null
        try {
            location = manager.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                ?: manager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
        } catch (_: SecurityException) {
            onLog("location: no permission")
        } catch (_: Exception) {
        }

        val json = JSONObject()
        if (location == null) {
            json.put("ok", false)
        } else {
            json.put("ok", true)
                .put("lat", location.latitude)
                .put("lon", location.longitude)
                .put("accuracy", location.accuracy.toDouble())
                .put("time", location.time)
        }

        return json.toString()
    }

    // ------------------------------------------------------------ передача

    private fun download(output: OutputStream, volumeParam: String?, relativePath: String?) {
        val volume = volumeParam?.toIntOrNull() ?: 0
        val file = resolve(volume, relativePath)

        if (file == null || !file.isFile) {
            onLog("download: not found $relativePath")
            respondText(output, "404 Not Found", "Файл не найден")
            return
        }

        val header = "HTTP/1.1 200 OK\r\n" +
            "Content-Type: application/octet-stream\r\n" +
            "Content-Disposition: attachment; filename=\"${file.name}\"\r\n" +
            "Content-Length: ${file.length()}\r\n" +
            "Connection: close\r\n\r\n"

        output.write(header.toByteArray(Charsets.UTF_8))
        file.inputStream().use { it.copyTo(output, 64 * 1024) }
        output.flush()

        onLog("download: ${file.name} (${humanSize(file.length())})")
    }

    private fun upload(
        input: InputStream,
        output: OutputStream,
        headers: Map<String, String>,
        params: Map<String, String>
    ) {
        val volume = params["v"]?.toIntOrNull() ?: 0
        val safeName = (params["n"] ?: "upload.bin")
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .trim()

        if (safeName.isEmpty() || safeName == "." || safeName == "..") {
            respondText(output, "400 Bad Request", "bad name")
            return
        }

        val directory = params["p"]?.let { resolve(volume, it) }
            ?: AppServer.volumes().getOrNull(volume)?.dir
            ?: return

        val length = headers["content-length"]?.toLongOrNull() ?: 0L
        if (length <= 0L) {
            respondText(output, "411 Length Required", "no length")
            return
        }

        val target = File(directory, safeName)
        FileOutputStream(target).use { stream ->
            val buffer = ByteArray(64 * 1024)
            var remaining = length

            while (remaining > 0L) {
                val chunk = minOf(buffer.size.toLong(), remaining).toInt()
                val read = input.read(buffer, 0, chunk)
                if (read <= 0) break
                stream.write(buffer, 0, read)
                remaining -= read
            }
        }

        onLog("upload: $safeName (${humanSize(length)})")
        respondText(output, "200 OK", "ok")
    }

    /** Не выпускаем запросы за пределы выбранного тома. */
    private fun resolve(volume: Int, relativePath: String?): File? {
        if (relativePath.isNullOrBlank()) return null

        val base = AppServer.volumes().getOrNull(volume)?.dir ?: return null

        return try {
            val candidate = File(base, relativePath)
            val basePath = base.canonicalPath + File.separator
            if (candidate.canonicalPath.startsWith(basePath)) candidate else null
        } catch (_: Exception) {
            null
        }
    }

    // -------------------------------------------------------------- ответы

    private fun respondJson(output: OutputStream, json: String) {
        respond(
            output,
            "200 OK",
            "application/json; charset=utf-8",
            json.toByteArray(Charsets.UTF_8)
        )
    }

    private fun respondHtml(output: OutputStream, html: String) {
        respond(output, "200 OK", "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
    }

    private fun respondText(output: OutputStream, code: String, text: String) {
        respond(output, code, "text/plain; charset=utf-8", text.toByteArray(Charsets.UTF_8))
    }

    private fun respond(
        output: OutputStream,
        code: String,
        contentType: String,
        body: ByteArray
    ) {
        val header = "HTTP/1.1 $code\r\n" +
            "Content-Type: $contentType\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "Connection: close\r\n\r\n"

        output.write(header.toByteArray(Charsets.UTF_8))
        output.write(body)
        output.flush()
    }

    private fun htmlPage(): String {
        val base = AppServer.volumes().firstOrNull()?.dir

        val files = base?.listFiles()
            ?.sortedBy { it.name.lowercase(Locale.ROOT) }
            ?.take(300)
            ?: emptyList()

        val rows = StringBuilder()
        for (file in files) {
            if (file.isDirectory) {
                rows.append(
                    "<tr><td class=\"dir\">[папка] ${escape(file.name)}</td><td></td></tr>"
                )
            } else {
                val encoded = encode(file.name)
                rows.append(
                    "<tr><td><a href=\"/download?t=$token&p=$encoded\">" +
                        "${escape(file.name)}</a></td>" +
                        "<td class=\"size\">${humanSize(file.length())}</td></tr>"
                )
            }
        }

        return """
<!doctype html>
<html lang="ru">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Файлы магнитолы</title>
<style>
 body { font-family: sans-serif; background: #0e1014; color: #eee; margin: 0; padding: 16px; }
 h1 { font-size: 20px; margin: 0 0 4px; }
 .muted { color: #8a94a2; font-size: 12px; margin: 4px 0 12px; }
 a { color: #4fc3f7; text-decoration: none; }
 table { width: 100%; border-collapse: collapse; font-size: 14px; }
 td { padding: 8px 4px; border-bottom: 1px solid #222; }
 td.size { color: #8a94a2; text-align: right; white-space: nowrap; }
 td.dir { color: #6f7783; }
 input[type=file] { color: #eee; margin: 12px 0; }
 button { background: #4fc3f7; border: 0; color: #0e1014; font-weight: bold;
          padding: 12px 18px; border-radius: 8px; font-size: 16px; }
 #st { min-height: 18px; }
</style>
</head>
<body>
<h1>Файлы магнитолы</h1>
<p class="muted">${escape(base?.absolutePath ?: "нет томов")}</p>
<input type="file" id="f" multiple>
<button onclick="up()">Загрузить на магнитолу</button>
<p id="st" class="muted"></p>
<table>$rows</table>
<script>
async function up() {
  var files = document.getElementById('f').files;
  var st = document.getElementById('st');
  for (var i = 0; i < files.length; i++) {
    st.textContent = 'Загрузка ' + files[i].name + '…';
    await fetch('/upload?t=$token&n=' + encodeURIComponent(files[i].name),
                { method: 'POST', body: files[i] });
  }
  location.reload();
}
fetch('/time?t=$token&ms=' + Date.now() + '&tz=' + new Date().getTimezoneOffset(),
      { method: 'POST' });
</script>
</body>
</html>
        """.trimIndent()
    }

    private fun escape(value: String): String = value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    private fun encode(value: String): String = try {
        URLEncoder.encode(value, "UTF-8")
    } catch (_: Exception) {
        value
    }

    private fun humanSize(bytes: Long): String {
        val kilobyte = 1024.0
        return when {
            bytes < kilobyte.toLong() -> "$bytes Б"
            bytes < (kilobyte * kilobyte).toLong() ->
                String.format(Locale.ROOT, "%.1f КБ", bytes / kilobyte)
            bytes < (kilobyte * kilobyte * kilobyte).toLong() ->
                String.format(Locale.ROOT, "%.1f МБ", bytes / kilobyte / kilobyte)
            else ->
                String.format(Locale.ROOT, "%.1f ГБ", bytes / kilobyte / kilobyte / kilobyte)
        }
    }
}
