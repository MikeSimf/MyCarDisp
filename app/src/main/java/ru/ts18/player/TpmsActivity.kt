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
import com.felhr.usbserial.UsbSerialDevice
import com.felhr.usbserial.UsbSerialInterface
import ru.ts18.player.databinding.ActivityTpmsBinding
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

    private var serial: UsbSerialDevice? = null
    private val handler = Handler(Looper.getMainLooper())
    private val buffer = ArrayList<Byte>()
    private var connected = false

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
            if (!connected) return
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

    private fun connect() {
        val devices = usbManager.deviceList.values.toList()

        val found = devices.joinToString("  ") {
            String.format(Locale.ROOT, "VID:%04X PID:%04X", it.vendorId, it.productId)
        }

        val device = devices.firstOrNull {
            it.vendorId == FTDI_VENDOR && it.productId == FTDI_PRODUCT
        } ?: devices.firstOrNull { it.vendorId == FTDI_VENDOR }

        if (device == null) {
            binding.tvStatus.text = if (found.isEmpty()) {
                getString(R.string.tpms_no_usb)
            } else {
                getString(R.string.tpms_not_found, found)
            }
            return
        }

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
        val connection = usbManager.openDevice(device)
        if (connection == null) {
            binding.tvStatus.text = getString(R.string.tpms_open_failed)
            return
        }

        val driver = UsbSerialDevice.createUsbSerialDevice(device, connection)
        if (driver == null) {
            binding.tvStatus.text = getString(R.string.tpms_open_failed)
            return
        }

        try {
            driver.open()
            driver.setBaudRate(9600)
            driver.setDataBits(UsbSerialInterface.DATA_BITS_8)
            driver.setStopBits(UsbSerialInterface.STOP_BITS_1)
            driver.setParity(UsbSerialInterface.PARITY_NONE)
            driver.setFlowControl(UsbSerialInterface.FLOW_CONTROL_OFF)
            driver.read { data -> onData(data) }
        } catch (e: Exception) {
            binding.tvStatus.text = getString(R.string.tpms_open_failed) + ": " + e.message
            return
        }

        serial = driver
        connected = true
        buffer.clear()

        binding.tvStatus.text = String.format(
            Locale.ROOT,
            getString(R.string.tpms_connected),
            device.vendorId,
            device.productId
        )

        handler.removeCallbacks(poller)
        handler.post(poller)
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
            serial?.write(bytes)
        } catch (_: Exception) {
            // Порт мог отвалиться — следующий цикл опроса попробует снова.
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
        connected = false

        try {
            serial?.close()
        } catch (_: Exception) {
        }
        serial = null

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
