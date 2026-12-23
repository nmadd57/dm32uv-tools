import { MAX_CHANNELS, MAX_ZONES, RC_MAX, RZ_MAX } from "./codeplug";
import { Doc, PlanError, arr, asInt, isInt, obj, same } from "./util";

/**
 * High-level operations on the exported document (what a UI calls). They keep cross references
 * consistent and never touch bytes: the result is a document that Codeplug.apply validates and patches.
 */
const analogDefaults = (): Doc => ({
  mode: "analog", forbid_tx: false, power: "high", lone_worker: false, bandwidth: "25k", scan_add: false, scan_list: 0,
  forbid_talkaround: false, aprs_rx: false, emergency_indicator: false, emergency_ack: false, emergency_system: 0, squelch: 3, rx_squelch_mode: "carrier/ctc", ptt_id_type: "off", ptt_id: 0,
  vox: false, scramble: false, compander: false, talkback: false, ptt_id_display: false, rx_tone: null, tx_tone: null,
});
const digitalDefaults = (): Doc => ({
  mode: "digital", forbid_tx: false, power: "high", lone_worker: false, bandwidth: "12.5k", scan_add: false, scan_list: 0,
  forbid_talkaround: false, aprs_rx: false, emergency_indicator: false, emergency_ack: false, emergency_system: 0, aprs_report_channel: 0, squelch: 3, rx_squelch_mode: "carrier/ctc", ptt_id_type: "off", color_code: 1,
  timeslot: "TS1", encryption: false, short_data_confirm: false, tdma_direct: false, private_confirm: false, rx_group: 0,
  rx_tone: null, tx_tone: null,
});
export const defaultsFor = (digital: boolean) => (digital ? digitalDefaults() : analogDefaults());

const section = (doc: Doc, name: string): unknown[] => {
  if (doc[name] === undefined || doc[name] === null) doc[name] = [];
  return arr(doc[name]);
};
const channels = (doc: Doc) => arr(doc.channels);
const nonNull = (m: Doc) => Object.fromEntries(Object.entries(m).filter(([, v]) => v !== null && v !== undefined));

export function renumber(doc: Doc) {
  channels(doc).forEach((c, i) => { obj(c).number = i + 1; });
  if (Array.isArray(doc.zones)) doc.zones.forEach((z, i) => { obj(z).number = i + 1; });
}

/** Resolve a reference (name or number) against doc[section] -> index. */
export function refIndex(doc: Doc, sec: string, v: unknown, what: string): number {
  const i = asInt(v);
  if (i !== null) return i;
  const hits = (Array.isArray(doc[sec]) ? (doc[sec] as Doc[]) : []).filter((x) => x.name === v).map((x) => x.index as number);
  if (hits.length !== 1) throw new PlanError(`${what} '${v}': ${hits.length === 0 ? "no such name" : "ambiguous, use the number"}`);
  return hits[0];
}

function freeIndex(items: unknown[], limit: number, what: string): number {
  const used = new Set(items.map((x) => asInt(obj(x).index)).filter((x): x is number => x !== null));
  for (let i = 1; i <= limit; i++) if (!used.has(i)) return i;
  throw new PlanError(`no free ${what} slot`);
}

// ------------------------------------------------------------------ channels
/** Append an analog channel (digital ones: use addDmrChannel). Returns its number. */
export function addChannel(doc: Doc, name: string, rx: unknown, tx: unknown = null, fields: Doc = {}): number {
  if (channels(doc).length >= MAX_CHANNELS) throw new PlanError("channel table is full");
  const f = { ...fields };
  if (!("mode" in f)) f.mode = "analog";
  if (f.mode === "digital" || f.mode === "fixed_digital") throw new PlanError("use add_dmr_channel for digital channels");
  const ch = analogDefaults();
  Object.assign(ch, nonNull(f));
  ch.name = name; ch.rx = rx; ch.tx = tx ?? rx;
  if (Array.isArray(doc.radio_ids) && doc.radio_ids.length && !("radio_id_index" in ch)) ch.radio_id_index = 0;
  channels(doc).push(ch);
  renumber(doc);
  return channels(doc).length;
}

/** Remove channels and renumber; zones and scan lists drop them and follow the renumbering. Returns removed names. */
/** Remove digital emergency systems (1-based) and keep the channels that use them right: a channel on a removed system goes to none,
 *  and a channel on a later system follows its system up. Returns the removed names. */
