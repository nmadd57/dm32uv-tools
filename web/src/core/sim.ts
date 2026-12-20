import { BASE, NPAGES, PAGE, SENTINEL } from "./image";
import { SerialPort } from "./link";
import { ascii, concat, unhex } from "./util";

export const CONTACT_BASE = 0x278000, BOOT_BASE = 0x150000, BOOT_SIZE = 0x26000;

/**
 * A software DM-32UV: enough of the protocol to talk to Radio, including page allocation for writes to the 0xFFF001
 * sentinel and a contacts region. Used by the tests and by the app's demo mode. Like the real radio, it answers
 * V-frames only before PROGRAM.
 */
export class SimSerial implements SerialPort {
  readonly mem: Uint8Array;
  contacts: Uint8Array;
  boot: Uint8Array;
  readonly writes: [number, number | string][] = [];
  programming = false;
  private out: Uint8Array = new Uint8Array(0);
  private inp: Uint8Array = new Uint8Array(0);

  constructor(raw: Uint8Array, private firmware = "DM32.NRF.01.049", private failWriteAt: number | null = null, contacts?: Uint8Array) {
    this.mem = raw.slice();
    this.contacts = contacts ? contacts.slice() : SimSerial.defaultContacts();
    this.boot = SimSerial.defaultBoot();
  }

  private static defaultBoot(): Uint8Array {
    const b = new Uint8Array(BOOT_SIZE);
    let o = 0;
    for (let y = 0; y < 320; y++) for (let x = 0; x < 240; x++) {
      const v = ((Math.floor(((x + y) * 31) / 558) << 11) | (Math.floor((y * 63) / 319) << 5) | Math.floor((x * 31) / 239)) & 0xffff;
      b[o++] = v & 0xff; b[o++] = v >> 8;
    }
    while (o < BOOT_SIZE) { b[o] = (o * 7) & 0xff; o++; }
    return b;
  }

  private static defaultContacts(): Uint8Array {
    const b = new Uint8Array(PAGE).fill(0xff);
    b[0] = 2; b[1] = 0; b[2] = 0; b[3] = 0;
    ["Alice", "Bob"].forEach((nm, i) => {
      const o = 0x10 + i * 0x5c;
      for (let k = 0; k < 16; k++) b[o + k] = k < nm.length ? nm.charCodeAt(k) : k === nm.length ? 0 : 0xff;
      const id = 3100 + i;
      b[o + 16] = id & 0xff; b[o + 17] = (id >> 8) & 0xff; b[o + 18] = (id >> 16) & 0xff;
    });
    return b;
  }

  async resetInput() { this.out = new Uint8Array(0); }
  async close() { this.programming = false; }
  async read(n: number, _timeoutMs: number): Promise<Uint8Array> {
    const k = Math.min(n, this.out.length);
    const r = this.out.slice(0, k);
    this.out = this.out.slice(k);
    return r;
  }
  private emit(...parts: (number | Uint8Array)[]) { this.out = concat(this.out, ...parts.map((p) => (typeof p === "number" ? Uint8Array.of(p) : p))); }
  private a24(b: Uint8Array, o: number) { return b[o] | (b[o + 1] << 8) | (b[o + 2] << 16); }
  private starts(b: Uint8Array, s: string) { return b.length >= s.length && [...s].every((c, i) => b[i] === c.charCodeAt(0)); }

  private vframe(fid: number): Uint8Array {
    let d: Uint8Array;
    switch (fid) {
      case 1: d = ascii(this.firmware); break;
      case 3: d = ascii("2022-06-27"); break;
      case 4: d = ascii("D1.01.01.004"); break;
      case 5: d = ascii("R1.00.01.001"); break;
      case 0xb: d = ascii("C1.00.01.001"); break;
      case 0xa: d = unhex("00100000ff8f0c00"); break;
      case 0xf: d = unhex("00802700ffbf6d00"); break;
      case 0xe: d = unhex("00001500ff5f1700"); break;
      default: d = new Uint8Array(0);
    }
    const sent = this.programming ? new Uint8Array(0) : d;     // like the real radio: V-frames are only answered before PROGRAM
    return concat(Uint8Array.of(0x56, fid, sent.length), sent);
  }

