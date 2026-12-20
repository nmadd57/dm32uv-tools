import { Unzlib, zlibSync } from "fflate";
import { CH_ALLOWED } from "./codeplug";
import { Contact } from "./contacts";
import * as Ops from "./ops";
import { Doc, PlanError, arr, asInt, canonicalJson, has, isInt, obj, safeParse } from "./util";

/**
 * Sharing channels, talk groups, contacts and zones via QR codes (frame format "DM32:1"), see docs/share-format.md.
 *   text    := "DM32:1:" part "/" total ":" chunk          (one per QR code)
 *   payload := base45( zlib( canonical-json ) )
 * Imported data is untrusted: sizes are capped, unknown fields rejected, and normal codeplug validation still applies.
 */
export const PREFIX = "DM32:1:";
const B45 = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ $%*+-./:";
export const MAX_CH = 64, MAX_TG = 64, MAX_CT = 200, MAX_ZN = 16, MAX_JSON = 64 * 1024;
export const STRIP = new Set(["number", "radio_id_index", "scan_list", "scan_add", "encryption", "encryption_key"]);

export function b45encode(b: Uint8Array): string {
  let s = "";
  let i = 0;
  for (; i + 1 < b.length; i += 2) { const n = b[i] * 256 + b[i + 1]; s += B45[n % 45] + B45[Math.floor(n / 45) % 45] + B45[Math.floor(n / 2025)]; }
  if (b.length % 2 === 1) { const x = b[b.length - 1]; s += B45[x % 45] + B45[Math.floor(x / 45)]; }
  return s;
}

export function b45decode(s: string): Uint8Array {
  const v = Array.from(s, (c) => { const k = B45.indexOf(c); if (k < 0) throw new PlanError("invalid share data (bad character)"); return k; });
  const out: number[] = [];
  let i = 0;
  for (; i + 2 < v.length; i += 3) {
    const n = v[i] + v[i + 1] * 45 + v[i + 2] * 2025;
    if (n > 0xffff) throw new PlanError("invalid share data");
    out.push(n >> 8, n & 0xff);
  }
  const rest = v.length - i;
  if (rest === 2) { const n = v[i] + v[i + 1] * 45; if (n > 0xff) throw new PlanError("invalid share data"); out.push(n); }
  else if (rest === 1) throw new PlanError("invalid share data (length)");
  return Uint8Array.from(out);
}

const refObj = (doc: Doc, sec: string, v: unknown): Doc | null => {
  if (v === null || v === undefined || (isInt(v) && v === 0)) return null;
  const idx = Ops.refIndex(doc, sec, v, sec);
  return (Array.isArray(doc[sec]) ? (doc[sec] as Doc[]) : []).find((x) => asInt(x.index) === idx) ?? null;
};

export function exportChannels(doc: Doc, numbers: number[]): Doc {
  const chans: Doc[] = [];
  for (const n of numbers) {
    if (!(n >= 1 && n <= arr(doc.channels).length)) throw new PlanError(`no such channel ${n}`);
    const c: Doc = {};
    for (const [k, v] of Object.entries(obj(arr(doc.channels)[n - 1]))) if (!STRIP.has(k)) c[k] = v;
    const tg = refObj(doc, "talk_groups", c.tx_contact); delete c.tx_contact;
    if (tg) c.tx_contact = { name: tg.name, id: tg.id, type: tg.type };
    const rg = refObj(doc, "rx_groups", c.rx_group); delete c.rx_group;
    if (rg) c.rx_group = { name: rg.name, ids: rg.ids };
    chans.push(c);
  }
  return { v: 1, ch: chans };
}

export interface ExportSel { channels?: number[]; talkGroups?: (number | string)[]; zones?: (number | string)[]; contacts?: Contact[] }

export function exportShare(doc: Doc, sel: ExportSel): Doc {
  const numbers = [...new Set(sel.channels ?? [])];
  const zn: Doc[] = [];
  for (const z of sel.zones ?? []) {
    const zz = Ops.zoneBy(doc, z);
    const members = arr(zz.channels).map((x) => asInt(x)!);
    for (const n of members) if (!numbers.includes(n)) numbers.push(n);
    zn.push({ name: zz.name, members: members.map((m) => numbers.indexOf(m)) });
  }
  const payload = exportChannels(doc, numbers);
  const tg: Doc[] = [];
  for (const r of [...new Set(sel.talkGroups ?? [])]) {
    const idx = Ops.refIndex(doc, "talk_groups", r, "talk group");
    const t = (doc.talk_groups as Doc[]).find((x) => asInt(x.index) === idx)!;
    tg.push({ name: t.name, id: t.id, type: t.type });
  }
  const ct = (sel.contacts ?? []).map((c) => ({ name: c.name, dmr_id: c.dmrId, callsign: c.callsign, city: c.city, state: c.state, country: c.country, remark: c.remark }));
  if (!tg.length && !ct.length && !zn.length) {
    if (arr(payload.ch).length === 0) throw new PlanError("nothing selected to share");
    return payload;
  }
  const out: Doc = { v: 2 };
  for (const [k, v] of [["ch", payload.ch], ["tg", tg], ["ct", ct], ["zn", zn]] as [string, unknown[]][]) if (v.length) out[k] = v;
  checkSizes(out);
  return out;
}

