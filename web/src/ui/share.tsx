import qrcode from "qrcode-generator";
import { useEffect, useRef, useState } from "preact/hooks";
import * as Contacts from "../core/contacts";
import { Contact } from "../core/contacts";
import * as Share from "../core/share";
import { Doc } from "../core/util";
import { edit, getState, notify, setContacts, setError } from "../store";
import { Dialog } from "./kit";

export interface Selection { channels?: number[]; talkGroups?: number[]; zones?: number[]; contacts?: Contact[] }

/** Draw one QR code into a canvas (no markup is built from data). */
function QrCanvas({ text }: { text: string }) {
  const ref = useRef<HTMLCanvasElement>(null);
  useEffect(() => {
    const qr = qrcode(0, "L");
    qr.addData(text, "Alphanumeric");
    qr.make();
    const n = qr.getModuleCount(), px = 6, quiet = 2, size = (n + 2 * quiet) * px;
    const c = ref.current!;
    c.width = size; c.height = size;
    const g = c.getContext("2d")!;
    g.fillStyle = "#fff"; g.fillRect(0, 0, size, size);
    g.fillStyle = "#000";
    for (let r = 0; r < n; r++) for (let k = 0; k < n; k++) if (qr.isDark(r, k)) g.fillRect((k + quiet) * px, (r + quiet) * px, px, px);
  }, [text]);
  return <canvas ref={ref} role="img" aria-label="QR code" />;
}

/** Show a selection as one or more QR codes, cycling through the parts. */
export function ShareDialog({ initial, onClose }: { initial: Selection; onClose: () => void }) {
  const doc = getState().loaded!.doc;
  let codes: string[] = [], err: string | null = null, payload: Doc | null = null;
  try { payload = Share.exportShare(doc, { channels: initial.channels, talkGroups: initial.talkGroups, zones: initial.zones, contacts: initial.contacts }); codes = Share.encode(payload, 450); } catch (e) { err = (e as Error).message; }
  const [i, setI] = useState(0);
  const [auto, setAuto] = useState(true);
  useEffect(() => { if (!auto || codes.length < 2) return; const t = setInterval(() => setI((x) => (x + 1) % codes.length), 1800); return () => clearInterval(t); }, [auto, codes.length]);
  const count = (k: string) => (payload && Array.isArray(payload[k]) ? (payload[k] as unknown[]).length : 0);
  return (
    <Dialog title="Share via QR code" onClose={onClose} actions={<button class="btn" onClick={onClose}>Done</button>}>
      {err ? <div class="err-text">{err}</div> : <>
        <p class="small muted">{[count("ch") && `${count("ch")} channel(s)`, count("tg") && `${count("tg")} talk group(s)`, count("zn") && `${count("zn")} zone(s)`, count("ct") && `${count("ct")} contact(s)`].filter(Boolean).join(", ")}.
          It holds frequencies, tones, talk groups and any contacts you picked. It never includes this radio's own IDs, scan lists or encryption keys. Contacts include the DMR IDs and names you chose.</p>
        <div style="text-align:center"><div class="qr"><QrCanvas text={codes[i]} /></div>
          <p class="small">{codes.length > 1 ? `Code ${i + 1} of ${codes.length}: the other phone scans each one in turn.` : "One code."}</p>
          {codes.length > 1 && <div class="row" style="justify-content:center"><button class="btn sm plain" onClick={() => { setAuto(false); setI((i + codes.length - 1) % codes.length); }}>Previous</button><button class="btn sm plain" onClick={() => setAuto(!auto)}>{auto ? "Pause" : "Play"}</button><button class="btn sm plain" onClick={() => { setAuto(false); setI((i + 1) % codes.length); }}>Next</button></div>}
        </div></>}
    </Dialog>
  );
}

declare global { interface Window { BarcodeDetector?: new (o: { formats: string[] }) => { detect(src: CanvasImageSource): Promise<{ rawValue: string }[]> } } }

