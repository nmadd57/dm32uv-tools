import { useState } from "preact/hooks";
import { decodeFreq, encodeFreq, checkAscii } from "../core/codec";
import { RC_MAX, RZ_MAX, RZ_MEMBERS } from "../core/codeplug";
import * as Ops from "../core/ops";
import { Doc } from "../core/util";
import { edit, useStore } from "../store";
import { ConfirmButton, Dialog, Field, Group, Select, Switch, TextInput } from "./kit";

const fmt = (v: unknown) => (typeof v === "number" ? String(v) : v === null || v === undefined ? "" : String(v));
const rdoc = (d: Doc): Doc => d.roaming as Doc;

const INFO = {
  auto: "When on, the radio moves between the repeaters in the selected roaming zone by itself as the signal changes.",
  timer: "How often, in minutes (1 to 255), the radio looks for a better repeater while roaming.",
  zone: "The roaming zone the radio uses. Each zone is a list of up to 16 roaming channels.",
  cc: "The DMR colour code of the repeater (0 to 15). It has to match the repeater.",
  slot: "The DMR time slot of the repeater, 1 or 2. It has to match the repeater.",
};

/** Roaming zones and roaming channels (blocks 0x65 and 0x66): the repeaters the radio hops between automatically. */
export function RoamingGroup() {
  const { loaded } = useStore();
  const [chDlg, setChDlg] = useState<number | "new" | null>(null);
  const [zoneDlg, setZoneDlg] = useState<number | "new" | null>(null);
  if (!loaded || !loaded.doc.roaming) return null;
  const r = rdoc(loaded.doc);
  const chans = r.channels as Doc[], zones = r.zones as Doc[];
  const setTimer = (x: string) => { const n = Number(x); if (Number.isInteger(n) && n >= 1 && n <= 255) edit((d) => { rdoc(d).timer = n; }, "Roaming timer changed."); };
  return (
    <Group title="Roaming" sub={`${chans.length} channels · ${zones.length} zones`}>
      <p class="small muted">Roaming lets the radio hop between repeaters by itself. Make roaming channels (a name, frequencies, colour code and time slot), group them into roaming zones, then choose the zone to use.</p>
      <Switch label="Auto roaming" info={INFO.auto} checked={r.auto_roaming === true} onChange={(v) => edit((d) => { rdoc(d).auto_roaming = v; }, v ? "Auto roaming on." : "Auto roaming off.")} />
      <div class="grid">
        <Field label="Timer (minutes)" info={INFO.timer}><TextInput inputMode="numeric" value={String(r.timer)} onInput={setTimer} /></Field>
        <Field label="Zone in use" info={INFO.zone}>
          <Select value={String(r.zone)} options={zones.length ? zones.map((z): [string, string] => [String(z.index), String(z.name)]) : [[String(r.zone), "(no zones)"]]}
            onChange={(x) => edit((d) => { rdoc(d).zone = Number(x); }, "Roaming zone selected.")} />
        </Field>
      </div>
      <h4>Roaming channels</h4>
      <ul class="list">{chans.map((c, i) => (
        <li class="btnrow" key={i} onClick={() => setChDlg(i)}>
          <span class="n">{String(c.index)}</span>
          <span class="main"><div class="l1">{String(c.name)}</div><div class="l2">{fmt(c.rx)} MHz{c.tx !== c.rx ? ` · TX ${fmt(c.tx)}` : ""} · CC {fmt(c.color_code)} · TS{fmt(c.slot)}</div></span>
        </li>
      ))}</ul>
      <div class="row"><button class="btn sm alt" disabled={chans.length >= RC_MAX} onClick={() => setChDlg("new")}>+ Roaming channel</button></div>
      <h4>Roaming zones</h4>
      <ul class="list">{zones.map((z, i) => (
        <li class="btnrow" key={i} onClick={() => setZoneDlg(i)}>
          <span class="n">{String(z.index)}</span>
          <span class="main"><div class="l1">{String(z.name)}{r.zone === z.index ? " (in use)" : ""}</div><div class="l2">{(z.channels as number[]).map((n) => String(chans[n - 1]?.name ?? `#${n}`)).join(", ") || "no channels"}</div></span>
        </li>
      ))}</ul>
      <div class="row"><button class="btn sm alt" disabled={zones.length >= RZ_MAX} onClick={() => setZoneDlg("new")}>+ Roaming zone</button></div>
      {chDlg !== null && <RoamChannelDialog index={chDlg} onClose={() => setChDlg(null)} />}
      {zoneDlg !== null && <RoamZoneDialog index={zoneDlg} onClose={() => setZoneDlg(null)} />}
    </Group>
  );
}

