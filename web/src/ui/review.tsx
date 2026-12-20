import { useState } from "preact/hooks";
import * as Diff from "../core/diff";
import { askUser, canWrite, discardEdits, pending, undo, useStore, writeToRadio } from "../store";
import { Card, ConfirmButton, Group } from "./kit";

export function Review() {
  const { loaded, history } = useStore();
  const [force, setForce] = useState(false);
  if (!loaded) return <Card title="Review & write">Read a radio or open a backup first (Radio tab).</Card>;
  const p = pending()!;
  const n = Diff.total(p.diff);
  const writable = canWrite();
  const mark = (k: string) => (k === "added" ? "+" : k === "removed" ? "−" : "~");
  const cls = (k: string) => (k === "added" ? "add" : k === "removed" ? "rem" : "chg");
  return (
    <div class="stack">
      <Card title="Review & write" info="Every change you have made, item by item, compared with what was read from the radio. Nothing is written until you press Write. Each block is read back and checked after it is written, and the calibration block is never written.">
        <p>{n ? <><b>{n}</b> change{n === 1 ? "" : "s"}: {Diff.summary(p.diff)}.</> : "No changes yet."}</p>
        <p class="small muted">{p.changes.length} settings/channel block(s){p.contactBlocks.length ? ` and ${p.contactBlocks.length} contacts block(s)` : ""} would be written.</p>
        {p.error && <div class="card err"><b>Can't write this yet:</b> {p.error}</div>}
        {p.problems.length > 0 && <div class="card warn" style="margin-top:.6rem"><b>Cross-reference problems</b><ul class="small">{p.problems.map((x) => <li key={x}>{x}</li>)}</ul>
          <label class="sw"><input type="checkbox" checked={force} onChange={(e) => setForce((e.target as HTMLInputElement).checked)} /><span class="lab">Write anyway</span></label></div>}
        {!writable && <p class="small muted" style="margin-top:.6rem">This data came from a file, so it can't be written directly: read the radio first, then apply your edits (or open the radio's own backup).</p>}
        <div class="row" style="margin-top:.8rem">
          <button class="btn" disabled={!writable || !n || !!p.error || (p.problems.length > 0 && !force)} onClick={async () => { if (await askUser("Write to the radio?", `${n} change(s) will be written to ${loaded.source === "demo" ? "the demo radio" : "the connected radio"}. Each block is verified by reading it back.\n\nKeep the cable connected and the radio on until it finishes.`, "Write")) void writeToRadio(force); }}>Write to the radio</button>
          <button class="btn plain" disabled={!history.length} onClick={undo}>Undo last edit</button>
          <ConfirmButton label="Discard all edits" title="Discard all edits?" body="Everything you changed since the data was loaded is thrown away." disabled={!n} onYes={discardEdits} />
        </div>
      </Card>
      {p.diff.sections.filter((s) => s.items.length).map((s) => (
        <Group key={s.key} title={s.title} sub={`${s.items.length}`} open>
          <ul class="list diff">{s.items.map((it) => (
            <li key={it.key + it.kind}><span class={"mark " + cls(it.kind)}>{mark(it.kind)}</span>
              <span class="main"><div class="l1">{it.label}</div>{it.fields.map((f) => <div class="fl" key={f.field}>{f.field}: {f.from || "—"} → {f.to || "—"}</div>)}</span></li>
          ))}</ul>
        </Group>
      ))}
    </div>
  );
}
