import { useRef, useState } from "preact/hooks";
import * as Bands from "../core/bands";
import { channelFieldInfo } from "../core/codeplug";
import { decodeFreq, decodeTone, encodeFreq, encodeTone, checkAscii } from "../core/codec";
import * as Csv from "../core/csvlists";
import * as Ops from "../core/ops";
import { Doc, asInt, isInt } from "../core/util";
import { HELP } from "../help";
import { edit, notify, setError, undo, useStore } from "../store";
import { Card, ConfirmButton, Dialog, Field, Group, Select, Switch, TextInput, download, stamp } from "./kit";
import { RoamingGroup } from "./roaming";
import { ShareDialog } from "./share";

const fmt = (v: unknown) => (typeof v === "number" ? String(v) : v === null || v === undefined ? "" : String(v));
const isDigital = (c: Doc) => c.mode === "digital" || c.mode === "fixed_digital";
const label = (k: string) => k.replace(/_/g, " ");
const BAND_KEY = "dm32.bandProfile";
const readBand = (): string => { try { const v = localStorage.getItem(BAND_KEY) ?? ""; return Bands.PROFILES.some((p) => p.id === v) ? v : ""; } catch { return ""; } };

export function Channels() {
  const { loaded } = useStore();
  const [editing, setEditing] = useState<number | null>(null);
  const [adding, setAdding] = useState<"analog" | "digital" | null>(null);
  const [zoneDlg, setZoneDlg] = useState<number | "new" | null>(null);
  const [q, setQ] = useState("");
  const [csv, setCsv] = useState(false);
  const [vfoDlg, setVfoDlg] = useState<string | null>(null);
  const [band, setBand] = useState(readBand);
  if (!loaded) return <Card title="Channels">Read a radio or open a backup first (Radio tab).</Card>;
  const doc = loaded.doc;
  const chans: Doc[] = doc.channels ?? [], zones: Doc[] = doc.zones ?? [];
  const inZone = new Set<number>(zones.flatMap((z) => z.channels as number[]));
  const unzoned = chans.filter((c) => !inZone.has(c.number));
  const match = (c: Doc) => !q || String(c.name).toLowerCase().includes(q.toLowerCase());
  const outside = band ? Bands.check(doc, band) : [];
  const outsideSet = new Set(outside.map((o) => o.number));
  const pickBand = (v: string) => { setBand(v); try { localStorage.setItem(BAND_KEY, v); } catch { /* storage may be blocked: the choice then lasts until reload */ } };
  const row = (c: Doc) => (
    <li class="btnrow" key={c.number} onClick={() => setEditing(c.number)}>
      <span class="n">{c.number}</span>
      <span class="main"><div class="l1">{c.name}</div><div class="l2">{fmt(c.rx)} MHz{c.tx !== c.rx && c.tx !== null ? ` · TX ${fmt(c.tx)}` : ""}{c.rx_tone ? ` · ${c.rx_tone}` : ""}</div></span>
      {c.forbid_tx === true && <span class="pill red" title="This channel forbids transmit: the radio will only receive on it">No TX</span>}
      {outsideSet.has(c.number) && <span class="pill red" title="TX is outside the selected band profile">TX out of band</span>}
      <span class={"pill" + (isDigital(c) ? " red" : "")}>{c.mode === "digital" ? `DMR CC${c.color_code} ${c.timeslot}` : c.mode}</span>
    </li>
  );
  return (
    <div class="stack">
      <div class="row">
        <input type="search" class="grow" placeholder="Search channels" aria-label="Search channels" value={q} onInput={(e) => setQ((e.target as HTMLInputElement).value)} />
        <button class="btn sm" onClick={() => setAdding("analog")}>+ Analog</button>
        <button class="btn sm alt" onClick={() => setAdding("digital")}>+ DMR</button>
        <ConfirmButton label="Block all TX" title="Block transmit on every channel?" ok="Block all" cls="btn sm alt"
          body={`All ${chans.length} channels will forbid transmit. Frequencies are kept. Afterwards you can allow individual channels (open a channel and tap “Allow transmit”) or all of them again, and you can undo it until you write to the radio.`}
          onYes={() => { edit((d) => { Ops.blockTransmit(d); }, "Transmit blocked on every channel."); }} />
        <button class="btn sm alt" onClick={() => edit((d) => { Ops.allowTransmit(d); }, "Transmit allowed on every channel.")}>Allow all TX</button>
        <button class="btn sm alt" onClick={() => setCsv(true)}>CSV</button>
      </div>
      <p class="muted small">{chans.length} channels in {zones.length} zones. Zones start collapsed; tap one to open it.</p>
      <Group title="Band check" sub={band ? `${outside.length} outside` : "off"} open={outside.length > 0}>
        <p class="small muted">A warning only: nothing is blocked. Pick the TX ranges of your radio's model variant (from the vendor software's list) and channels that transmit outside them are marked. The radio can't tell us its variant, so check your radio's documentation. Receiving is not limited.</p>
        <Field label="Model variant"><Select value={band} onChange={pickBand} options={[["", "Off"], ...Bands.PROFILES.map((p): [string, string] => [p.id, p.label])]} /></Field>
        {outside.length > 0 && <ul class="list">{outside.slice(0, 50).map((o) => <li class="btnrow" key={o.number} onClick={() => setEditing(o.number)}><span class="n">{o.number}</span><span class="main"><div class="l1">{o.name}</div><div class="l2">TX {o.tx} MHz</div></span></li>)}</ul>}
        {outside.length > 50 && <p class="small muted">…and {outside.length - 50} more.</p>}
      </Group>
      {doc.vfo && Object.keys(doc.vfo).length > 0 && (
        <Group title="VFO A / VFO B" sub="the radio's two free-tuning channels">
          <p class="small muted">The radio's VFOs are two free-tuning channels. You can change their frequencies, tones, power, bandwidth and mode here. They have no name, and the talk group of a digital VFO is set on the radio.</p>
          <ul class="list">{Object.keys(doc.vfo as Doc).map((w) => {
            const v = (doc.vfo as Doc)[w] as Doc;
            return (
              <li class="btnrow" key={w} onClick={() => setVfoDlg(w)}>
                <span class="n">{w.toUpperCase()}</span>
                <span class="main"><div class="l1">VFO {w.toUpperCase()}</div><div class="l2">{fmt(v.rx)} MHz{v.tx !== v.rx && v.tx !== null ? ` · TX ${fmt(v.tx)}` : v.tx === null ? " · no TX" : ""}{v.rx_tone ? ` · ${v.rx_tone}` : ""}</div></span>
                <span class={"pill" + (isDigital(v) ? " red" : "")}>{String(v.mode)}</span>
              </li>
            );
          })}</ul>
        </Group>
      )}
      <RoamingGroup />
      {zones.map((z, zi) => {
        const members = chans.filter((c) => (z.channels as number[]).includes(c.number) && match(c));
        if (q && !members.length) return null;
        return (
          <Group key={zi} title={z.name} sub={`${(z.channels as number[]).length} channels`} open={!!q}>
            <div class="row" style="margin-bottom:.5rem"><button class="btn sm alt" onClick={() => setZoneDlg(zi)}>Edit zone</button>
              <ConfirmButton label="Block transmit" title={`Block transmit on all of “${z.name}”?`} ok="Block transmit" cls="btn sm alt"
                body={`All ${(z.channels as number[]).length} channels in this zone will forbid transmit. Their frequencies are kept, and you can allow any of them again or undo it until you write to the radio.`}
                onYes={() => { edit((d) => { Ops.blockTransmit(d, z.channels as number[]); }, `Transmit blocked on ${(z.channels as number[]).length} channels in “${z.name}”.`); }} />
              <button class="btn sm alt" onClick={() => edit((d) => { Ops.allowTransmit(d, z.channels as number[]); }, `Transmit allowed on the channels in “${z.name}”.`)}>Allow transmit</button></div>
            <ul class="list">{members.map(row)}</ul>
          </Group>
        );
      })}
      {unzoned.filter(match).length > 0 && <Group title="Not in any zone" sub={`${unzoned.length} channels`} open={!!q}><ul class="list">{unzoned.filter(match).map(row)}</ul></Group>}
      <div class="row"><button class="btn sm alt" onClick={() => setZoneDlg("new")}>+ New zone</button></div>
      {editing !== null && <ChannelDialog number={editing} onClose={() => setEditing(null)} />}
      {adding && <AddChannelDialog kind={adding} onClose={() => setAdding(null)} />}
      {zoneDlg !== null && <ZoneDialog index={zoneDlg} onClose={() => setZoneDlg(null)} />}
      {csv && <ListsCsvDialog onClose={() => setCsv(false)} />}
      {vfoDlg && <VfoDialog which={vfoDlg} onClose={() => setVfoDlg(null)} />}
    </div>
  );
}

