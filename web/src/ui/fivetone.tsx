import { FT_SC_N } from "../core/codeplug";
import { Doc } from "../core/util";
import { edit, useStore } from "../store";
import { Draft, withCurrent } from "./inline";
import { Field, Group, Select } from "./kit";

const INFO: Record<string, string> = {
  self_id: "This radio's own Five Tone ID: 1 to 5 symbols, 0 to 9 and A to F.",
  decode_standard: "The tone set the radio uses to decode incoming Five Tone calls.",
  decode_response: "What the radio does when it decodes a call addressed to it: nothing, an alert tone, or an alert tone and an acknowledgement.",
  pre_carrier: "How long the radio transmits before it starts the tones, in milliseconds (300 to 5000, in steps of 50).",
  auto_reset: "How many seconds the radio waits after the last Five Tone activity before it resets its signalling state (1 to 255).",
  delay_after_send: "The pause after the code has been sent, in milliseconds (10 to 2550, in steps of 10).",
  ptt_id_pause: "The pause after the PTT ID, in seconds: off, or 5 to 75.",
  messages: "Eight function codes. Each has a function (squelch, all call, emergency alarm, stun, kill, wake up or group call), the response when it is received, and a code of 1 to 12 symbols.",
  message_code: "1 to 12 symbols, 0 to 9 and A to F.",
  ptt_id: "A code the radio sends automatically: at the start (BOT) or at the end (EOT) of every transmission. Up to 16 symbols, empty for none.",
  encode_standard: "The tone set used to send the code.",
  tone_long: "How long each tone of the code sounds, in milliseconds (30 to 100, in steps of 10).",
  special_calls: "Up to 32 calls the radio can send. A call is off, an ANI call or a data transmission, with the other side's code, a delimiter, and a name.",
  other_side_code: "The code of the radio being called: up to 5 symbols, 0 to 9 and A to F.",
  delimiter: "A symbol sent in the middle of the code, or none.",
  data_code: "The code sent for a data transmission: up to 16 symbols, 0 to 9 and A to F.",
  call_type: "Off leaves the entry unused. ANI sends the radio's ID with the call. Data transmission sends the data code.",
  name: "A label for the call, up to 16 plain characters.",
};
const STANDARDS: [string, string][] = [["zvei1", "ZVEI1"], ["zvei2", "ZVEI2"], ["zvei3", "ZVEI3"], ["ccir1", "CCIR1"], ["ccir2", "CCIR2"], ["ccir3", "CCIR3"], ["eea", "EEA"], ["eia", "EIA"]];
const RESPONSES: [string, string][] = [["none", "None"], ["alert_tone", "Alert tone"], ["alert_tone_and_ack", "Alert tone and ack"]];
const FUNCS: [string, string][] = [["squelch", "Squelch"], ["all_call", "All call"], ["emergency_alarm", "Emergency alarm"], ["stun", "Stun"], ["kill", "Kill"], ["wake_up", "Wake up"], ["group_call", "Group call"]];
const CALLS: [string, string][] = [["off", "Off"], ["ani", "ANI"], ["data", "Data transmission"]];
const DELIMS: [string, string][] = [["none", "No pause in the middle"], ...[..."ABCDEF"].map((c): [string, string] => [c, c])];
const range = (lo: number, hi: number, step = 1) => { const out: [string, string][] = []; for (let v = lo; v <= hi; v += step) out.push([String(v), String(v)]); return out; };
const PRE = range(300, 5000, 50), RESET = range(1, 255), DELAY = range(10, 2550, 10), TONES = range(30, 100, 10);
const PAUSE: [string, string][] = [["0", "Off"], ...range(5, 75)];
const ft = (d: Doc): Doc => d.five_tone as Doc;
const symbols = (max: number) => (x: string) => x.toUpperCase().replace(/[^0-9A-F]/g, "").slice(0, max);
const symbolCheck = (lo: number, hi: number) => (t: string) => (t.length >= lo && t.length <= hi ? null : lo === hi ? `${lo} symbols, 0 to 9 and A to F.` : `${lo} to ${hi} symbols, 0 to 9 and A to F.`);
const asNum = (v: string): number | string => (v.startsWith("raw:") ? v : Number(v));

