import { Radio } from "./link";
import { LinkError, concat } from "./util";

/**
 * The start-up picture: 240 x 320 pixels of raw 16-bit colour, no header, at 0x150000 (V-frame 0x0E).
 * Writing replaces the 153,600 picture bytes only (37 full 4 KB blocks, then one 2 KB block); the last 2 KB of
 * the region is never touched. Layout confirmed on a real DM-32UV: little-endian RGB565, red in the top 5 bits.
 */
export const W = 240, H = 320, IMAGE_BYTES = W * H * 2, REGION_START = 0x150000, REGION_END = 0x175fff;
const BLOCK = 4096, FULL = Math.floor(IMAGE_BYTES / BLOCK), TAIL = IMAGE_BYTES - FULL * BLOCK;

export interface Layout { bgr: boolean; littleEndian: boolean }
export const DEFAULT_LAYOUT: Layout = { bgr: false, littleEndian: true };

/** Raw bytes -> packed 0xRRGGBB ints. */
export function unpack(raw: Uint8Array, layout: Layout = DEFAULT_LAYOUT): Int32Array {
  const out = new Int32Array(raw.length >> 1);
  for (let p = 0; p < out.length; p++) {
    const a = raw[p * 2], b = raw[p * 2 + 1];
    const v = layout.littleEndian ? a | (b << 8) : (a << 8) | b;
    const hi = v >>> 11, g = (v >>> 5) & 0x3f, lo = v & 0x1f;
    const r5 = layout.bgr ? lo : hi, b5 = layout.bgr ? hi : lo;
    out[p] = (((r5 << 3) | (r5 >> 2)) << 16) | (((g << 2) | (g >> 4)) << 8) | ((b5 << 3) | (b5 >> 2));
  }
  return out;
}

/** Packed RGB ints (alpha ignored) -> raw bytes. */
export function pack(rgb: Int32Array, layout: Layout = DEFAULT_LAYOUT): Uint8Array {
  const out = new Uint8Array(rgb.length * 2);
  for (let p = 0; p < rgb.length; p++) {
    const r5 = ((rgb[p] >> 16) & 0xff) >> 3, g = ((rgb[p] >> 8) & 0xff) >> 2, b5 = (rgb[p] & 0xff) >> 3;
    const hi = layout.bgr ? b5 : r5, lo = layout.bgr ? r5 : b5;
    const v = (hi << 11) | (g << 5) | lo;
    if (layout.littleEndian) { out[p * 2] = v & 0xff; out[p * 2 + 1] = v >> 8; } else { out[p * 2] = v >> 8; out[p * 2 + 1] = v & 0xff; }
  }
  return out;
}

function roughness(raw: Uint8Array, le: boolean): number {
  const px = unpack(raw, { bgr: true, littleEndian: le });
  let tot = 0, n = 0;
  for (let y = 0; y < H; y += 2) for (let x = 0; x < W - 1; x++) {
    const a = px[y * W + x], b = px[y * W + x + 1];
    tot += Math.abs(((a >> 16) & 0xff) - ((b >> 16) & 0xff)) + Math.abs(((a >> 8) & 0xff) - ((b >> 8) & 0xff)) + Math.abs((a & 0xff) - (b & 0xff));
    n += 3;
  }
  return tot / Math.max(1, n);
}

/** [littleEndian, confident]. A flat or blank picture can't tell, and then little-endian is assumed. */
export function detectEndian(raw: Uint8Array): [boolean, boolean] {
  if (raw.length !== IMAGE_BYTES) throw new Error("not a start-up picture");
  const le = roughness(raw, true), be = roughness(raw, false), mx = Math.max(le, be);
  if (mx === 0) return [true, false];
  if (Math.abs(le - be) < 0.15 * mx || mx < 1) return [true, false];
  return [le < be, true];
}

export function checkRegion(r: Radio) {
  const d = r.vframes.get(0x0e) ?? new Uint8Array(0);     // asked during the handshake: after PROGRAM the radio answers V-frames with nothing
  const start = d.length === 8 ? d[0] | (d[1] << 8) | (d[2] << 16) : -1;
  const end = d.length === 8 ? d[4] | (d[5] << 8) | (d[6] << 16) : -1;
  if (start !== REGION_START || end !== REGION_END) throw new LinkError("this radio doesn't report the start-up picture region where expected; not touching it");
}

export async function read(r: Radio, progress?: (d: number, t: number) => void): Promise<Uint8Array> {
  checkRegion(r);
  const parts: Uint8Array[] = [];
  for (let k = 0; k < FULL; k++) { parts.push(await r.read(REGION_START + k * BLOCK, BLOCK)); progress?.(k + 1, FULL + 1); }
  parts.push(await r.read(REGION_START + FULL * BLOCK, TAIL)); progress?.(FULL + 1, FULL + 1);
  const out = concat(...parts);
  if (out.length !== IMAGE_BYTES) throw new LinkError("incomplete read of the start-up picture");
  return out;
}

/** Write the picture and verify it by reading it back. The caller must already have saved the old one. */
export async function write(r: Radio, data: Uint8Array, progress?: (d: number, t: number) => void) {
  if (data.length !== IMAGE_BYTES) throw new Error(`a start-up picture is exactly ${IMAGE_BYTES} bytes`);
  checkRegion(r);
  for (let k = 0; k < FULL; k++) { await r.writeBlock(REGION_START + k * BLOCK, data.slice(k * BLOCK, (k + 1) * BLOCK)); progress?.(k + 1, FULL + 1); }
  await r.writeBlock(REGION_START + FULL * BLOCK, data.slice(FULL * BLOCK, IMAGE_BYTES)); progress?.(FULL + 1, FULL + 1);
  const back = await read(r);
  const bad = data.findIndex((x, i) => back[i] !== x);
  if (bad >= 0) throw new LinkError(`verify failed: the picture read back differs (first difference at byte ${bad}). Restore the backup of the old picture.`);
}