function encKeys(doc: Doc): Doc[] {
  const d = doc.encryption_keys as Doc | undefined;
  if (!d || Object.keys(d).length === 0) throw new PlanError("this image has no key block (0x10)");
  return d.keys as Doc[];
}

/** Append a key slot (up to 8). `key` is hex digits and is required for every type but none; it stays write-only. */
export function addEncryptionKey(doc: Doc, name: string, type: string, key?: string | null) {
  const keys = encKeys(doc);
  if (keys.length >= 8) throw new PlanError("all 8 key slots are in use");
  const e: Doc = { name, type };
  if (key !== undefined && key !== null) e.key = key;
  keys.push(e);
}

/** Replace the key of slot `number` (1-based); the type stays as it is. */
export function setEncryptionKey(doc: Doc, number: number, key: string) {
  const keys = encKeys(doc);
  if (!(number >= 1 && number <= keys.length) || keys[number - 1].slot === "unused") throw new PlanError(`no encryption key in slot ${number}`);
  keys[number - 1].key = key;
}

/** Remove key slots (1-based). Later keys move up and keep their key bytes (each carries a `from` pointer, never the key itself). A channel that
 *  used a removed key stops encrypting (key none, encryption off); a channel on a later key follows its key up. Returns the removed names. */
export function removeEncryptionKeys(doc: Doc, numbers: number[]): string[] {
  const keys = encKeys(doc);
  const gone = Array.from(new Set(numbers)).sort((a, b) => a - b);
  const bad = gone.filter((x) => !(x >= 1 && x <= keys.length) || keys[x - 1].slot === "unused");
  if (bad.length) throw new PlanError(`no such encryption key slot(s): ${JSON.stringify(bad)}`);
  const newnum = new Map<number, number>(); let k = 0;
  for (let old = 1; old <= keys.length; old++) if (!gone.includes(old)) { k++; newnum.set(old, k); }
  const kept: Doc[] = [];
  for (let old = 1; old <= keys.length; old++) {
    if (gone.includes(old)) continue;
    const e: Doc = { ...keys[old - 1] };
    if (e.slot !== "unused" && !Object.prototype.hasOwnProperty.call(e, "from")) e.from = old;
    kept.push(e);
  }
  while (kept.length && kept[kept.length - 1].slot === "unused") kept.pop();
  const removed = gone.map((x) => keys[x - 1].name as string);
  (doc.encryption_keys as Doc).keys = kept;
  for (const c of ((doc.channels as Doc[] | undefined) ?? [])) {
    const v = c.encryption_key;
    if (typeof v === "number" && Number.isInteger(v) && v) {
      if (gone.includes(v) || !newnum.has(v)) { c.encryption_key = 0; if (Object.prototype.hasOwnProperty.call(c, "encryption")) c.encryption = false; }
      else c.encryption_key = newnum.get(v)!;
    }
  }
  return removed;
}

export function removeEmergencySystems(doc: Doc, numbers: number[]): string[] {
  const dd = doc.digital_emergency as Doc | undefined;
  if (!dd || !Object.keys(dd).length) throw new PlanError("this image has no emergency block (0x10)");
  const systems = dd.systems as Doc[];
  const gone = Array.from(new Set(numbers)).sort((a, b) => a - b);
  const bad = gone.filter((x) => !(x >= 1 && x <= systems.length));
  if (bad.length) throw new PlanError(`no such emergency system(s): [${bad.join(", ")}]`);
  const newnum = new Map<number, number>(); let k = 0;
  for (let old = 1; old <= systems.length; old++) if (!gone.includes(old)) newnum.set(old, ++k);
  const removed = gone.map((x) => systems[x - 1].name as string);
  dd.systems = systems.filter((_, i) => !gone.includes(i + 1));
  for (const c of Array.isArray(doc.channels) ? (doc.channels as Doc[]) : []) {
    const v = c.emergency_system;
    if (typeof v === "number" && Number.isInteger(v) && v !== 0) c.emergency_system = newnum.get(v) ?? 0;
  }
  return removed;
}