/** Five Tone signalling: ID and timing, eight message codes, PTT ID start and end, and 32 special calls (block 0x03, from 0x730). */
export function FiveToneGroup() {
  const { loaded } = useStore();
  if (!loaded || !loaded.doc.five_tone || Object.keys(loaded.doc.five_tone as Doc).length === 0) return null;
  const d = ft(loaded.doc);
  const msgs = d.messages as Doc[], calls = d.special_calls as Doc[];
  const set = (k: string, v: unknown) => edit((x) => { ft(x)[k] = v; });
  const setMsg = (i: number, k: string, v: unknown) => edit((x) => { (ft(x).messages as Doc[])[i][k] = v; });
  const setPtt = (key: string, k: string, v: unknown) => edit((x) => { (ft(x)[key] as Doc)[k] = v; });
  const setCall = (i: number, k: string, v: unknown) => edit((x) => { (ft(x).special_calls as Doc[])[i][k] = v; });
  const pick = (label: string, info: string, cur: unknown, opts: [string, string][], on: (v: string) => void) =>
    <Field label={label} info={info}><Select value={String(cur)} options={withCurrent(opts, String(cur))} onChange={on} /></Field>;
  const used = calls.filter((c) => c.call_type !== "off").length;
  return (
    <Group title="Five Tone" sub={`${used} special call${used === 1 ? "" : "s"}`}>
      <p class="small muted">Five Tone signalling for analog channels: this radio's ID and timing, the function codes it understands, the codes it sends at the start and end of a transmission, and up to {FT_SC_N} special calls. Bytes this app does not know about are left as they are. Side tone and first delay time are not editable here: the vendor software stores both in the same byte, so it is not known which is which.</p>
      <Draft label="Self ID" info={INFO.self_id} maxLength={5} value={String(d.self_id)} clean={symbols(5)} check={symbolCheck(1, 5)} commit={(t) => set("self_id", t)} />
      {pick("Decode standard", INFO.decode_standard, d.decode_standard, STANDARDS, (v) => set("decode_standard", v))}
      {pick("Decode response", INFO.decode_response, d.decode_response, RESPONSES, (v) => set("decode_response", v))}
      {pick("Pre-carrier time (ms)", INFO.pre_carrier, d.pre_carrier, PRE, (v) => set("pre_carrier", asNum(v)))}
      {pick("Auto reset time (s)", INFO.auto_reset, d.auto_reset, RESET, (v) => set("auto_reset", asNum(v)))}
      {pick("Delay time after send (ms)", INFO.delay_after_send, d.delay_after_send, DELAY, (v) => set("delay_after_send", asNum(v)))}
      {pick("PTT ID pause (s)", INFO.ptt_id_pause, d.ptt_id_pause, PAUSE, (v) => set("ptt_id_pause", asNum(v)))}
      <Group title="Message codes" sub="8 entries">
        <p class="small muted">{INFO.messages}</p>
        {msgs.map((m, i) => (
          <Group key={i} title={`Message ${i + 1}`} sub={`${m.function}${m.code ? ` · ${m.code}` : ""}`}>
            {pick("Function", INFO.messages, m.function, FUNCS, (v) => setMsg(i, "function", v))}
            {pick("Response", INFO.decode_response, m.response, RESPONSES, (v) => setMsg(i, "response", v))}
            <Draft label="Code" info={INFO.message_code} maxLength={12} value={String(m.code)} clean={symbols(12)} check={symbolCheck(1, 12)} commit={(t) => setMsg(i, "code", t)} />
          </Group>
        ))}
      </Group>
      {(["bot", "eot"] as const).map((key) => {
        const e = d[key] as Doc;
        const title = key === "bot" ? "PTT ID start (BOT)" : "PTT ID end (EOT)";
        return (
          <Group key={key} title={title} sub={String(e.id) || "none"}>
            <Draft label="ID" info={INFO.ptt_id} maxLength={16} value={String(e.id)} clean={symbols(16)} check={symbolCheck(0, 16)} commit={(t) => setPtt(key, "id", t)} />
            {pick("Encode standard", INFO.encode_standard, e.standard, STANDARDS, (v) => setPtt(key, "standard", v))}
            {pick("Tone length (ms)", INFO.tone_long, e.tone_long, TONES, (v) => setPtt(key, "tone_long", asNum(v)))}
          </Group>
        );
      })}
      <Group title="Special calls" sub={`${used} of ${FT_SC_N} in use`}>
        <p class="small muted">{INFO.special_calls}</p>
        {calls.map((c, i) => (
          <Group key={i} title={`Call ${i + 1}`} sub={c.call_type === "off" ? "off" : `${c.name || "-"} · ${c.call_type}`}>
            {pick("Call type", INFO.call_type, c.call_type, CALLS, (v) => setCall(i, "call_type", v))}
            <Draft label="Name" info={INFO.name} maxLength={16} value={String(c.name)} clean={(x) => x.replace(/[^\x20-\x7e]/g, "").slice(0, 16)} check={() => null} commit={(t) => setCall(i, "name", t)} />
            <Draft label="Other side code" info={INFO.other_side_code} maxLength={5} value={String(c.other_side_code)} clean={symbols(5)} check={symbolCheck(0, 5)} commit={(t) => setCall(i, "other_side_code", t)} />
            {pick("Middle delimiter", INFO.delimiter, c.delimiter, DELIMS, (v) => setCall(i, "delimiter", v))}
            {pick("Encode standard", INFO.encode_standard, c.standard, STANDARDS, (v) => setCall(i, "standard", v))}
            {pick("Tone length (ms)", INFO.tone_long, c.tone_long, TONES, (v) => setCall(i, "tone_long", asNum(v)))}
            <Draft label="Data transmission code" info={INFO.data_code} maxLength={16} value={String(c.data_code)} clean={symbols(16)} check={symbolCheck(0, 16)} commit={(t) => setCall(i, "data_code", t)} />
          </Group>
        ))}
      </Group>
    </Group>
  );
}