function VfoDialog({ which, onClose }: { which: string; onClose: () => void }) {
  const { loaded } = useStore();
  const cur: Doc = (loaded!.doc.vfo as Doc)[which] as Doc;
  const [v, setV] = useState<Doc>({ ...cur });
  const set = (k: string, val: unknown) => setV((o) => ({ ...o, [k]: val }));
  const errs: Record<string, string> = {};
  for (const k of ["rx", "tx"] as const) { try { if (!(k === "tx" && (v[k] === null || v[k] === ""))) { const n = Number(v[k]); if (!Number.isFinite(n)) throw new Error("not a number"); decodeFreq(encodeFreq(n)); } } catch (e) { errs[k] = (e as Error).message; } }
  for (const k of ["rx_tone", "tx_tone"] as const) { try { if (v[k]) decodeTone(encodeTone(v[k])); } catch (e) { errs[k] = (e as Error).message; } }
  const bad = Object.keys(errs).length > 0;
  const modes = ["analog", "digital"]; if (!modes.includes(String(cur.mode))) modes.push(String(cur.mode));
  const save = () => {
    const out: Doc = { ...v };
    for (const k of ["rx", "tx"]) out[k] = out[k] === "" || out[k] === null ? (k === "tx" ? null : out[k]) : Number(out[k]);
    for (const k of ["rx_tone", "tx_tone"]) if (out[k] === "") out[k] = null;
    if (edit((d) => { Object.assign((d.vfo as Doc)[which] as Doc, out); }, `VFO ${which.toUpperCase()} changed.`)) onClose();
  };
  return (
    <Dialog title={`VFO ${which.toUpperCase()}`} onClose={onClose} actions={<><span class="grow" /><button class="btn plain" onClick={onClose}>Cancel</button><button class="btn" disabled={bad} onClick={save}>Save</button></>}>
      <Field label="Mode" info="Analog (FM) or digital (DMR). Switching to digital resets the color code to 1 and the time slot to TS1; set the talk group on the radio."><Select value={String(v.mode)} options={modes.map((x) => [x, x])} onChange={(x) => set("mode", x)} /></Field>
      <div class="grid">
        <Field label="RX MHz" error={errs.rx}><TextInput inputMode="decimal" value={fmt(v.rx)} onInput={(x) => set("rx", x)} /></Field>
        <Field label="TX MHz (blank = no transmit)" error={errs.tx}><TextInput inputMode="decimal" value={fmt(v.tx)} onInput={(x) => set("tx", x)} /></Field>
        <Field label="RX tone" error={errs.rx_tone}><TextInput value={fmt(v.rx_tone)} placeholder="100.0 or D023N" onInput={(x) => set("rx_tone", x)} /></Field>
        <Field label="TX tone" error={errs.tx_tone}><TextInput value={fmt(v.tx_tone)} placeholder="100.0 or D023N" onInput={(x) => set("tx_tone", x)} /></Field>
        <Field label="Power"><Select value={String(v.power)} options={["low", "mid", "high"].map((x) => [x, x])} onChange={(x) => set("power", x)} /></Field>
        <Field label="Bandwidth"><Select value={String(v.bandwidth)} options={["12.5k", "25k"].map((x) => [x, x])} onChange={(x) => set("bandwidth", x)} /></Field>
      </div>
    </Dialog>
  );
}

