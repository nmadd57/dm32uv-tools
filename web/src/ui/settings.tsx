import { oneKeyFieldInfo, settingChoices, settingKind, settingRange } from "../core/codeplug";
import { Doc } from "../core/util";
import { SETTING_HELP, SETTING_SECTIONS, SETTING_TITLES } from "../help";
import { edit, useStore } from "../store";
import { useState } from "preact/hooks";
import { AprsGroup } from "./aprs";
import { DtmfGroup } from "./dtmf";
import { TwoToneGroup } from "./twotone";
import { Card, Dialog, Field, Group, Info, Select, Switch, TextInput } from "./kit";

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
      {other.length > 0 && <Group title="Other" sub="settings this app does not group yet">{other.map(control)}</Group>}
    </div>
  );
}
const OK_TITLES: Record<string, string> = { one_touch_call: "One touch call", fun_plus: "Fun+" };
const OK_HELP: Record<string, string> = {
  call_type: "What this one-touch key does: nothing (off), an analog call, or a digital (DMR) call.",
  call_object: "Who the key calls: the contact or ID number the radio uses. One touch call takes up to 65535, Fun+ up to 255.",
  digital_call_type: "For a digital call, the kind of call to send: private, group, message, call alert, radio check, remote monitor, active or kill.",
  sms: "The number of the canned message to send, for a message call.",
  operate_mode: "Call places a call; menu opens a radio menu.",
  menu_select: "The menu this Fun+ key opens when its operate mode is menu.",
  call_way: "Off, analog or digital, for a Fun+ key that places a call.",
};
const okLabel = (k: string) => k.replace(/_/g, " ");

function OneKey({ doc }: { doc: Doc }) {
  const [dlg, setDlg] = useState<[string, number] | null>(null);
  const one = doc.one_key as Record<string, Doc[]>;
  const summary = (r: Doc) => Object.entries(r).filter(([k]) => k !== "index").map(([, v]) => String(v)).join(" · ");
  return (
    <Group title="One-key operation" sub="One Touch Call and Fun+ keys">
      <p class="small muted">One Touch Call places a call with one key; Fun+ opens a menu or places a call from the keypad. Only the fields of an entry are edited: the radio's other bytes are left alone. The Analog Call table is not editable because the notes are unclear about its layout.</p>
      {Object.keys(one).map((t) => (
        <div key={t}>
          <h4 style="margin:.5rem 0 .25rem">{OK_TITLES[t] ?? t}</h4>
          <ul class="list">{one[t].map((r, i) => (
            <li class="btnrow" key={i} onClick={() => setDlg([t, i])}>
              <span class="n">{i + 1}</span><span class="main"><div class="l1">{OK_TITLES[t]} {i + 1}</div><div class="l2">{summary(r)}</div></span>
            </li>))}
          </ul>
        </div>
      ))}
      {dlg && <OneKeyDialog table={dlg[0]} at={dlg[1]} onClose={() => setDlg(null)} />}
    </Group>
  );
}

function OneKeyDialog({ table, at, onClose }: { table: string; at: number; onClose: () => void }) {
  const { loaded } = useStore();
  const cur = ((loaded!.doc.one_key as Record<string, Doc[]>)[table])[at];
  const info = oneKeyFieldInfo(table);
  const [v, setV] = useState<Doc>({ ...cur });
  const bad = info.some((f) => f.max !== undefined && !(Number.isInteger(Number(v[f.key])) && Number(v[f.key]) >= 0 && Number(v[f.key]) <= f.max));
  const save = () => {
    const out: Doc = {};
    for (const f of info) out[f.key] = f.max !== undefined ? Number(v[f.key]) : v[f.key];
    if (edit((d) => { Object.assign(((d.one_key as Record<string, Doc[]>)[table])[at], out); }, `${OK_TITLES[table]} ${at + 1} changed.`)) onClose();
  };
  return (
    <Dialog title={`${OK_TITLES[table]} ${at + 1}`} onClose={onClose} actions={<><span class="grow" /><button class="btn plain" onClick={onClose}>Cancel</button><button class="btn" disabled={bad} onClick={save}>Save</button></>}>
      <div class="grid">{info.map((f) => f.choices
        ? <Field key={f.key} label={okLabel(f.key)} info={OK_HELP[f.key]}><Select value={String(v[f.key])} options={f.choices.map((c) => [c, c])} onChange={(x) => setV((o) => ({ ...o, [f.key]: x }))} /></Field>
        : <Field key={f.key} label={`${okLabel(f.key)} (0-${f.max})`} info={OK_HELP[f.key]} error={bad && !(Number(v[f.key]) >= 0 && Number(v[f.key]) <= f.max! && Number.isInteger(Number(v[f.key]))) ? "A whole number in range." : undefined}>
            <TextInput type="number" inputMode="numeric" value={String(v[f.key])} onInput={(x) => setV((o) => ({ ...o, [f.key]: x }))} /></Field>)}
      </div>
    </Dialog>
  );
}

export { Info };
