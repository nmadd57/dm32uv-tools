import { MAX_CHANNELS, MAX_ZONES } from "./codeplug";
import { defuse, parseCsv, undefuse } from "./contacts";
import * as Ops from "./ops";
import { Doc, PlanError, arr, asInt } from "./util";

/**
 * Channel and zone lists as CSV, using the vendor programming software's column names and wording. A port of
 * dm32/csvlists.py: the exact export text and every import result are pinned by the shared golden vectors.
 * Works on the exported document only. Import is all or nothing: the first bad row stops it with its row number.
 */
type Col = { header: string; key: string; kind: string };
const C = (header: string, key: string, kind: string): Col => ({ header, key, kind });

const CHANNEL_COLUMNS: Col[] = [
  C("No.", "number", "skip"), C("Channel Name", "name", "s"), C("Channel Type", "mode", "mode"),
  C("RX Frequency[MHz]", "rx", "f"), C("TX Frequency[MHz]", "tx", "f"), C("Power", "power", "power"),
  C("Band Width", "bandwidth", "bandwidth"), C("Scan List", "scan_list", "sl"), C("Emergency System", "emergency_system", "i"),
  C("Squelch Level", "squelch", "i"), C("APRS Report Type", "aprs_report", "aprs"), C("Forbid TX", "forbid_tx", "b"),
  C("APRS Receive", "aprs_rx", "b"), C("Forbid Talkaround", "forbid_talkaround", "b"), C("Auto Scan", "scan_add", "b"),
  C("Lone Work", "lone_worker", "b"), C("Emergency Indicator", "emergency_indicator", "b"), C("Emergency ACK", "emergency_ack", "b"),
  C("TX Contact", "tx_contact", "tg"), C("RX Group List", "rx_group", "rg"), C("Color Code", "color_code", "i"),
  C("Time Slot", "timeslot", "slot"), C("Encryption", "encryption", "b"), C("Encryption ID", "encryption_key", "i"),
  C("Direct Dual Mode", "tdma_direct", "b"), C("Private Confirm", "private_confirm", "b"), C("Short Data Confirm", "short_data_confirm", "b"),
  C("DMR ID", "radio_id_index", "i"), C("CTC/DCS Decode", "rx_tone", "t"), C("CTC/DCS Encode", "tx_tone", "t"),
  C("Scramble", "scramble", "b"), C("RX Squelch Mode", "rx_squelch_mode", "sqm"), C("Signaling Type", "signaling", "sig"),
  C("PTT ID", "ptt_id_type", "pttid"), C("VOX Function", "vox", "b"), C("PTT ID Display", "ptt_id_display", "b"),
];

const CHOICES: Record<string, [string, string][]> = {
  mode: [["analog", "Analog"], ["digital", "Digital"], ["fixed_analog", "Fixed Analog"], ["fixed_digital", "Fixed Digital"]],
  power: [["low", "Low"], ["mid", "Middle"], ["high", "High"]],
  bandwidth: [["12.5k", "12.5KHz"], ["25k", "25KHz"]],
  aprs: [["off", "Off"], ["digital", "Digital"], ["analog", "Analog"]],
  slot: [["TS1", "Slot 1"], ["TS2", "Slot 2"]],
  sqm: [["carrier/ctc", "Carrier/CTC"], ["optional", "Optional Signaling"], ["ctc&optional", "CTC & Optional Signaling"], ["ctc|optional", "CTC | Optional Signaling"]],
  sig: [["none", "None"], ["dtmf", "DTMF"], ["two_tone", "Two Tone"], ["five_tone", "Five Tone"], ["mdc1200", "BDC1200"]],
  pttid: [["off", "OFF"], ["bot", "BOT"], ["eot", "EOT"], ["both", "BOTH"]],
};
const EXTRA: Record<string, Record<string, string>> = {
  sig: { mdc1200: "mdc1200", "mdc-1200": "mdc1200", "bdc-1200": "mdc1200" },
  power: { medium: "mid" },
  slot: { ts1: "TS1", ts2: "TS2", "1": "TS1", "2": "TS2" },
};
const TRUE = new Set(["on", "yes", "true", "1"]), FALSE = new Set(["off", "no", "false", "0"]);
const FAMILY: Record<string, string> = { analog: "analog", fixed_analog: "analog", digital: "digital", fixed_digital: "digital" };
const FLOAT_RE = /^[+-]?(\d+\.?\d*|\.\d+)([eE][+-]?\d+)?$/, INT_RE = /^[+-]?\d+$/;

