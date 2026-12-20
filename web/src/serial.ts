import { SerialPort } from "./core/link";
import { concat, LinkError } from "./core/util";

/** Web Serial (Chromium) as a byte pipe. All data stays in the browser. */
export const serialSupported = () => typeof navigator !== "undefined" && "serial" in navigator;

export class WebSerialPort implements SerialPort {
  private queue: Uint8Array[] = [];
  private waiter: (() => void) | null = null;
  private reader: ReadableStreamDefaultReader<Uint8Array> | null = null;
  private writer: WritableStreamDefaultWriter<Uint8Array> | null = null;
  private pump: Promise<void> | null = null;
  private closed = false;

  private constructor(private port: SerialPort_) {}

  /** Ask the user to pick a port (needs a click), or reuse the one they already granted. */
  static async open(reuse = true): Promise<WebSerialPort> {
    if (!serialSupported()) throw new LinkError("This browser has no Web Serial support. Use Chrome, Edge or another Chromium browser on a computer or an Android phone.");
    let port: SerialPort_ | undefined;
    if (reuse) {
      const granted = await navigator.serial.getPorts();
      if (granted.length === 1) port = granted[0];
    }
    if (!port) {
      try { port = await navigator.serial.requestPort(); } catch { throw new LinkError("No port was selected."); }
    }
    try { await port.open({ baudRate: 115200, dataBits: 8, stopBits: 1, parity: "none", flowControl: "none", bufferSize: 65536 }); }
    catch (e) { throw new LinkError("Could not open the port: " + (e as Error).message + ". Is another program using it?"); }
    try { await port.setSignals({ dataTerminalReady: true, requestToSend: true }); } catch { /* not every adapter supports it */ }
    const p = new WebSerialPort(port);
    p.start();
    return p;
  }

  private start() {
    this.reader = this.port.readable!.getReader();
    this.writer = this.port.writable!.getWriter();
    const reader = this.reader;
    this.pump = (async () => {
      try {
        for (;;) {
          const { value, done } = await reader.read();
          if (done) break;
          if (value && value.length) { this.queue.push(value); this.waiter?.(); }
        }
      } catch { /* closed or unplugged */ } finally { this.closed = true; this.waiter?.(); }
    })();
  }

  async write(data: Uint8Array) {
    if (this.closed || !this.writer) throw new LinkError("The port is closed (cable unplugged?).");
    await this.writer.write(data);
  }

  async read(n: number, timeoutMs: number): Promise<Uint8Array> {
    if (!this.queue.length && !this.closed && timeoutMs > 0) {
      await new Promise<void>((resolve) => {
        const t = setTimeout(() => { this.waiter = null; resolve(); }, timeoutMs);
        this.waiter = () => { clearTimeout(t); this.waiter = null; resolve(); };
      });
    }
    if (!this.queue.length) {
      if (this.closed) throw new LinkError("The port closed unexpectedly (cable unplugged?).");
      return new Uint8Array(0);
    }
    const all = this.queue.length === 1 ? this.queue[0] : concat(...this.queue);
    this.queue = all.length > n ? [all.subarray(n)] : [];
    return all.slice(0, n);
  }

  async resetInput() { this.queue = []; }

  async close() {
    if (this.closed && !this.reader) return;
    this.closed = true;
    try { await this.reader?.cancel(); } catch { /* ignore */ }
    try { await this.pump; } catch { /* ignore */ }
    try { this.reader?.releaseLock(); } catch { /* ignore */ }
    try { await this.writer?.close(); } catch { /* ignore */ }
    try { this.writer?.releaseLock(); } catch { /* ignore */ }
    try { await this.port.close(); } catch { /* ignore */ }
    this.reader = null; this.writer = null;
  }
}

// the DOM type, renamed because our own interface is called SerialPort
type SerialPort_ = globalThis.SerialPort;
