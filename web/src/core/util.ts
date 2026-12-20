/** Errors, small helpers and a synchronous SHA-256 (the browser's own digest is async-only). */

export class CodecError extends Error {}
export class PlanError extends Error {}
export class ImageError extends Error {}
export class LinkError extends Error {}
export class ContactError extends Error {}

/** A parsed document: objects, arrays, strings, numbers, booleans, null. */
// eslint-disable-next-line @typescript-eslint/no-explicit-any
export type Doc = Record<string, any>;

export const isInt = (v: unknown): v is number => typeof v === "number" && Number.isInteger(v);
export const asInt = (v: unknown): number | null => (isInt(v) ? v : null);

export function obj(v: unknown, what = "an object"): Doc {
  if (v === null || typeof v !== "object" || Array.isArray(v)) throw new PlanError(`expected ${what}`);
  return v as Doc;
}
export function arr(v: unknown, what = "a list"): unknown[] {
  if (!Array.isArray(v)) throw new PlanError(`expected ${what}`);
  return v;
}

/** Deep structural equality; numbers compare by value (JSON has no int/float distinction in JS). */
export function same(a: unknown, b: unknown): boolean {
  if (a === b) return true;
  if (Array.isArray(a) && Array.isArray(b)) return a.length === b.length && a.every((x, i) => same(x, b[i]));
  if (a && b && typeof a === "object" && typeof b === "object" && !Array.isArray(a) && !Array.isArray(b)) {
    const ka = Object.keys(a), kb = Object.keys(b);
    return ka.length === kb.length && ka.every((k) => Object.prototype.hasOwnProperty.call(b, k) && same((a as Doc)[k], (b as Doc)[k]));
  }
  return false;
}
export const numEq = same;

export const has = (o: object, k: string) => Object.prototype.hasOwnProperty.call(o, k);

/** JSON.parse that refuses keys able to alter an object's prototype, at any depth. */
export function safeParse(text: string): unknown {
  const v = JSON.parse(text);
  const walk = (x: unknown, depth: number) => {
    if (depth > 64) throw new PlanError("nesting too deep");
    if (Array.isArray(x)) x.forEach((y) => walk(y, depth + 1));
    else if (x && typeof x === "object") {
      for (const k of Object.keys(x)) {
        if (k === "__proto__" || k === "constructor" || k === "prototype") throw new PlanError("forbidden key in data");
        walk((x as Doc)[k], depth + 1);
      }
    }
  };
  walk(v, 0);
  return v;
}

/** Canonical JSON: keys sorted, no spaces, ASCII only (matches Python's sort_keys + separators). */
export function canonicalJson(v: unknown): string {
  if (v === null || typeof v === "boolean") return String(v);
  if (typeof v === "number") {
    if (!Number.isFinite(v)) throw new Error("not JSON");
    return Number.isInteger(v) ? String(v) : String(v);
  }
  if (typeof v === "string") return quote(v);
  if (Array.isArray(v)) return "[" + v.map(canonicalJson).join(",") + "]";
  if (typeof v === "object") {
    const o = v as Doc;
    return "{" + Object.keys(o).sort().filter((k) => o[k] !== undefined).map((k) => quote(k) + ":" + canonicalJson(o[k])).join(",") + "}";
  }
  throw new Error("not JSON");
}
function quote(s: string): string {
  let out = '"';
  for (const ch of s) {
    const c = ch.codePointAt(0)!;
    if (ch === '"') out += '\\"';
    else if (ch === "\\") out += "\\\\";
    else if (ch === "\n") out += "\\n";
    else if (ch === "\r") out += "\\r";
    else if (ch === "\t") out += "\\t";
    else if (c < 0x20 || c > 0x7e) {
      if (c > 0xffff) { const x = c - 0x10000; out += "\\u" + hex4(0xd800 + (x >> 10)) + "\\u" + hex4(0xdc00 + (x & 0x3ff)); }
      else out += "\\u" + hex4(c);
    } else out += ch;
  }
  return out + '"';
}
const hex4 = (n: number) => n.toString(16).padStart(4, "0");

