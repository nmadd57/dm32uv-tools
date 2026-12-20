import { ContactError, PlanError, asInt, isInt, obj, arr } from "./util";

/** One DMR contact. `flag` is a byte of unknown purpose that is carried along unchanged. */
export interface Contact { name: string; dmrId: number; callsign: string; city: string; state: string; country: string; remark: string; flag: number }
export const contact = (name: string, dmrId: number, o: Partial<Contact> = {}): Contact =>
  ({ name, dmrId, callsign: "", city: "", state: "", country: "", remark: "", flag: 0, ...o });

export interface CsvReport { added: number; updated: number; unchanged: number; rejected: [number, string][] }

export const PAGE = 4096, REC = 92, PER = 44, HDR = 0x10, MAX_CONTACTS = 150000, MAX_ID = 0xffffff;
export const CONTACT_KEYS = new Set(["name", "dmr_id", "callsign", "city", "state", "country", "remark"]);

export const entryOffset = (i: number) => { const page = Math.floor(i / PER); return page * PAGE + (page === 0 ? HDR : 0) + (i % PER) * REC; };
export const blocksFor = (count: number) => Math.max(1, Math.floor((count + PER - 1) / PER));

function cstr(d: Uint8Array, from: number, n: number): string {
  let s = "";
  for (let k = from; k < from + n; k++) { const x = d[k]; if (x === 0 || x === 0xff) break; s += String.fromCharCode(x); }
  return s;
}

export function countOf(data: Uint8Array): number {
  if (data.length < HDR) throw new ContactError("contact data too short");
  const n = (data[0] | (data[1] << 8) | (data[2] << 16)) + data[3] * 0x1000000;
  if (n === 0xffffffff) return 0;
  if (n > MAX_CONTACTS) throw new ContactError(`implausible contact count ${n}`);
  if (n > 0 && entryOffset(n - 1) + REC > data.length) throw new ContactError("contact data is shorter than its count says");
  return n;
}

export function decodeEntry(d: Uint8Array, i: number): Contact {
  const o = entryOffset(i);
  return {
    name: cstr(d, o, 16), dmrId: d[o + 16] | (d[o + 17] << 8) | (d[o + 18] << 16), callsign: cstr(d, o + 20, 8), city: cstr(d, o + 28, 16),
    state: cstr(d, o + 44, 16), country: cstr(d, o + 60, 16), remark: cstr(d, o + 76, 16), flag: d[o + 19],
  };
}
export const decode = (data: Uint8Array): Contact[] => Array.from({ length: countOf(data) }, (_, i) => decodeEntry(data, i));

function field(label: string, v: string, n: number): string {
  const s = v.trim();
  if (s.length > n - 1) throw new ContactError(`${label} '${s}' is longer than ${n - 1} characters`);
  for (let i = 0; i < s.length; i++) { const c = s.charCodeAt(i); if (c < 32 || c > 126) throw new ContactError(`${label} '${s}' must be plain ASCII`); }
  return s;
}

function clean(c: Contact, idText: string | null = null): Contact {
  const name = field("name", c.name, 16), callsign = field("callsign", c.callsign, 8), city = field("city", c.city, 16);
  const state = field("state", c.state, 16), country = field("country", c.country, 16), remark = field("remark", c.remark, 16);
  if (name === "") throw new ContactError("a contact needs a name");
  let id: number;
  if (idText !== null) {
    const t = idText.trim();
    if (!/^[+-]?\d+$/.test(t)) throw new ContactError(`bad DMR ID '${idText}'`);
    const big = BigInt(t);
    if (big < 1n || big > BigInt(MAX_ID)) throw new ContactError(`DMR ID ${t} is outside 1..${MAX_ID}`);
    id = Number(big);
  } else id = c.dmrId;
  if (!Number.isInteger(id) || id < 1 || id > MAX_ID) throw new ContactError(`DMR ID ${id} is outside 1..${MAX_ID}`);
  return { name, dmrId: id, callsign, city, state, country, remark, flag: c.flag >= 0 && c.flag <= 255 ? c.flag : 0 };
}

export function validate(contacts: Contact[]): Contact[] {
  const seen = new Map<number, number>();
  const out = contacts.map((c, n) => {
    const cc = clean(c);
    const prev = seen.get(cc.dmrId);
    if (prev !== undefined) throw new ContactError(`DMR ID ${cc.dmrId} appears twice (contacts ${prev} and ${n + 1})`);
    seen.set(cc.dmrId, n + 1);
    return cc;
  });
  if (out.length > MAX_CONTACTS) throw new ContactError(`too many contacts (${out.length}; the radio holds ${MAX_CONTACTS})`);
  return out;
}

