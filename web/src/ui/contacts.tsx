import { useRef, useState } from "preact/hooks";
import * as C from "../core/contacts";
import { Contact } from "../core/contacts";
import { ContactError } from "../core/util";
import { HELP } from "../help";
import { notify, setContacts, setError, useStore } from "../store";
import { Card, ConfirmButton, Dialog, Field, Switch, TextInput, download, stamp } from "./kit";
import { ShareDialog } from "./share";

export function ContactsScreen() {
  const { loaded } = useStore();
  const [q, setQ] = useState("");
  const [dlg, setDlg] = useState<Contact | "new" | null>(null);
  const [sel, setSel] = useState<Set<number>>(new Set());
  const [csv, setCsv] = useState(false);
  const [share, setShare] = useState(false);
  if (!loaded) return <Card title="Contacts">Read a radio or open a backup first (Radio tab).</Card>;
  if (!loaded.contacts) return <Card title="Contacts">This data has no contact list. A backup made with “Read radio” includes it.</Card>;
  const cs = loaded.contacts;
  const shown = cs.filter((c) => !q || `${c.name} ${c.callsign} ${c.dmrId} ${c.city}`.toLowerCase().includes(q.toLowerCase()));
  const toggle = (id: number) => setSel((s) => { const t = new Set(s); if (t.has(id)) t.delete(id); else t.add(id); return t; });
  const changed = loaded.baseContacts && (cs.length !== loaded.baseContacts.length || JSON.stringify(cs) !== JSON.stringify(loaded.baseContacts));
  return (
    <div class="stack">
      <div class="row">
        <input type="search" class="grow" placeholder="Search name, callsign or ID" aria-label="Search contacts" value={q} onInput={(e) => setQ((e.target as HTMLInputElement).value)} />
        <button class="btn sm" onClick={() => setDlg("new")}>+ Add</button>
        <button class="btn sm alt" onClick={() => setCsv(true)}>CSV</button>
      </div>
      <p class="muted small">{cs.length} contacts{changed ? " · unsaved changes (see Review & write)" : ""}. Showing the first 300 matches.</p>
      {sel.size > 0 && (
        <div class="row"><span class="pill red">{sel.size} selected</span>
          <button class="btn sm alt" onClick={() => setShare(true)}>Share via QR</button>
          <ConfirmButton label="Delete selected" title={`Delete ${sel.size} contact(s)?`} body="They are removed from the list. Nothing changes on the radio until you write." onYes={() => { setContacts(C.remove(cs, [...sel])); setSel(new Set()); notify("Deleted."); }} />
          <button class="btn sm plain" onClick={() => setSel(new Set())}>Clear</button></div>
      )}
      <Card><ul class="list">
        {shown.slice(0, 300).map((c) => (
          <li key={c.dmrId}><input type="checkbox" aria-label={`Select ${c.name}`} checked={sel.has(c.dmrId)} onChange={() => toggle(c.dmrId)} />
            <span class="main" style="cursor:pointer" onClick={() => setDlg(c)}><div class="l1">{c.name}</div><div class="l2">ID {c.dmrId}{c.callsign ? ` · ${c.callsign}` : ""}{c.city ? ` · ${c.city}` : ""}</div></span></li>
        ))}
        {!shown.length && <li class="muted">Nothing matches.</li>}
      </ul></Card>
      {dlg && <ContactDialog c={dlg === "new" ? null : dlg} all={cs} onClose={() => setDlg(null)} />}
      {csv && <CsvDialog all={cs} onClose={() => setCsv(false)} />}
      {share && <ShareDialog initial={{ contacts: cs.filter((c) => sel.has(c.dmrId)) }} onClose={() => setShare(false)} />}
    </div>
  );
}