function RoamChannelDialog({ index, onClose }: { index: number | "new"; onClose: () => void }) {
  const { loaded } = useStore();
  const cur: Doc | null = index === "new" ? null : ((rdoc(loaded!.doc).channels as Doc[])[index]);
  const [v, setV] = useState<Doc>({ name: cur?.name ?? "", rx: cur?.rx ?? "", tx: cur?.tx ?? "", color_code: cur?.color_code ?? 1, slot: cur?.slot ?? 1 });
  const set = (k: string, x: unknown) => setV((o) => ({ ...o, [k]: x }));
  const errs: Record<string, string> = {};
  try { checkAscii(String(v.name), 16, "name"); if (!v.name) errs.name = "Give the channel a name."; } catch (e) { errs.name = (e as Error).message; }
  for (const k of ["rx", "tx"] as const) {
    if (k === "tx" && v.tx === "") continue;
    try { const n = Number(v[k]); if (v[k] === "" || !Number.isFinite(n)) throw new Error("Enter a frequency in MHz."); decodeFreq(encodeFreq(n)); } catch (e) { errs[k] = (e as Error).message; }
  }
  const cc = Number(v.color_code); if (!Number.isInteger(cc) || cc < 0 || cc > 15) errs.color_code = "0 to 15.";
  const bad = Object.keys(errs).length > 0;
  const save = () => {
    const rx = Number(v.rx), tx = v.tx === "" ? rx : Number(v.tx), slot = Number(v.slot);
    const ok = edit((d) => {
      if (index === "new") Ops.addRoamingChannel(d, String(v.name), rx, tx, cc, slot);
      else Object.assign((rdoc(d).channels as Doc[])[index], { name: String(v.name), rx, tx, color_code: cc, slot });
    }, index === "new" ? `Added roaming channel “${v.name}”.` : "Roaming channel changed.");
    if (ok) onClose();
  };
  const del = () => { if (index !== "new" && edit((d) => { Ops.removeRoamingChannels(d, [index + 1]); }, "Roaming channel deleted. Undo is in the top bar.")) onClose(); };
  return (
    <Dialog title={index === "new" ? "New roaming channel" : "Roaming channel"} onClose={onClose} actions={<>
      {index !== "new" && <ConfirmButton label="Delete" title="Delete this roaming channel?" body="It is removed from every roaming zone that lists it, and the later channels move up one number." onYes={del} />}
      <span class="grow" /><button class="btn plain" onClick={onClose}>Cancel</button><button class="btn" disabled={bad} onClick={save}>Save</button></>}>
      <Field label="Name" error={v.name ? errs.name : null}><TextInput value={String(v.name)} maxLength={16} onInput={(x) => set("name", x)} /></Field>
      <div class="grid">
        <Field label="RX MHz" error={v.rx !== "" ? errs.rx : null}><TextInput inputMode="decimal" value={fmt(v.rx)} onInput={(x) => set("rx", x)} /></Field>
        <Field label="TX MHz (blank = same as RX)" error={errs.tx}><TextInput inputMode="decimal" value={fmt(v.tx)} onInput={(x) => set("tx", x)} /></Field>
        <Field label="Colour code" info={INFO.cc} error={errs.color_code}><TextInput inputMode="numeric" value={fmt(v.color_code)} onInput={(x) => set("color_code", x)} /></Field>
        <Field label="Time slot" info={INFO.slot}><Select value={String(v.slot)} options={[["1", "TS1"], ["2", "TS2"]]} onChange={(x) => set("slot", Number(x))} /></Field>
      </div>
    </Dialog>
  );
}

function RoamZoneDialog({ index, onClose }: { index: number | "new"; onClose: () => void }) {
  const { loaded } = useStore();
  const chans = rdoc(loaded!.doc).channels as Doc[];
  const cur: Doc | null = index === "new" ? null : ((rdoc(loaded!.doc).zones as Doc[])[index]);
  const [name, setName] = useState<string>(String(cur?.name ?? ""));
  const [sel, setSel] = useState<number[]>([...((cur?.channels as number[]) ?? [])]);
  let err: string | null = null;
  try { checkAscii(name, 16, "zone name"); if (!name) err = "Give the zone a name."; if (sel.length > RZ_MEMBERS) err = `A roaming zone holds at most ${RZ_MEMBERS} channels.`; } catch (e) { err = (e as Error).message; }
  const toggle = (n: number) => setSel((s) => (s.includes(n) ? s.filter((x) => x !== n) : [...s, n]));
  const save = () => {
    const ok = edit((d) => {
      if (index === "new") Ops.addRoamingZone(d, name, sel);
      else { const z = (rdoc(d).zones as Doc[])[index]; z.name = name; z.channels = sel; }
    }, index === "new" ? `Added roaming zone “${name}”.` : "Roaming zone changed.");
    if (ok) onClose();
  };
  const del = () => { if (index !== "new" && edit((d) => { Ops.removeRoamingZones(d, [index + 1]); }, "Roaming zone deleted. Undo is in the top bar.")) onClose(); };
  return (
    <Dialog title={index === "new" ? "New roaming zone" : "Roaming zone"} onClose={onClose} actions={<>
      {index !== "new" && <ConfirmButton label="Delete" title="Delete this roaming zone?" body="The zone is removed. Its roaming channels stay. If it was the zone in use, zone 1 is selected." onYes={del} />}
      <span class="grow" /><button class="btn plain" onClick={onClose}>Cancel</button><button class="btn" disabled={!!err} onClick={save}>Save</button></>}>
      <Field label="Name" error={name ? err : null}><TextInput value={name} maxLength={16} onInput={setName} /></Field>
      <p class="muted small">{sel.length} of {RZ_MEMBERS} channels. They are tried in the order you tick them.</p>
      {chans.length === 0 && <p class="muted small">Add roaming channels first.</p>}
      <ul class="list" style="max-height:40dvh;overflow:auto">
        {chans.map((c) => <li key={String(c.index)}><input type="checkbox" id={`rz${c.index}`} checked={sel.includes(c.index as number)} onChange={() => toggle(c.index as number)} /><label for={`rz${c.index}`} class="main"><span class="n">{String(c.index)}</span> {String(c.name)}{sel.includes(c.index as number) ? ` · #${sel.indexOf(c.index as number) + 1}` : ""}</label></li>)}
      </ul>
    </Dialog>
  );
}
