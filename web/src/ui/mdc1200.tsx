import { MD_CMAX, MD_GROUP_MAX, MD_PERSONAL_MAX } from "../core/codeplug";
import { Doc } from "../core/util";
import { edit, useStore } from "../store";
import { Draft, withCurrent } from "./inline";
import { ConfirmButton, Field, Group, Select, Switch } from "./kit";

const INFO: Record<string, string> = {
  personal_id: "This radio's own MDC1200 ID, four hexadecimal digits (0001 to DEEE). Other radios call it by this number.",
  group_id: "The MDC1200 group this radio answers to, three hexadecimal digits (000 to EEE). It is sent with an E in front, so group 123 is E123.",
  ptt_beep_tone: "Plays a short beep when the radio sends its MDC1200 ID at the start of a transmission.",
  ptt_id_decode: "Lets the radio decode the MDC1200 ID of the radio it is receiving and show or use it.",
  pre_carrier: "How long the radio transmits before it sends the ID burst, in milliseconds (300 to 5000, in steps of 50). Gives the other receiver time to open.",
  bit_sync_length: "The length of the bit-sync preamble sent before the ID data (0 to 96). Longer is more reliable on a slow receiver and takes longer on air.",
  auto_reset: "How many seconds the radio waits after the last MDC1200 activity before it resets its signalling state (1 to 255).",
  ptt_id_pause: "How many seconds the radio waits between sending the ID again when you key up repeatedly. Off sends it every time (5 to 75 seconds).",
  contacts: "The people and groups the radio can call with MDC1200. A private contact has its own ID (0001 to DEEE), a group contact an ID from E000 to EFFF, and an all-call is always EFFF. There can be 1 to 64.",
};
const LABEL: Record<string, string> = { pre_carrier: "Pre-carrier time (ms)", bit_sync_length: "Bit sync length", auto_reset: "Auto reset time (s)", ptt_id_pause: "PTT ID pause time (s)" };
const range = (lo: number, hi: number, step = 1) => { const out: number[] = []; for (let n = lo; n <= hi; n += step) out.push(n); return out; };
const OPTIONS: Record<string, [string, string][]> = {
  pre_carrier: range(300, 5000, 50).map((n): [string, string] => [String(n), String(n)]),
  bit_sync_length: range(0, 96).map((n): [string, string] => [String(n), String(n)]),
  auto_reset: range(1, 255).map((n): [string, string] => [String(n), String(n)]),
  ptt_id_pause: [["0", "Off"], ...range(5, 75).map((n): [string, string] => [String(n), String(n)])],
};
const TYPES: [string, string][] = [["private", "Private"], ["group", "Group"], ["all", "All"]];
const DEFAULT_ID: Record<string, string> = { private: "0001", group: "E001", all: "EFFF" };
const md = (d: Doc): Doc => d.mdc1200 as Doc;
const hexClean = (n: number) => (x: string) => x.replace(/[^0-9a-fA-F]/g, "").toUpperCase().slice(0, n);
const hexOk = (t: string, digits: number, lo: number, hi: number) => t.length === digits && /^[0-9A-F]+$/.test(t) && parseInt(t, 16) >= lo && parseInt(t, 16) <= hi;
const hex = (n: number, d: number) => n.toString(16).toUpperCase().padStart(d, "0");
const idCheck = (type: string) => (t: string) =>
  type === "private" ? (hexOk(t, 4, 1, MD_PERSONAL_MAX) ? null : `0001 to ${hex(MD_PERSONAL_MAX, 4)}.`)
    : (hexOk(t, 4, 0xe000, 0xefff) ? null : "E000 to EFFF.");

