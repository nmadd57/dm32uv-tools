import { DT_CHARS, DT_NUM } from "../core/codeplug";
import { Doc } from "../core/util";
import { edit, useStore } from "../store";
import { Draft, withCurrent } from "./inline";
import { Field, Group, Select, Switch } from "./kit";

const INFO: Record<string, string> = {
  side_tone: "Plays the DTMF tones in the radio's own speaker while it sends them.",
  pre_carrier: "How long the radio transmits before it starts sending digits, in milliseconds. Gives the other radio's receiver time to open.",
  first_digit: "How long the first digit is held, in milliseconds. A longer first digit helps a receiver that is slow to open.",
  send_duration: "How long each digit tone sounds, in milliseconds.",
  send_interval: "The gap between digits, in milliseconds.",
  auto_reset: "How many seconds the radio waits after the last DTMF activity before it resets its signalling state (1 to 255).",
  self_id: "This radio's own DTMF ID: exactly three digits.",
  ptt_id_up: "The code sent when you press PTT, up to 16 characters from 0-9, A-D, * and #.",
  ptt_id_down: "The code sent when you release PTT, up to 16 characters from 0-9, A-D, * and #.",
  stun_code: "The code that makes this radio stop transmitting and receiving when it hears it.",
  kill_code: "The code that disables this radio when it hears it.",
  group_code: "The character that stands for 'all radios in the group' in a DTMF call. Off means no group code.",
  interval_sign: "The character used to separate repeated digits in a code, so 11 can be sent as 1A1.",
  auto_answer: "What the radio does when it receives a DTMF call: nothing, play an alert tone, or play an alert tone and send an acknowledgement.",
  ptt_id_pause: "How many seconds the radio pauses between sending the PTT ID and the voice (0 = off, otherwise 5 to 75).",
  dial_min_duration: "The shortest time, in milliseconds, a dialled key must be held to count as a digit.",
  encode: "Sixteen stored DTMF codes, each up to 16 characters from 0-9, A-D, * and #. Choose one on the radio to send it.",
};
const LABEL: Record<string, string> = {
  pre_carrier: "Pre-carrier time (ms)", first_digit: "First digit time (ms)", send_duration: "Send duration (ms)", send_interval: "Send interval (ms)",
  auto_reset: "Auto reset time (s)", dial_min_duration: "Dial code minimum duration (ms)", ptt_id_pause: "PTT ID pause (s)",
};

const dt = (d: Doc): Doc => d.dtmf as Doc;
const clean = (v: string) => v.toUpperCase().replace(/[^0-9A-D*#]/g, "").slice(0, 16);
const numOptions = (key: string): number[] => { const n = DT_NUM.find((x) => x[0] === key)!; const out: number[] = []; for (let b = n[4]; b <= n[5]; b++) out.push(n[2] + n[3] * b); return out; };
const PAUSES = [0, ...Array.from({ length: 71 }, (_, i) => i + 5)];
const GROUPS: [string, string][] = [["off", "Off"], ...["A", "B", "C", "D", "*", "#"].map((c): [string, string] => [c, c])];
const SIGNS: [string, string][] = ["A", "B", "C", "D", "*", "#"].map((c): [string, string] => [c, c]);
const ANSWERS: [string, string][] = [["off", "Off"], ["alert_tone", "Alert tone"], ["alert_tone_and_ack", "Alert tone and ack"]];
const numSelect = (key: string, cur: unknown, all: number[]): [string, string][] => {
  const o = all.map((n): [string, string] => [String(n), key === "ptt_id_pause" && n === 0 ? "Off" : String(n)]);
  return withCurrent(o, String(cur));
};

/** DTMF signalling: timing, the self ID and the PTT ID, stun and kill codes, group code and sixteen stored encode entries (block 0x06). */
export function DtmfGroup() {
  const { loaded } = useStore();
  if (!loaded || !loaded.doc.dtmf || Object.keys(loaded.doc.dtmf as Doc).length === 0) return null;
  const d = dt(loaded.doc);
  const entries = (d.encode as string[]).filter((e) => e !== "").length;
  const set = (k: string, v: unknown) => edit((x) => { dt(x)[k] = v; });
  const setNum = (k: string) => (v: string) => set(k, v.startsWith("raw:") ? v : Number(v));
  const num = (k: string, all: number[]) => <Field key={k} label={LABEL[k]} info={INFO[k]}><Select value={String(d[k])} options={numSelect(k, d[k], all)} onChange={setNum(k)} /></Field>;
  const code = (k: string, label: string) => <Draft key={k} label={label} info={INFO[k]} maxLength={16} value={String(d[k])} clean={clean} check={() => null} commit={(t) => set(k, t)} />;
  const sel = (k: string, label: string, opts: [string, string][]) => <Field label={label} info={INFO[k]}><Select value={String(d[k])} options={withCurrent(opts, String(d[k]))} onChange={(v) => set(k, v)} /></Field>;
  return (
    <Group title="DTMF" sub={`${entries} stored code${entries === 1 ? "" : "s"}`}>
      <p class="small muted">DTMF signalling for analog channels: the tone timing, this radio's own ID, the PTT ID, stun and kill codes, and sixteen stored codes you can send. Bytes this app does not know about are left alone. The vendor software's "Special Call" code is not supported, because it is not stored in the radio's blocks we know.</p>
      <Switch label="Side tone" info={INFO.side_tone} checked={d.side_tone === true} onChange={(v) => set("side_tone", v)} />
      {num("pre_carrier", numOptions("pre_carrier"))}{num("first_digit", numOptions("first_digit"))}{num("send_duration", numOptions("send_duration"))}{num("send_interval", numOptions("send_interval"))}
      {num("auto_reset", numOptions("auto_reset"))}{num("dial_min_duration", numOptions("dial_min_duration"))}{num("ptt_id_pause", PAUSES)}
      <Draft label="Self ID (3 digits)" info={INFO.self_id} inputMode="numeric" maxLength={3} value={String(d.self_id)} clean={(x) => x.replace(/[^0-9]/g, "").slice(0, 3)}
        check={(t) => (/^[0-9]{3}$/.test(t) ? null : "Exactly three digits, 0 to 9.")} commit={(t) => set("self_id", t)} />
      {code("ptt_id_up", "PTT ID up code")}{code("ptt_id_down", "PTT ID down code")}{code("stun_code", "Stun code")}{code("kill_code", "Kill code")}
      {sel("group_code", "Group code", GROUPS)}{sel("interval_sign", "Interval sign", SIGNS)}{sel("auto_answer", "Auto answer", ANSWERS)}
      <Group title="Stored codes" sub="16 entries">
        <p class="small muted">{INFO.encode} Leave an entry empty to clear it. Allowed characters: {DT_CHARS}</p>
        {(d.encode as string[]).map((r, i) => (
          <Draft key={i} label={`Code ${i + 1}`} info={INFO.encode} maxLength={16} value={r} clean={clean} check={() => null}
            commit={(t) => edit((x) => { (dt(x).encode as string[])[i] = t; })} />
        ))}
      </Group>
    </Group>
  );
}