function ChannelDialog({ number, onClose }: { number: number; onClose: () => void }) {
  const { loaded } = useStore();
  const doc = loaded!.doc;
  const cur: Doc = (doc.channels as Doc[]).find((c) => c.number === number)!;
  const [v, setV] = useState<Doc>({ ...cur });
  const [share, setShare] = useState(false);
  const digital = isDigital(v);
  const fields = channelFieldInfo().filter((f) => !f.family || (digital ? f.family === "digital" : f.family === "analog"));
  const set = (k: string, val: unknown) => setV((o) => ({ ...o, [k]: val }));
  const errs: Record<string, string> = {};
  try { checkAscii(String(v.name ?? ""), 16, "name"); } catch (e) { errs.name = (e as Error).message; }
  for (const k of ["rx", "tx"] as const) { try { if (!(k === "tx" && (v[k] === null || v[k] === ""))) { const n = Number(v[k]); if (!Number.isFinite(n)) throw new Error("not a number"); decodeFreq(encodeFreq(n)); } } catch (e) { errs[k] = "Enter a frequency in MHz, such as 146.520 (" + (e as Error).message + ")"; } }
  for (const k of ["rx_tone", "tx_tone"] as const) { try { if (v[k]) decodeTone(encodeTone(v[k])); } catch (e) { errs[k] = (e as Error).message; } }
  const bad = Object.keys(errs).length > 0;
  const tgs: Doc[] = doc.talk_groups ?? [], rxg: Doc[] = doc.rx_groups ?? [], sls: Doc[] = doc.scan_lists ?? [];
  const common = ["power", "bandwidth", "squelch", "scan_add", "forbid_tx"];
  const save = () => {
    const out: Doc = { ...v };
    for (const k of ["rx", "tx"]) out[k] = out[k] === "" || out[k] === null ? (k === "tx" ? null : out[k]) : Number(out[k]);
    for (const k of ["rx_tone", "tx_tone"]) if (out[k] === "") out[k] = null;
    if (edit((d) => { Object.assign((d.channels as Doc[]).find((c) => c.number === number)!, out); }, "Channel changed.")) onClose();
  };
  const remove = () => { if (edit((d) => { Ops.removeChannels(d, [number]); }, `Deleted channel ${number}. Undo is in the top bar.`)) onClose(); };
  const ctl = (f: ReturnType<typeof channelFieldInfo>[number]) => {
    const val = v[f.key];
    if (f.kind === "bool") return <Switch key={f.key} label={label(f.key)} checked={val === true} onChange={(b) => set(f.key, b)} />;
    if (f.kind === "enum") return <Field key={f.key} label={label(f.key)}><Select value={String(val)} options={f.choices!.map((c) => [c, c])} onChange={(x) => set(f.key, x)} /></Field>;
    return <Field key={f.key} label={label(f.key)}><TextInput type="number" inputMode="numeric" value={fmt(val)} onInput={(x) => set(f.key, x === "" ? 0 : Number(x))} /></Field>;
  };
  const emNames: string[] = (((doc.digital_emergency as Doc | undefined)?.systems as Doc[] | undefined) ?? []).map((x) => String(x.name));
  const emOptions: [string, string][] = [["0", "None"], ...emNames.map((nm, i): [string, string] => [String(i + 1), `${i + 1} ${nm}`])];
  const known = new Set([...common, "emergency_indicator", "emergency_ack", "emergency_system", "aprs_report_channel", "color_code", "timeslot", "rx_group", "scan_list", "radio_id_index", "encryption", "encryption_key"]);
  return (
    <Dialog title={`Channel ${number}`} onClose={onClose} actions={<>
      {cur.forbid_tx === true
        ? <button class="btn sm alt" onClick={() => { if (edit((d) => { Ops.allowTransmit(d, [number]); }, `Transmit allowed on “${cur.name}”.`)) onClose(); }}>Allow transmit</button>
        : <ConfirmButton label="Block transmit" title="Block transmit on this channel?" ok="Block transmit" cls="btn sm alt"
            body={`“${cur.name}” will forbid transmit: the radio will only receive on it. Its frequencies are kept, and you can allow it again or undo it until you write to the radio.`}
            onYes={() => { if (edit((d) => { Ops.blockTransmit(d, [number]); }, `Transmit blocked on “${cur.name}”.`)) onClose(); }} />}
      <ConfirmButton label="Delete" title="Delete this channel?" body={`“${cur.name}” will be removed from the channel list and from every zone and scan list. You can undo it until you write to the radio.`} onYes={remove} />
      <button class="btn sm alt" onClick={() => setShare(true)}>Share via QR</button>
      <span class="grow" /><button class="btn plain" onClick={onClose}>Cancel</button><button class="btn" disabled={bad} onClick={save}>Save</button></>}>
      {share && <ShareDialog initial={{ channels: [number] }} onClose={() => setShare(false)} />}
      <Field label="Name" info={HELP.CHANNEL_NAME} error={errs.name}><TextInput value={String(v.name ?? "")} maxLength={16} onInput={(x) => set("name", x)} /></Field>
      <div class="grid">
        <Field label="RX MHz" error={errs.rx}><TextInput inputMode="decimal" value={fmt(v.rx)} onInput={(x) => set("rx", x)} /></Field>
        <Field label="TX MHz (blank = same)" error={errs.tx}><TextInput inputMode="decimal" value={fmt(v.tx)} onInput={(x) => set("tx", x)} /></Field>
        <Field label="RX tone" error={errs.rx_tone}><TextInput value={fmt(v.rx_tone)} placeholder="100.0 or D023N" onInput={(x) => set("rx_tone", x)} /></Field>
        <Field label="TX tone" error={errs.tx_tone}><TextInput value={fmt(v.tx_tone)} placeholder="100.0 or D023N" onInput={(x) => set("tx_tone", x)} /></Field>
        <Field label="Power"><Select value={String(v.power)} options={["low", "mid", "high"].map((x) => [x, x])} onChange={(x) => set("power", x)} /></Field>
        <Field label="Bandwidth"><Select value={String(v.bandwidth)} options={["12.5k", "25k"].map((x) => [x, x])} onChange={(x) => set("bandwidth", x)} /></Field>
      </div>
      {digital && (
        <div class="grid">
          <Field label="Color code (0-15)"><TextInput type="number" inputMode="numeric" value={fmt(v.color_code)} onInput={(x) => set("color_code", Number(x))} /></Field>
          <Field label="APRS report channel" info="Which of the eight APRS report channels (Settings → APRS) this digital channel sends its position reports on. It only matters when the channel's APRS report mode is on."><Select value={String(v.aprs_report_channel ?? 0)} options={Array.from({ length: 8 }, (_, i): [string, string] => [String(i), String(i + 1)]).concat(isInt(v.aprs_report_channel) && (v.aprs_report_channel as number) > 7 ? [[String(v.aprs_report_channel), `${v.aprs_report_channel} (outside 1-8)`]] : [])} onChange={(x) => set("aprs_report_channel", Number(x))} /></Field>
          <Field label="Time slot"><Select value={String(v.timeslot)} options={[["TS1", "TS1"], ["TS2", "TS2"]]} onChange={(x) => set("timeslot", x)} /></Field>
          <Field label="Transmit talk group"><Select value={String(v.tx_contact ?? 0)} options={[["0", "none"], ...tgs.map((t): [string, string] => [String(t.index), `${t.name} (${t.id})`])]} onChange={(x) => set("tx_contact", Number(x))} /></Field>
          <Field label="Receive group" info="The list of talk groups this channel listens to. “none” hears every group the repeater sends."><Select value={String(isInt(v.rx_group) ? v.rx_group : v.rx_group ?? 0)} options={[["0", "none"], ...rxg.map((g): [string, string] => [String(g.index), String(g.name)])]} onChange={(x) => set("rx_group", Number(x))} /></Field>
        </div>
      )}
      <Field label="Scan list" info="Which scan list this channel belongs to."><Select value={String(v.scan_list ?? 0)} options={[["0", "none"], ...sls.map((s): [string, string] => [String(s.index), String(s.name)])]} onChange={(x) => set("scan_list", Number(x))} /></Field>
      <div class="grid">
        <Switch label="Emergency indicator" info="Marks this channel as an emergency channel on the radio." checked={v.emergency_indicator === true} onChange={(b) => set("emergency_indicator", b)} />
        <Switch label="Emergency acknowledge" info="Whether the radio expects an acknowledgement when an emergency call is made on this channel." checked={v.emergency_ack === true} onChange={(b) => set("emergency_ack", b)} />
        {digital && <Field label="Emergency system" info="Which digital emergency system (Settings → Digital emergency) this channel uses. Only digital channels have one.">
          <Select value={String(v.emergency_system ?? 0)} options={emOptions.some(([k]) => k === String(v.emergency_system ?? 0)) ? emOptions : [...emOptions, [String(v.emergency_system), `${v.emergency_system} (no such system)`]]} onChange={(x) => set("emergency_system", Number(x))} />
        </Field>}
      </div>
      <Group title="More fields" flat>
        <div class="grid">{fields.filter((f) => !known.has(f.key) || ["squelch", "scan_add", "forbid_tx"].includes(f.key)).map(ctl)}</div>
      </Group>
    </Dialog>
  );
}