function checkSizes(p: Doc) {
  const n = (k: string) => (Array.isArray(p[k]) ? (p[k] as unknown[]).length : 0);
  if (n("ch") > MAX_CH) throw new PlanError(`a share holds at most ${MAX_CH} channels`);
  if (n("tg") > MAX_TG) throw new PlanError(`a share holds at most ${MAX_TG} talk groups`);
  if (n("ct") > MAX_CT) throw new PlanError(`a share holds at most ${MAX_CT} contacts`);
  if (n("zn") > MAX_ZN) throw new PlanError(`a share holds at most ${MAX_ZN} zones`);
}

export function encode(payload: Doc, maxChunk = 800): string[] {
  const raw = Uint8Array.from(canonicalJson(payload), (c) => c.charCodeAt(0));
  const data = b45encode(zlibSync(raw, { level: 9 }));
  const parts: string[] = [];
  for (let i = 0; i < data.length;) {
    let j = Math.min(i + maxChunk, data.length);
    while (j < data.length && data[j - 1] === " ") j++;      // never end a part with a space: tools that trim would corrupt it
    parts.push(data.slice(i, j));
    i = j;
  }
  if (!parts.length) parts.push("");
  return parts.map((p, k) => `${PREFIX}${k + 1}/${parts.length}:${p}`);
}

/** Inflate with a hard output cap, feeding the decompressor a little at a time so a bomb is stopped early. */
function inflateCapped(comp: Uint8Array, cap: number): Uint8Array {
  const chunks: Uint8Array[] = [];
  let size = 0, finished = false;
  const z = new Unzlib((chunk, final) => {
    size += chunk.length;
    if (size > cap) throw new PlanError("share data too large");
    chunks.push(chunk);
    if (final) finished = true;
  });
  try {
    for (let i = 0; i < comp.length; i += 256) z.push(comp.subarray(i, Math.min(i + 256, comp.length)), i + 256 >= comp.length);
    if (comp.length === 0) z.push(new Uint8Array(0), true);
  } catch (e) {
    if (e instanceof PlanError) throw e;
    throw new PlanError("corrupt share data");
  }
  if (!finished) throw new PlanError("corrupt share data");
  const out = new Uint8Array(size);
  let o = 0;
  for (const c of chunks) { out.set(c, o); o += c.length; }
  return out;
}

/** Reassemble parts (any order, duplicates ok) and return the payload. */
export function decode(strings: string[]): Doc {
  const parts = new Map<number, string>();
  let total: number | null = null;
  for (const raw of strings) {
    const s = raw.replace(/^[\r\n]+|[\r\n]+$/g, "");        // not trim(): a part may legitimately end with a space
    if (!s.startsWith(PREFIX)) throw new PlanError("not a DM32 share code");
    const rest = s.slice(PREFIX.length);
    const colon = rest.indexOf(":");
    if (colon < 0) throw new PlanError("malformed share code");
    const kn = rest.slice(0, colon).split("/");
    const k = /^\d+$/.test(kn[0] ?? "") ? Number(kn[0]) : null;
    const n = /^\d+$/.test(kn[1] ?? "") ? Number(kn[1]) : null;
    if (kn.length !== 2 || k === null || n === null) throw new PlanError("malformed share code");
    if (k < 1 || k > n || n > 64 || (total !== null && total !== n)) throw new PlanError("inconsistent share parts");
    total = n;
    parts.set(k, rest.slice(colon + 1));
  }
  if (total === null || parts.size !== total) {
    const missing = Array.from({ length: total ?? 0 }, (_, i) => i + 1).filter((i) => !parts.has(i));
    throw new PlanError(`incomplete share: missing part(s) [${missing.join(", ")}]`);
  }
  const comp = b45decode(Array.from({ length: total }, (_, i) => parts.get(i + 1)!).join(""));
  const json = inflateCapped(comp, MAX_JSON);
  let payload: unknown;
  try { payload = safeParse(new TextDecoder("utf-8", { fatal: true }).decode(json)); } catch { throw new PlanError("corrupt share data"); }
  const p = payload && typeof payload === "object" && !Array.isArray(payload) ? (payload as Doc) : null;
  const version = p && isInt(p.v) ? p.v : null;
  if (!p || (version !== 1 && version !== 2)) throw new PlanError("unsupported share version");
  if (version === 1) {
    if (!Array.isArray(p.ch)) throw new PlanError("unsupported share version");
    if (p.ch.length < 1 || p.ch.length > MAX_CH) throw new PlanError("share must contain 1..64 channels");
    return p;
  }
  const extra = Object.keys(p).filter((k) => !["v", "ch", "tg", "ct", "zn"].includes(k)).sort();
  if (extra.length) throw new PlanError(`share contains unsupported part(s): [${extra.join(", ")}]`);
  for (const k of ["ch", "tg", "ct", "zn"]) if (has(p, k) && !Array.isArray(p[k])) throw new PlanError(`malformed share (${k} is not a list)`);
  if (!["ch", "tg", "ct", "zn"].some((k) => Array.isArray(p[k]) && p[k].length)) throw new PlanError("the share is empty");
  checkSizes(p);
  const nch = Array.isArray(p.ch) ? p.ch.length : 0;
  for (const z of Array.isArray(p.zn) ? p.zn : []) {
    const zm = z && typeof z === "object" && !Array.isArray(z) ? (z as Doc) : null;
    const members = zm?.members;
    if (!zm || Object.keys(zm).sort().join() !== "members,name" || typeof zm.name !== "string" || !Array.isArray(members) || members.length > 64 ||
      members.some((m: unknown) => !isInt(m) || m < 0 || m >= nch)) throw new PlanError("malformed zone in share");
  }
  return p;
}