export function removeChannels(doc: Doc, numbers: number[]): string[] {
  const nums = [...new Set(numbers)].sort((a, b) => a - b);
  const n = channels(doc).length;
  const bad = nums.filter((x) => x < 1 || x > n);
  if (bad.length) throw new PlanError(`no such channel(s): ${JSON.stringify(bad)}`);
  const gone = new Set(nums);
  const newnum = new Map<number, number>();
  let k = 0;
  for (let old = 1; old <= n; old++) if (!gone.has(old)) newnum.set(old, ++k);
  const removed = channels(doc).map((x) => obj(x)).filter((c) => gone.has(c.number)).map((c) => c.name as string);
  doc.channels = channels(doc).filter((c) => !gone.has(obj(c).number as number));
  for (const sec of ["zones", "scan_lists"]) {
    for (const item of Array.isArray(doc[sec]) ? (doc[sec] as Doc[]) : []) {
      item.channels = (Array.isArray(item.channels) ? item.channels : []).map((c: number) => newnum.get(c)).filter((c: number | undefined) => c !== undefined);
    }
  }
  const ap = doc.aprs as Doc | undefined;                        // APRS report channels: a removed channel becomes "current channel" (0)
  if (ap && Array.isArray(ap.report_channels)) ap.report_channels = (ap.report_channels as number[]).map((c) => (c ? (newnum.get(c) ?? 0) : 0));
  const de = doc.digital_emergency as Doc | undefined;           // emergency revert channels: a removed channel becomes "none" (0)
  if (de && Array.isArray(de.systems)) for (const e of de.systems as Doc[]) if (typeof e.revert_channel === "number" && e.revert_channel) e.revert_channel = newnum.get(e.revert_channel) ?? 0;
  renumber(doc);
  return removed;
}

// ------------------------------------------------------------------ talk groups / rx groups
export function findOrAddTalkGroup(doc: Doc, name: string, dmrId: number, callType = "group"): number {
  const tgs = section(doc, "talk_groups");
  for (const t of tgs.map((x) => obj(x))) if (same(t.id, dmrId) && t.type === callType) return t.index as number;
  const idx = freeIndex(tgs, 169, "talk group");
  tgs.push({ index: idx, name, id: dmrId, type: callType });
  tgs.sort((a, b) => (obj(a).index as number) - (obj(b).index as number));
  return idx;
}

/** Remove a talk group; channels using it must be reassigned (or the call is refused). Returns number reassigned. */
export function removeTalkGroup(doc: Doc, ref: unknown, reassign: unknown = null): number {
  const idx = refIndex(doc, "talk_groups", ref, "talk group");
  const users = channels(doc).map((x) => obj(x)).filter((c) => {
    const tc = c.tx_contact;
    return !(tc === null || tc === undefined || (isInt(tc) && tc === 0)) && refIndex(doc, "talk_groups", tc, "tx_contact") === idx;
  });
  if (users.length && reassign === null) throw new PlanError(`talk group ${idx} is used by channel(s) ${JSON.stringify(users.map((c) => c.number))}; pass a replacement or remove them first`);
  for (const c of users) c.tx_contact = reassign ?? 0;
  doc.talk_groups = arr(doc.talk_groups).filter((t) => obj(t).index !== idx);
  return users.length;
}

export function findOrAddRxGroup(doc: Doc, name: string, ids: unknown[]): number {
  const groups = section(doc, "rx_groups");
  for (const g of groups.map((x) => obj(x))) if (same(g.ids, ids)) return g.index as number;
  const idx = freeIndex(groups, 32, "rx group");
  groups.push({ index: idx, name: name.slice(0, 11), ids: [...ids] });
  groups.sort((a, b) => (obj(a).index as number) - (obj(b).index as number));
  return idx;
}

// ------------------------------------------------------------------ DMR channel
export interface DmrOpts {
  colorCode?: number; timeslot?: string; tgName?: string | null; tgId?: number | null; tgType?: string; tg?: unknown; rxGroup?: unknown; fields?: Doc;
}
/**
 * Add a digital channel. The transmit talk group is either an existing one (`tg`: name or number) or
 * (tgName, tgId[, tgType]) which is created if no talk group has that ID/type yet. `rxGroup` is an
 * existing group (name/number) or a list of DMR IDs (a group is found or created).
 */