function AddChannelDialog({ kind, onClose }: { kind: "analog" | "digital"; onClose: () => void }) {
  const { loaded } = useStore();
  const tgs: Doc[] = loaded!.doc.talk_groups ?? [];
  const [name, setName] = useState(""); const [rx, setRx] = useState(""); const [tx, setTx] = useState("");
  const [tone, setTone] = useState(""); const [cc, setCc] = useState("1"); const [slot, setSlot] = useState("TS1"); const [tg, setTg] = useState("0");
  let err: string | null = null;
  try { checkAscii(name, 16, "name"); if (!name) throw new Error("Give the channel a name."); const n = Number(rx); if (!rx || !Number.isFinite(n)) throw new Error("Enter the receive frequency in MHz."); encodeFreq(n); if (tx) encodeFreq(Number(tx)); if (tone) encodeTone(tone); } catch (e) { err = (e as Error).message; }
  const add = () => {
    const f = tx ? Number(tx) : null;
    const ok = edit((d) => {
      if (kind === "analog") Ops.addChannel(d, name, Number(rx), f, tone ? { rx_tone: tone, tx_tone: tone } : {});
      else Ops.addDmrChannel(d, name, Number(rx), f, { colorCode: Number(cc), timeslot: slot, tg: Number(tg) || null });
    }, `Added “${name}”.`);
    if (ok) onClose();
  };
  return (
    <Dialog title={kind === "analog" ? "Add an analog channel" : "Add a DMR channel"} onClose={onClose} actions={<><button class="btn plain" onClick={onClose}>Cancel</button><button class="btn" disabled={!!err} onClick={add}>Add</button></>}>
      <Field label="Name" info={HELP.CHANNEL_NAME}><TextInput value={name} maxLength={16} onInput={setName} /></Field>
      <div class="grid">
        <Field label="RX MHz"><TextInput inputMode="decimal" value={rx} onInput={setRx} /></Field>
        <Field label="TX MHz (blank = same)"><TextInput inputMode="decimal" value={tx} onInput={setTx} /></Field>
        {kind === "analog" ? <Field label="TX tone"><TextInput value={tone} placeholder="100.0 or D023N" onInput={setTone} /></Field> : <>
          <Field label="Color code (0-15)"><TextInput type="number" value={cc} onInput={setCc} /></Field>
          <Field label="Time slot"><Select value={slot} options={[["TS1", "TS1"], ["TS2", "TS2"]]} onChange={setSlot} /></Field>
          <Field label="Transmit talk group"><Select value={tg} options={[["0", "none"], ...tgs.map((t): [string, string] => [String(t.index), `${t.name} (${t.id})`])]} onChange={setTg} /></Field></>}
      </div>
      {err && name && rx && <div class="err-text">{err}</div>}
    </Dialog>
  );
}