export const hex2 = (v: number) => ((v >> 4) & 15).toString(16) + (v & 15).toString(16);
export const hex = (b: Uint8Array) => Array.from(b, hex2).join("");
export function unhex(s: string): Uint8Array {
  if (s.length % 2 || /[^0-9a-fA-F]/.test(s)) throw new Error("bad hex");
  const out = new Uint8Array(s.length / 2);
  for (let i = 0; i < out.length; i++) out[i] = parseInt(s.slice(2 * i, 2 * i + 2), 16);
  return out;
}
export const bytesEq = (a: Uint8Array, b: Uint8Array) => a.length === b.length && a.every((x, i) => x === b[i]);
export const concat = (...parts: Uint8Array[]) => {
  const out = new Uint8Array(parts.reduce((n, p) => n + p.length, 0));
  let o = 0;
  for (const p of parts) { out.set(p, o); o += p.length; }
  return out;
};
export const ascii = (s: string) => Uint8Array.from(s, (c) => c.charCodeAt(0) & 0xff);
export const le = (v: number, n: number) => Uint8Array.from({ length: n }, (_, i) => (v >>> (8 * i)) & 0xff);
export const sleep = (ms: number) => new Promise<void>((r) => setTimeout(r, ms));

// ---- SHA-256 (FIPS 180-4) ----------------------------------------------------------------
const K = new Uint32Array([
  0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5, 0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3,
  0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174, 0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
  0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967, 0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13,
  0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85, 0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
  0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3, 0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208,
  0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2,
]);
export function sha256(data: Uint8Array): Uint8Array {
  const h = new Uint32Array([0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a, 0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19]);
  const len = data.length;
  const total = (((len + 9 + 63) >> 6) << 6);
  const buf = new Uint8Array(total);
  buf.set(data);
  buf[len] = 0x80;
  const dv = new DataView(buf.buffer);
  dv.setUint32(total - 8, Math.floor((len * 8) / 0x100000000));
  dv.setUint32(total - 4, (len * 8) >>> 0);
  const w = new Uint32Array(64);
  const rotr = (x: number, n: number) => (x >>> n) | (x << (32 - n));
  for (let off = 0; off < total; off += 64) {
    for (let i = 0; i < 16; i++) w[i] = dv.getUint32(off + 4 * i);
    for (let i = 16; i < 64; i++) {
      const s0 = rotr(w[i - 15], 7) ^ rotr(w[i - 15], 18) ^ (w[i - 15] >>> 3);
      const s1 = rotr(w[i - 2], 17) ^ rotr(w[i - 2], 19) ^ (w[i - 2] >>> 10);
      w[i] = (w[i - 16] + s0 + w[i - 7] + s1) >>> 0;
    }
    let [a, b, c, d, e, f, g, hh] = h;
    for (let i = 0; i < 64; i++) {
      const S1 = rotr(e, 6) ^ rotr(e, 11) ^ rotr(e, 25);
      const ch = (e & f) ^ (~e & g);
      const t1 = (hh + S1 + ch + K[i] + w[i]) >>> 0;
      const S0 = rotr(a, 2) ^ rotr(a, 13) ^ rotr(a, 22);
      const mj = (a & b) ^ (a & c) ^ (b & c);
      const t2 = (S0 + mj) >>> 0;
      hh = g; g = f; f = e; e = (d + t1) >>> 0; d = c; c = b; b = a; a = (t1 + t2) >>> 0;
    }
    h[0] += a; h[1] += b; h[2] += c; h[3] += d; h[4] += e; h[5] += f; h[6] += g; h[7] += hh;
  }
  const out = new Uint8Array(32);
  const odv = new DataView(out.buffer);
  for (let i = 0; i < 8; i++) odv.setUint32(4 * i, h[i]);
  return out;
}
export const sha256hex = (b: Uint8Array) => hex(sha256(b));
