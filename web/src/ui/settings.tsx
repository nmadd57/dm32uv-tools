import { settingChoices, settingKind, settingRange } from "../core/codeplug";
import { SETTING_HELP, SETTING_SECTIONS, SETTING_TITLES } from "../help";
import { edit, useStore } from "../store";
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
      {other.length > 0 && <Group title="Other" sub="settings this app does not group yet">{other.map(control)}</Group>}
    </div>
  );
}
export { Info };