export function addDmrChannel(doc: Doc, name: string, rx: unknown, tx: unknown = null, o: DmrOpts = {}): number {
  if (channels(doc).length >= MAX_CHANNELS) throw new PlanError("channel table is full");
  const tgType = o.tgType ?? "group";
  let tgIdx = 0;
  if (o.tg !== undefined && o.tg !== null) tgIdx = refIndex(doc, "talk_groups", o.tg, "talk group");
  else if (o.tgId !== undefined && o.tgId !== null) tgIdx = findOrAddTalkGroup(doc, o.tgName ?? `TG ${o.tgId}`, o.tgId, tgType);
  let rxg = 0;
  if (o.rxGroup !== undefined && o.rxGroup !== null) {
    rxg = Array.isArray(o.rxGroup) ? findOrAddRxGroup(doc, `RXG ${name}`.slice(0, 11), o.rxGroup) : refIndex(doc, "rx_groups", o.rxGroup, "rx group");
  }
  const ch = digitalDefaults();
  Object.assign(ch, nonNull(o.fields ?? {}));
  ch.name = name; ch.rx = rx; ch.tx = tx ?? rx; ch.color_code = o.colorCode ?? 1; ch.timeslot = o.timeslot ?? "TS1";
  ch.rx_group = rxg; ch.tx_contact = tgIdx;
  if (Array.isArray(doc.radio_ids) && doc.radio_ids.length && !("radio_id_index" in ch)) ch.radio_id_index = 0;
  channels(doc).push(ch);
  renumber(doc);
  return channels(doc).length;
}

// ------------------------------------------------------------------ roaming zones and channels
function roam(doc: Doc): Doc {
  if (!doc.roaming) doc.roaming = { auto_roaming: false, timer: 1, zone: 1, channels: [], zones: [] };
  return doc.roaming;
}

/** Append a roaming channel; returns its number. */
export function addRoamingChannel(doc: Doc, name: string, rx: unknown, tx: unknown = null, colorCode: unknown = 0, slot: unknown = 1): number {
  const chans = roam(doc).channels as Doc[];
  if (chans.length >= RC_MAX) throw new PlanError(`all ${RC_MAX} roaming channel slots are used`);
  const n = chans.length + 1;
  chans.push({ index: n, name, rx, tx: tx ?? rx, color_code: colorCode, slot });
  return n;
}

function renumberPlan(items: Doc[], numbers: unknown[], what: string): [Set<number>, Map<number, number>] {
  const n = items.length;
  const bad = numbers.filter((x) => !isInt(x) || x < 1 || x > n);
  if (bad.length) throw new PlanError(`no such roaming ${what}(s): ${JSON.stringify(bad)}`);
  const gone = new Set(numbers as number[]);
  const newnum = new Map<number, number>();
  let k = 0;
  for (let old = 1; old <= n; old++) if (!gone.has(old)) newnum.set(old, ++k);
  return [gone, newnum];
}

/** Remove roaming channels and renumber; zones drop them and follow the renumbering. */
export function removeRoamingChannels(doc: Doc, numbers: unknown[]): string[] {
  const r = roam(doc);
  const chans = r.channels as Doc[];
  const [gone, newnum] = renumberPlan(chans, numbers, "channel");
  const removed = chans.filter((c) => gone.has(c.index)).map((c) => c.name as string);
  r.channels = chans.filter((c) => !gone.has(c.index)).map((c) => ({ ...c, index: newnum.get(c.index) }));
  for (const z of r.zones as Doc[]) z.channels = (z.channels as number[]).filter((c) => newnum.has(c)).map((c) => newnum.get(c));
  return removed;
}

/** Append a roaming zone with the given member channel numbers; returns its number. */
export function addRoamingZone(doc: Doc, name: string, channels: unknown[] = []): number {
  const zones = roam(doc).zones as Doc[];
  if (zones.length >= RZ_MAX) throw new PlanError(`all ${RZ_MAX} roaming zone slots are used`);
  const n = zones.length + 1;
  zones.push({ index: n, name, channels: [...channels] });
  return n;
}

/** Remove roaming zones and renumber. The selected zone follows its zone; if it was removed, zone 1 is selected. */
export function removeRoamingZones(doc: Doc, numbers: unknown[]): string[] {
  const r = roam(doc);
  const zones = r.zones as Doc[];
  const [gone, newnum] = renumberPlan(zones, numbers, "zone");
  const removed = zones.filter((z) => gone.has(z.index)).map((z) => z.name as string);
  r.zones = zones.filter((z) => !gone.has(z.index)).map((z) => ({ ...z, index: newnum.get(z.index) }));
  r.zone = newnum.get(r.zone) ?? 1;
  return removed;
}

