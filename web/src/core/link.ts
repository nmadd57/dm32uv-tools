import { BASE, Image, NPAGES, PAGE, SIZE } from "./image";
import { LinkError, ascii, concat, hex, hex2, sleep } from "./util";

/** Byte pipe to the radio: Web Serial in the browser, the simulator in tests. */
export interface SerialPort {
  write(data: Uint8Array): Promise<void>;
  /** Read up to n bytes, waiting at most timeoutMs for data; may return fewer (or none). */
  read(n: number, timeoutMs: number): Promise<Uint8Array>;
  resetInput(): Promise<void>;
  close(): Promise<void>;
}

const a24 = (a: number) => Uint8Array.of(a & 0xff, (a >> 8) & 0xff, (a >> 16) & 0xff);
const u16le = (n: number) => Uint8Array.of(n & 0xff, (n >> 8) & 0xff);
const text = (b?: Uint8Array) => (b ? String.fromCharCode(...b).replace(/\0+$/, "") : "");

/**
 * Serial protocol for the DM-32UV. Reads use 0x52, writes 0x57; nothing else mutates radio state.
 * Closing the port is how the radio leaves programming mode. V-frames are only answered BEFORE PROGRAM.
 */
export class Radio {
  idMap: Map<number, number> | null = null;
  readonly vframes = new Map<number, Uint8Array>();
  model = "";
  private fast: boolean;

  constructor(private port: SerialPort, private opts: { settle?: boolean; log?: (s: string) => void } = {}) {
    this.fast = opts.settle === false;
  }
  private log = (s: string) => this.opts.log?.(s);
  private async wait(ms: number) { if (!this.fast && ms > 0) await sleep(ms); }

  /** Settle after opening the port: the radio ignores the first bytes. */
  async init() { if (!this.fast) { await sleep(400); await this.port.resetInput(); await sleep(400); } }

  private async rd(n: number, timeoutMs = 5000): Promise<Uint8Array> {
    const out = new Uint8Array(n);
    let got = 0;
    const deadline = Date.now() + timeoutMs;
    while (got < n) {
      const left = deadline - Date.now();
      const chunk = await this.port.read(n - got, Math.max(left, 0));
      if (chunk.length) { out.set(chunk.subarray(0, n - got), got); got += chunk.length; }
      else if (left <= 0) throw new LinkError(`short read: wanted ${n} bytes, got ${got} (${hex(out.subarray(0, got))})`);
    }
    return out;
  }
  private async tx(b: Uint8Array, delayMs = 50) { await this.port.write(b); await this.wait(delayMs); }

  get firmware() { return text(this.vframes.get(1)); }

  async connect(): Promise<string> {
    let r: Uint8Array | null = null;
    for (let attempt = 0; attempt < 4; attempt++) {
      await this.tx(ascii("PSEARCH"), 160);
      try { r = await this.rd(8, 2000); break; } catch (e) {
        if (!(e instanceof LinkError)) throw e;
        this.log(`no reply to PSEARCH (attempt ${attempt + 1}), retrying`);
        await this.wait(500); await this.port.resetInput();
      }
    }
    if (!r) throw new LinkError("no reply from the radio: is it powered on, with the cable connected and not stuck in programming mode (power-cycle it)?");
    const txt = String.fromCharCode(...r.subarray(1, 8));
    if (r[0] !== 6 || !["DP570", "DM32", "DM-32"].some((m) => txt.includes(m))) throw new LinkError(`unexpected radio identity: ${hex(r)}`);
    this.model = txt.replace(/\0+$/, "");
    await this.wait(50);
    await this.tx(ascii("PASSSTA"));
    const p = await this.rd(3);
    if (p[0] !== 0x50) throw new LinkError(`PASSSTA: ${hex(p)}`);
    await this.wait(50);
    await this.tx(ascii("SYSINFO"));
    if ((await this.rd(1))[0] !== 6) throw new LinkError("SYSINFO not ACKed");
    for (const fid of [1, 3, 4, 5, 0xa, 0xb, 0xe, 0xf]) this.vframes.set(fid, await this.vframe(fid));
    return this.model;
  }

