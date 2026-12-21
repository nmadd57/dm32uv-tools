import { useState } from "preact/hooks";
import { TT_ENC_MAX, TT_TIME } from "../core/codeplug";
import { Doc } from "../core/util";
import { edit, useStore } from "../store";
import { ConfirmButton, Dialog, Field, Group, Select, Switch, TextInput } from "./kit";

const INFO: Record<string, string> = {
  pre_carrier: "How long the radio transmits before it starts the tones, in milliseconds. Gives the other radio's receiver time to open.",
  first_tone: "How long the first tone of a call sounds, in milliseconds.",
  second_tone: "How long the second tone of a call sounds, in milliseconds.",
  long_tone: "How long the single long tone of a long-tone call sounds, in milliseconds.",
  interval: "The gap between two calls sent one after the other, in milliseconds.",
  polite_wait: "How long the radio waits for the channel to be clear before it sends, in milliseconds.",
  freq: "One of the four tone frequencies a decode format can use, in hertz (288.5 to 3106.8, in steps of 0.1). A format such as A-B means a first tone at A followed by a second tone at B.",
  auto_reset: "How many seconds the radio waits after the last Two Tone activity before it resets its signalling state (1 to 255).",
  idle_ack: "Sends an acknowledgement when the radio receives a call while it is idle.",
  side_tone: "Plays the tones in the radio's own speaker while it sends them.",
  decode: "The four formats the radio listens for. Each row has the tone pair to decode, what the radio does when it hears it, and whether it replies.",
  encode: "The calls the radio can send. Each entry has a name, a dual tone (two tones) or single tone, and the frequencies in hertz. The second frequency only matters for a dual tone.",
};
const LABEL: Record<string, string> = {
  pre_carrier: "Pre-carrier time (ms)", first_tone: "First tone duration (ms)", second_tone: "Second tone duration (ms)", long_tone: "Long tone duration (ms)",
  interval: "Interval time (ms)", polite_wait: "Polite wait time (ms)", auto_reset: "Auto reset time (s)",
};
const LETTERS = ["freq_a", "freq_b", "freq_c", "freq_d"];
const FORMATS: [string, string][] = [["none", "None"], ...[..."ABCD"].flatMap((a) => [..."ABCD"].filter((b) => b !== a).map((b): [string, string] => [`${a}-${b}`, `${a}-${b}`])), ["long_d", "Long D"]];
const CALLS: [string, string][] = [["none", "None"], ["call_alert", "Call alert"], ["voice_call_alert", "Voice call alert"], ["select_call", "Select call"]];
const REPLIES: [string, string][] = [["no", "No"], ["yes", "Yes"]];
const TYPES: [string, string][] = [["dual", "Dual tone"], ["single", "Single tone"]];
const withCurrent = (opts: [string, string][], cur: string): [string, string][] => (opts.some(([v]) => v === cur) ? opts : [...opts, [cur, `(radio value ${cur.replace("raw:", "")})`]]);
const timeOptions = (key: string): number[] => { const t = TT_TIME.find((x) => x[0] === key)!; const out: number[] = []; for (let b = t[2]; b <= t[3]; b++) out.push(b * 100); return out; };
const AUTO = Array.from({ length: 255 }, (_, i) => i + 1);
const tt = (d: Doc): Doc => d.two_tone as Doc;
const hz = (v: unknown) => (typeof v === "number" ? `${v.toFixed(1)} Hz` : String(v));
/** Text typed for a frequency: digits and one dot; empty means "not valid yet". */
const freqText = (v: unknown) => (typeof v === "number" ? v.toFixed(1) : String(v));
const parseFreq = (s: string): number | string | null => (s.startsWith("raw:") ? s : /^\d{1,4}(\.\d)?$/.test(s) && Number.isFinite(Number(s)) ? Number(s) : null);
const freqOk = (v: number | string | null) => typeof v === "string" || (v !== null && v >= 288.5 && v <= 3106.8);

