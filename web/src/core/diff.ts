import { Contact } from "./contacts";
import { Doc, asInt, canonicalJson, isInt, same } from "./util";

export interface FieldChange { field: string; from: string; to: string }
export interface ItemChange { kind: "added" | "removed" | "changed"; label: string; fields: FieldChange[]; key: string }
export interface SectionDiff { key: string; title: string; items: ItemChange[] }
export interface DiffResult { sections: SectionDiff[] }

export const isEmpty = (d: DiffResult) => d.sections.every((s) => s.items.length === 0);
export const total = (d: DiffResult) => d.sections.reduce((n, s) => n + s.items.length, 0);
export function summary(d: DiffResult): string {
  if (isEmpty(d)) return "No differences.";
  return d.sections.filter((s) => s.items.length).map((s) => {
    const c = (k: string) => s.items.filter((i) => i.kind === k).length;
    return s.title.toLowerCase() + ": " + ([[c("added"), "added"], [c("removed"), "removed"], [c("changed"), "changed"]] as [number, string][]).filter(([n]) => n > 0).map(([n, w]) => `${n} ${w}`).join(", ");
  }).join(" · ");
}

function show(v: unknown): string {
  if (v === null || v === undefined) return "—";
  if (typeof v === "number") return Number.isInteger(v) ? String(v) : v.toFixed(6).replace(/0+$/, "").replace(/\.$/, "");
  if (typeof v === "boolean") return v ? "on" : "off";
  if (typeof v === "object") return canonicalJson(v);
  return String(v);
}

type Rec = Doc;
type Keyed = Map<string, Rec>;
const items = (doc: Doc, key: string): Rec[] => (Array.isArray(doc[key]) ? (doc[key] as Rec[]) : []);

/** How each section's items are identified when matching two documents. */
export const KEYS: Record<string, (r: Rec) => string> = {
  channels: (r) => String(r.name), talk_groups: (r) => `${r.id}/${r.type}`, zones: (r) => String(r.name),
  scan_lists: (r) => String(r.name), rx_groups: (r) => String(r.name), radio_ids: (r) => String(r.id),
  quick_messages: (r) => String(r.text),
};

export function keyed(list: Rec[], key: (r: Rec) => string): Keyed {
  const seen = new Map<string, number>();
  const m: Keyed = new Map();
  for (const it of list) {
    const k = key(it), n = (seen.get(k) ?? 0) + 1;
    seen.set(k, n);
    m.set(n === 1 ? k : `${k} #${n}`, it);
  }
  return m;
}
export const keyedSection = (doc: Doc, section: string): Keyed => keyed(items(doc, section), KEYS[section]);

function refLabel(doc: Doc, section: string, v: unknown): string {
  if (v === null || v === undefined || (isInt(v) && v === 0)) return "—";
  if (typeof v === "string") return v;
  const it = items(doc, section).find((x) => asInt(x.index) === asInt(v));
  if (!it) return `#${v}`;
  return section === "talk_groups" ? `${it.name} (${it.id})` : String(it.name);
}
const channelName = (doc: Doc, n: unknown) => { const c = items(doc, "channels")[(asInt(n) ?? 0) - 1]; return c ? String(c.name) : `#${n}`; };

function listDiff(left: string[], right: string[]): [string[], string[]] {
  const l = [...left], r = [...right];
  for (const x of right) { const i = l.indexOf(x); if (i >= 0) l.splice(i, 1); }
  for (const x of left) { const i = r.indexOf(x); if (i >= 0) r.splice(i, 1); }
  return [l, r];
}

type Norm = (k: string, v: unknown) => unknown;
const id: Norm = (_k, v) => v;

function fields(l: Rec, r: Rec, ln: Norm, rn: Norm, skip: string[] = []): FieldChange[] {
  const out: FieldChange[] = [];
  for (const k of new Set([...Object.keys(l), ...Object.keys(r)])) {
    if (skip.includes(k)) continue;
    const a = ln(k, l[k]), b = rn(k, r[k]);
    if (!same(a, b)) out.push({ field: k, from: show(a), to: show(b) });
  }
  return out;
}