function ZoneDialog({ index, onClose }: { index: number | "new"; onClose: () => void }) {
  const { loaded } = useStore();
  const doc = loaded!.doc;
  const chans: Doc[] = doc.channels ?? [];
  const cur: Doc | null = index === "new" ? null : (doc.zones as Doc[])[index];
  const [name, setName] = useState<string>(cur?.name ?? "");
  const [sel, setSel] = useState<Set<number>>(new Set(cur?.channels ?? []));
  const [q, setQ] = useState("");
  const [share, setShare] = useState(false);
  let err: string | null = null;
  try { checkAscii(name, 11, "zone name"); if (!name) err = "Give the zone a name."; if (sel.size > 64) err = "A zone holds at most 64 channels."; } catch (e) { err = (e as Error).message; }
  const toggle = (n: number) => setSel((s) => { const t = new Set(s); if (t.has(n)) t.delete(n); else t.add(n); return t; });
  const save = () => {
    const members = [...sel].sort((a, b) => a - b);
    const ok = edit((d) => {
      if (index === "new") Ops.addZone(d, name, members);
      else { const z = (d.zones as Doc[])[index]; z.name = name; z.channels = members; }
    }, index === "new" ? `Added zone “${name}”.` : "Zone changed.");
    if (ok) onClose();
  };
  const del = () => { if (index !== "new" && edit((d) => Ops.removeZone(d, index + 1), "Zone deleted. Undo is in the top bar.")) onClose(); };
  const shown = chans.filter((c) => !q || String(c.name).toLowerCase().includes(q.toLowerCase()));
  return (
    <Dialog title={index === "new" ? "New zone" : "Edit zone"} onClose={onClose} actions={<>
      {index !== "new" && <ConfirmButton label="Delete zone" title="Delete this zone?" body="The zone is removed. Its channels stay in the channel list." onYes={del} />}
      {index !== "new" && <button class="btn sm alt" onClick={() => setShare(true)}>Share via QR</button>}
      <span class="grow" /><button class="btn plain" onClick={onClose}>Cancel</button><button class="btn" disabled={!!err} onClick={save}>Save</button></>}>
      {share && index !== "new" && <ShareDialog initial={{ zones: [index + 1] }} onClose={() => setShare(false)} />}
      <Field label="Name" info={HELP.ZONE_NAME} error={name ? err : null}><TextInput value={name} maxLength={11} onInput={setName} /></Field>
      <p class="muted small">{sel.size} of 64 channels selected.</p>
      <input type="search" placeholder="Filter channels" aria-label="Filter channels" value={q} onInput={(e) => setQ((e.target as HTMLInputElement).value)} />
      <ul class="list" style="max-height:40dvh;overflow:auto;margin-top:.5rem">
        {shown.map((c) => <li key={c.number}><input type="checkbox" id={`z${c.number}`} checked={sel.has(c.number)} onChange={() => toggle(c.number)} /><label for={`z${c.number}`} class="main"><span class="n">{c.number}</span> {c.name}</label></li>)}
      </ul>
    </Dialog>
  );
}