/** Scan or paste share codes; shows what the share holds before anything is added. */
export function ScanDialog({ onClose }: { onClose: () => void }) {
  const [parts, setParts] = useState<Map<string, string>>(new Map());
  const [paste, setPaste] = useState("");
  const [camErr, setCamErr] = useState<string | null>(null);
  const video = useRef<HTMLVideoElement>(null);
  const seen = useRef<string[]>([]);
  const add = (raw: string) => { if (raw.startsWith(Share.PREFIX) && !seen.current.includes(raw)) { seen.current = [...seen.current, raw]; setParts(new Map(seen.current.map((s) => [s, s]))); } };

  useEffect(() => {
    if (!window.BarcodeDetector) { setCamErr("This browser cannot scan QR codes with the camera. Paste the code text below, or choose a picture of the code."); return; }
    let stop = false, stream: MediaStream | null = null;
    (async () => {
      try {
        stream = await navigator.mediaDevices.getUserMedia({ video: { facingMode: "environment" } });
        const v = video.current!; v.srcObject = stream; await v.play();
        const det = new window.BarcodeDetector!({ formats: ["qr_code"] });
        while (!stop) { try { for (const r of await det.detect(v)) add(r.rawValue); } catch { /* frame not ready */ } await new Promise((r) => setTimeout(r, 250)); }
      } catch (e) { setCamErr("Camera unavailable: " + (e as Error).message); }
    })();
    return () => { stop = true; stream?.getTracks().forEach((t) => t.stop()); };
  }, []);

  const all = [...parts.keys(), ...paste.split(/\r?\n/).map((s) => s.replace(/^[\r\n]+|[\r\n]+$/g, "")).filter((s) => s.startsWith(Share.PREFIX))];
  let payload: Doc | null = null, err: string | null = null;
  if (all.length) { try { payload = Share.decode(all); } catch (e) { err = (e as Error).message; } }
  const total = all.length ? Number(/^DM32:1:\d+\/(\d+):/.exec(all[0])?.[1] ?? 0) : 0;
  const n = (k: string) => (payload && Array.isArray(payload[k]) ? (payload[k] as unknown[]).length : 0);

  const fromPicture = async (f: File) => {
    try {
      if (!window.BarcodeDetector) throw new Error("this browser cannot read QR codes from pictures; paste the text instead");
      const bmp = await createImageBitmap(f);
      for (const r of await new window.BarcodeDetector({ formats: ["qr_code"] }).detect(bmp)) add(r.rawValue);
    } catch (e) { setError(e); }
  };
  const doImport = () => {
    if (!payload) return;
    const ok = edit((d) => {
      Share.importAll(d, payload!);
    });
    if (ok && n("ct")) {
      try {
        const cur = getState().loaded!.contacts;
        if (!cur) throw new Error("this data has no contact list, so the contacts in the share were skipped");
        setContacts(Contacts.mergeShared(cur, payload.ct)[0]);
      } catch (e) { setError(e); }
    }
    if (ok) { notify("Added from the share. Review & write sends it to the radio."); onClose(); }
  };
  return (
    <Dialog title="Scan a share code" onClose={onClose} actions={<><button class="btn plain" onClick={onClose}>Cancel</button><button class="btn" disabled={!payload} onClick={doImport}>Add to my data</button></>}>
      {!camErr ? <video ref={video} class="cam" muted playsInline /> : <p class="small muted">{camErr}</p>}
      <p class="small">{total ? `Have ${new Set(all).size} of ${total} part(s).` : "Point the camera at a code. A big share is several codes: scan each one."}</p>
      {err && total > 0 && new Set(all).size >= total && <div class="err-text">{err}</div>}
      {payload && <div class="card" style="margin:.5rem 0">This share has: {[n("ch") && `${n("ch")} channel(s)`, n("tg") && `${n("tg")} talk group(s)`, n("zn") && `${n("zn")} zone(s)`, n("ct") && `${n("ct")} contact(s)`].filter(Boolean).join(", ")}.</div>}
      <label class="f"><span class="lab">Or paste the code text (one code per line)</span><textarea rows={3} value={paste} onInput={(e) => setPaste((e.target as HTMLTextAreaElement).value)} /></label>
      <label class="f"><span class="lab">Or choose a picture of the code</span><input type="file" accept="image/*" onChange={(e) => { const f = (e.target as HTMLInputElement).files?.[0]; if (f) void fromPicture(f); (e.target as HTMLInputElement).value = ""; }} /></label>
    </Dialog>
  );
}
