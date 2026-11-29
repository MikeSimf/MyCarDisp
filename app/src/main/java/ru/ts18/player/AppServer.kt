package ru.ts18.player

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Сервер приложения: живёт всё время, пока жив процесс.
 *
 *  - HTTP на 8080 — файлы и API для телефонного приложения;
 *  - UDP на 8081 — обнаружение: телефон шлёт широковещательный запрос,
 *    магнитола отвечает своим адресом, портом и кодом доступа.
 */
object AppServer {

    const val PORT = 8080
    const val DISCOVERY_PORT = 8081
    const val VERSION = "0.5"

    private var server: FileServer? = null
    private var discovery: Thread? = null

    /** Код доступа, он же в адресе. Хранится между запусками. */
    var token: String = ""
        private set

    var rootPath: String = ""
        private set

    /** Один том: флешка или внутренняя память. */
    data class Volume(val name: String, val dir: File)

    fun start(context: Context) {
        if (server != null) return

        val prefs = context.getSharedPreferences("app", Context.MODE_PRIVATE)
        token = prefs.getString("token", null)
            ?: (1000..9999).random().toString().also {
                prefs.edit().putString("token", it).apply()
            }

        val all = volumes()
        rootPath = all.firstOrNull()?.dir?.absolutePath ?: "/storage/emulated/0"

        val created = FileServer(context.applicationContext, token) { message ->
            Logs.add("http", message)
        }

        if (created.start(PORT)) {
            server = created
            Logs.add(
                "server",
                "started port=$PORT ip=${ipAddress()} token=$token " +
                    "volumes=${all.joinToString { "${it.name}:${it.dir.absolutePath}" }}"
            )
            startDiscovery()
        } else {
            Logs.add("server", "FAILED to start on port $PORT")
        }
    }

    /**
     * Тома для файлов: сначала флешки, потом внутренняя память.
     * Раньше брался только первый том, поэтому внутренняя память
     * не была видна телефону.
     */
    fun volumes(): List<Volume> {
        val result = ArrayList<Volume>()

        val external = File("/storage").listFiles()
            ?.filter { it.isDirectory && it.name != "emulated" && it.name != "self" }
            ?.sortedBy { it.name }
            ?: emptyList()

        for (dir in external) {
            if (dir.canRead()) {
                val name = if (dir.name.contains("-")) "Флешка" else dir.name
                result.add(Volume(name, dir))
            }
        }

        val internal = File("/storage/emulated/0")
        if (internal.isDirectory) {
            result.add(Volume("Внутренняя", internal))
        }

        return result
    }

    fun ipAddress(): String {
        return try {
            NetworkInterface.getNetworkInterfaces().toList()
                .flatMap { it.inetAddresses.toList() }
                .firstOrNull { !it.isLoopbackAddress && it is Inet4Address }
                ?.hostAddress
                ?: "0.0.0.0"
        } catch (_: Exception) {
            "0.0.0.0"
        }
    }

    fun url(): String = "http://${ipAddress()}:$PORT/?t=$token"

    private fun startDiscovery() {
        if (discovery != null) return

        discovery = Thread {
            try {
                val socket = DatagramSocket(DISCOVERY_PORT)
                socket.broadcast = true
                val buffer = ByteArray(256)
                Logs.add("discovery", "listening on $DISCOVERY_PORT")

                while (true) {
                    val packet = DatagramPacket(buffer, buffer.size)
                    socket.receive(packet)

                    val reply = JSONObject()
                        .put("name", "TS18 Player")
                        .put("ip", ipAddress())
                        .put("port", PORT)
                        .put("token", token)
                        .put("version", VERSION)
                        .toString()

                    val bytes = reply.toByteArray(Charsets.UTF_8)
                    socket.send(
                        DatagramPacket(bytes, bytes.size, packet.address, packet.port)
                    )
                    Logs.add("discovery", "answered ${packet.address.hostAddress}")
                }
            } catch (e: Exception) {
                Logs.add("discovery", "FAILED: ${e.message}")
            }
        }.apply { isDaemon = true }

        discovery?.start()
    }
}
