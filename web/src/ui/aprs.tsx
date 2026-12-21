import { isDigitalMode } from "../core/codeplug";
import { Doc } from "../core/util";
import { edit, useStore } from "../store";
import { Draft, numNorm, whole } from "./inline";
import { Field, Group, Select, Switch } from "./kit";

const INFO = {
  send: "How often the radio sends its APRS position report, in seconds (30 to 7200, in steps of 30). 0 turns scheduled reports off.",
  beacon: "When on, the radio reports the fixed position below instead of a position from a GPS receiver.",
  lat: "Fixed latitude in degrees, as text such as 12.345678 (0 to 90, up to six decimals, nine characters at most). Choose the hemisphere in the next field.",
  lon: "Fixed longitude in degrees, as text such as 123.45678 (0 to 180, up to six decimals, nine characters at most). Choose the hemisphere in the next field.",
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
const aprs = (d: Doc): Doc => d.aprs as Doc;
const dirOptions = (cur: string, a: [string, string], b: [string, string]): [string, string][] => [...(cur ? [] : [["", "(not set)"] as [string, string]]), a, b];

/** APRS beacon, fixed position and digital report settings (inside the settings block 0x04). */
export function AprsGroup() {
  const { loaded } = useStore();
  if (!loaded || !loaded.doc.aprs || Object.keys(loaded.doc.aprs as Doc).length === 0) return null;
  const a = aprs(loaded.doc);
  const chans = loaded.doc.channels as Doc[];
  const set = (k: string, v: unknown) => edit((d) => { aprs(d)[k] = v; });
  const setSlot = (i: number, n: number) => edit((d) => { (aprs(d).report_channels as number[])[i] = n; });
  const slotOptions: [string, string][] = [["0", "Current channel"], ...chans.filter((c) => isDigitalMode(c.mode as string)).map((c): [string, string] => [String(c.number), `${c.number}  ${c.name}`])];
  const latDir = String(a.latitude_dir ?? ""), lonDir = String(a.longitude_dir ?? "");
  return (
    <Group title="APRS" sub={a.send_interval ? `every ${a.send_interval} s` : "reports off"}>
      <p class="small muted">The radio can send its position as an APRS report. Set how often, a fixed position to report, and which channels digital reports use. The bytes this app does not know about are left alone.</p>
      <Draft label="Send interval (seconds, 0 = off)" info={INFO.send} inputMode="numeric" norm={numNorm} value={String(a.send_interval)}
        check={(t) => (whole(t, 0, 7200, 30) ? null : "0, or 30 to 7200 in steps of 30.")} commit={(t) => set("send_interval", Number(t))} />
      <Switch label="Fixed beacon" info={INFO.beacon} checked={a.fixed_beacon === true} onChange={(v) => set("fixed_beacon", v)} />
      <Draft label="Latitude" info={INFO.lat} maxLength={9} value={String(a.latitude)}
        check={(t) => (latOk(t) ? null : "Degrees 0 to 90, up to 6 decimals.")} commit={(t) => set("latitude", t)} />
      <Field label="Latitude hemisphere" info={INFO.lat}><Select value={latDir} options={dirOptions(latDir, ["N", "North"], ["S", "South"])} onChange={(v) => v && set("latitude_dir", v)} /></Field>
      <Draft label="Longitude" info={INFO.lon} maxLength={9} value={String(a.longitude)}
        check={(t) => (lonOk(t) ? null : "Degrees 0 to 180, up to 6 decimals.")} commit={(t) => set("longitude", t)} />
      <Field label="Longitude hemisphere" info={INFO.lon}><Select value={lonDir} options={dirOptions(lonDir, ["E", "East"], ["W", "West"])} onChange={(v) => v && set("longitude_dir", v)} /></Field>
      <Draft label="Repeater active delay (ms)" info={INFO.delay} inputMode="numeric" norm={numNorm} value={String(a.repeater_delay)}
        check={(t) => (whole(t, 0, 1000, 100) ? null : "0, or 100 to 1000 in steps of 100.")} commit={(t) => set("repeater_delay", Number(t))} />
      <Field label="Call type" info={INFO.call}><Select value={String(a.call_type)} options={[["private", "Private"], ["group", "Group"]]} onChange={(v) => set("call_type", v)} /></Field>
      <Draft label="Upload ID" info={INFO.upload} inputMode="numeric" norm={numNorm} value={String(a.upload_id)}
        check={(t) => (whole(t, 0, 16777215) ? null : "A whole number from 0 to 16777215.")} commit={(t) => set("upload_id", Number(t))} />
      <Group title="Report channels" sub="8 slots">
        {(a.report_channels as number[]).map((n, i) => {
          const v = String(n);
          return <Field key={i} label={`Report channel ${i + 1}`} info={INFO.report}>
            <Select value={v} options={slotOptions.some(([o]) => o === v) ? slotOptions : [...slotOptions, [v, `#${v} (not a digital channel)`]]} onChange={(x) => setSlot(i, Number(x))} /></Field>;
        })}
      </Group>
    </Group>
  );
}