/** Two Tone signalling: timing, the four tone frequencies, the decode table and up to 32 encode entries (block 0x03). */
export function TwoToneGroup() {
  const { loaded } = useStore();
  const [dlg, setDlg] = useState<"settings" | "decode" | "encode" | null>(null);
  if (!loaded || !loaded.doc.two_tone || Object.keys(loaded.doc.two_tone as Doc).length === 0) return null;
  const d = tt(loaded.doc);
  const enc = d.encode as Doc[], dec = d.decode as Doc[];
  const used = dec.filter((r) => r.format !== "none").length;
  return (
    <Group title="Two Tone" sub={`${enc.length} encode entr${enc.length === 1 ? "y" : "ies"}`}>
      <p class="small muted">Two Tone signalling for analog channels: the tone timing and frequencies, the call formats the radio decodes, and the calls it can send. Bytes this app does not know about are left as they are.</p>
      <ul class="list">
        <li><span class="main"><div class="l1">Timing</div><div class="l2">pre-carrier {String(d.pre_carrier)} ms · first {String(d.first_tone)} ms · second {String(d.second_tone)} ms · long {String(d.long_tone)} ms · interval {String(d.interval)} ms · polite wait {String(d.polite_wait)} ms</div></span></li>
        <li><span class="main"><div class="l1">Tones</div><div class="l2">{LETTERS.map((k) => `${k.slice(-1).toUpperCase()} ${hz(d[k])}`).join(" · ")} · idle ack {d.idle_ack ? "on" : "off"} · side tone {d.side_tone ? "on" : "off"} · auto reset {String(d.auto_reset)} s</div></span></li>
        <li><span class="main"><div class="l1">Decode table</div><div class="l2">{used === 0 ? "no formats set" : dec.map((r, i) => (r.format === "none" ? null : `${i + 1}: ${String(r.format).replace("long_d", "Long D")} (${String(r.call_type).replace(/_/g, " ")})`)).filter(Boolean).join(" · ")}</div></span></li>
        <li><span class="main"><div class="l1">Encode entries</div><div class="l2">{enc.map((e) => `${e.name} (${e.type === "dual" ? `${hz(e.first)} + ${hz(e.second)}` : hz(e.first)})`).join(" · ") || "none"}</div></span></li>
      </ul>
      <div class="row"><button class="btn sm alt" onClick={() => setDlg("settings")}>Edit Two Tone…</button><button class="btn sm alt" onClick={() => setDlg("decode")}>Edit decode table…</button><button class="btn sm alt" onClick={() => setDlg("encode")}>Edit encode entries…</button></div>
      {dlg === "settings" && <SettingsDialog onClose={() => setDlg(null)} />}
      {dlg === "decode" && <DecodeDialog onClose={() => setDlg(null)} />}
      {dlg === "encode" && <EncodeDialog onClose={() => setDlg(null)} />}
    </Group>
  );
}

function SettingsDialog({ onClose }: { onClose: () => void }) {
  const { loaded } = useStore();
  const cur = tt(loaded!.doc);
  const keys = ["pre_carrier", "first_tone", "second_tone", "long_tone", "interval", "polite_wait", "auto_reset"];
  const [v, setV] = useState<Record<string, string>>(() => ({ ...Object.fromEntries(keys.map((k) => [k, String(cur[k])])), ...Object.fromEntries(LETTERS.map((k) => [k, freqText(cur[k])])) }));
  const [idle, setIdle] = useState(cur.idle_ack === true);
  const [tone, setTone] = useState(cur.side_tone === true);
  const set = (k: string) => (x: string) => setV((o) => ({ ...o, [k]: x }));
  const bad = LETTERS.filter((k) => !freqOk(parseFreq(v[k])));
  const save = () => {
    const out: Doc = { idle_ack: idle, side_tone: tone };
    for (const k of keys) out[k] = v[k].startsWith("raw:") ? v[k] : Number(v[k]);
    for (const k of LETTERS) out[k] = parseFreq(v[k]);
    if (edit((d) => { Object.assign(tt(d), out); }, "Two Tone settings changed.")) onClose();
  };
  const num = (k: string, all: number[]) => <Field key={k} label={LABEL[k]} info={INFO[k]}>
    <Select value={v[k]} options={withCurrent(all.map((n): [string, string] => [String(n), String(n)]), v[k])} onChange={set(k)} /></Field>;
  return (
    <Dialog title="Two Tone" onClose={onClose} actions={<><span class="grow" /><button class="btn plain" onClick={onClose}>Cancel</button><button class="btn" disabled={bad.length > 0} onClick={save}>Save</button></>}>
      <div class="grid">
        {keys.filter((k) => k !== "auto_reset").map((k) => num(k, timeOptions(k)))}
        {LETTERS.map((k) => <Field key={k} label={`${k.slice(-1).toUpperCase()} frequency (Hz)`} info={INFO.freq} error={bad.includes(k) ? "288.5 to 3106.8, one decimal at most." : null}>
          <TextInput inputMode="decimal" maxLength={6} value={v[k]} onInput={(x) => set(k)(x.replace(/[^0-9.]/g, ""))} /></Field>)}
        {num("auto_reset", AUTO)}
        <Switch label="Idle ack" info={INFO.idle_ack} checked={idle} onChange={setIdle} />
        <Switch label="Side tone" info={INFO.side_tone} checked={tone} onChange={setTone} />
      </div>
    </Dialog>
  );
}