export interface ImportReport { channels: number[]; talkGroupsAdded: number; talkGroupsExisting: number; zones: string[] }

const sameKeys = (o: Doc, keys: string[]) => Object.keys(o).sort().join() === [...keys].sort().join();

export function importAll(doc: Doc, payload: Doc): ImportReport {
  let added = 0, existing = 0;
  for (const x of Array.isArray(payload.tg) ? payload.tg : []) {
    const t = x && typeof x === "object" && !Array.isArray(x) ? (x as Doc) : null;
    if (!t || !sameKeys(t, ["name", "id", "type"]) || !isInt(t.id) || typeof t.name !== "string" || !["group", "private", "all"].includes(t.type))
      throw new PlanError("malformed talk group in share");
    const before = Array.isArray(doc.talk_groups) ? doc.talk_groups.length : 0;
    Ops.findOrAddTalkGroup(doc, t.name, t.id, t.type);
    if (arr(doc.talk_groups).length > before) added++; else existing++;
  }
  const newChannels = importChannels(doc, { ch: payload.ch ?? [] });
  const zones: string[] = [];
  for (const z of Array.isArray(payload.zn) ? payload.zn : []) {
    const zm = obj(z);
    const base = zm.name as string;
    let name = base, k = 1;
    while ((Array.isArray(doc.zones) ? (doc.zones as Doc[]) : []).some((q) => q.name === name)) {
      k++;
      name = base.slice(0, Math.max(0, 11 - String(k).length - 1)) + " " + k;
    }
    Ops.addZone(doc, name, arr(zm.members).map((m) => newChannels[asInt(m)!]));
    zones.push(name);
  }
  return { channels: newChannels, talkGroupsAdded: added, talkGroupsExisting: existing, zones };
}

/** Append the shared channels to `doc`. Returns the new channel numbers. */
export function importChannels(doc: Doc, payload: Doc, zone: unknown = null): number[] {
  const added: number[] = [];
  const allowed = new Set([...CH_ALLOWED, "tx_contact", "rx_group"]);
  for (const x of arr(payload.ch)) {
    if (!x || typeof x !== "object" || Array.isArray(x)) throw new PlanError("malformed channel in share");
    const c0 = x as Doc;
    const bad = Object.keys(c0).filter((k) => !allowed.has(k) || STRIP.has(k)).sort();
    if (bad.length) throw new PlanError(`share contains unsupported field(s): [${bad.join(", ")}]`);
    const c: Doc = { ...c0 };
    const tg = c.tx_contact; delete c.tx_contact;
    const rg = c.rx_group; delete c.rx_group;
    if (arr(doc.channels).length >= 4000) throw new PlanError("channel table is full");
    if (tg !== undefined && tg !== null) {
      const t = tg && typeof tg === "object" && !Array.isArray(tg) ? (tg as Doc) : null;
      if (!t || !sameKeys(t, ["name", "id", "type"]) || !isInt(t.id) || typeof t.name !== "string" || typeof t.type !== "string") throw new PlanError("malformed talk group in share");
      c.tx_contact = Ops.findOrAddTalkGroup(doc, t.name, t.id, t.type);
    }
    if (rg !== undefined && rg !== null) {
      const r = rg && typeof rg === "object" && !Array.isArray(rg) ? (rg as Doc) : null;
      if (!r || !sameKeys(r, ["name", "ids"]) || !Array.isArray(r.ids)) throw new PlanError("malformed rx group in share");
      c.rx_group = Ops.findOrAddRxGroup(doc, typeof r.name === "string" ? r.name : "RXG", r.ids);
    }
    const mode = has(c, "mode") ? c.mode : "analog";
    const ch = Ops.defaultsFor(mode === "digital" || mode === "fixed_digital");
    Object.assign(ch, c);
    if (Array.isArray(doc.radio_ids) && doc.radio_ids.length && !has(ch, "radio_id_index")) ch.radio_id_index = 0;
    arr(doc.channels).push(ch);
    Ops.renumber(doc);
    added.push(arr(doc.channels).length);
  }
  if (zone !== null && zone !== undefined) Ops.zoneAddChannels(doc, zone, added);
  return added;
}
