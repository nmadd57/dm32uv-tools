import { useState } from "preact/hooks";
import { isDigitalMode } from "../core/codeplug";
import { Doc } from "../core/util";
import { edit, useStore } from "../store";
import { Dialog, Field, Group, Select, Switch, TextInput } from "./kit";

const INFO = {
  send: "How often the radio sends its APRS position report, in seconds (30 to 7200, in steps of 30). 0 turns scheduled reports off.",
  beacon: "When on, the radio reports the fixed position below instead of a position from a GPS receiver.",
  lat: "Fixed latitude in degrees, as text such as 12.345678 (0 to 90, up to six decimals, nine characters at most). Choose the hemisphere on the right.",
  lon: "Fixed longitude in degrees, as text such as 123.45678 (0 to 180, up to six decimals, nine characters at most). Choose the hemisphere on the right.",
  delay: "How long the radio waits after reaching a repeater before it sends the report, in milliseconds (0 = off, 100 to 1000 in steps of 100).",
  call: "Whether digital APRS reports go out as a group call or a private call.",
  upload: "The DMR ID the radio puts on its reports (0 to 16777215).",
  report: "The channel the radio uses for each of its eight report slots. Current channel sends on whichever channel is selected.",
};

const COORD = (max: number, digits: number) => (t: string) => {
  if (!new RegExp(`^[0-9]{1,${digits}}(\\.[0-9]{1,6})?$`).test(t) || t.length > 9) return false;
  const [w, f = ""] = t.split(".");
  return Number(w) < max || (Number(w) === max && f.replace(/0/g, "") === "");
};
const latOk = COORD(90, 2), lonOk = COORD(180, 3);
const whole = (s: string, lo: number, hi: number, step = 1) => /^\d+$/.test(s) && Number(s) >= lo && Number(s) <= hi && Number(s) % step === 0;
const aprs = (d: Doc): Doc => d.aprs as Doc;

/** APRS beacon, fixed position and digital report settings (inside the settings block 0x04). */
export function AprsGroup() {
  const { loaded } = useStore();
  const [dlg, setDlg] = useState(false);
  if (!loaded || !loaded.doc.aprs || Object.keys(loaded.doc.aprs as Doc).length === 0) return null;
  const a = aprs(loaded.doc);
  const chans = loaded.doc.channels as Doc[];
  const name = (n: number) => (n === 0 ? "current channel" : String(chans[n - 1]?.name ?? `#${n}`));
  return (
    <Group title="APRS" sub={a.send_interval ? `every ${a.send_interval} s` : "reports off"}>
      <p class="small muted">The radio can send its position as an APRS report. Set how often, a fixed position to report, and which channels digital reports use. The bytes this app does not know about are left alone.</p>
      <ul class="list">
        <li><span class="main"><div class="l1">Reports</div><div class="l2">{a.send_interval ? `every ${a.send_interval} s` : "off"} · fixed beacon {a.fixed_beacon ? "on" : "off"}</div></span></li>
        <li><span class="main"><div class="l1">Fixed position</div><div class="l2">{String(a.latitude) || "-"} {String(a.latitude_dir ?? "?")}, {String(a.longitude) || "-"} {String(a.longitude_dir ?? "?")}</div></span></li>
        <li><span class="main"><div class="l1">Digital</div><div class="l2">{a.call_type} call · upload ID {String(a.upload_id)} · repeater delay {a.repeater_delay ? `${a.repeater_delay} ms` : "off"}</div></span></li>
        <li><span class="main"><div class="l1">Report channels</div><div class="l2">{(a.report_channels as number[]).map((n, i) => `${i + 1}: ${name(n)}`).join(" · ")}</div></span></li>
      </ul>
      <div class="row"><button class="btn sm alt" onClick={() => setDlg(true)}>Edit APRS…</button></div>
      {dlg && <AprsDialog onClose={() => setDlg(false)} />}
    </Group>
  );
}

