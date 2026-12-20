package dm32.app

import android.app.Application
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import androidx.core.content.ContextCompat
import com.hoho.android.usbserial.driver.UsbSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import dm32.core.LinkError
import dm32.core.SerialPort
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * [SerialPort] over a usb-serial-for-android port (the CH340 programming cable, 115200 8N1).
 * Reads always use a large buffer and hand the surplus out on later calls: a bulk transfer into a buffer
 * smaller than what the adapter delivers silently loses the rest, which corrupts the radio's replies.
 */
class UsbPortAdapter(private val port: UsbSerialPort) : SerialPort {
    private val buf = ByteArray(4096)
    private var pending = ByteArray(0)

    override fun write(data: ByteArray) = port.write(data, 5000)

    override fun read(n: Int, timeoutMs: Int): ByteArray {
        if (pending.isEmpty()) {
            val got = port.read(buf, maxOf(timeoutMs, 1))
            if (got > 0) pending = buf.copyOf(got)
        }
        val k = minOf(n, pending.size)
        val out = pending.copyOfRange(0, k)
        pending = pending.copyOfRange(k, pending.size)
        return out
    }

    override fun resetInput() {
        pending = ByteArray(0)
        runCatching { port.purgeHwBuffers(false, true) }
        while (runCatching { port.read(buf, 20) }.getOrDefault(0) > 0) { /* drain */ }
    }

    // closing the port is how the radio leaves programming mode
    override fun close() { runCatching { port.close() } }
}

class UsbLink(private val app: Application) {
    private val manager get() = app.getSystemService(Context.USB_SERVICE) as UsbManager

    fun driver(): UsbSerialDriver? = UsbSerialProber.getDefaultProber().findAllDrivers(manager).firstOrNull()

    fun describe(): String = driver()?.device?.let { "USB cable: ${it.productName ?: "serial adapter"} (%04x:%04x)".format(it.vendorId, it.productId) }
        ?: "No USB serial cable detected"

    /** Opens the first serial adapter, asking for USB permission if needed. */
    suspend fun open(): SerialPort {
        val driver = driver() ?: throw LinkError("No USB serial cable found. Connect the programming cable through a USB-OTG adapter.")
        val device = driver.device
        if (!manager.hasPermission(device)) requestPermission(device)
        val conn = manager.openDevice(device) ?: throw LinkError("USB permission denied")
        val port = driver.ports[0]
        port.open(conn)
        port.setParameters(115200, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
        runCatching { port.setDTR(true) }          // the Python tool's serial library asserts both lines on open
        runCatching { port.setRTS(true) }
        return UsbPortAdapter(port)
    }

    private suspend fun requestPermission(device: UsbDevice) = suspendCancellableCoroutine { cont ->
        val action = "dm32.tools.USB_PERMISSION"
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                runCatching { app.unregisterReceiver(this) }
                if (i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) cont.resume(Unit)
                else cont.resumeWithException(LinkError("USB permission denied"))
            }
        }
        ContextCompat.registerReceiver(app, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        cont.invokeOnCancellation { runCatching { app.unregisterReceiver(receiver) } }
        val pi = PendingIntent.getBroadcast(app, 0, Intent(action).setPackage(app.packageName), PendingIntent.FLAG_MUTABLE)
        manager.requestPermission(device, pi)
    }
}
