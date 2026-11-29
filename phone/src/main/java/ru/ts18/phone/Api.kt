package ru.ts18.phone

import org.json.JSONObject
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.URL
import java.net.URLEncoder

/**
 * Связь с магнитолой: поиск в сети и HTTP-запросы к её API.
 *
 * Магнитола слушает UDP 8081 и отвечает адресом, портом и кодом доступа.
 * Дальше всё общение идёт по HTTP на 8080.
 */
object Api {

    const val DISCOVERY_PORT = 8081

    var base: String = ""
    var token: String = ""

    data class Found(val ip: String, val port: Int, val token: String)

    /**
     * Широковещательный запрос: «кто здесь магнитола?».
     * Пробуем и общий broadcast, и адрес подсети — в некоторых сетях
     * 255.255.255.255 не проходит, а 192.168.43.255 доходит.
     */
    fun discover(): Found? {
        val targets = (listOf("255.255.255.255") + subnetBroadcasts()).distinct()

        repeat(3) {
            for (target in targets) {
                val found = tryDiscover(target, 600)
                if (found != null) return found
            }
            try {
                Thread.sleep(250)
            } catch (_: InterruptedException) {
            }
        }

        return null
    }

    private fun tryDiscover(target: String, timeoutMs: Int): Found? {
        return try {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                socket.soTimeout = timeoutMs

                val message = "TS18?".toByteArray()
                socket.send(
                    DatagramPacket(
                        message,
                        message.size,
                        InetAddress.getByName(target),
                        DISCOVERY_PORT
                    )
                )

                val buffer = ByteArray(512)
                val packet = DatagramPacket(buffer, buffer.size)
                socket.receive(packet)

                val text = String(packet.data, 0, packet.length, Charsets.UTF_8)
                val json = JSONObject(text)

                Found(
                    json.getString("ip"),
                    json.optInt("port", 8080),
                    json.getString("token")
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun subnetBroadcasts(): List<String> {
        return try {
            NetworkInterface.getNetworkInterfaces().toList()
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .filter { !it.isLoopbackAddress }
                .mapNotNull { address ->
                    val parts = address.hostAddress?.split(".")
                    if (parts != null && parts.size == 4) {
                        "${parts[0]}.${parts[1]}.${parts[2]}.255"
                    } else {
                        null
                    }
                }
                .distinct()
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** Сведения о сервере. Единственный адрес без кода доступа. */
    fun info(ip: String, port: Int = 8080): JSONObject {
        val connection = URL("http://$ip:$port/api/info").openConnection() as HttpURLConnection
        connection.connectTimeout = 4000
        connection.readTimeout = 6000
        return connection.inputStream.bufferedReader().use { JSONObject(it.readText()) }
    }

    fun request(path: String, method: String = "GET"): String {
        val separator = if (path.contains('?')) "&" else "?"
        val connection = URL(base + path + separator + "t=" + token)
            .openConnection() as HttpURLConnection

        connection.requestMethod = method
        connection.connectTimeout = 4000
        connection.readTimeout = 12000

        if (method == "POST") {
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(0)
            connection.outputStream.use { }
        }

        return connection.inputStream.bufferedReader().use { it.readText() }
    }

    fun upload(
        volume: Int,
        directory: String,
        name: String,
        stream: InputStream,
        length: Long
    ): Boolean {
        val params = StringBuilder("/upload?v=")
        params.append(volume)
        params.append("&n=").append(URLEncoder.encode(name, "UTF-8"))

        if (directory.isNotEmpty()) {
            params.append("&p=").append(URLEncoder.encode(directory, "UTF-8"))
        }
        params.append("&t=").append(token)

        val connection = URL(base + params.toString()).openConnection() as HttpURLConnection
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.connectTimeout = 5000
        connection.readTimeout = 60000
        connection.setFixedLengthStreamingMode(length)

        connection.outputStream.use { output ->
            stream.use { input -> input.copyTo(output, 64 * 1024) }
        }

        return connection.responseCode in 200..299
    }

    /** Отправка произвольного текста на внешний адрес (например, в Apps Script). */
    fun postText(url: String, text: String): Boolean {
        return try {
            val connection = URL(url).openConnection() as HttpURLConnection
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.connectTimeout = 8000
            connection.readTimeout = 20000
            connection.setRequestProperty("Content-Type", "text/plain; charset=utf-8")

            val bytes = text.toByteArray(Charsets.UTF_8)
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.outputStream.use { it.write(bytes) }

            connection.responseCode in 200..299
        } catch (_: Exception) {
            false
        }
    }
}