function AprsDialog({ onClose }: { onClose: () => void }) {
  const { loaded } = useStore();
  const cur = aprs(loaded!.doc);
  const chans = loaded!.doc.channels as Doc[];
  const [send, setSend] = useState(String(cur.send_interval));
  const [beacon, setBeacon] = useState(cur.fixed_beacon === true);
  const [lat, setLat] = useState(String(cur.latitude)), [latDir, setLatDir] = useState(String(cur.latitude_dir ?? ""));
  const [lon, setLon] = useState(String(cur.longitude)), [lonDir, setLonDir] = useState(String(cur.longitude_dir ?? ""));
  const [delay, setDelay] = useState(String(cur.repeater_delay));
  const [call, setCall] = useState(String(cur.call_type));
  const [upload, setUpload] = useState(String(cur.upload_id));
  const [rep, setRep] = useState<string[]>((cur.report_channels as number[]).map(String));
  // A value the radio already holds stays acceptable (the apps never re-validate unchanged fields), anything new must be valid.
  const okSend = whole(send, 0, 7200, 30) || send === String(cur.send_interval);
  const okLat = (latOk(lat) && ["N", "S"].includes(latDir)) || (lat === cur.latitude && latDir === String(cur.latitude_dir ?? ""));
  const okLon = (lonOk(lon) && ["E", "W"].includes(lonDir)) || (lon === cur.longitude && lonDir === String(cur.longitude_dir ?? ""));
  const okDelay = whole(delay, 0, 1000, 100) || delay === String(cur.repeater_delay);
  const okUp = whole(upload, 0, 16777215) || upload === String(cur.upload_id);
  const all = okSend && okLat && okLon && okDelay && okUp;
  const save = () => {
    const out: Doc = { send_interval: Number(send), fixed_beacon: beacon, latitude: lat, longitude: lon, repeater_delay: Number(delay), call_type: call, upload_id: Number(upload), report_channels: rep.map(Number) };
    if (latDir) out.latitude_dir = latDir;
    if (lonDir) out.longitude_dir = lonDir;
    if (edit((d) => { Object.assign(aprs(d), out); }, "APRS settings changed.")) onClose();
  };
  const slotOptions: [string, string][] = [["0", "Current channel"], ...chans.filter((c) => isDigitalMode(c.mode as string)).map((c): [string, string] => [String(c.number), `${c.number}  ${c.name}`])];
  return (
    <Dialog title="APRS" onClose={onClose} actions={<><span class="grow" /><button class="btn plain" onClick={onClose}>Cancel</button><button class="btn" disabled={!all} onClick={save}>Save</button></>}>
      <div class="grid">
        <Field label="Send interval (seconds, 0 = off)" info={INFO.send} error={okSend ? null : "0, or 30 to 7200 in steps of 30."}><TextInput type="number" inputMode="numeric" value={send} onInput={setSend} /></Field>
        <Switch label="Fixed beacon" info={INFO.beacon} checked={beacon} onChange={setBeacon} />
        <Field label="Latitude" info={INFO.lat} error={okLat ? null : "Degrees 0 to 90 (up to 6 decimals) and a hemisphere."}><TextInput value={lat} maxLength={9} onInput={setLat} /></Field>
        <Field label="Latitude hemisphere" info={INFO.lat}><Select value={latDir} options={[...(latDir ? [] : [["", "(not set)"] as [string, string]]), ["N", "North"], ["S", "South"]]} onChange={setLatDir} /></Field>
        <Field label="Longitude" info={INFO.lon} error={okLon ? null : "Degrees 0 to 180 (up to 6 decimals) and a hemisphere."}><TextInput value={lon} maxLength={9} onInput={setLon} /></Field>
        <Field label="Longitude hemisphere" info={INFO.lon}><Select value={lonDir} options={[...(lonDir ? [] : [["", "(not set)"] as [string, string]]), ["E", "East"], ["W", "West"]]} onChange={setLonDir} /></Field>
        <Field label="Repeater active delay (ms)" info={INFO.delay} error={okDelay ? null : "0, or 100 to 1000 in steps of 100."}><TextInput type="number" inputMode="numeric" value={delay} onInput={setDelay} /></Field>
        <Field label="Call type" info={INFO.call}><Select value={call} options={[["private", "Private"], ["group", "Group"]]} onChange={setCall} /></Field>
        <Field label="Upload ID" info={INFO.upload} error={okUp ? null : "A whole number from 0 to 16777215."}><TextInput type="number" inputMode="numeric" value={upload} onInput={setUpload} /></Field>
        {rep.map((v, i) => (
          <Field key={i} label={`Report channel ${i + 1}`} info={INFO.report}>
            <Select value={v} options={slotOptions.some(([o]) => o === v) ? slotOptions : [...slotOptions, [v, `#${v} (not a digital channel)`]]} onChange={(x) => setRep((r) => r.map((y, j) => (j === i ? x : y)))} />
          </Field>
        ))}
      </div>
    </Dialog>
  );
}