export function encodeEntry(c: Contact): Uint8Array {
  const e = new Uint8Array(REC).fill(0xff);
  const put = (a: number, v: string) => { for (let i = 0; i < v.length; i++) e[a + i] = v.charCodeAt(i); e[a + v.length] = 0; };
  put(0, c.name); put(20, c.callsign); put(28, c.city); put(44, c.state); put(60, c.country); put(76, c.remark);
  e[16] = c.dmrId & 0xff; e[17] = (c.dmrId >> 8) & 0xff; e[18] = (c.dmrId >> 16) & 0xff; e[19] = c.flag & 0xff;
  return e;
}

const sameC = (a: Contact, b: Contact) => a.name === b.name && a.dmrId === b.dmrId && a.callsign === b.callsign && a.city === b.city && a.state === b.state && a.country === b.country && a.remark === b.remark;

/** `data` patched so the database holds exactly `contacts` (blocks are only ever added at the end). */
export function apply(data: Uint8Array, contacts: Contact[]): Uint8Array {
  const oldN = countOf(data);
  const nw = validate(contacts);
  if (nw.length === oldN && nw.every((c, i) => sameC(decodeEntry(data, i), c))) return data.slice();
  const need = blocksFor(nw.length) * PAGE;
  const out = new Uint8Array(Math.max(data.length, need));
  out.set(data);
  if (data.length < need) out.fill(0xff, data.length, need);
  nw.forEach((c, i) => {
    if (i < oldN && sameC(decodeEntry(data, i), c)) return;
    out.set(encodeEntry(c), entryOffset(i));
  });
  for (let i = nw.length; i < oldN; i++) out.fill(0xff, entryOffset(i), entryOffset(i) + REC);
  const n = nw.length;
  out[0] = n & 0xff; out[1] = (n >> 8) & 0xff; out[2] = (n >> 16) & 0xff; out[3] = (n >>> 24) & 0xff;
  return out;
}

export function changedBlocks(old: Uint8Array, nw: Uint8Array): number[] {
  const n = Math.max(old.length, nw.length) / PAGE;
  const out: number[] = [];
  for (let k = 0; k < n; k++) {
    const a = old.subarray(Math.min(k * PAGE, old.length), Math.min((k + 1) * PAGE, old.length));
    const b = nw.subarray(Math.min(k * PAGE, nw.length), Math.min((k + 1) * PAGE, nw.length));
    if (a.length !== b.length || a.some((x, i) => x !== b[i])) out.push(k);
  }
  return out;
}

export const add = (contacts: Contact[], c: Contact): Contact[] => { const r = [...contacts, c]; validate(r); return r; };

/** Remove by DMR ID (number) or exact name (string); an unknown reference is an error. */
export function remove(contacts: Contact[], refs: (number | string)[]): Contact[] {
  let out = [...contacts];
  for (const r of refs) {
    const hit = out.filter((c) => (typeof r === "number" && c.dmrId === r) || (typeof r === "string" && c.name === r));
    if (!hit.length) throw new ContactError(`no contact '${r}'`);
    out = out.filter((c) => !hit.includes(c));
  }
  return out;
}

function upsert(out: Contact[], byId: Map<number, number>, rec: Contact, counts: { added: number; updated: number; unchanged: number }) {
  const at = byId.get(rec.dmrId);
  if (at === undefined) { byId.set(rec.dmrId, out.length); out.push(rec); counts.added++; }
  else if (sameC(out[at], rec)) counts.unchanged++;
  else { out[at] = { ...rec, flag: out[at].flag }; counts.updated++; }
}

/** Merge contacts from a share (objects with name, dmr_id, ...) on the DMR ID. */
export function mergeShared(contacts: Contact[], items: unknown[]): [Contact[], CsvReport] {
  const out = [...contacts];
  const byId = new Map(out.map((c, k) => [c.dmrId, k] as [number, number]));
  const counts = { added: 0, updated: 0, unchanged: 0 };
  for (const it of items) {
    const m = it && typeof it === "object" && !Array.isArray(it) ? (it as Record<string, unknown>) : null;
    if (!m || !("name" in m) || !("dmr_id" in m) || Object.keys(m).some((k) => !CONTACT_KEYS.has(k)) || !isInt(m.dmr_id) ||
      Object.entries(m).some(([k, v]) => k !== "dmr_id" && typeof v !== "string")) throw new PlanError("malformed contact in share");
    const s = (k: string) => (typeof m[k] === "string" ? (m[k] as string) : "");
    upsert(out, byId, clean(contact(s("name"), asInt(m.dmr_id)!, { callsign: s("callsign"), city: s("city"), state: s("state"), country: s("country"), remark: s("remark") })), counts);
  }
  validate(out);
  return [out, { ...counts, rejected: [] }];
}