  async write(data: Uint8Array) {
    this.inp = concat(this.inp, data);
    for (;;) {
      const b = this.inp;
      if (!b.length) return;
      const drop = (n: number) => { this.inp = this.inp.slice(n); };
      if (this.starts(b, "PSEARCH")) { drop(7); this.programming = false; this.emit(6, ascii("DP570UV")); }
      else if (this.starts(b, "PASSSTA")) { drop(7); this.emit(0x50, 0, 0); }
      else if (this.starts(b, "SYSINFO")) { drop(7); this.emit(6); }
      else if (b[0] === 0x56 && b.length >= 5) { const f = b[4]; drop(5); this.emit(this.vframe(f)); }
      else if (b.length >= 12 && b[0] === 0xff && b[1] === 0xff && b[2] === 0xff && b[3] === 0xff && b[4] === 0x0c && this.starts(b.subarray(5), "PROGRAM")) { drop(12); this.emit(6); }
      else if (b[0] === 2 && b.length === 1) { this.inp = new Uint8Array(0); this.emit(new Uint8Array(8).fill(0xff)); }
      else if (b[0] === 6 && b.length === 1) { this.inp = new Uint8Array(0); this.emit(6); this.programming = true; }
      else if (b[0] === 0x52 && b.length >= 6) {
        const a = this.a24(b, 1), n = b[4] | (b[5] << 8);
        drop(6);
        let d: Uint8Array;
        if (a === SENTINEL) d = new Uint8Array(PAGE);
        else if (a >= BOOT_BASE && a < BOOT_BASE + BOOT_SIZE) { const o = a - BOOT_BASE; d = Uint8Array.from({ length: n }, (_, i) => (o + i < this.boot.length ? this.boot[o + i] : 0xff)); }
        else if (a >= CONTACT_BASE) { const o = a - CONTACT_BASE; d = Uint8Array.from({ length: n }, (_, i) => (o + i < this.contacts.length ? this.contacts[o + i] : 0xff)); }
        else d = this.mem.slice(a - BASE, a - BASE + n);
        this.emit(0x57, b.slice(1, 6), d);
      }
      else if (b[0] === 0x57 && b.length >= 6 && this.a24(b, 1) >= BOOT_BASE && this.a24(b, 1) < BOOT_BASE + BOOT_SIZE) {
        const a = this.a24(b, 1), n = b[4] | (b[5] << 8);
        if (b.length < 6 + n) return;
        const payload = b.slice(6, 6 + n);
        drop(6 + n);
        if (this.failWriteAt !== null && this.writes.length >= this.failWriteAt) { this.emit(0x15); continue; }
        this.boot.set(payload, a - BOOT_BASE);
        this.writes.push([a, "boot"]); this.emit(6);
      }
      else if (b[0] === 0x57 && b.length >= 4102) {
        let a = this.a24(b, 1);
        const payload = b.slice(6, 4102);
        drop(4102);
        if (this.failWriteAt !== null && this.writes.length >= this.failWriteAt) { this.emit(0x15); continue; }
        const pid = payload[0xfff];
        if (a >= CONTACT_BASE && a !== SENTINEL) {
          const o = a - CONTACT_BASE;
          if (this.contacts.length < o + PAGE) { const g = new Uint8Array(o + PAGE).fill(0xff); g.set(this.contacts); this.contacts = g; }
          this.contacts.set(payload, o);
          this.writes.push([a, "contacts"]); this.emit(6); continue;
        }
        if (a === SENTINEL) {                                   // allocate a free page
          let free = -1;
          for (let i = 0; i < NPAGES; i++) { const x = this.mem[i * PAGE + 0xfff]; if (x === 0 || x === 0xff) { free = i; break; } }
          if (free < 0) throw new Error("no free page");
          a = BASE + free * PAGE;
        }
        this.mem.set(payload, a - BASE);
        this.writes.push([a, pid]);
        this.emit(6);
      }
      else return;                                              // wait for more bytes
    }
  }
}
