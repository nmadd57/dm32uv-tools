import { oneKeyFieldInfo, settingChoices, settingKind, settingRange } from "../core/codeplug";
import { Doc } from "../core/util";
import { SETTING_HELP, SETTING_SECTIONS, SETTING_TITLES } from "../help";
import { edit, useStore } from "../store";
import { AprsGroup } from "./aprs";
import { DtmfGroup } from "./dtmf";
import { FiveToneGroup } from "./fivetone";
import { AnalogContactsGroup } from "./analogcontacts";
import { EncryptionKeysGroup } from "./encryptionkeys";
import { EmergencyGroup } from "./emergency";
import { Mdc1200Group } from "./mdc1200";
import { TwoToneGroup } from "./twotone";
import { Draft, numNorm, whole } from "./inline";
import { Card, Field, Group, Info, Select, Switch, TextInput } from "./kit";

const title = (k: string) => SETTING_TITLES[k] ?? k.replace(/_/g, " ");

export function Settings() {
  const { loaded } = useStore();
  if (!loaded) return <Card title="Settings">Read a radio or open a backup first (Radio tab).</Card>;
  const s = loaded.doc.settings as Record<string, unknown>;
  const set = (k: string, v: unknown) => edit((d) => { d.settings[k] = v; });
  const known = new Set(SETTING_SECTIONS.flatMap((x) => x[2]));
  const other = Object.keys(s).filter((k) => !known.has(k));
  const control = (k: string) => {
    const kind = settingKind(k), help = SETTING_HELP[k] ?? "No description yet.";
    if (kind === "bool") return <Switch key={k} label={title(k)} info={help} checked={s[k] === true} onChange={(v) => set(k, v)} />;
    if (kind === "enum") return <Field key={k} label={title(k)} info={help}><Select value={String(s[k])} options={settingChoices(k)!.map((c) => [c, c])} onChange={(v) => set(k, v)} /></Field>;
    if (kind === "int") { const r = settingRange(k); return <Field key={k} label={title(k)} info={help}><input type="number" min={r?.[0]} max={r?.[1]} value={String(s[k])} onInput={(e) => { const n = Number((e.target as HTMLInputElement).value); if (Number.isInteger(n)) set(k, n); }} />{r && <div class="muted small">{r[0]} to {r[1]}</div>}</Field>; }
    return <Field key={k} label={title(k)} info={help}><TextInput value={String(s[k] ?? "")} maxLength={13} onInput={(v) => set(k, v)} /></Field>;
  };
  return (
    <div class="stack">
      <p class="muted small">Each setting has an <span class="info" aria-hidden="true" style="pointer-events:none">i</span> button that explains it. Sections start collapsed.</p>
      {SETTING_SECTIONS.map(([name, sub, keys]) => <Group key={name} title={name} sub={sub}>{keys.filter((k) => k in s).map(control)}</Group>)}
      {loaded.doc.one_key && Object.keys(loaded.doc.one_key).length > 0 && <OneKey doc={loaded.doc} />}
      <AprsGroup />
      <DtmfGroup />
      <TwoToneGroup />
      <FiveToneGroup />
      <Mdc1200Group />
      <AnalogContactsGroup />
      <EncryptionKeysGroup />
      <EmergencyGroup />
      {other.length > 0 && <Group title="Other" sub="settings this app does not group yet">{other.map(control)}</Group>}
    </div>
  );
}
const OK_TITLES: Record<string, string> = { one_touch_call: "One touch call", fun_plus: "Fun+", analog_call: "Analog call" };
const OK_HELP: Record<string, string> = {
  call_type: "What this one-touch key does: nothing (off), an analog call, or a digital (DMR) call.",
  call_object: "Who the key calls: the contact or ID number the radio uses. One touch call takes up to 65535, Fun+ up to 255.",
  digital_call_type: "For a digital call, the kind of call to send: private, group, message, call alert, radio check, remote monitor, active or kill.",
  sms: "The number of the canned message to send, for a message call.",
  operate_mode: "Call places a call; menu opens a radio menu.",
  menu_select: "The menu this Fun+ key opens when its operate mode is menu.",
  call_way: "Off, analog or digital, for a Fun+ key that places a call.",
  call_id: "For an analog call key: which stored item to send, counting from 1 (0 = none). DTMF has 16 codes, Two Tone and Five Tone special calls 32 each. It must be 0 when the call type is off.",
};
const okLabel = (k: string) => k.replace(/_/g, " ");
/** The largest stored-item number an analog call key can point at, by call type. */
const AC_ID_MAX: Record<string, number> = { off: 0, dtmf: 16, two_tone: 32, five_tone: 32 };

function OneKey({ doc }: { doc: Doc }) {
  const one = doc.one_key as Record<string, Doc[]>;
  const summary = (r: Doc) => Object.entries(r).filter(([k]) => k !== "index").map(([, v]) => String(v)).join(" · ");
  const set = (t: string, i: number, k: string, v: unknown) => edit((d) => {
    const row = ((d.one_key as Record<string, Doc[]>)[t])[i];
    row[k] = v;
    if (t === "analog_call" && k === "call_type") row.call_id = 0;          // changing the type clears the stored-item number, as in the vendor software
  });
  const idMax = (t: string, r: Doc, f: { max?: number }) => (t === "analog_call" ? (AC_ID_MAX[String(r.call_type)] ?? f.max!) : f.max!);
  return (
    <Group title="One-key operation" sub="One Touch Call, Fun+ and Analog Call keys">
      <p class="small muted">One Touch Call places a call with one key; Fun+ opens a menu or places a call from the keypad. Only the fields of an entry are edited: the radio's other bytes are left alone. Analog Call keys send a stored DTMF code, Two Tone encode entry or Five Tone special call: pick the type, then the number (1-based) of the stored item. Changing the type clears the number, as in the vendor software.</p>
      {Object.keys(one).map((t) => {
        const info = oneKeyFieldInfo(t);
        return (
          <Group key={t} title={OK_TITLES[t] ?? t} sub={`${one[t].length} entries`}>
            {one[t].map((r, i) => (
              <Group key={i} title={`${OK_TITLES[t]} ${i + 1}`} sub={summary(r)}>
                {info.map((f) => f.choices
                  ? <Field key={f.key} label={okLabel(f.key)} info={OK_HELP[f.key]}><Select value={String(r[f.key])} options={f.choices.map((c) => [c, c])} onChange={(x) => set(t, i, f.key, x)} /></Field>
                  : <Draft key={`${f.key}:${t === "analog_call" ? String(r.call_type) : ""}`} label={`${okLabel(f.key)} (0-${idMax(t, r, f)})`} info={OK_HELP[f.key]} inputMode="numeric" norm={numNorm} value={String(r[f.key])}
                      check={(x) => (whole(x, 0, idMax(t, r, f)) ? null : "A whole number in range.")} commit={(x) => set(t, i, f.key, Number(x))} />)}
              </Group>
            ))}
          </Group>
        );
      })}
    </Group>
  );
}

export { Info };
