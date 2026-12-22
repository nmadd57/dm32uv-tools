import { DE_MAX, DE_ALARM_MODES, DE_ALARM_TYPES, isDigitalMode } from "../core/codeplug";
import * as Ops from "../core/ops";
import { Doc } from "../core/util";
import { edit, useStore } from "../store";
import { Draft, numNorm, whole } from "./inline";
import { ConfirmButton, Field, Group, Select, Switch } from "./kit";

const INFO = {
  systems: "Digital emergency systems: what the radio does when its emergency button is pressed on a digital channel. There can be up to 8. Each channel chooses one of them in its own settings.",
  name: "The name of this emergency system, 1 to 10 plain characters. No two systems can share a name.",
  type: "What the radio does on the air and on its speaker. None turns the system off; the other choices set whether the alarm is audible, silent, or sent with voice.",
  mode: "Emergency Alarm only sends an alarm, Alarm Call sends an alarm and then lets you talk, and Emergency Call goes straight to a call.",
  revert: "The digital channel the radio switches to when the alarm is sent. None keeps the current channel.",
  retries: "How many times the radio repeats the alarm if nobody answers (1 to 15). Used by the Emergency Alarm and Alarm Call modes.",
  hot: "How long the microphone stays open after the alarm, in seconds (10 to 120, in steps of 10).",
  calls: "The alarm call number: how many alarm calls the radio makes (1 to 255).",
  rx: "How long the radio listens for a reply after an alarm, in seconds (10 to 120, in steps of 10).",
  auto: "When on, the radio keeps making emergency calls by itself after the alarm.",
};
const de = (d: Doc): Doc => d.digital_emergency as Doc;
const label = (m: Map<number, string>) => (v: string) => v.replace(/_/g, " ").replace(/^./, (c) => c.toUpperCase());
const typeOpts = (cur: string): [string, string][] => [...(Array.from(DE_ALARM_TYPES.values()).includes(cur) ? [] : [[cur, cur] as [string, string]]), ...Array.from(DE_ALARM_TYPES.values()).map((v): [string, string] => [v, label(DE_ALARM_TYPES)(v)])];
const modeOpts = (cur: string): [string, string][] => [...(Array.from(DE_ALARM_MODES.values()).includes(cur) ? [] : [[cur, cur] as [string, string]]), ...Array.from(DE_ALARM_MODES.values()).map((v): [string, string] => [v, label(DE_ALARM_MODES)(v)])];
const secOpts = (cur: unknown): [string, string][] => [...(typeof cur === "number" ? [] : [[String(cur), String(cur)] as [string, string]]), ...Array.from({ length: 12 }, (_, i): [string, string] => [String((i + 1) * 10), `${(i + 1) * 10} s`])];

/** Digital emergency systems: up to 8 alarm setups (block 0x10; the encryption keys in the same block are never touched). */
export function EmergencyGroup() {
  const { loaded } = useStore();
  if (!loaded || !loaded.doc.digital_emergency || Object.keys(loaded.doc.digital_emergency as Doc).length === 0) return null;
  const systems = de(loaded.doc).systems as Doc[];
  const chans = loaded.doc.channels as Doc[];
  const set = (i: number, patch: Doc) => edit((x) => { Object.assign((de(x).systems as Doc[])[i], patch); });
  const add = () => edit((x) => {
    const list = de(x).systems as Doc[];
    const names = new Set(list.map((s) => s.name));
    let n = list.length + 1; while (names.has(`Sys ${n}`)) n++;
    list.push({ name: `Sys ${n}`, alarm_type: "none", alarm_mode: "emergency_call", revert_channel: 0, retries: 5, hot_mic: 10, alarm_call_number: 1, rx_duration: 10, auto_emergency_call: false });
  });
  const revertOpts = (cur: unknown): [string, string][] => {
    const digital = chans.filter((c) => isDigitalMode(c.mode as string));
    const known = cur === 0 || digital.some((c) => c.number === cur);
    return [["0", "None"], ...(known ? [] : [[String(cur), `#${cur} (not a digital channel)`] as [string, string]]), ...digital.map((c): [string, string] => [String(c.number), `${c.number}  ${c.name}`])];
  };
  return (
    <Group title="Digital Emergency" sub={`${systems.length} system${systems.length === 1 ? "" : "s"}`}>
      <p class="small muted">{INFO.systems} Values the radio holds that this app does not recognise are shown as they are and kept unless you change that field. The encryption keys stored beside these are never touched.</p>
      <Group title="Systems" sub={`${systems.length} of ${DE_MAX}`}>
        {systems.map((s, i) => (
          <Group key={i} title={`System ${i + 1}`} sub={s.slot === "unused" ? "unused slot" : `${s.name}`}>
            <Draft label="Name" info={INFO.name} maxLength={10} value={String(s.name)} clean={(x) => x.replace(/[^\x20-\x7e]/g, "").slice(0, 10)}
              check={(t) => (t.length < 1 || t.length > 10 ? "1 to 10 characters." : systems.some((o, j) => j !== i && o.name === t) ? "Another system already has this name." : null)}
              commit={(t) => set(i, { name: t })} />
            <Field label="Alarm type" info={INFO.type}><Select value={String(s.alarm_type)} options={typeOpts(String(s.alarm_type))} onChange={(v) => set(i, { alarm_type: v })} /></Field>
            <Field label="Alarm mode" info={INFO.mode}><Select value={String(s.alarm_mode)} options={modeOpts(String(s.alarm_mode))} onChange={(v) => set(i, { alarm_mode: v })} /></Field>
            <Field label="Revert channel" info={INFO.revert}><Select value={String(s.revert_channel)} options={revertOpts(s.revert_channel)} onChange={(v) => set(i, { revert_channel: Number(v) })} /></Field>
            <Draft label="Retries" info={INFO.retries} inputMode="numeric" norm={numNorm} value={String(s.retries)}
              check={(t) => (whole(t, 1, 15) ? null : "1 to 15.")} commit={(t) => set(i, { retries: Number(t) })} />
            <Field label="Hot mic duration" info={INFO.hot}><Select value={String(s.hot_mic)} options={secOpts(s.hot_mic)} onChange={(v) => set(i, { hot_mic: Number(v) })} /></Field>
            <Draft label="Alarm call number" info={INFO.calls} inputMode="numeric" norm={numNorm} value={String(s.alarm_call_number)}
              check={(t) => (whole(t, 1, 255) ? null : "1 to 255.")} commit={(t) => set(i, { alarm_call_number: Number(t) })} />
            <Field label="RX duration" info={INFO.rx}><Select value={String(s.rx_duration)} options={secOpts(s.rx_duration)} onChange={(v) => set(i, { rx_duration: Number(v) })} /></Field>
            <Switch label="Auto emergency call" info={INFO.auto} checked={s.auto_emergency_call === true} onChange={(v) => set(i, { auto_emergency_call: v })} />
            <div class="row"><ConfirmButton label="Remove" title={`Remove emergency system ${i + 1}?`} body="The system is removed and the ones after it move up. Channels that use it are set to none, and channels on a later system follow it up. Undo brings it back until you write." ok="Remove"
              onYes={() => edit((x) => { Ops.removeEmergencySystems(x, [i + 1]); })} /></div>
          </Group>
        ))}
        <div class="row"><button class="btn sm alt" disabled={systems.length >= DE_MAX} onClick={add}>Add system</button></div>
      </Group>
    </Group>
  );
}
