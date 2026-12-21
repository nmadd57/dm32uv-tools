import { TT_ENC_MAX, TT_TIME } from "../core/codeplug";
import { Doc } from "../core/util";
import { edit, useStore } from "../store";
import { Draft, numNorm, withCurrent } from "./inline";
import { ConfirmButton, Field, Group, Select, Switch } from "./kit";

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
const timeOptions = (key: string): number[] => { const t = TT_TIME.find((x) => x[0] === key)!; const out: number[] = []; for (let b = t[2]; b <= t[3]; b++) out.push(b * 100); return out; };
const AUTO = Array.from({ length: 255 }, (_, i) => i + 1);
const tt = (d: Doc): Doc => d.two_tone as Doc;
/** Text typed for a frequency: digits and one dot; empty means "not valid yet". */
const freqText = (v: unknown) => (typeof v === "number" ? v.toFixed(1) : String(v));
const parseFreq = (s: string): number | string | null => (s.startsWith("raw:") ? s : /^\d{1,4}(\.\d)?$/.test(s) && Number.isFinite(Number(s)) ? Number(s) : null);
const freqOk = (v: number | string | null) => typeof v === "string" || (v !== null && v >= 288.5 && v <= 3106.8);

const freqCheck = (t: string) => (freqOk(parseFreq(t)) ? null : "288.5 to 3106.8, one decimal at most.");
const hzClean = (x: string) => x.replace(/[^0-9.]/g, "").slice(0, 6);
const TIMING = ["pre_carrier", "first_tone", "second_tone", "long_tone", "interval", "polite_wait"];

/** Two Tone signalling: timing, the four tone frequencies, the decode table and up to 32 encode entries (block 0x03). */
export function TwoToneGroup() {
  const { loaded } = useStore();
  if (!loaded || !loaded.doc.two_tone || Object.keys(loaded.doc.two_tone as Doc).length === 0) return null;
  const d = tt(loaded.doc);
  const enc = d.encode as Doc[], dec = d.decode as Doc[];
  const set = (k: string, v: unknown) => edit((x) => { tt(x)[k] = v; });
  const num = (k: string, all: number[]) => <Field key={k} label={LABEL[k]} info={INFO[k]}>
    <Select value={String(d[k])} options={withCurrent(all.map((n): [string, string] => [String(n), String(n)]), String(d[k]))} onChange={(v) => set(k, v.startsWith("raw:") ? v : Number(v))} /></Field>;
  const setDec = (i: number, k: string, v: string) => edit((x) => { (tt(x).decode as Doc[])[i][k] = v; });
  const setEnc = (i: number, k: string, v: unknown) => edit((x) => { (tt(x).encode as Doc[])[i][k] = v; });
  const add = () => edit((x) => { (tt(x).encode as Doc[]).push({ name: `Encode ${enc.length + 1}`.slice(0, 16), type: "dual", first: 500, second: 1000 }); });
  return (
    <Group title="Two Tone" sub={`${enc.length} encode entr${enc.length === 1 ? "y" : "ies"}`}>
      <p class="small muted">Two Tone signalling for analog channels: the tone timing and frequencies, the call formats the radio decodes, and the calls it can send. Bytes this app does not know about are left as they are.</p>
      {TIMING.map((k) => num(k, timeOptions(k)))}
      {LETTERS.map((k) => <Draft key={k} label={`${k.slice(-1).toUpperCase()} frequency (Hz)`} info={INFO.freq} inputMode="decimal" norm={numNorm} maxLength={6} value={freqText(d[k])}
        clean={hzClean} check={freqCheck} commit={(t) => set(k, parseFreq(t))} />)}
      {num("auto_reset", AUTO)}
      <Switch label="Idle ack" info={INFO.idle_ack} checked={d.idle_ack === true} onChange={(v) => set("idle_ack", v)} />
      <Switch label="Side tone" info={INFO.side_tone} checked={d.side_tone === true} onChange={(v) => set("side_tone", v)} />
      <Group title="Decode table" sub="4 rows">
        <p class="small muted">{INFO.decode}</p>
        {dec.map((r, i) => (
          <div key={i}>
            <Field label={`Row ${i + 1} format`} info={INFO.decode}><Select value={String(r.format)} options={withCurrent(FORMATS, String(r.format))} onChange={(v) => setDec(i, "format", v)} /></Field>
            <Field label={`Row ${i + 1} call type`} info={INFO.decode}><Select value={String(r.call_type)} options={withCurrent(CALLS, String(r.call_type))} onChange={(v) => setDec(i, "call_type", v)} /></Field>
            <Field label={`Row ${i + 1} reply`} info={INFO.decode}><Select value={String(r.reply)} options={withCurrent(REPLIES, String(r.reply))} onChange={(v) => setDec(i, "reply", v)} /></Field>
          </div>
        ))}
      </Group>
      <Group title="Encode entries" sub={`${enc.length} of ${TT_ENC_MAX}`}>
        <p class="small muted">{INFO.encode} There can be 1 to {TT_ENC_MAX} entries; names are 1 to 16 plain characters.</p>
        {enc.map((e, i) => (
          <Group key={i} title={`Entry ${i + 1}`} sub={`${e.name}`}>
            <Draft label="Name" info={INFO.encode} maxLength={16} value={String(e.name)} clean={(x) => x.replace(/[^\x20-\x7e]/g, "").slice(0, 16)}
              check={(t) => (t.length >= 1 && t.length <= 16 ? null : "1 to 16 characters.")} commit={(t) => setEnc(i, "name", t)} />
            <Field label="Type" info={INFO.encode}><Select value={String(e.type)} options={withCurrent(TYPES, String(e.type))} onChange={(v) => setEnc(i, "type", v)} /></Field>
            <Draft label="First tone (Hz)" info={INFO.freq} inputMode="decimal" norm={numNorm} maxLength={6} value={freqText(e.first)} clean={hzClean} check={freqCheck} commit={(t) => setEnc(i, "first", parseFreq(t))} />
            <Draft label="Second tone (Hz)" info={INFO.freq} inputMode="decimal" norm={numNorm} maxLength={6} value={freqText(e.second)} clean={hzClean} check={freqCheck} commit={(t) => setEnc(i, "second", parseFreq(t))} />
            <div class="row"><ConfirmButton label="Remove" title={`Remove entry ${i + 1}?`} body="The entry is removed from the list. Undo brings it back until you write." ok="Remove" disabled={enc.length <= 1}
              onYes={() => edit((x) => { (tt(x).encode as Doc[]).splice(i, 1); })} /></div>
          </Group>
        ))}
        <div class="row"><button class="btn sm alt" disabled={enc.length >= TT_ENC_MAX} onClick={add}>Add entry</button></div>
      </Group>
    </Group>
  );
}