// ------------------------------------------------------------------ CSV
const ALIASES: [string, string[]][] = [
  ["dmr_id", ["radio id", "radioid", "dmr id", "dmrid", "id", "dmr_id", "radio_id"]],
  ["callsign", ["callsign", "call sign", "call", "callsign/name"]],
  ["name", ["name", "contact name", "first name", "firstname", "fname"]],
  ["city", ["city", "town"]],
  ["state", ["state", "province", "state/province", "region", "state/prov"]],
  ["country", ["country"]],
  ["remark", ["remarks", "remark", "comment", "comments", "notes", "note"]],
];

/** RFC 4180 rows (quotes, doubled quotes, embedded commas and newlines). */
export function parseCsv(text: string): string[][] {
  const rows: string[][] = [];
  let row: string[] = [], cell = "", inQuotes = false, any = false;
  const endCell = () => { row.push(cell); cell = ""; };
  const endRow = () => { rows.push(row); row = []; any = false; };
  for (let i = 0; i < text.length; i++) {
    const ch = text[i];
    if (inQuotes) {
      if (ch === '"') { if (text[i + 1] === '"') { cell += '"'; i++; } else inQuotes = false; } else cell += ch;
    } else if (ch === '"') { inQuotes = true; any = true; }
    else if (ch === ",") { endCell(); any = true; }
    else if (ch === "\r") { if (text[i + 1] === "\n") i++; endCell(); endRow(); }
    else if (ch === "\n") { endCell(); endRow(); }
    else { cell += ch; any = true; }
  }
  if (any || cell.length) { endCell(); endRow(); }
  return rows;
}

export function importCsv(contacts: Contact[], text: string, replace = false): [Contact[], CsvReport] {
  const rows = parseCsv(text.replace(/^\uFEFF+/, ""));
  if (!rows.length) throw new ContactError("the CSV is empty");
  const low = rows[0].map((s) => s.trim().toLowerCase());
  const idx = new Map<string, number>();
  for (const [key, names] of ALIASES) for (const n of names) if (low.includes(n)) { idx.set(key, low.indexOf(n)); break; }
  if (!idx.has("dmr_id") || (!idx.has("name") && !idx.has("callsign")))
    throw new ContactError("the CSV needs a header row with a DMR/Radio ID column and a Name or Callsign column");
  const out: Contact[] = replace ? [] : [...contacts];
  const byId = new Map(out.map((c, k) => [c.dmrId, k] as [number, number]));
  const counts = { added: 0, updated: 0, unchanged: 0 };
  const rejects: [number, string][] = [];
  rows.slice(1).forEach((row, k) => {
    const ln = k + 2;
    if (row.every((c) => c.trim() === "")) return;
    const g = (key: string) => { const i = idx.get(key); return i !== undefined && i < row.length ? undefuse(row[i].trim()) : ""; };
    try {
      const cs = g("callsign"), nm = g("name");
      const joined = cs && nm ? `${cs} ${nm}`.trim() : cs || nm;
      upsert(out, byId, clean(contact(joined.slice(0, 15).trim(), 0, { callsign: cs, city: g("city"), state: g("state"), country: g("country"), remark: g("remark") }), g("dmr_id")), counts);
    } catch (e) { if (e instanceof ContactError) rejects.push([ln, e.message]); else throw e; }
  });
  validate(out);
  return [out, { ...counts, rejected: rejects }];
}

/** Cells starting with = + - @ would be run as formulas by a spreadsheet: they are prefixed with a quote. */
export const defuse = (s: string) => (/^[=+\-@\t\r]/.test(s) ? "'" + s : s);

export const undefuse = (s: string) => (/^'[=+\-@\t\r]/.test(s) ? s.slice(1) : s);

export function exportCsv(contacts: Contact[]): string {
  const q = (s: string) => (/[,"\n\r]/.test(s) ? '"' + s.replace(/"/g, '""') + '"' : s);
  let out = "Radio ID,Callsign,Name,City,State,Country,Remarks\n";
  for (const c of contacts) {
    const nm = c.callsign && c.name.startsWith(c.callsign + " ") ? c.name.slice(c.callsign.length + 1) : c.name;
    out += [String(c.dmrId), c.callsign, nm, c.city, c.state, c.country, c.remark].map((v, i) => q(i === 0 ? v : defuse(v))).join(",") + "\n";
  }
  return out;
}

/** JSON-friendly steps used by the golden vectors. */
export function runSteps(contacts: Contact[], steps: unknown[]): Contact[] {
  let cs = contacts;
  for (const st of steps) {
    const s = obj(st);
    const str = (k: string) => (typeof s[k] === "string" ? (s[k] as string) : "");
    switch (s.op) {
      case "add": cs = add(cs, contact(str("name"), s.dmr_id as number, { callsign: str("callsign"), city: str("city"), state: str("state"), country: str("country"), remark: str("remark") })); break;
      case "rm": cs = remove(cs, arr(s.refs) as (number | string)[]); break;
      case "csv": cs = importCsv(cs, s.text as string, s.replace === true)[0]; break;
      default: throw new ContactError(`unknown step '${s.op}'`);
    }
  }
  return cs;
}
