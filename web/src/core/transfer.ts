import { strFromU8, strToU8, unzipSync, zipSync } from "fflate";
import { Codeplug } from "./codeplug";
import { Change, Image, PAGE, SENTINEL, SIZE } from "./image";
import { Radio } from "./link";
import { Doc, LinkError, bytesEq, concat, hex2, isInt, obj, safeParse, sha256hex } from "./util";

export const CONTACT_PER_BLOCK = 44, CAL_BLOCK = 0x02;
const MAX_CONTACTS_BYTES = 8 * 1024 * 1024, MAX_TEXT = 4 * 1024 * 1024;

export class BundleError extends Error {}

/** Write one 4 KB page at a time, verifying each by read-back. New pages use the sentinel address. */
export async function writePages(r: Radio, changes: Change[], log: (s: string) => void = () => {}, progress: (d: number, t: number) => void = () => {}) {
  for (const [i, c] of changes.entries()) {
    await r.writePage(c.addr, c.data);
    let addr = c.addr;
    if (addr === SENTINEL) {
      const a = (await r.scanIds()).get(c.id);
      if (a === undefined) throw new LinkError(`block 0x${hex2(c.id)} did not appear after write`);
      addr = a;
    }
    if (!bytesEq(await r.read(addr), c.data)) throw new LinkError(`verify failed for block 0x${hex2(c.id)} at 0x${addr.toString(16)}`);
    log(`  [${i + 1}/${changes.length}] block 0x${hex2(c.id)} written and verified`);
    progress(i + 1, changes.length);
  }
}

// ---------------------------------------------------------------- contacts region
export function contactsRange(r: Radio): [number, number] {
  const d = r.vframes.get(0x0f) ?? new Uint8Array(0);     // asked during the handshake: the radio doesn't answer V-frames after PROGRAM
  if (d.length !== 8) throw new LinkError("radio did not report a contacts region");
  const le = (o: number) => (d[o] | (d[o + 1] << 8) | (d[o + 2] << 16) | (d[o + 3] << 24)) >>> 0;
  return [le(0), le(4)];
}

/** [start_addr, bytes of the used 4 KB blocks]. */
export async function readContacts(r: Radio, log: (s: string) => void = () => {}): Promise<[number, Uint8Array]> {
  const [start, end] = contactsRange(r);
  if (start === 0 && end === 0) return [start, new Uint8Array(0)];
  const h = await r.read(start, 4);
  let count = (h[0] | (h[1] << 8) | (h[2] << 16)) + h[3] * 0x1000000;
  if (count === 0xffffffff) count = 0;
  if (count > 150000) throw new LinkError(`implausible contact count ${count}`);
  const blocks = Math.max(1, Math.floor((count + CONTACT_PER_BLOCK - 1) / CONTACT_PER_BLOCK));
  const parts: Uint8Array[] = [];
  for (let k = 0; k < blocks; k++) { parts.push(await r.read(start + k * PAGE)); log(`  contacts block ${k + 1}/${blocks}`); }
  return [start, concat(...parts)];
}

export async function writeContacts(r: Radio, start: number, data: Uint8Array, log: (s: string) => void = () => {}) {
  const n = data.length / PAGE;
  for (let k = 0; k < n; k++) {
    const blk = data.slice(k * PAGE, (k + 1) * PAGE);
    await r.writePage(start + k * PAGE, blk);
    if (!bytesEq(await r.read(start + k * PAGE), blk)) throw new LinkError(`verify failed for contacts block ${k}`);
    log(`  contacts block ${k + 1}/${n} written and verified`);
  }
}

/** Write only the changed contacts blocks (data blocks first, block 0 with the count last), each verified. */
export async function writeContactChanges(r: Radio, start: number, old: Uint8Array, nw: Uint8Array, changed: number[],
  log: (s: string) => void = () => {}, progress: (d: number, t: number) => void = () => {}): Promise<number[]> {
  if (!changed.length) return [];
  for (const k of changed) {
    if ((k + 1) * PAGE <= old.length && !bytesEq(await r.read(start + k * PAGE), old.subarray(k * PAGE, (k + 1) * PAGE)))
      throw new LinkError(`contacts block ${k} on the radio differs from the last read; read again`);
  }
  const order = [...changed.filter((k) => k !== 0), ...(changed.includes(0) ? [0] : [])];
  for (const [n, k] of order.entries()) {
    const blk = nw.slice(k * PAGE, (k + 1) * PAGE);
    await r.writePage(start + k * PAGE, blk);
    if (!bytesEq(await r.read(start + k * PAGE), blk)) throw new LinkError(`verify failed for contacts block ${k}`);
    log(`  [${n + 1}/${order.length}] contacts block ${k} written and verified`);
    progress(n + 1, order.length);
  }
  return order;
}

// ---------------------------------------------------------------- bundle (.dm32bak = zip)
export interface Bundle { manifest: Doc; image: Image; contacts: Uint8Array | null; contactsStart: number | null }

