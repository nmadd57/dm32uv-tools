import { MAX_CHANNELS, MAX_ZONES } from "./codeplug";
import { Doc, PlanError, arr, asInt, isInt, obj, same } from "./util";

/**
 * High-level operations on the exported document (what a UI calls). They keep cross references
 * consistent and never touch bytes: the result is a document that Codeplug.apply validates and patches.
 */
const analogDefaults = (): Doc => ({
  mode: "analog", forbid_tx: false, power: "high", lone_worker: false, bandwidth: "25k", scan_add: false, scan_list: 0,
  forbid_talkaround: false, aprs_rx: false, squelch: 3, rx_squelch_mode: "carrier/ctc", ptt_id_type: "off", ptt_id: 0,
  vox: false, scramble: false, compander: false, talkback: false, ptt_id_display: false, rx_tone: null, tx_tone: null,
});
const digitalDefaults = (): Doc => ({
  mode: "digital", forbid_tx: false, power: "high", lone_worker: false, bandwidth: "12.5k", scan_add: false, scan_list: 0,
  forbid_talkaround: false, aprs_rx: false, squelch: 3, rx_squelch_mode: "carrier/ctc", ptt_id_type: "off", color_code: 1,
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