  async vframe(fid: number): Promise<Uint8Array> {
    await this.tx(Uint8Array.of(0x56, 0, 0, 0, fid));
    const h = await this.rd(3);
    if (h[0] !== 0x56 || h[1] !== fid) throw new LinkError(`bad V-frame header ${hex(h)}`);
    const d = h[2] ? await this.rd(h[2]) : new Uint8Array(0);
    await this.wait(50);
    return d;
  }

  async program() {
    await this.tx(concat(Uint8Array.of(0xff, 0xff, 0xff, 0xff, 0x0c), ascii("PROGRAM")), 10);
    if ((await this.rd(1))[0] !== 6) throw new LinkError("PROGRAM not ACKed");
    await this.tx(Uint8Array.of(2), 10);
    if (!(await this.rd(8)).every((x) => x === 0xff)) throw new LinkError("mode 02 reply bad");
    await this.tx(Uint8Array.of(6), 10);
    if ((await this.rd(1))[0] !== 6) throw new LinkError("programming ACK failed");
    await this.wait(10);
  }

  async close() { try { await this.port.close(); } finally { await this.wait(400); } }

  async read(addr: number, n = PAGE): Promise<Uint8Array> {
    await this.tx(concat(Uint8Array.of(0x52), a24(addr), u16le(n)), 0);
    const h = await this.rd(6);
    if (h[0] !== 0x57) throw new LinkError(`bad read header ${hex(h)}`);
    const ln = h[4] | (h[5] << 8);
    if (ln === 0 || ln > n) throw new LinkError(`bad read length ${ln}`);
    return this.rd(ln, 15000);
  }

  private async put(addr: number, data: Uint8Array) {
    await this.tx(concat(Uint8Array.of(0x57), a24(addr), u16le(data.length), data), 0);
    const r = await this.rd(1);
    if (r[0] !== 6) throw new LinkError(`write at 0x${addr.toString(16).padStart(6, "0")} not ACKed (got ${hex(r)})`);
    await this.wait(150);
  }
  async writePage(addr: number, data: Uint8Array) {
    if (data.length !== PAGE) throw new LinkError("page must be 4096 bytes");
    await this.put(addr, data);
  }
  /** A 4096- or 2048-byte block (the only sizes the vendor software uses). */
  async writeBlock(addr: number, data: Uint8Array) {
    if (data.length !== 2048 && data.length !== PAGE) throw new LinkError("block must be 2048 or 4096 bytes");
    await this.put(addr, data);
  }

  /** Probe +0xFFF of every page -> {logical_id: physical_addr}. */
  async scanIds(): Promise<Map<number, number>> {
    const m = new Map<number, number>();
    for (let i = 0; i < NPAGES; i++) {
      const a = BASE + i * PAGE;
      const b = (await this.read(a + 0xfff, 1))[0];
      if (b !== 0 && b !== 0xff) {
        if (m.has(b)) throw new LinkError(`duplicate logical id 0x${hex2(b)} on radio`);
        m.set(b, a);
      }
      await this.wait(5);
    }
    this.idMap = m;
    return m;
  }

  async readImage(progress?: (done: number, total: number) => void): Promise<Image> {
    const raw = new Uint8Array(SIZE);
    for (let i = 0; i < NPAGES; i++) {
      const page = await this.read(BASE + i * PAGE);
      if (page.length !== PAGE) throw new LinkError("incomplete read");
      raw.set(page, i * PAGE);
      progress?.(i + 1, NPAGES);
    }
    return new Image(raw, { model: this.model, firmware: this.firmware, build_date: text(this.vframes.get(3)), codeplug_version: text(this.vframes.get(0xb)) });
  }
}