function DecodeDialog({ onClose }: { onClose: () => void }) {
  const { loaded } = useStore();
  const [rows, setRows] = useState<Doc[]>(() => (tt(loaded!.doc).decode as Doc[]).map((r) => ({ ...r })));
  const set = (i: number, k: string) => (x: string) => setRows((o) => o.map((r, j) => (j === i ? { ...r, [k]: x } : r)));
  const save = () => { if (edit((d) => { tt(d).decode = rows.map((r) => ({ ...r })); }, "Two Tone decode table changed.")) onClose(); };
  return (
    <Dialog title="Two Tone decode table" onClose={onClose} actions={<><span class="grow" /><button class="btn plain" onClick={onClose}>Cancel</button><button class="btn" onClick={save}>Save</button></>}>
      <p class="small muted">{INFO.decode}</p>
      {rows.map((r, i) => (
        <div key={i} class="grid">
          <Field label={`Row ${i + 1} format`} info={INFO.decode}><Select value={String(r.format)} options={withCurrent(FORMATS, String(r.format))} onChange={set(i, "format")} /></Field>
          <Field label="Call type" info={INFO.decode}><Select value={String(r.call_type)} options={withCurrent(CALLS, String(r.call_type))} onChange={set(i, "call_type")} /></Field>
          <Field label="Reply" info={INFO.decode}><Select value={String(r.reply)} options={withCurrent(REPLIES, String(r.reply))} onChange={set(i, "reply")} /></Field>
        </div>
      ))}
    </Dialog>
  );
}

function EncodeDialog({ onClose }: { onClose: () => void }) {
  const { loaded } = useStore();
  const [rows, setRows] = useState<Doc[]>(() => (tt(loaded!.doc).encode as Doc[]).map((e) => ({ name: e.name, type: String(e.type), first: freqText(e.first), second: freqText(e.second) })));
  const set = (i: number, k: string) => (x: string) => setRows((o) => o.map((r, j) => (j === i ? { ...r, [k]: x } : r)));
  const parsed = rows.map((r) => ({ first: parseFreq(String(r.first)), second: parseFreq(String(r.second)) }));
  const nameBad = rows.map((r) => String(r.name).length < 1 || String(r.name).length > 16);
  const anyBad = parsed.some((p) => !freqOk(p.first) || !freqOk(p.second)) || nameBad.some(Boolean) || rows.length < 1;
  const add = () => setRows((o) => [...o, { name: `Encode ${o.length + 1}`.slice(0, 16), type: "dual", first: "500.0", second: "1000.0" }]);
  const save = () => {
    const out = rows.map((r, i) => ({ name: r.name, type: r.type, first: parsed[i].first, second: parsed[i].second }));
    if (edit((d) => { tt(d).encode = out; }, "Two Tone encode entries changed.")) onClose();
  };
  return (
    <Dialog title="Two Tone encode entries" onClose={onClose} actions={<><button class="btn sm alt" disabled={rows.length >= TT_ENC_MAX} onClick={add}>Add entry</button><span class="grow" /><button class="btn plain" onClick={onClose}>Cancel</button><button class="btn" disabled={anyBad} onClick={save}>Save</button></>}>
      <p class="small muted">{INFO.encode} There can be 1 to {TT_ENC_MAX} entries; names are 1 to 16 plain characters.</p>
      {rows.map((r, i) => (
        <div key={i} class="grid">
          <Field label={`Entry ${i + 1} name`} info={INFO.encode} error={nameBad[i] ? "1 to 16 characters." : null}><TextInput value={String(r.name)} maxLength={16} onInput={(x) => set(i, "name")(x.replace(/[^\x20-\x7e]/g, ""))} /></Field>
          <Field label="Type" info={INFO.encode}><Select value={String(r.type)} options={withCurrent(TYPES, String(r.type))} onChange={set(i, "type")} /></Field>
          <Field label="First tone (Hz)" info={INFO.freq} error={freqOk(parsed[i].first) ? null : "288.5 to 3106.8."}><TextInput inputMode="decimal" maxLength={6} value={String(r.first)} onInput={(x) => set(i, "first")(x.replace(/[^0-9.]/g, ""))} /></Field>
          <Field label="Second tone (Hz)" info={INFO.freq} error={freqOk(parsed[i].second) ? null : "288.5 to 3106.8."}><TextInput inputMode="decimal" maxLength={6} value={String(r.second)} onInput={(x) => set(i, "second")(x.replace(/[^0-9.]/g, ""))} /></Field>
          <div class="row"><ConfirmButton label="Remove" title={`Remove entry ${i + 1}?`} body="The entry is removed from the list when you save. Cancel the dialog to keep it." ok="Remove" disabled={rows.length <= 1} onYes={() => setRows((o) => o.filter((_, j) => j !== i))} /></div>
        </div>
      ))}
    </Dialog>
  );
}
