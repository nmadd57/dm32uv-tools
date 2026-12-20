import { Page } from "./codec";
import { ImageError, bytesEq, hex2, sha256hex } from "./util";

export const PAGE = 0x1000;
export const BASE = 0x001000;
export const NPAGES = 200;
export const SIZE = PAGE * NPAGES;
export const SENTINEL = 0xfff001;

export interface Change { id: number; addr: number; data: Uint8Array }
export type Meta = Record<string, string | null | undefined>;

/** The radio's config region as 4 KB pages keyed by logical block id (the byte at +0xFFF). */
export class Image {
  readonly raw: Uint8Array;
  readonly orig: Uint8Array;
  readonly newPages = new Map<number, Uint8Array>();     // id -> bytes (no physical page yet)
  readonly addr = new Map<number, number>();             // id -> physical address

  constructor(raw: Uint8Array, readonly meta: Meta = {}) {
    if (raw.length !== SIZE) throw new ImageError(`image must be ${SIZE} bytes, got ${raw.length}`);
    this.raw = raw.slice();
    this.orig = raw.slice();
    for (let i = 0; i < NPAGES; i++) {
      const pid = this.raw[i * PAGE + 0xfff];
      if (pid === 0x00 || pid === 0xff) continue;
      if (this.addr.has(pid)) throw new ImageError(`duplicate logical block id 0x${hex2(pid)}`);
      this.addr.set(pid, BASE + i * PAGE);
    }
  }

  sha256() { return sha256hex(this.raw); }
  has(pid: number) { return this.addr.has(pid) || this.newPages.has(pid); }

  /** Mutable view of a page. `create` makes a blank 0xFF page for a block that does not exist yet. */
  page(pid: number, create = false): Page {
    const a = this.addr.get(pid);
    if (a !== undefined) return new Page(this.raw, a - BASE, PAGE);
    const n = this.newPages.get(pid);
    if (n) return new Page(n, 0, PAGE);
    if (!create) throw new ImageError(`block 0x${hex2(pid)} is not present in this image`);
    const p = new Uint8Array(PAGE).fill(0xff);
    p[0xfff] = pid;
    this.newPages.set(pid, p);
    return new Page(p, 0, PAGE);
  }

  /** Every page that differs from load time (new pages use the SENTINEL address). */
  changedPages(): Change[] {
    const out: Change[] = [];
    for (const [pid, a] of this.addr) {
      const o = a - BASE;
      if (!bytesEq(this.raw.subarray(o, o + PAGE), this.orig.subarray(o, o + PAGE))) out.push({ id: pid, addr: a, data: this.raw.slice(o, o + PAGE) });
    }
    for (const [pid, p] of this.newPages) out.push({ id: pid, addr: SENTINEL, data: p.slice() });
    return out.sort((x, y) => x.id - y.id);
  }

  /** Pages that differ from `base`. Refuses if a block moved between the two images. */
  diff(base: Image): Change[] {
    const out: Change[] = [];
    const ids = [...new Set([...this.addr.keys(), ...this.newPages.keys()])].sort((a, b) => a - b);
    for (const pid of ids) {
      const nw = this.page(pid).bytes();
      if (base.addr.has(pid)) {
        if (this.addr.get(pid) !== base.addr.get(pid)) throw new ImageError(`block 0x${hex2(pid)} moved between images; refusing`);
        if (bytesEq(base.page(pid).bytes(), nw)) continue;
        out.push({ id: pid, addr: base.addr.get(pid)!, data: nw });
      } else if (base.newPages.has(pid)) {
        if (!bytesEq(base.page(pid).bytes(), nw)) out.push({ id: pid, addr: SENTINEL, data: nw });
      } else out.push({ id: pid, addr: SENTINEL, data: nw });
    }
    return out;
  }
}
