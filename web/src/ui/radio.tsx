import { useRef, useState } from "preact/hooks";
import { serialSupported } from "../serial";
import { askUser, backupFile, canWrite, clearLoaded, editCount, loadDemo, openFile, readRadio, restoreFromBackup, useStore } from "../store";
import { Card, ConfirmButton, Group, Switch, download, stamp } from "./kit";
import { ScanDialog } from "./share";

export function RadioHome() {
  const { loaded, log } = useStore();
  const open = useRef<HTMLInputElement>(null), restore = useRef<HTMLInputElement>(null);
  const [scan, setScan] = useState(false);
  const [withContacts, setWithContacts] = useState(false);
  const edits = editCount();
  const serial = serialSupported();
  return (
    <div class="stack">
      <Card title={loaded ? loaded.label : "Nothing loaded"} info="This page runs entirely in your browser. Your radio data is never sent anywhere: it is read over the USB cable by this page, kept in memory, and gone when you close the tab (unless you save a backup file).">
        {loaded ? <p class="muted small">{loaded.source === "radio" ? "Read from your radio" : loaded.source === "demo" ? "Fictional example data: safe to experiment with" : "Opened from a file (can't be written directly)"} · {loaded.doc.channels?.length ?? 0} channels · {loaded.doc.zones?.length ?? 0} zones · {loaded.doc.talk_groups?.length ?? 0} talk groups{loaded.contacts ? ` · ${loaded.contacts.length} contacts` : ""}{edits ? ` · ${edits} unsaved edit(s)` : ""}</p>
          : <p class="muted small">Connect the radio with its programming cable, switch it on, and read it. Or open a backup file, or try the demo.</p>}
        <div class="row">
          <button class="btn" disabled={!serial} onClick={() => { if (!loaded || !edits) void readRadio(); else void askUser("Read the radio again?", "You have unsaved edits. Reading again replaces them.", "Read").then((y) => { if (y) void readRadio(); }); }}>Read radio</button>
          <button class="btn alt" onClick={() => open.current?.click()}>Open backup…</button>
          {loaded && <button class="btn alt" onClick={() => { void backupFile(false).then((b) => { if (b) download(`dm32-backup-${stamp()}.dm32bak`, b, "application/zip"); }); }}>Save backup</button>}
          {loaded && <button class="btn alt" onClick={() => { void backupFile(true).then((b) => { if (b) download(`dm32-backup-${stamp()}.dm32bak`, b, "application/octet-stream"); }); }}>Save encrypted backup…</button>}
        </div>
        <input ref={open} class="sr" type="file" accept=".dm32bak,.zip,.img,.bin" onChange={(e) => { const f = (e.target as HTMLInputElement).files?.[0]; if (f) void openFile(f); (e.target as HTMLInputElement).value = ""; }} />
        {!serial && <p class="small bad" style="margin-top:.6rem">This browser can't talk to USB serial devices. Use Chrome, Edge or another Chromium browser (desktop or Android). You can still open backups and use the demo here.</p>}
      </Card>
      {loaded && !canWrite() && <Card cls="warn">This data came from a file. You can browse and edit it and save a new backup, but only data read from a radio can be written back.</Card>}
      <Group title="More" sub="start-up picture, demo, scan a QR code, restore a backup, clear">
        <div class="stack">
          <div class="row"><a class="btn alt" href="#/splash">Start-up picture</a><span class="muted small">Back up the picture the radio shows at power-on, or upload a replacement.</span></div>
          <div class="row"><button class="btn alt" onClick={() => void loadDemo()}>Load the demo radio</button><span class="muted small">Fictional data; writes go to a simulator.</span></div>
          <div class="row"><button class="btn alt" disabled={!loaded} onClick={() => setScan(true)}>Scan a QR code</button><span class="muted small">Add channels, talk groups, zones or contacts that someone shared.</span></div>
          <div><p class="small"><b>Restore a backup to the radio</b>: shows exactly what would change and asks before writing. Calibration is never restored.</p>
            <Switch label="Also restore the contact list" checked={withContacts} onChange={setWithContacts} />
            <button class="btn alt" disabled={!serial} onClick={() => restore.current?.click()}>Choose a backup to restore…</button>
            <input ref={restore} class="sr" type="file" accept=".dm32bak,.zip" onChange={(e) => { const f = (e.target as HTMLInputElement).files?.[0]; if (f) void restoreFromBackup(f, withContacts); (e.target as HTMLInputElement).value = ""; }} /></div>
          <ConfirmButton label="Clear loaded data" title="Clear the loaded data?" body={edits ? `You have ${edits} unsaved edit(s). They will be lost.` : "The loaded data is removed from this page. The radio is not affected."} ok="Clear" disabled={!loaded} onYes={clearLoaded} cls="btn danger" />
        </div>
      </Group>
      {log.length > 0 && <Group title="Activity log" sub={`${log.length} lines`}><pre class="small" style="max-height:16rem">{log.slice(-60).join("\n")}</pre></Group>}
      {scan && <ScanDialog onClose={() => setScan(false)} />}
    </div>
  );
}