/** MDC1200 (BDC1200 in the vendor software): the radio's IDs, timing and the contact table (block 0x06). */
export function Mdc1200Group() {
  const { loaded } = useStore();
  if (!loaded || !loaded.doc.mdc1200 || Object.keys(loaded.doc.mdc1200 as Doc).length === 0) return null;
  const d = md(loaded.doc);
  const contacts = d.contacts as Doc[];
  const set = (k: string, v: unknown) => edit((x) => { md(x)[k] = v; });
  const sel = (k: string) => <Field key={k} label={LABEL[k]} info={INFO[k]}>
    <Select value={String(d[k])} options={withCurrent(OPTIONS[k], String(d[k]))} onChange={(v) => set(k, v.startsWith("raw:") ? v : Number(v))} /></Field>;
  const setContact = (i: number, patch: Doc) => edit((x) => { Object.assign((md(x).contacts as Doc[])[i], patch); });
  const add = () => edit((x) => {
    const list = md(x).contacts as Doc[];
    const used = new Set(list.map((c) => c.id));
    let n = 1;
    while (used.has(`E${hex(n, 3)}`) && n <= 0xeee) n++;
    list.push({ name: `Contact ${list.length + 1}`.slice(0, 16), type: "group", id: `E${hex(n, 3)}` });
  });
  return (
    <Group title="MDC1200" sub={`${contacts.length} contact${contacts.length === 1 ? "" : "s"}`}>
      <p class="small muted">MDC1200 signalling for analog channels (called BDC1200 in the vendor software): this radio's IDs, the ID burst timing and the contacts it can call. Bytes this app does not know about are left as they are.</p>
      <Draft label="Personal ID" info={INFO.personal_id} maxLength={4} value={String(d.personal_id)} clean={hexClean(4)}
        check={(t) => (hexOk(t, 4, 1, MD_PERSONAL_MAX) ? null : `0001 to ${hex(MD_PERSONAL_MAX, 4)}, four hex digits.`)} commit={(t) => set("personal_id", t)} />
      <Draft label="Group ID" info={INFO.group_id} maxLength={3} value={String(d.group_id)} clean={hexClean(3)}
        check={(t) => (hexOk(t, 3, 0, MD_GROUP_MAX) ? null : `000 to ${hex(MD_GROUP_MAX, 3)}, three hex digits.`)} commit={(t) => set("group_id", t)} />
      <Switch label="PTT beep tone" info={INFO.ptt_beep_tone} checked={d.ptt_beep_tone === true} onChange={(v) => set("ptt_beep_tone", v)} />
      <Switch label="PTT ID decode" info={INFO.ptt_id_decode} checked={d.ptt_id_decode === true} onChange={(v) => set("ptt_id_decode", v)} />
      {["pre_carrier", "bit_sync_length", "auto_reset", "ptt_id_pause"].map(sel)}
      <Group title="Contacts" sub={`${contacts.length} of ${MD_CMAX}`}>
        <p class="small muted">{INFO.contacts} Names are 1 to 16 plain characters.</p>
        {contacts.map((c, i) => (
          <Group key={i} title={`Contact ${i + 1}`} sub={`${c.name}`}>
            <Draft label="Name" info={INFO.contacts} maxLength={16} value={String(c.name)} clean={(x) => x.replace(/[^\x20-\x7e]/g, "").slice(0, 16)}
              check={(t) => (t.length >= 1 && t.length <= 16 ? null : "1 to 16 characters.")} commit={(t) => setContact(i, { name: t })} />
            <Field label="Type" info={INFO.contacts}><Select value={String(c.type)} options={withCurrent(TYPES, String(c.type))}
              onChange={(v) => setContact(i, v.startsWith("raw:") ? { type: v } : { type: v, id: DEFAULT_ID[v] })} /></Field>
            {c.type === "all"
              ? <Field label="ID" info={INFO.contacts}><span>EFFF (an all-call always uses this)</span></Field>
              : <Draft label="ID" info={INFO.contacts} maxLength={4} value={String(c.id)} clean={hexClean(4)} check={idCheck(String(c.type))} commit={(t) => setContact(i, { id: t })} />}
            <div class="row"><ConfirmButton label="Remove" title={`Remove contact ${i + 1}?`} body="The contact is removed from the list and the ones after it move up. Undo brings it back until you write." ok="Remove"
              disabled={contacts.length <= 1} onYes={() => edit((x) => { (md(x).contacts as Doc[]).splice(i, 1); })} /></div>
          </Group>
        ))}
        <div class="row"><button class="btn sm alt" disabled={contacts.length >= MD_CMAX} onClick={add}>Add contact</button></div>
      </Group>
    </Group>
  );
}