function ContactDialog({ c, all, onClose }: { c: Contact | null; all: Contact[]; onClose: () => void }) {
  const [v, setV] = useState<Contact>(c ?? C.contact("", 0));
  const [idText, setIdText] = useState(c ? String(c.dmrId) : "");
  const set = (k: keyof Contact, x: string) => setV((o) => ({ ...o, [k]: x }));
  let err: string | null = null;
  const next = { ...v, dmrId: Number(idText) };
  try { C.validate((c ? all.map((x) => (x.dmrId === c.dmrId ? next : x)) : [...all, next])); } catch (e) { err = e instanceof ContactError ? e.message : String(e); }
  const save = () => { try { setContacts(c ? all.map((x) => (x.dmrId === c.dmrId ? { ...next, flag: x.flag } : x)) : C.add(all, next)); notify("Saved. Write it to the radio from Review & write."); onClose(); } catch (e) { setError(e); } };
  return (
    <Dialog title={c ? "Edit contact" : "Add a contact"} onClose={onClose} actions={<><button class="btn plain" onClick={onClose}>Cancel</button><button class="btn" disabled={!!err} onClick={save}>Save</button></>}>
      <Field label="Name" info={HELP.CONTACT_NAME}><TextInput value={v.name} maxLength={15} onInput={(x) => set("name", x)} /></Field>
      <div class="grid">
        <Field label="DMR ID"><TextInput inputMode="numeric" value={idText} onInput={setIdText} /></Field>
        <Field label="Callsign (max 7)"><TextInput value={v.callsign} maxLength={7} onInput={(x) => set("callsign", x)} /></Field>
        <Field label="City"><TextInput value={v.city} maxLength={15} onInput={(x) => set("city", x)} /></Field>
        <Field label="State / province"><TextInput value={v.state} maxLength={15} onInput={(x) => set("state", x)} /></Field>
        <Field label="Country"><TextInput value={v.country} maxLength={15} onInput={(x) => set("country", x)} /></Field>
        <Field label="Remark"><TextInput value={v.remark} maxLength={15} onInput={(x) => set("remark", x)} /></Field>
      </div>
      {err && (v.name || idText) && <div class="err-text">{err}</div>}
    </Dialog>
  );
}

function CsvDialog({ all, onClose }: { all: Contact[]; onClose: () => void }) {
  const file = useRef<HTMLInputElement>(null);
  const [replace, setReplace] = useState(false);
  const [report, setReport] = useState<{ out: Contact[]; rep: C.CsvReport } | null>(null);
  const onFile = async (f: File) => {
    try {
      if (f.size > 20 * 1024 * 1024) throw new ContactError("that file is too large");
      const [out, rep] = C.importCsv(all, await f.text(), replace);
      setReport({ out, rep });
    } catch (e) { setError(e); }
  };
  return (
    <Dialog title="Contacts CSV" onClose={onClose} actions={report ? <><button class="btn plain" onClick={() => setReport(null)}>Back</button><button class="btn" onClick={() => { setContacts(report.out); notify(`Imported: ${report.rep.added} added, ${report.rep.updated} updated.`); onClose(); }}>Apply</button></> : <button class="btn plain" onClick={onClose}>Close</button>}>
      {!report ? <>
        <p class="small muted">Columns are matched by header: Radio ID, Callsign, Name, City, State, Country, Remarks. Spreadsheets can open the exported file; cells that start with = + - or @ are prefixed with an apostrophe so they are never run as formulas.</p>
        <Switch label="Replace the whole list when importing" checked={replace} onChange={setReplace} />
        <div class="row">
          <button class="btn" onClick={() => file.current?.click()}>Import a CSV file…</button>
          <button class="btn alt" onClick={() => download(`contacts-${stamp()}.csv`, C.exportCsv(all), "text/csv")}>Export CSV</button>
        </div>
        <input ref={file} type="file" accept=".csv,text/csv" class="sr" onChange={(e) => { const f = (e.target as HTMLInputElement).files?.[0]; if (f) void onFile(f); (e.target as HTMLInputElement).value = ""; }} />
      </> : <>
        <p><b>{report.rep.added}</b> to add, <b>{report.rep.updated}</b> to update, <b>{report.rep.unchanged}</b> unchanged{report.rep.rejected.length ? `, ${report.rep.rejected.length} rejected` : ""}. The list will hold {report.out.length} contacts.</p>
        {report.rep.rejected.length > 0 && <ul class="small bad">{report.rep.rejected.slice(0, 8).map(([ln, why]) => <li key={ln}>Line {ln}: {why}</li>)}</ul>}
      </>}
    </Dialog>
  );
}
