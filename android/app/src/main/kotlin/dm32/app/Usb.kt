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
import com.hoho.android.usbserial.util.SerialInputOutputManager
import dm32.core.SerialPort
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * [SerialPort] over a usb-serial-for-android port (the CH340 programming cable, 115200 8N1).
 *
 * Reading uses the library's recommended SerialInputOutputManager: one background thread does blocking
 * reads and queues the bytes. Polling the port with short timeouts loses data and can crash natively
 * (documented in the library), so [read] only waits on that queue.
 */
class UsbPortAdapter(private val port: UsbSerialPort) : SerialPort, SerialInputOutputManager.Listener {
    private val lock = ReentrantLock()
    private val arrived = lock.newCondition()
    private var pending = ByteArray(0)
    private var failure: Exception? = null
    private val io = SerialInputOutputManager(port, this)

    init {
        io.setReadBufferSize(4096)
        io.start()
    }

    override fun onNewData(data: ByteArray) {
        lock.withLock { pending += data; arrived.signalAll() }
    }

    override fun onRunError(e: Exception) {
        lock.withLock { failure = e; arrived.signalAll() }
    }

    override fun write(data: ByteArray) = port.write(data, 5000)

    override fun read(n: Int, timeoutMs: Int): ByteArray = lock.withLock {
        var left = TimeUnit.MILLISECONDS.toNanos(timeoutMs.toLong())
        while (pending.isEmpty() && failure == null && left > 0) left = arrived.awaitNanos(left)
        if (pending.isEmpty()) {
            failure?.let { throw LinkError("USB read failed: ${it.message}") }
            return@withLock ByteArray(0)
        }
        val k = minOf(n, pending.size)
        val out = pending.copyOfRange(0, k)
        pending = pending.copyOfRange(k, pending.size)
        out
    }

    override fun resetInput() {
        Thread.sleep(30)                                   // let bytes already on the wire land first
        lock.withLock { pending = ByteArray(0) }
    }

    // closing the port is how the radio leaves programming mode
    override fun close() {
        runCatching { io.stop() }
        runCatching { port.close() }
    }
}

class UsbLink(private val app: Application) {
    private val manager get() = app.getSystemService(Context.USB_SERVICE) as UsbManager

    fun driver(): UsbSerialDriver? = UsbSerialProber.getDefaultProber().findAllDrivers(manager).firstOrNull()

    fun describe(): String {
        val d = driver()?.device ?: return "No USB serial cable detected"
        // the product name needs USB permission on Android 10+; reading it without one throws
        val name = if (manager.hasPermission(d)) runCatching { d.productName }.getOrNull() else null
        return "USB cable: ${name ?: "serial adapter"} (%04x:%04x)".format(d.vendorId, d.productId)
    }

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
