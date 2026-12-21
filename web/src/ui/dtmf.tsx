import { useState } from "preact/hooks";
import { DT_CHARS, DT_NUM } from "../core/codeplug";
import { Doc } from "../core/util";
import { edit, useStore } from "../store";
import { Dialog, Field, Group, Select, Switch, TextInput } from "./kit";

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
const withCurrent = (opts: [string, string][], cur: string): [string, string][] => (opts.some(([v]) => v === cur) ? opts : [...opts, [cur, `(radio value ${cur.replace("raw:", "")})`]]);
const numSelect = (key: string, cur: unknown, all: number[]): [string, string][] => {
  const o = all.map((n): [string, string] => [String(n), key === "ptt_id_pause" && n === 0 ? "Off" : String(n)]);
  return withCurrent(o, String(cur));
};

/** DTMF signalling: timing, the self ID and the PTT ID, stun and kill codes, group code and sixteen stored encode entries (block 0x06). */
export function DtmfGroup() {
  const { loaded } = useStore();
  const [dlg, setDlg] = useState<"settings" | "encode" | null>(null);
  if (!loaded || !loaded.doc.dtmf || Object.keys(loaded.doc.dtmf as Doc).length === 0) return null;
  const d = dt(loaded.doc);
  const entries = (d.encode as string[]).filter((e) => e !== "").length;
  return (
    <Group title="DTMF" sub={`${entries} stored code${entries === 1 ? "" : "s"}`}>
      <p class="small muted">DTMF signalling for analog channels: the tone timing, this radio's own ID, the PTT ID, stun and kill codes, and sixteen stored codes you can send. Bytes this app does not know about are left alone. The vendor software's "Special Call" code is not supported, because it is not stored in the radio's blocks we know.</p>
      <ul class="list">
        <li><span class="main"><div class="l1">Timing</div><div class="l2">pre-carrier {String(d.pre_carrier)} ms · first digit {String(d.first_digit)} ms · digit {String(d.send_duration)} ms · gap {String(d.send_interval)} ms · reset {String(d.auto_reset)} s · side tone {d.side_tone ? "on" : "off"}</div></span></li>
        <li><span class="main"><div class="l1">IDs and codes</div><div class="l2">self {String(d.self_id) || "-"} · PTT up {String(d.ptt_id_up) || "-"} · PTT down {String(d.ptt_id_down) || "-"} · stun {String(d.stun_code) || "-"} · kill {String(d.kill_code) || "-"}</div></span></li>
        <li><span class="main"><div class="l1">Behaviour</div><div class="l2">group code {String(d.group_code)} · interval sign {String(d.interval_sign)} · auto answer {String(d.auto_answer).replace(/_/g, " ")} · PTT ID pause {String(d.ptt_id_pause)} · dial minimum {String(d.dial_min_duration)} ms</div></span></li>
      </ul>
      <div class="row"><button class="btn sm alt" onClick={() => setDlg("settings")}>Edit DTMF…</button><button class="btn sm alt" onClick={() => setDlg("encode")}>Edit stored codes…</button></div>
      {dlg === "settings" && <SettingsDialog onClose={() => setDlg(null)} />}
      {dlg === "encode" && <EncodeDialog onClose={() => setDlg(null)} />}
    </Group>
  );
}

