import { CodecError, hex2, unhex } from "./util";

/** A window onto a byte array (a page, or a record inside one). Reads are unsigned and bounds-checked. */
export class Page {
  constructor(readonly buf: Uint8Array, readonly off: number, readonly size: number) {}
  get(i: number): number {
    if (!(i >= 0 && i < this.size)) throw new RangeError(`${i} of ${this.size}`);
    return this.buf[this.off + i];
  }
  set(i: number, v: number) {
    if (!(i >= 0 && i < this.size)) throw new RangeError(`${i} of ${this.size}`);
    this.buf[this.off + i] = v & 0xff;
  }
  sub(from: number, len: number): Page {
    if (from < 0 || len < 0 || from + len > this.size) throw new RangeError(`sub(${from},${len}) of ${this.size}`);
    return new Page(this.buf, this.off + from, len);
  }
  bytes(from = 0, len = this.size - from): Uint8Array {
    if (from < 0 || len < 0 || from + len > this.size) throw new RangeError(`bytes(${from},${len}) of ${this.size}`);
    return this.buf.slice(this.off + from, this.off + from + len);
  }
  put(at: number, data: Uint8Array) {
    if (at < 0 || at + data.length > this.size) throw new RangeError(`put(${at},${data.length}) of ${this.size}`);
    this.buf.set(data, this.off + at);
  }
  fill(at: number, len: number, v: number) { this.put(at, new Uint8Array(len).fill(v & 0xff)); }
}

export const NO_TX = new Uint8Array([0xff, 0xff, 0xff, 0xff]);

// ---- exact decimal handling (no float rounding surprises) -----------------------------------
interface Dec { neg: boolean; digits: bigint; exp: number }   // value = (-1)^neg * digits * 10^exp

function parseDec(s: string, what: string): Dec {
  const m = /^\s*([+-]?)(\d*)(?:\.(\d*))?(?:[eE]([+-]?\d+))?\s*$/.exec(s);
  if (!m || (m[2] === "" && (m[3] ?? "") === "")) throw new CodecError(`bad number ${what}`);
  const frac = m[3] ?? "";
  return { neg: m[1] === "-", digits: BigInt((m[2] || "0") + frac), exp: Number(m[4] ?? 0) - frac.length };
}

export function toDec(v: unknown): Dec {
  if (typeof v === "number") {
    if (!Number.isFinite(v)) throw new CodecError(`bad number ${v}`);
    return parseDec(v.toPrecision(15), String(v));              // shortest decimal a user could have typed
  }
  if (typeof v === "string") return parseDec(v, v);
  throw new CodecError(`bad number ${String(v)}`);
}

/** round-half-up(v * 10^scale) as a bigint */
function scaled(d: Dec, scale: number): bigint {
  const e = d.exp + scale;
  let n: bigint;
  if (e >= 0) n = d.digits * 10n ** BigInt(e);
  else {
    const div = 10n ** BigInt(-e);
    n = d.digits / div;
    if ((d.digits % div) * 2n >= div) n += 1n;                  // HALF_UP on the magnitude
  }
  return d.neg ? -n : n;
}

// ---- frequency ------------------------------------------------------------------------------
/** 4 bytes BCD little-endian, 10 Hz resolution -> MHz (null for FF FF FF FF). */
export function decodeFreq(b: Uint8Array): number | null {
  if (b.length === 4 && b.every((x) => x === 0xff)) return null;
  let s = "";
  for (let i = b.length - 1; i >= 0; i--) s += hex2(b[i]);
  if (!/^[0-9]+$/.test(s)) throw new CodecError(`invalid BCD frequency ${Array.from(b, hex2).join("")}`);
  return Number(s) / 100000;
}

export function encodeFreq(mhz: unknown): Uint8Array {
  if (mhz === null || mhz === undefined) return NO_TX.slice();
  const n = scaled(toDec(mhz), 5);
  if (n < 0n || n > 99999999n) throw new CodecError(`frequency out of range: ${String(mhz)}`);
  const s = n.toString().padStart(8, "0");
  const out = new Uint8Array(4);
  for (let i = 0; i < 4; i++) out[i] = (Number(s[2 * i]) << 4) | Number(s[2 * i + 1]);
  return out.reverse();
}