// ------------------------------------------------------------------ quick text messages
export const MAX_QUICK = 20;

export function addQuickMessage(doc: Doc, text: string): number {
  const msgs = section(doc, "quick_messages");
  if (msgs.length >= MAX_QUICK) throw new PlanError(`all ${MAX_QUICK} quick message slots are used`);
  msgs.push({ index: msgs.length + 1, text });
  return msgs.length;
}

/** Remove a message; later ones move up so the slots stay contiguous. */
export function removeQuickMessage(doc: Doc, slot: number) {
  const msgs = Array.isArray(doc.quick_messages) ? (doc.quick_messages as Doc[]) : [];
  const keep = msgs.filter((m) => m.index !== slot);
  if (keep.length === msgs.length) throw new PlanError(`no quick message in slot ${slot}`);
  doc.quick_messages = keep.map((m, i) => ({ index: i + 1, text: m.text }));
}

// ------------------------------------------------------------------ transmit block
function setForbidTx(doc: Doc, numbers: unknown[] | null, value: boolean): number {
  const all = Array.isArray(doc.channels) ? (doc.channels as Doc[]) : [];
  let targets: Doc[];
  if (numbers === null) targets = all;
  else {
    const byNumber = new Map<number, Doc>(all.map((c) => [c.number as number, c]));
    const nums = [...new Set(numbers)];
    const bad = nums.filter((n) => !isInt(n) || !byNumber.has(n as number));
    if (bad.length) throw new PlanError(`no such channel(s): ${JSON.stringify(bad)}`);
    targets = nums.map((n) => byNumber.get(n as number)!);
  }
  let changed = 0;
  for (const c of targets) if (c.forbid_tx !== value) { c.forbid_tx = value; changed++; }
  return changed;
}

/**
 * Set the "forbid transmit" flag on channels (every channel when `numbers` is null). Frequencies are kept, so
 * allowTransmit puts a channel back exactly as it was. Unknown channel numbers are refused before anything changes.
 * Returns how many channels were changed.
 */
export const blockTransmit = (doc: Doc, numbers: unknown[] | null = null) => setForbidTx(doc, numbers, true);
/** Clear the "forbid transmit" flag (every channel when `numbers` is null): the manual allow after a global block. */
export const allowTransmit = (doc: Doc, numbers: unknown[] | null = null) => setForbidTx(doc, numbers, false);

// ------------------------------------------------------------------ zones
export function addZone(doc: Doc, name: string, chans: number[] = []): number {
  const zones = section(doc, "zones");
  if (zones.length >= MAX_ZONES) throw new PlanError("zone table is full");
  zones.push({ number: zones.length + 1, name, channels: [...chans] });
  return zones.length;
}

export function zoneBy(doc: Doc, ref: unknown): Doc {
  const zs = Array.isArray(doc.zones) ? (doc.zones as Doc[]) : [];
  const i = asInt(ref);
  if (i !== null) {
    if (i < 1 || i > zs.length) throw new PlanError(`no zone ${i}`);
    return zs[i - 1];
  }
  const hits = zs.filter((z) => z.name === ref);
  if (hits.length !== 1) throw new PlanError(`zone '${ref}': ${hits.length === 0 ? "no such zone" : "ambiguous"}`);
  return hits[0];
}

export function zoneAddChannels(doc: Doc, ref: unknown, chans: number[]) {
  const z = zoneBy(doc, ref);
  const list = arr(z.channels);
  for (const c of chans) {
    if (c < 1 || c > channels(doc).length) throw new PlanError(`no such channel ${c}`);
    if (!list.some((x) => asInt(x) === c)) list.push(c);
  }
  if (list.length > 64) throw new PlanError("a zone holds at most 64 channels");
}

export function removeZone(doc: Doc, ref: unknown) {
  const z = zoneBy(doc, ref);
  doc.zones = arr(doc.zones).filter((x) => x !== z);
  (doc.zones as Doc[]).forEach((zz, i) => { zz.number = i + 1; });
}

// ------------------------------------------------------------------ scan lists
export function addScanList(doc: Doc, name: string, chans: number[] = []): number {
  const sl = section(doc, "scan_lists");
  sl.push({ index: sl.length + 1, name, channels: [...chans] });
  return sl.length;
}