function compare(title: string, key: string, l: Keyed, r: Keyed, label: (k: string, v: Rec) => string, change: (a: Rec, b: Rec) => FieldChange[]): SectionDiff {
  const out: ItemChange[] = [];
  for (const [k, a] of l) {
    const b = r.get(k);
    if (!b) out.push({ kind: "removed", label: label(k, a), fields: [], key: k });
    else { const ch = change(a, b); if (ch.length) out.push({ kind: "changed", label: label(k, b), fields: ch, key: k }); }
  }
  for (const [k, b] of r) if (!l.has(k)) out.push({ kind: "added", label: label(k, b), fields: [], key: k });
  return { key, title, items: out };
}

export function docs(left: Doc, right: Doc): DiffResult {
  const sections: SectionDiff[] = [];
  const chResolve = (doc: Doc): Norm => (k, v) => k === "tx_contact" ? refLabel(doc, "talk_groups", v) : k === "rx_group" ? refLabel(doc, "rx_groups", v) : k === "scan_list" ? refLabel(doc, "scan_lists", v) : v;
  const byName = (d: Doc, s: string) => keyed(items(d, s), (r) => String(r.name));
  // Channels are matched by name. A channel that was only renamed has no partner by name, so leftovers on the two
  // sides are paired by channel number: that shows one "changed" row (and unchanged zones) instead of remove + add.
  const lch = byName(left, "channels"), rch = byName(right, "channels");
  const renamed = new Map<number, string>();                       // channel number -> its name on the left
  const rch2: Keyed = new Map(rch);
  const takenR = new Set<string>();
  for (const [kl, a] of lch) {
    if (rch.has(kl)) continue;
    for (const [kr, b] of rch) if (!lch.has(kr) && !takenR.has(kr) && b.number === a.number) { takenR.add(kr); rch2.delete(kr); rch2.set(kl, b); renamed.set(b.number as number, String(a.name)); break; }
  }
  sections.push(compare("Channels", "channels", lch, rch2, (_, c) => `${c.number}  ${c.name}`,
    (a, b) => fields(a, b, chResolve(left), chResolve(right), ["number"])));
  // the two VFOs, matched by A / B; references compared by name like channels
  const vfos = (doc: Doc) => new Map(Object.entries((doc.vfo ?? {}) as Record<string, Rec>));
  sections.push(compare("VFOs", "vfo", vfos(left), vfos(right), (k) => `VFO ${k.toUpperCase()}`, (a, b) => fields(a, b, chResolve(left), chResolve(right))));
  // One Touch Call and Fun+ entries, matched by table and position
  const oneKey = (doc: Doc) => {
    const m = new Map<string, Rec>();
    for (const [t, rows] of Object.entries((doc.one_key ?? {}) as Record<string, Rec[]>)) if (Array.isArray(rows)) rows.forEach((r, i) => m.set(`${t}:${i + 1}`, r));
    return m;
  };
  const okLabel = (k: string) => `${k.startsWith("one_touch_call") ? "One touch call" : "Fun+"} ${k.slice(k.indexOf(":") + 1)}`;
  sections.push(compare("One-key operation", "one_key", oneKey(left), oneKey(right), (k) => okLabel(k), (a, b) => fields(a, b, id, id, ["index"])));
  // DTMF: one item with a line per differing setting; the sixteen encode entries are compared one by one
  const dtmfItem = (doc: Doc) => {
    const m = new Map<string, Rec>(); const d = doc.dtmf as Rec | undefined;
    if (d && Object.keys(d).length) {
      const flat: Rec = {};
      for (const [k, v] of Object.entries(d)) if (k !== "encode") flat[k] = v;
      (Array.isArray(d.encode) ? d.encode : []).forEach((e: unknown, i: number) => { flat[`code ${i + 1}`] = e; });
      m.set("dtmf", flat);
    }
    return m;
  };
  sections.push(compare("DTMF", "dtmf", dtmfItem(left), dtmfItem(right), () => "DTMF", (a, b) => fields(a, b, id, id)));
  // Two Tone: one item with a line per differing setting, the decode rows and encode entries compared one by one
  const ttItem = (doc: Doc) => {
    const m = new Map<string, Rec>(); const d = doc.two_tone as Rec | undefined;
    if (d && Object.keys(d).length) {
      const flat: Rec = {};
      for (const [k, v] of Object.entries(d)) if (k !== "decode" && k !== "encode") flat[k] = v;
      const t = (x: unknown) => (x === undefined || x === null ? "-" : String(x));
      (Array.isArray(d.decode) ? d.decode : []).forEach((r: Rec, i: number) => { flat[`decode ${i + 1}`] = `${t(r.format)}, ${t(r.call_type)}, reply ${t(r.reply)}`; });
      (Array.isArray(d.encode) ? d.encode : []).forEach((e: Rec, i: number) => {
        flat[`encode ${i + 1}`] = `${t(e.name)}: ${t(e.type)} ${t(e.first)} Hz` + (e.type === "dual" ? ` + ${t(e.second)} Hz` : "");
      });
      m.set("two_tone", flat);
    }
    return m;
  };
  sections.push(compare("Two Tone", "two_tone", ttItem(left), ttItem(right), () => "Two Tone", (a, b) => fields(a, b, id, id)));
  // Five Tone: one item with a line per differing setting; message codes, PTT IDs and special calls are compared one by one
  const ftItem = (doc: Doc) => {
    const m = new Map<string, Rec>(); const d = doc.five_tone as Rec | undefined;
    if (d && Object.keys(d).length) {
      const flat: Rec = {};
      for (const [k, v] of Object.entries(d)) if (!["messages", "bot", "eot", "special_calls"].includes(k)) flat[k] = v;
      const t = (x: unknown) => (x === undefined || x === null ? "-" : String(x));
      (Array.isArray(d.messages) ? d.messages : []).forEach((e: Rec, i: number) => { flat[`message ${i + 1}`] = `${t(e.function)}, ${t(e.response)}, code ${t(e.code)}`; });
      for (const [k, label] of [["bot", "PTT ID start"], ["eot", "PTT ID end"]] as const) { const e = d[k] as Rec | undefined; if (e) flat[label] = `${t(e.id)}, ${t(e.standard)}, ${t(e.tone_long)} ms`; }
      (Array.isArray(d.special_calls) ? d.special_calls : []).forEach((e: Rec, i: number) => {
        flat[`special call ${i + 1}`] = `${t(e.name)}: ${t(e.call_type)}, other ${t(e.other_side_code)}, delimiter ${t(e.delimiter)}, ${t(e.standard)} ${t(e.tone_long)} ms, data ${t(e.data_code)}`;
      });
      m.set("five_tone", flat);
    }
    return m;
  };
  sections.push(compare("Five Tone", "five_tone", ftItem(left), ftItem(right), () => "Five Tone", (a, b) => fields(a, b, id, id)));
  // MDC1200: one item with a line per differing setting; the contacts are compared one by one
  const mdItem = (doc: Doc) => {
    const m = new Map<string, Rec>(); const d = doc.mdc1200 as Rec | undefined;
    if (d && Object.keys(d).length) {
      const flat: Rec = {};
      for (const [k, v] of Object.entries(d)) if (k !== "contacts") flat[k] = v;
      const t = (x: unknown) => (x === undefined || x === null ? "-" : String(x));
      (Array.isArray(d.contacts) ? d.contacts : []).forEach((e: Rec, i: number) => { flat[`contact ${i + 1}`] = `${t(e.name)}: ${t(e.type)} ${t(e.id)}`; });
      m.set("mdc1200", flat);
    }
    return m;
  };
  sections.push(compare("MDC1200", "mdc1200", mdItem(left), mdItem(right), () => "MDC1200", (a, b) => fields(a, b, id, id)));
  // Analog Contacts: one item with a line per contact
  const acItem = (doc: Doc) => {
    const m = new Map<string, Rec>(); const d = doc.analog_contacts as Rec | undefined;
    if (d && Object.keys(d).length) {
      const flat: Rec = {};
      const t = (x: unknown) => (x === undefined || x === null ? "-" : String(x));
      (Array.isArray(d.contacts) ? d.contacts : []).forEach((e: Rec, i: number) => { flat[`contact ${i + 1}`] = `${t(e.name)}: ${t(e.id)}`; });
      m.set("analog_contacts", flat);
    }
    return m;
  };
  sections.push(compare("Analog Contacts", "analog_contacts", acItem(left), acItem(right), () => "Analog Contacts", (a, b) => fields(a, b, id, id)));
  // Digital emergency systems: one item with a line per system
  const deItem = (doc: Doc) => {
    const m = new Map<string, Rec>(); const d = doc.digital_emergency as Rec | undefined;
    if (d && Object.keys(d).length) {
      const flat: Rec = {};
      const t = (x: unknown) => (x === undefined || x === null ? "-" : String(x));
      (Array.isArray(d.systems) ? d.systems : []).forEach((e: Rec, i: number) => {
        flat[`system ${i + 1}`] = e.slot === "unused" ? "(unused slot)"
          : `${t(e.name)}: ${t(e.alarm_type)}, ${t(e.alarm_mode)}, revert ${t(e.revert_channel)}, retries ${t(e.retries)}, hot mic ${t(e.hot_mic)}, calls ${t(e.alarm_call_number)}, rx ${t(e.rx_duration)}, auto ${t(e.auto_emergency_call)}`;
      });
      m.set("digital_emergency", flat);
    }
    return m;
  };
  sections.push(compare("Digital Emergency", "digital_emergency", deItem(left), deItem(right), () => "Digital Emergency", (a, b) => fields(a, b, id, id)));
  // Encryption keys: one item with a line per key slot. A pending key is only ever shown as "new key", never its value.
  const ekItem = (doc: Doc) => {
    const m = new Map<string, Rec>(); const d = doc.encryption_keys as Rec | undefined;
    if (d && Object.keys(d).length) {
      const flat: Rec = {};
      const t = (x: unknown) => (x === undefined || x === null ? "-" : String(x));
      (Array.isArray(d.keys) ? d.keys : []).forEach((e: Rec, i: number) => {
        if (e.slot === "unused") { flat[`key ${i + 1}`] = "(unused slot)"; return; }
        const state = Object.prototype.hasOwnProperty.call(e, "key") ? "new key" : e.has_key === true ? (e.fingerprint ? `key ${e.fingerprint}` : "key set") : e.has_key === false ? "no key" : "key set";
        const from = typeof e.from === "number" && Number.isInteger(e.from) ? e.from : null;
        flat[`key ${i + 1}`] = `${t(e.name)}: ${t(e.type)}, ${state}${from !== null && from !== i + 1 ? `, moved from slot ${from}` : ""}`;
      });
      m.set("encryption_keys", flat);
    }
    return m;
  };
  sections.push(compare("Encryption Keys", "encryption_keys", ekItem(left), ekItem(right), () => "Encryption Keys", (a, b) => fields(a, b, id, id)));
  // APRS: one item with a line per differing setting; report channels are shown by channel name, like zone members
  const aprsItem = (doc: Doc) => { const m = new Map<string, Rec>(); const a = doc.aprs as Rec | undefined; if (a && Object.keys(a).length) m.set("aprs", a); return m; };
  const aprsResolve = (doc: Doc) => (k: string, v: unknown) => (k === "report_channels" && Array.isArray(v) ? v.map((n) => ((asInt(n) ?? 0) === 0 ? "current" : channelName(doc, n))) : v);
  sections.push(compare("APRS", "aprs", aprsItem(left), aprsItem(right), () => "APRS", (a, b) => fields(a, b, aprsResolve(left), aprsResolve(right))));
  // roaming: the global setup as one item (the selected zone shown by name), then channels and zones matched by name
  const roamItems = (doc: Doc, key: string): Rec[] => (Array.isArray(doc.roaming?.[key]) ? (doc.roaming[key] as Rec[]) : []);
  const roamName = (doc: Doc, n: unknown) => String(roamItems(doc, "channels")[(asInt(n) ?? 0) - 1]?.name ?? `#${n}`);
  const roamSetup = (doc: Doc) => {
    const m = new Map<string, Rec>();
    const r = doc.roaming as Rec | undefined;
    if (r) m.set("roaming", { auto_roaming: r.auto_roaming, timer: r.timer, zone: roamItems(doc, "zones").find((z) => asInt(z.index) === asInt(r.zone))?.name ?? r.zone });
    return m;
  };
  sections.push(compare("Roaming setup", "roaming", roamSetup(left), roamSetup(right), () => "Roaming setup", (a, b) => fields(a, b, id, id)));
  const roamKeyed = (doc: Doc, key: string) => keyed(roamItems(doc, key), (r) => String(r.name));
  sections.push(compare("Roaming channels", "roaming_channels", roamKeyed(left, "channels"), roamKeyed(right, "channels"), (_, c) => `${c.index}  ${c.name}`,
    (a, b) => fields(a, b, id, id, ["index"])));
  sections.push(compare("Roaming zones", "roaming_zones", roamKeyed(left, "zones"), roamKeyed(right, "zones"), (_, z) => String(z.name), (a, b) => {
    const out = fields(a, b, id, id, ["channels", "index"]);
    const [gone, nw] = listDiff((Array.isArray(a.channels) ? a.channels : []).map((c: unknown) => roamName(left, c)), (Array.isArray(b.channels) ? b.channels : []).map((c: unknown) => roamName(right, c)));
    if (gone.length || nw.length) out.push({ field: "channels (members)", from: gone.join(", "), to: nw.join(", ") });
    return out;
  }));
  const tgKey = (r: Rec) => `${r.id}/${r.type}`;
  sections.push(compare("Talk groups", "talk_groups", keyed(items(left, "talk_groups"), tgKey), keyed(items(right, "talk_groups"), tgKey), (_, t) => `${t.name}  (${t.id})`,
    (a, b) => fields(a, b, id, id, ["index"])));
  const members = (title: string, key: string) => compare(title, key, byName(left, key), byName(right, key), (_, z) => String(z.name), (a, b) => {
    const out = fields(a, b, id, id, ["channels", "number", "index"]);
    const [gone, nw] = listDiff((Array.isArray(a.channels) ? a.channels : []).map((c: unknown) => channelName(left, c)), (Array.isArray(b.channels) ? b.channels : []).map((c: unknown) => renamed.get(c as number) ?? channelName(right, c)));
    if (gone.length || nw.length) out.push({ field: "channels (members)", from: gone.join(", "), to: nw.join(", ") });
    return out;
  });
  sections.push(members("Zones", "zones"));
  sections.push(members("Scan lists", "scan_lists"));
  sections.push(compare("RX groups", "rx_groups", byName(left, "rx_groups"), byName(right, "rx_groups"), (_, g) => String(g.name), (a, b) => {
    const out = fields(a, b, id, id, ["ids", "index"]);
    const [gone, nw] = listDiff((Array.isArray(a.ids) ? a.ids : []).map(String), (Array.isArray(b.ids) ? b.ids : []).map(String));
    if (gone.length || nw.length) out.push({ field: "ids (members)", from: gone.join(", "), to: nw.join(", ") });
    return out;
  }));
  const ridKey = (r: Rec) => String(r.id);
  sections.push(compare("Radio IDs", "radio_ids", keyed(items(left, "radio_ids"), ridKey), keyed(items(right, "radio_ids"), ridKey), (_, x) => `${x.name ?? ""}  (${x.id})`.trim(),
    (a, b) => fields(a, b, id, id, ["index"])));
  // canned messages, matched by text so removing one (which renumbers the rest) isn't read as many edits
  const qtKey = (r: Rec) => String(r.text);
  sections.push(compare("Quick messages", "quick_messages", keyed(items(left, "quick_messages"), qtKey), keyed(items(right, "quick_messages"), qtKey), (_, x) => String(x.text),
    (a, b) => fields(a, b, id, id, ["index"])));
  const sf = fields((left.settings ?? {}) as Rec, (right.settings ?? {}) as Rec, id, id);
  sections.push({ key: "settings", title: "Settings", items: sf.length ? [{ kind: "changed", label: "Radio settings", fields: sf, key: "settings" }] : [] });
  return { sections };
}

export function contacts(left: Contact[], right: Contact[]): SectionDiff {
  const m = (l: Contact[]): Keyed => new Map(l.map((c) => [String(c.dmrId), { name: c.name, callsign: c.callsign, city: c.city, state: c.state, country: c.country, remark: c.remark }] as [string, Rec]));
  const ids = new Map([...left, ...right].map((c) => [String(c.dmrId), c] as [string, Contact]));
  return compare("Contacts", "contacts", m(left), m(right), (k) => `${ids.get(k)?.name}  (ID ${k})`, (a, b) => fields(a, b, id, id));
}

/** Everything: the codeplug sections plus, when both sides have them, the contact list. */
export function all(left: Doc, right: Doc, lc: Contact[] | null, rc: Contact[] | null): DiffResult {
  const d = docs(left, right);
  return lc && rc ? { sections: [...d.sections, contacts(lc, rc)] } : d;
}