function SettingsDialog({ onClose }: { onClose: () => void }) {
  const { loaded } = useStore();
  const cur = dt(loaded!.doc);
  const [v, setV] = useState<Record<string, string>>(() => ({
    pre_carrier: String(cur.pre_carrier), first_digit: String(cur.first_digit), send_duration: String(cur.send_duration), send_interval: String(cur.send_interval),
    auto_reset: String(cur.auto_reset), dial_min_duration: String(cur.dial_min_duration), ptt_id_pause: String(cur.ptt_id_pause), self_id: String(cur.self_id),
    ptt_id_up: String(cur.ptt_id_up), ptt_id_down: String(cur.ptt_id_down), stun_code: String(cur.stun_code), kill_code: String(cur.kill_code),
    group_code: String(cur.group_code), interval_sign: String(cur.interval_sign), auto_answer: String(cur.auto_answer),
  }));
  const [tone, setTone] = useState(cur.side_tone === true);
  const set = (k: string) => (x: string) => setV((o) => ({ ...o, [k]: x }));
  const okSelf = /^[0-9]{3}$/.test(v.self_id) || v.self_id === String(cur.self_id);
  const save = () => {
    const out: Doc = { side_tone: tone, self_id: v.self_id };
    for (const k of ["pre_carrier", "first_digit", "send_duration", "send_interval", "auto_reset", "dial_min_duration", "ptt_id_pause"]) out[k] = v[k].startsWith("raw:") ? v[k] : Number(v[k]);
    for (const k of ["ptt_id_up", "ptt_id_down", "stun_code", "kill_code", "group_code", "interval_sign", "auto_answer"]) out[k] = v[k];
    if (edit((d) => { Object.assign(dt(d), out); }, "DTMF settings changed.")) onClose();
  };
  const num = (k: string, all: number[]) => <Field key={k} label={LABEL[k]} info={INFO[k]}><Select value={v[k]} options={numSelect(k, cur[k], all)} onChange={set(k)} /></Field>;
  const code = (k: string, label: string) => <Field key={k} label={label} info={INFO[k]}><TextInput value={v[k]} maxLength={16} onInput={(x) => set(k)(clean(x))} /></Field>;
  return (
    <Dialog title="DTMF" onClose={onClose} actions={<><span class="grow" /><button class="btn plain" onClick={onClose}>Cancel</button><button class="btn" disabled={!okSelf} onClick={save}>Save</button></>}>
      <div class="grid">
        <Switch label="Side tone" info={INFO.side_tone} checked={tone} onChange={setTone} />
        {num("pre_carrier", numOptions("pre_carrier"))}{num("first_digit", numOptions("first_digit"))}{num("send_duration", numOptions("send_duration"))}{num("send_interval", numOptions("send_interval"))}
        {num("auto_reset", numOptions("auto_reset"))}{num("dial_min_duration", numOptions("dial_min_duration"))}{num("ptt_id_pause", PAUSES)}
        <Field label="Self ID (3 digits)" info={INFO.self_id} error={okSelf ? null : "Exactly three digits, 0 to 9."}><TextInput inputMode="numeric" maxLength={3} value={v.self_id} onInput={(x) => set("self_id")(x.replace(/[^0-9]/g, "").slice(0, 3))} /></Field>
        {code("ptt_id_up", "PTT ID up code")}{code("ptt_id_down", "PTT ID down code")}{code("stun_code", "Stun code")}{code("kill_code", "Kill code")}
        <Field label="Group code" info={INFO.group_code}><Select value={v.group_code} options={withCurrent(GROUPS, v.group_code)} onChange={set("group_code")} /></Field>
        <Field label="Interval sign" info={INFO.interval_sign}><Select value={v.interval_sign} options={withCurrent(SIGNS, v.interval_sign)} onChange={set("interval_sign")} /></Field>
        <Field label="Auto answer" info={INFO.auto_answer}><Select value={v.auto_answer} options={withCurrent(ANSWERS, v.auto_answer)} onChange={set("auto_answer")} /></Field>
      </div>
    </Dialog>
  );
}

function EncodeDialog({ onClose }: { onClose: () => void }) {
  const { loaded } = useStore();
  const [rows, setRows] = useState<string[]>(() => [...(dt(loaded!.doc).encode as string[])]);
  const save = () => { if (edit((d) => { dt(d).encode = rows.slice(); }, "DTMF stored codes changed.")) onClose(); };
  return (
    <Dialog title="DTMF stored codes" onClose={onClose} actions={<><span class="grow" /><button class="btn plain" onClick={onClose}>Cancel</button><button class="btn" onClick={save}>Save</button></>}>
      <p class="small muted">{INFO.encode} Leave an entry empty to clear it. Allowed characters: {DT_CHARS}</p>
      <div class="grid">{rows.map((r, i) => (
        <Field key={i} label={`Code ${i + 1}`} info={INFO.encode}><TextInput value={r} maxLength={16} onInput={(x) => setRows((o) => o.map((y, j) => (j === i ? clean(x) : y)))} /></Field>
      ))}</div>
    </Dialog>
  );
}
