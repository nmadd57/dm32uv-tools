package dm32.core

/**
 * Wraps a [SerialPort] and remembers the most recent traffic (hex, with time since open), so a failed
 * handshake can be diagnosed from the error message alone. Large transfers log only their first bytes.
 */
class TracingPort(private val inner: SerialPort, private val keep: Int = 40) : SerialPort {
    private val events = ArrayDeque<String>()
    private val t0 = System.nanoTime()

    private fun note(kind: String, b: ByteArray) {
        val ms = (System.nanoTime() - t0) / 1_000_000
        val head = Codec.hex(b.copyOf(minOf(b.size, 24)))
        val line = "+${ms}ms $kind ${b.size}B $head" + if (b.size > 24) "…" else ""
        synchronized(events) { events.addLast(line); while (events.size > keep) events.removeFirst() }
    }

    fun tail(n: Int = 14): List<String> = synchronized(events) { events.toList().takeLast(n) }

    override fun write(data: ByteArray) { note("TX", data); inner.write(data) }

    override fun read(n: Int, timeoutMs: Int): ByteArray {
        val r = inner.read(n, timeoutMs)
        if (r.isNotEmpty()) note("RX", r)
        return r
    }

    override fun resetInput() { synchronized(events) { events.addLast("(input flushed)") }; inner.resetInput() }
    override fun close() = inner.close()
}