export function makeBundle(img: Image, contacts: Uint8Array | null = null, contactsStart: number | null = null, now = new Date()): Uint8Array {
  if (img.newPages.size) throw new BundleError("cannot back up an image with unwritten new pages");
  const man: Doc = {
    format: "dm32bak", version: 1, created: now.toISOString().replace(/\.\d+Z$/, "Z"),
    model: img.meta.model ?? null, firmware: img.meta.firmware ?? null, codeplug_version: img.meta.codeplug_version ?? null, config_sha256: img.sha256(),
  };
  const files: Record<string, Uint8Array> = { "config.img": img.raw };
  if (contacts) {
    files["contacts.bin"] = contacts;
    man.contacts = { start: contactsStart, bytes: contacts.length, sha256: sha256hex(contacts) };
  }
  try { files["codeplug.json"] = strToU8(JSON.stringify(new Codeplug(img).export(), null, 1)); } catch { /* a convenience copy only */ }
  files["manifest.json"] = strToU8(JSON.stringify(man, null, 1));
  return zipSync(files, { level: 6 });
}

export function openBundle(data: Uint8Array): Bundle {
  const caps: Record<string, number> = { "config.img": SIZE, "contacts.bin": MAX_CONTACTS_BYTES, "manifest.json": MAX_TEXT };
  let files: Record<string, Uint8Array>;
  try {
    // only known names are ever read, and each is capped by its *declared* size, which also bounds the allocation
    files = unzipSync(data, { filter: (f) => Object.prototype.hasOwnProperty.call(caps, f.name) && f.originalSize <= caps[f.name] });
  } catch { throw new BundleError("not a dm32 backup bundle"); }
  for (const [k, v] of Object.entries(files)) if (v.length > caps[k]) throw new BundleError("backup entry too large");
  const manText = files["manifest.json"], cfg = files["config.img"];
  if (!manText || !cfg) throw new BundleError("not a dm32 backup bundle");
  let man: Doc;
  try { man = obj(safeParse(strFromU8(manText))); } catch { throw new BundleError("not a dm32 backup bundle"); }
  if (man.format !== "dm32bak" || man.version !== 1) throw new BundleError("unsupported backup bundle version");
  if (cfg.length !== SIZE) throw new BundleError("backup is corrupt (config size)");
  if (sha256hex(cfg) !== man.config_sha256) throw new BundleError("backup is corrupt (config checksum mismatch)");
  const s = (v: unknown) => (typeof v === "string" ? v : null);
  const img = new Image(cfg, { model: s(man.model), firmware: s(man.firmware), codeplug_version: s(man.codeplug_version) });
  let contacts: Uint8Array | null = null, start: number | null = null;
  if (Object.prototype.hasOwnProperty.call(man, "contacts")) {
    const cm = obj(man.contacts);
    contacts = files["contacts.bin"] ?? null;
    if (!contacts) throw new BundleError("backup is corrupt (contacts missing)");
    if (sha256hex(contacts) !== cm.sha256) throw new BundleError("backup is corrupt (contacts checksum mismatch)");
    start = isInt(cm.start) ? cm.start : null;
    if (start !== null && (start < 0 || start > 0xffffff || start % PAGE !== 0)) throw new BundleError("backup is corrupt (contacts address)");
  }
  return { manifest: man, image: img, contacts, contactsStart: start };
}

// ---------------------------------------------------------------- restore planning
export function describeDiff(pid: number, live: Uint8Array, backup: Uint8Array): string {
  const at: number[] = [];
  for (let i = 0; i < Math.min(live.length, backup.length); i++) if (live[i] !== backup[i]) at.push(i);
  const shown = at.slice(0, 6).map((i) => "0x" + i.toString(16).toUpperCase().padStart(3, "0")).join(", ") + (at.length > 6 ? ", …" : "");
  return `block 0x${hex2(pid).toUpperCase()}: ${at.length} byte(s) differ (offsets ${shown})`;
}

/** Pages to write so that `live` ends up with `backup`'s content, matched by logical block id. Calibration is skipped unless asked for. */
export function planRestore(backup: Image, live: Image, includeCalibration = false): [Change[], string[]] {
  const changes: Change[] = [];
  const notes: string[] = [];
  for (const pid of [...backup.addr.keys()].sort((a, b) => a - b)) {
    const data = backup.page(pid).bytes();
    if (pid === CAL_BLOCK && !includeCalibration) {
      if (live.has(pid) && !bytesEq(live.page(pid).bytes(), data)) notes.push("calibration (block 0x02) differs but is never restored without --include-calibration");
      continue;
    }
    if (live.has(pid)) {
      const now = live.page(pid).bytes();
      if (!bytesEq(now, data)) { changes.push({ id: pid, addr: live.addr.get(pid)!, data }); notes.push(describeDiff(pid, now, data)); }
    } else changes.push({ id: pid, addr: SENTINEL, data });
  }
  for (const pid of [...live.addr.keys()].filter((p) => !backup.addr.has(p)).sort((a, b) => a - b))
    notes.push(`block 0x${hex2(pid)} exists on the radio but not in the backup: left unchanged`);
  return [changes, notes];
}