export { asInt, undo };

type Report = Record<string, unknown> & { added: number; updated: number; unchanged: number; ignored_columns?: string[] };

/** Channel and zone lists as CSV, with the vendor software's column names. Import is checked on a copy first. */
function ListsCsvDialog({ onClose }: { onClose: () => void }) {
  const { loaded } = useStore();
  const [what, setWhat] = useState<"channels" | "zones">("channels");
  const [replace, setReplace] = useState(false);
  const [plan, setPlan] = useState<{ text: string; rep: Report } | null>(null);
  const file = useRef<HTMLInputElement>(null);
  if (!loaded) return null;
  const run = (doc: Doc, text: string): Report => (what === "channels" ? Csv.channelsFromCsv(doc, text, replace) : Csv.zonesFromCsv(doc, text, replace)) as Report;
  const onFile = async (f: File) => {
    try {
      if (f.size > 20 * 1024 * 1024) throw new Error("that file is too large");
      const text = await f.text();
      setPlan({ text, rep: run(JSON.parse(JSON.stringify(loaded.doc)), text) });
    } catch (e) { setError(e); }
  };
  const apply = () => {
    if (!plan) return;
    if (edit((d) => { run(d, plan.text); })) notify(`Imported ${what}: ${plan.rep.added} added, ${plan.rep.updated} updated. Write it to the radio from Review & write.`);
    onClose();
  };
  return (
    <Dialog title="Channels and zones as CSV" onClose={onClose}
      actions={plan ? <><button class="btn plain" onClick={() => setPlan(null)}>Back</button><button class="btn" onClick={apply}>Apply</button></> : <button class="btn plain" onClick={onClose}>Close</button>}>
      {!plan ? <>
        <p class="small muted">Columns use the vendor software's names (Channel Name, RX Frequency[MHz], Power, Time Slot and so on) and are matched by header, so a file with only some columns works. Rows are matched by name: an existing name is updated with the cells that are filled in, a new name is added. Cells that start with = + - or @ are prefixed with an apostrophe so a spreadsheet never runs them as formulas. The layout follows the vendor's column names but has not been checked against a file the vendor software wrote.</p>
        <Field label="List"><Select value={what} onChange={(v) => setWhat(v as "channels" | "zones")} options={[["channels", "Channels"], ["zones", "Zones (members separated by |)"]]} /></Field>
        <Switch label={`Replace all existing ${what} when importing`} checked={replace} onChange={setReplace} />
        <div class="row">
          <button class="btn" onClick={() => file.current?.click()}>Import a CSV file…</button>
          <button class="btn alt" onClick={() => download(`${what}-${stamp()}.csv`, what === "channels" ? Csv.channelsToCsv(loaded.doc) : Csv.zonesToCsv(loaded.doc), "text/csv")}>Export CSV</button>
        </div>
        <input ref={file} type="file" accept=".csv,text/csv" class="sr" onChange={(e) => { const f = (e.target as HTMLInputElement).files?.[0]; if (f) void onFile(f); (e.target as HTMLInputElement).value = ""; }} />
      </> : <>
        <p><b>{plan.rep.added}</b> to add, <b>{plan.rep.updated}</b> to update, <b>{plan.rep.unchanged}</b> unchanged.</p>
        {!!plan.rep.ignored_columns?.length && <p class="small muted">Columns not used: {plan.rep.ignored_columns.join(", ")}.</p>}
        <p class="small muted">Nothing changes on the radio until you write it from Review & write, and Undo reverts the import.</p>
      </>}
    </Dialog>
  );
}