const norm = (h: string) => h.trim().toLowerCase().split(/\s+/).filter(Boolean).join(" ");
const fmtFreq = (v: unknown) => (v === null || v === undefined ? "" : (v as number).toFixed(5));
const q = (s: string) => (/[,"\n\r]/.test(s) ? '"' + s.replace(/"/g, '""') + '"' : s);
const list = (doc: Doc, key: string): Doc[] => (Array.isArray(doc[key]) ? (doc[key] as Doc[]) : []);
const deepCopy = (d: Doc): Doc => JSON.parse(JSON.stringify(d));
const truthy = (v: unknown) => (typeof v === "number" ? v !== 0 : typeof v === "string" ? v !== "" : !!v);
const nameOf = (items: Doc[], idx: unknown) => (asInt(idx) === null ? undefined : items.find((x) => asInt(x.index) === asInt(idx))?.name as string | undefined);

function lookup(table: string, label: string): string | undefined {
  const t = norm(label);
  for (const [v, lab] of CHOICES[table]) if (t === norm(lab) || t === norm(v)) return v;
  return EXTRA[table]?.[t];
}

// ------------------------------------------------------------------ channels: export
export function channelsToCsv(doc: Doc): string {
  const scans = list(doc, "scan_lists"), tgs = list(doc, "talk_groups"), rxgs = list(doc, "rx_groups");
  let out = CHANNEL_COLUMNS.map((c) => q(c.header)).join(",") + "\n";
  for (const c of list(doc, "channels")) {
    out += CHANNEL_COLUMNS.map((col) => {
      const v = c[col.key];
      let cell: string;
      if (col.kind === "skip") cell = String(c.number);
      else if (!(col.key in c)) cell = "";
      else if (col.kind === "s") cell = v as string;
      else if (col.kind === "f") cell = fmtFreq(v);
      else if (col.kind === "i") cell = v === null || v === undefined ? "" : String(v);
      else if (col.kind === "b") cell = truthy(v) ? "On" : "Off";
      else if (col.kind === "t") cell = v === null || v === undefined ? "None" : String(v);
      else if (col.kind === "sl") cell = !truthy(v) ? "None" : nameOf(scans, v) ?? String(v);
      else if (col.kind === "tg") cell = !truthy(v) ? "None" : typeof v === "string" ? v : nameOf(tgs, v) ?? String(v);
      else if (col.kind === "rg") cell = !truthy(v) ? "None" : typeof v === "string" ? v : nameOf(rxgs, v) ?? String(v);
      else cell = CHOICES[col.kind].find(([d]) => d === v)?.[1] ?? String(v);
      return q(defuse(cell));
    }).join(",") + "\n";
  }
  return out;
}

// ------------------------------------------------------------------ channels: import
function parseCell(kind: string, text: string, doc: Doc, what: string): unknown {
  const t = text.trim();
  if (kind === "s") return t;
  if (kind === "f") { if (!FLOAT_RE.test(t)) throw new PlanError(`${what}: '${t}' is not a frequency in MHz`); return Number(t); }
  if (kind === "i") { if (norm(t) === "none") return 0; if (!INT_RE.test(t)) throw new PlanError(`${what}: '${t}' is not a whole number`); return parseInt(t, 10); }
  if (kind === "b") { if (TRUE.has(norm(t))) return true; if (FALSE.has(norm(t))) return false; throw new PlanError(`${what}: '${t}' is not On or Off`); }
  if (kind === "t") return norm(t) === "none" ? null : t;
  if (kind === "sl" || kind === "tg" || kind === "rg") {
    if (norm(t) === "none") return 0;
    const [sect, label] = kind === "sl" ? ["scan_lists", "scan list"] : kind === "tg" ? ["talk_groups", "talk group"] : ["rx_groups", "receive group"];
    const hits = list(doc, sect).filter((x) => x.name === t);
    if (!hits.length) throw new PlanError(`${what}: no ${label} named '${t}'`);
    if (hits.length > 1) throw new PlanError(`${what}: more than one ${label} is named '${t}'`);
    return kind === "sl" ? hits[0].index : t;
  }
  const v = lookup(kind, t);
  if (v === undefined) throw new PlanError(`${what}: '${t}' is not one of ${CHOICES[kind].map(([, l]) => l).join(", ")}`);
  return v;
}

/** Merge a channel CSV into `doc` (rows matched on channel name). With replace the existing channels go first. */
export function channelsFromCsv(doc: Doc, text: string, replace = false): Doc {
  const rows = parseCsv(text.replace(/^\uFEFF+/, ""));
  if (!rows.length) throw new PlanError("the CSV is empty");
  const cols = new Map<number, Col>(), ignored: string[] = [];
  const byHeader = new Map(CHANNEL_COLUMNS.map((c) => [norm(c.header), c]));
  rows[0].forEach((h, i) => {
    const c = byHeader.get(norm(h));
    if (c && c.kind !== "skip") cols.set(i, c); else if (h.trim() && norm(h) !== "no.") ignored.push(h.trim());
  });
  if (![...cols.values()].some((c) => c.key === "name")) throw new PlanError("the CSV needs a header row with a 'Channel Name' column");
  const work = deepCopy(doc);
  if (replace && list(work, "channels").length) Ops.removeChannels(work, list(work, "channels").map((c) => c.number as number));
  let added = 0, updated = 0, unchanged = 0;
  rows.slice(1).forEach((row, n) => {
    const ln = n + 2;
    if (!row.some((x) => x.trim())) return;
    const given: Doc = {};
    for (const [i, col] of cols) {
      const cell = i < row.length ? undefuse(row[i].trim()) : "";
      if (cell !== "") given[col.key] = parseCell(col.kind, cell, work, `row ${ln}, '${col.header}'`);
    }
    const name = given.name as string | undefined;
    if (!name) throw new PlanError(`row ${ln}: the channel name is empty`);
    const chans = list(work, "channels");
    const hits = chans.filter((c) => c.name === name);
    if (hits.length > 1) throw new PlanError(`row ${ln}: more than one channel is named '${name}'; rename them first`);
    if (hits.length) {
      const ch = hits[0];
      if (FAMILY[(given.mode ?? ch.mode) as string] !== FAMILY[ch.mode as string])
        throw new PlanError(`row ${ln}: '${name}' is ${ch.mode}; changing a channel between analog and digital is not supported (remove it first)`);
      const before = JSON.stringify(ch);
      Object.assign(ch, given);
      if (JSON.stringify(ch) === before) unchanged++; else updated++;
      return;
    }
    if (!("rx" in given)) throw new PlanError(`row ${ln}: a new channel needs an RX Frequency`);
    if (chans.length >= MAX_CHANNELS) throw new PlanError(`row ${ln}: the channel table is full (${MAX_CHANNELS})`);
    const mode = (given.mode as string | undefined) ?? "analog";
    const ch: Doc = { ...Ops.defaultsFor(FAMILY[mode] === "digital"), ...given };
    if (!("tx" in ch)) ch.tx = ch.rx;
    if (FAMILY[mode] === "digital") { if (!("tx_contact" in ch)) ch.tx_contact = 0; if (!("rx_group" in ch)) ch.rx_group = 0; }
    if (list(work, "radio_ids").length && !("radio_id_index" in ch)) ch.radio_id_index = 0;
    arr(work.channels).push(ch);
    Ops.renumber(work);
    added++;
  });
  for (const k of Object.keys(doc)) delete doc[k];
  Object.assign(doc, work);
  return { added, updated, unchanged, ignored_columns: ignored };
}

// ------------------------------------------------------------------ zones
export function zonesToCsv(doc: Doc): string {
  const names = list(doc, "channels").map((c) => c.name as string);
  let out = "No.,Zone Name,Channel Members\n";
  for (const z of list(doc, "zones")) {
    const m = (Array.isArray(z.channels) ? (z.channels as number[]) : []).map((n) => {
      const nm = names[n - 1];
      return nm === undefined || names.filter((x) => x === nm).length !== 1 || nm.includes("|") ? `#${n}` : nm;
    }).join("|");
    out += [String(z.number), defuse(z.name as string), defuse(m)].map(q).join(",") + "\n";
  }
  return out;
}

function member(token: string, chans: Doc[], ln: number): number {
  const t = token.trim();
  const hits = chans.filter((c) => c.name === t).map((c) => c.number as number);
  if (hits.length === 1) return hits[0];
  if (hits.length > 1) throw new PlanError(`row ${ln}: more than one channel is named '${t}'; use #number instead`);
  const digits = t.startsWith("#") ? t.slice(1) : t;
  if (/^\d+$/.test(digits) && Number(digits) >= 1 && Number(digits) <= chans.length) return Number(digits);
  throw new PlanError(`row ${ln}: no channel '${t}'`);
}

export function zonesFromCsv(doc: Doc, text: string, replace = false): Doc {
  const rows = parseCsv(text.replace(/^\uFEFF+/, ""));
  if (!rows.length) throw new PlanError("the CSV is empty");
  const low = rows[0].map(norm);
  const ni = low.indexOf("zone name");
  if (ni < 0) throw new PlanError("the CSV needs a header row with a 'Zone Name' column");
  const mi = low.indexOf("channel members") >= 0 ? low.indexOf("channel members") : null;
  const work = deepCopy(doc);
  if (replace) work.zones = [];
  let added = 0, updated = 0, unchanged = 0;
  rows.slice(1).forEach((row, n) => {
    const ln = n + 2;
    if (!row.some((x) => x.trim())) return;
    const name = ni < row.length ? undefuse(row[ni].trim()) : "";
    if (!name) throw new PlanError(`row ${ln}: the zone name is empty`);
    let members: number[] | null = null;
    if (mi !== null) {
      const cell = mi < row.length ? undefuse(row[mi].trim()) : "";
      members = [];
      for (const tok of cell ? cell.split("|") : []) {
        const num = member(tok, list(work, "channels"), ln);
        if (!members.includes(num)) members.push(num);
      }
    }
    const hits = list(work, "zones").filter((z) => z.name === name);
    if (hits.length > 1) throw new PlanError(`row ${ln}: more than one zone is named '${name}'`);
    if (hits.length) {
      const cur = (hits[0].channels as number[]) ?? [];
      if (members === null || JSON.stringify(members) === JSON.stringify(cur)) unchanged++; else { hits[0].channels = members; updated++; }
    } else {
      if (list(work, "zones").length >= MAX_ZONES) throw new PlanError(`row ${ln}: the zone table is full (${MAX_ZONES})`);
      Ops.addZone(work, name, members ?? []);
      added++;
    }
  });
  for (const k of Object.keys(doc)) delete doc[k];
  Object.assign(doc, work);
  return { added, updated, unchanged };
}
