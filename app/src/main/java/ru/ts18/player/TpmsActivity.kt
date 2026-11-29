package ru.ts18.player

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.hoho.android.usbserial.driver.FtdiSerialDriver
import com.hoho.android.usbserial.driver.ProbeTable
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import ru.ts18.player.databinding.ActivityTpmsBinding
import java.io.IOException
import java.util.Locale

/**
 * Свой экран давления в шинах для блока TEYES TPMS.
 *
 * Блок — это USB-UART на чипе FTDI (VID 0403, PID 6015), 9600 бод.
 * Протокол простой: посылаем 7 байт, получаем пакет на каждое колесо.
 *
 *   Запрос:   AA 41 A1 07 63 NN CS   (NN — номер колеса 1..4)
 *   Ответ:    AA A1 41 0E 63 NN ID ID ID P P T S CS
 *
 * P — давление с шагом 0.025 бар, T — температура + 50, S — биты тревог.
 * CS — сумма предыдущих байт с переполнением.
 */
class TpmsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityTpmsBinding
    private lateinit var usbManager: UsbManager

    private var port: UsbSerialPort? = null
    private var reader: Thread? = null

    @Volatile
    private var running = false

    private val handler = Handler(Looper.getMainLooper())
    private val buffer = ArrayList<Byte>()

    private val permissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != ACTION_PERMISSION) return

            @Suppress("DEPRECATION")
            val device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE) as? UsbDevice
            val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)

            if (granted && device != null) {
                openDevice(device)
            } else {
                binding.tvStatus.text = getString(R.string.tpms_permission_denied)
            }
        }
    }

    /** Раз в две секунды опрашиваем все четыре колеса. */
    private val poller = object : Runnable {
        override fun run() {
            if (!running) return
            for (wheel in 1..4) {
                send(command(wheel))
            }
            handler.postDelayed(this, 2000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityTpmsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        usbManager = getSystemService(Context.USB_SERVICE) as UsbManager

        binding.btnRetry.setOnClickListener { connect() }
        binding.btnFallback.setOnClickListener { openTeyesApp() }

        registerReceiver(permissionReceiver, IntentFilter(ACTION_PERMISSION))
        connect()
    }

    // ------------------------------------------------------------ подключение

    private fun findDriver(): com.hoho.android.usbserial.driver.UsbSerialDriver? {
        val table = ProbeTable()
        table.addProduct(FTDI_VENDOR, FTDI_PRODUCT, FtdiSerialDriver::class.java)
        table.addProduct(FTDI_VENDOR, 0x6001, FtdiSerialDriver::class.java)

        val drivers = UsbSerialProber(table).findAllDrivers(usbManager)
        return drivers.firstOrNull {
            it.device.vendorId == FTDI_VENDOR && it.device.productId == FTDI_PRODUCT
        } ?: drivers.firstOrNull { it.device.vendorId == FTDI_VENDOR }
    }

    private fun connect() {
        val driver = findDriver()
        if (driver == null) {
            val devices = usbManager.deviceList.values.toList()
            val found = devices.joinToString("  ") {
                String.format(Locale.ROOT, "VID:%04X PID:%04X", it.vendorId, it.productId)
            }

            binding.tvStatus.text = if (found.isEmpty()) {
                getString(R.string.tpms_no_usb)
            } else {
                getString(R.string.tpms_not_found, found)
            }
            Logs.add("tpms", "no driver; devices=$found")
            return
        }

        Logs.add(
            "tpms",
            "driver vid=${driver.device.vendorId} pid=${driver.device.productId}"
        )

        val device = driver.device
        if (usbManager.hasPermission(device)) {
            openDevice(device)
            return
        }

        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }

        val intent = Intent(ACTION_PERMISSION).setPackage(packageName)
        val pending = PendingIntent.getBroadcast(this, 0, intent, flags)
        usbManager.requestPermission(device, pending)
    }

    private fun openDevice(device: UsbDevice) {
        val driver = findDriver()
        if (driver == null || driver.ports.isEmpty()) {
            binding.tvStatus.text = getString(R.string.tpms_open_failed)
            return
        }

        val connection = usbManager.openDevice(device)
        if (connection == null) {
            binding.tvStatus.text = getString(R.string.tpms_open_failed)
            return
        }

        val serialPort = driver.ports[0]

        try {
            serialPort.open(connection)
            serialPort.setParameters(
                9600,
                8,
                UsbSerialPort.STOPBITS_1,
                UsbSerialPort.PARITY_NONE
            )
            serialPort.setDTR(true)
            serialPort.setRTS(true)
        } catch (e: Exception) {
            binding.tvStatus.text = getString(R.string.tpms_open_failed) + ": " + e.message
            Logs.add("tpms", "open failed: ${e.message}")
            return
        }

        port = serialPort
        buffer.clear()

        binding.tvStatus.text = String.format(
            Locale.ROOT,
            getString(R.string.tpms_connected),
            device.vendorId,
            device.productId
        )

        startReader(serialPort)
        Logs.add("tpms", "port opened, polling")

        handler.removeCallbacks(poller)
        handler.post(poller)
    }

    /** Отдельный поток: читаем порт с таймаутом, чтобы не блокировать UI. */
    private fun startReader(serialPort: UsbSerialPort) {
        running = true

        reader = Thread {
            val chunk = ByteArray(256)

            while (running) {
                try {
                    val count = serialPort.read(chunk, 200)
                    if (count > 0) {
                        onData(chunk.copyOf(count))
                    }
                } catch (e: IOException) {
                    // Таймаут чтения — это норма, когда блок молчит.
                    try {
                        Thread.sleep(100)
                    } catch (_: InterruptedException) {
                    }
                } catch (_: Exception) {
                    break
                }
            }
        }.apply { isDaemon = true }

        reader?.start()
    }

    // ---------------------------------------------------------------- обмен

    private fun command(wheel: Int): ByteArray {
        val body = byteArrayOf(
            0xAA.toByte(), 0x41, 0xA1.toByte(), 0x07, 0x63, wheel.toByte()
        )
        var sum = 0
        for (byte in body) {
            sum = (sum + (byte.toInt() and 0xFF)) and 0xFF
        }
        return body + sum.toByte()
    }

    private fun send(bytes: ByteArray) {
        try {
            port?.write(bytes, 500)
        } catch (_: Exception) {
            // Порт мог отвалиться — следующий цикл попробует снова.
        }
    }

    private fun onData(data: ByteArray) {
        synchronized(buffer) {
            for (byte in data) buffer.add(byte)

            while (true) {
                val start = buffer.indexOfFirst { it == 0xAA.toByte() }
                if (start < 0) {
                    buffer.clear()
                    return
                }
                if (start > 0) {
                    repeat(start) { buffer.removeAt(0) }
                }
                if (buffer.size < 4) return

                val length = buffer[3].toInt() and 0xFF
                if (length < 5 || length > 64) {
                    buffer.removeAt(0)
                    continue
                }
                if (buffer.size < length) return

                val packet = ByteArray(length) { buffer[it] }
                repeat(length) { buffer.removeAt(0) }

                var sum = 0
                for (index in 0 until length - 1) {
                    sum = (sum + (packet[index].toInt() and 0xFF)) and 0xFF
                }

                if (sum == (packet[length - 1].toInt() and 0xFF)) {
                    handlePacket(packet)
                }
            }
        }
    }

    private fun handlePacket(packet: ByteArray) {
        if (packet.size < 14) return
        if ((packet[4].toInt() and 0xFF) != 0x63) return

        val wheel = packet[5].toInt() and 0xFF
        if (wheel !in 1..4) return

        val rawPressure = ((packet[9].toInt() and 0xFF) shl 8) or
            (packet[10].toInt() and 0xFF)
        val pressure = rawPressure * 0.025f
        val temperature = (packet[11].toInt() and 0xFF) - 50
        val status = packet[12].toInt() and 0xFF

        runOnUiThread { showWheel(wheel, pressure, temperature, status) }
    }

    // ------------------------------------------------------------- отрисовка

    private fun showWheel(wheel: Int, pressure: Float, temperature: Int, status: Int) {
        val pressureView = when (wheel) {
            1 -> binding.w1Pressure
            2 -> binding.w2Pressure
            3 -> binding.w3Pressure
            else -> binding.w4Pressure
        }

        val temperatureView = when (wheel) {
            1 -> binding.w1Temp
            2 -> binding.w2Temp
            3 -> binding.w3Temp
            else -> binding.w4Temp
        }

        val statusView = when (wheel) {
            1 -> binding.w1Status
            2 -> binding.w2Status
            3 -> binding.w3Status
            else -> binding.w4Status
        }

        pressureView.text = String.format(Locale.ROOT, "%.2f", pressure)
        temperatureView.text = getString(R.string.tpms_temperature, temperature)

        val (text, color) = statusText(status)
        statusView.text = text
        statusView.setTextColor(color)
    }

    private fun statusText(status: Int): Pair<String, Int> {
        if (status == 0) {
            return getString(R.string.tpms_ok) to Color.parseColor("#66BB6A")
        }

        val parts = ArrayList<String>()
        if (status and 0x01 != 0) parts.add(getString(R.string.tpms_leak))
        if (status and 0x04 != 0) parts.add(getString(R.string.tpms_hot))
        if (status and 0x08 != 0) parts.add(getString(R.string.tpms_low))
        if (status and 0x10 != 0) parts.add(getString(R.string.tpms_high))
        if (status and 0x40 != 0) parts.add(getString(R.string.tpms_lost))
        if (status and 0x80 != 0) parts.add(getString(R.string.tpms_battery))

        if (parts.isEmpty()) {
            return String.format(Locale.ROOT, "0x%02X", status) to
                Color.parseColor("#9AA4B2")
        }

        return parts.joinToString(", ") to Color.parseColor("#EF5350")
    }

    private fun openTeyesApp() {
        val packages = packageManager.getInstalledPackages(0)

        for (info in packages) {
            val name = info.packageName.lowercase()
            if (name.contains("tpms") || name.contains("tire")) {
                val intent = packageManager.getLaunchIntentForPackage(info.packageName)
                if (intent != null) {
                    startActivity(intent)
                    return
                }
            }
        }

        Toast.makeText(this, getString(R.string.no_tpms_app), Toast.LENGTH_LONG).show()
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        running = false

        try {
            port?.close()
        } catch (_: Exception) {
        }
        port = null
        reader = null

        try {
            unregisterReceiver(permissionReceiver)
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val ACTION_PERMISSION = "ru.ts18.player.USB_PERMISSION"
        private const val FTDI_VENDOR = 0x0403
        private const val FTDI_PRODUCT = 0x6015
    }
}