// ---- CTCSS / DCS ----------------------------------------------------------------------------
/** 2 bytes -> null | "127.3" (CTCSS) | "D023N" / "D023I" (DCS) | "raw:XXXX". */
export function decodeTone(b: Uint8Array): string | null {
  const lo = b[0], hi = b[1];
  if ((lo === 0xff && hi === 0xff) || (lo === 0 && hi === 0)) return null;
  if (hi >= 0x80) {
    const h = hi & 0x0f, t = lo >> 4, o = lo & 0x0f;
    if ((hi & 0x30) !== 0 || Math.max(h, t, o) > 7) return "raw:" + hex2(lo) + hex2(hi);
    return `D${h}${t}${o}` + (hi >= 0xc0 ? "I" : "N");
  }
  const s = hex2(hi) + hex2(lo);
  if (!/^[0-9]+$/.test(s)) return "raw:" + hex2(lo) + hex2(hi);
  const n = parseInt(s, 10);
  return `${Math.floor(n / 10)}.${n % 10}`;
}

export function encodeTone(v: unknown): Uint8Array {
  if (v === null || v === undefined) return new Uint8Array([0xff, 0xff]);
  const s = String(v);
  const low = s.toLowerCase();
  if (s === "" || low === "none" || low === "off") return new Uint8Array([0xff, 0xff]);
  if (s.startsWith("raw:")) {
    let r: Uint8Array;
    try { r = unhex(s.slice(4)); } catch { throw new CodecError(`bad raw tone ${s}`); }
    if (r.length !== 2) throw new CodecError(`bad raw tone ${s}`);
    return r;
  }
  if (s[0] === "D" || s[0] === "d") {
    const code = s.length >= 2 ? s.slice(1, -1) : "";
    const pol = s[s.length - 1].toUpperCase();
    if (code.length !== 3 || !/^[0-7]{3}$/.test(code) || (pol !== "N" && pol !== "I"))
      throw new CodecError(`bad DCS code '${s}' (use e.g. D023N or D023I)`);
    const hi = (pol === "I" ? 0xc0 : 0x80) | Number(code[0]);
    return new Uint8Array([(Number(code[1]) << 4) | Number(code[2]), hi]);
  }
  let n: bigint;
  try { n = scaled(toDec(v), 1); } catch { throw new CodecError(`bad tone '${s}'`); }
  if (n < 1n || n > 2999n) throw new CodecError(`CTCSS tone out of range: ${s}`);
  const d = n.toString().padStart(4, "0");
  return new Uint8Array([(Number(d[2]) << 4) | Number(d[3]), (Number(d[0]) << 4) | Number(d[1])]);
}

// ---- strings --------------------------------------------------------------------------------
const pyWs = (c: number) => c === 0x20 || (c >= 9 && c <= 13) || (c >= 0x1c && c <= 0x1f);

export function decodeStr(b: Uint8Array): string {
  let end = b.indexOf(0);
  if (end < 0) end = b.length;
  let s = "";
  for (let i = 0; i < end; i++) {
    const x = b[i];
    if (x === 0xff) continue;
    s += x < 0x80 ? String.fromCharCode(x) : "\uFFFD";
  }
  let a = 0, e = s.length;
  while (a < e && pyWs(s.charCodeAt(a))) a++;
  while (e > a && pyWs(s.charCodeAt(e - 1))) e--;
  return s.slice(a, e);
}

export function checkAscii(s: string, size: number, what = "name") {
  for (let i = 0; i < s.length; i++) {
    const c = s.charCodeAt(i);
    if (c < 0x20 || c > 0x7e) throw new CodecError(`${what} '${s}': only printable ASCII is allowed`);
  }
  if (s.length > size) throw new CodecError(`${what} '${s}' is ${s.length} chars, max ${size}`);
}

/** Fixed-size field; `size` is the full width. */
export function encodeStr(s: string | null | undefined, size: number, pad = 0x00, terminate = true): Uint8Array {
  const str = s ?? "";
  checkAscii(str, terminate ? size - 1 : size, "text");
  const out = new Uint8Array(size).fill(pad);
  for (let i = 0; i < str.length; i++) out[i] = str.charCodeAt(i);
  if (str.length < size) out[str.length] = 0;
  return out;
}

// ---- bit fields -----------------------------------------------------------------------------
export const shiftOf = (mask: number) => 31 - Math.clz32(mask & -mask);
export const getBits = (p: Page, off: number, mask: number) => (p.get(off) & mask) >> shiftOf(mask);
export function setBits(p: Page, off: number, mask: number, v: number) {
  const sh = shiftOf(mask);
  if (!Number.isInteger(v) || v < 0 || v > mask >> sh) throw new CodecError(`value ${v} does not fit in mask 0x${hex2(mask).toUpperCase()}`);
  p.set(off, (p.get(off) & ~mask & 0xff) | ((v << sh) & mask));
}
