import { useEffect, useState } from "preact/hooks";
import { Codeplug } from "./core/codeplug";
import * as Contacts from "./core/contacts";
import { Contact } from "./core/contacts";
import * as Diff from "./core/diff";
import { Image } from "./core/image";
import { Radio } from "./core/link";
import { SimSerial } from "./core/sim";
import * as Transfer from "./core/transfer";
import * as Vault from "./core/vault";
import { Doc, LinkError, PlanError, bytesEq } from "./core/util";
import * as Writer from "./core/writer";
import { WebSerialPort } from "./serial";

/** The app's one piece of shared state: what is loaded, what has been edited, and what the radio is doing. */
export type Source = "radio" | "backup" | "demo" | "image";
export interface Loaded {
  source: Source;
  label: string;
  base: Image;                 // exactly as read; the safe baseline for every write
  baseDoc: Doc;
  doc: Doc;                    // the working copy that screens edit
  contacts: Contact[] | null;
  baseContacts: Contact[] | null;
  contactsRaw: Uint8Array | null;
  contactsStart: number | null;
}
export interface Busy { label: string; done: number; total: number }
export interface Ask { title: string; body: string; ok: string; resolve: (yes: boolean) => void }
/** A password prompt. `confirm` asks twice (when choosing a password); resolves null when cancelled. */
export interface PasswordAsk { title: string; body: string; confirm: boolean; resolve: (password: string | null) => void }
/** Thrown to stop an operation the user cancelled; shown to nobody. */
export class Cancelled extends Error {}
export interface State { loaded: Loaded | null; busy: Busy | null; error: string | null; notice: string | null; log: string[]; rev: number; ask: Ask | null; pw: PasswordAsk | null; history: Doc[] }

let state: State = { loaded: null, busy: null, error: null, notice: null, log: [], rev: 0, ask: null, pw: null, history: [] };
const subs = new Set<() => void>();
const set = (p: Partial<State>) => { state = { ...state, ...p, rev: state.rev + 1 }; subs.forEach((f) => f()); };
export const getState = () => state;
export function useStore(): State {
  const [, force] = useState(0);
  useEffect(() => { const f = () => force((n) => n + 1); subs.add(f); return () => { subs.delete(f); }; }, []);
  return state;
}

export const clone = <T,>(v: T): T => structuredClone(v);
const logLine = (s: string) => set({ log: [...state.log.slice(-200), s] });
export const setError = (e: unknown) => set({ error: e instanceof Error ? e.message : String(e) });
export const clearError = () => set({ error: null });
export const notify = (s: string | null) => set({ notice: s });
const progress = (label: string) => (done: number, total: number) => set({ busy: { label, done, total } });

async function guarded<T>(label: string, f: () => Promise<T>): Promise<T | undefined> {
  if (state.busy) return undefined;
  set({ busy: { label, done: 0, total: 0 }, error: null });
  try { return await f(); } catch (e) { if (!(e instanceof Cancelled)) setError(e); return undefined; } finally { set({ busy: null }); }
}

function load(l: Omit<Loaded, "baseDoc" | "doc">) {
  const baseDoc = new Codeplug(l.base).export();
  set({ loaded: { ...l, baseDoc, doc: clone(baseDoc) }, notice: null, history: [] });
}

// ------------------------------------------------------------------ loading
export async function readRadio() {
  let radio: Radio | null = null;
  await guarded("Connecting", async () => {
    const port = await WebSerialPort.open();
    radio = new Radio(port, { log: logLine });
    await radio.init();
    const b = await Writer.backup(radio, true, logLine, (p) => set({ busy: { label: p.step, done: p.done, total: p.total } }));
    load({ source: "radio", label: `Radio ${radio.firmware}`, base: b.image, contacts: b.contacts ? Contacts.decode(b.contacts) : null, baseContacts: b.contacts ? Contacts.decode(b.contacts) : null, contactsRaw: b.contacts, contactsStart: b.contactsStart });
  });
  try { await (radio as Radio | null)?.close(); } catch { /* ignore */ }
}

export async function loadDemo() {
  await guarded("Loading demo", async () => {
    const res = await fetch(import.meta.env.BASE_URL + "demo.img");
    if (!res.ok) throw new Error("could not load the demo data");
    const raw = new Uint8Array(await res.arrayBuffer());
    const sim = new SimSerial(raw);
    const radio = new Radio(sim, { settle: false });
    await radio.connect(); await radio.program();
    const img = await radio.readImage();
    const [start, data] = await Transfer.readContacts(radio);
    load({ source: "demo", label: "Demo radio (fictional data)", base: img, contacts: Contacts.decode(data), baseContacts: Contacts.decode(data), contactsRaw: data, contactsStart: start });
  });
}

export async function openFile(file: File) {
  await guarded("Opening", async () => {
    if (file.size > 20 * 1024 * 1024) throw new PlanError("that file is too large to be a radio backup");
    let data: Uint8Array = new Uint8Array(await file.arrayBuffer());
    if (Vault.isEncrypted(data)) data = await unlock(data, file.name);
    if (data.length === 819200) {
      load({ source: "image", label: file.name, base: new Image(data, {}), contacts: null, baseContacts: null, contactsRaw: null, contactsStart: null });
      return;
    }
    const b = Transfer.openBundle(data);
    const cs = b.contacts ? Contacts.decode(b.contacts) : null;
    load({ source: "backup", label: file.name, base: b.image, contacts: cs, baseContacts: cs, contactsRaw: b.contacts, contactsStart: b.contactsStart });
  });
}

export function clearLoaded() { set({ loaded: null, notice: null, history: [] }); }
export function discardEdits() {
  const l = state.loaded;
  if (l) set({ loaded: { ...l, doc: clone(l.baseDoc), contacts: l.baseContacts ? [...l.baseContacts] : null }, history: [] });
}

// ------------------------------------------------------------------ editing
export function edit(f: (doc: Doc) => void, notice?: string): boolean {
  const l = state.loaded;
  if (!l) return false;
  const doc = clone(l.doc);
  try { f(doc); } catch (e) { setError(e); return false; }
  set({ loaded: { ...l, doc }, history: [...state.history.slice(-49), l.doc], ...(notice ? { notice } : {}) });
  return true;
}
export function undo() {
  const l = state.loaded, h = state.history;
  if (!l || !h.length) return;
  set({ loaded: { ...l, doc: h[h.length - 1] }, history: h.slice(0, -1), notice: "Undone." });
}
/** Ask the user a yes/no question in a dialog; resolves when they answer. */
/** Ask for a password in a dialog. Resolves null if the user cancels. */
export const askPassword = (title: string, body: string, confirm = false) =>
  new Promise<string | null>((resolve) => set({ busy: null, pw: { title, body, confirm, resolve: (p) => { set({ pw: null }); resolve(p); } } }));

/** Decrypt a password-protected backup, asking for the password again after a wrong one, until it works or the user cancels. */
async function unlock(data: Uint8Array, name: string): Promise<Uint8Array> {
  if (!Vault.isEncrypted(data)) return data;
  let note = "";
  for (;;) {
    const pw = await askPassword("Password-protected backup", `${note}Enter the password for ${name}.`);
    if (pw === null) throw new Cancelled();
    try { return await Vault.decrypt(data, pw); }
    catch (e) { if (e instanceof Vault.VaultError && /wrong password/.test(e.message)) { note = "That password did not work. "; continue; } throw e; }
  }
}

/** The current data as a backup file; with `protect`, asks for a new password and encrypts it. Null if cancelled or nothing is loaded. */
export async function backupFile(protect: boolean): Promise<Uint8Array | null> {
  const plain = backupBytes();
  if (!plain || !protect) return plain;
  const pw = await askPassword("Protect this backup", `Choose a password of at least ${Vault.MIN_PASSWORD} characters. There is no way to recover the backup if you forget it, and it is not stored anywhere.`, true);
  if (pw === null) return null;
  try { return await Vault.encrypt(plain, pw); } catch (e) { setError(e); return null; }
}

export const askUser = (title: string, body: string, ok = "Continue") => new Promise<boolean>((resolve) => set({ ask: { title, body, ok, resolve: (y) => { set({ ask: null }); resolve(y); } } }));
export function setContacts(cs: Contact[]) { const l = state.loaded; if (l) set({ loaded: { ...l, contacts: cs } }); }

export interface Pending { diff: Diff.DiffResult; changes: ReturnType<typeof Writer.prepareEdits>; problems: string[]; contactBlocks: number[]; error: string | null }

/** What would be written right now, computed offline. */
export function pending(): Pending | null {
  const l = state.loaded;
  if (!l) return null;
  const diff = Diff.all(l.baseDoc, l.doc, l.baseContacts, l.contacts);
  let changes: Pending["changes"] = [], problems: string[] = [], error: string | null = null;
  try {
    const work = new Image(l.base.raw, l.base.meta);
    new Codeplug(work).apply(clone(l.doc));
    problems = new Codeplug(work).check();
    changes = work.diff(l.base);
    for (const c of changes) if (Writer.PROTECTED.has(c.id) || !Writer.WRITABLE.has(c.id)) throw new PlanError(`refusing to write block 0x${c.id.toString(16)}`);
  } catch (e) { error = e instanceof Error ? e.message : String(e); }
  let contactBlocks: number[] = [];
  if (l.contacts && l.contactsRaw && !error) {
    try { contactBlocks = Contacts.changedBlocks(l.contactsRaw, Contacts.apply(l.contactsRaw, l.contacts)); } catch (e) { error = e instanceof Error ? e.message : String(e); }
  }
  return { diff, changes, problems, contactBlocks, error };
}

export const canWrite = () => state.loaded?.source === "radio" || state.loaded?.source === "demo";
export const editCount = () => { const p = pending(); return p ? Diff.total(p.diff) : 0; };

// ------------------------------------------------------------------ writing
export async function writeToRadio(force = false) {
  const l = state.loaded;
  if (!l) return;
  if (!canWrite()) { setError(new PlanError("Only data read from a radio can be written back. Use Read radio first, then apply your changes (or a preset) to it.")); return; }
  let radio: Radio | null = null;
  await guarded("Writing", async () => {
    const work = new Image(l.base.raw, l.base.meta);
    new Codeplug(work).apply(clone(l.doc));
    const changes = Writer.prepareEdits(work, l.base, force);
    const port = l.source === "demo" ? new SimSerial(l.base.raw) : await WebSerialPort.open();
    radio = new Radio(port, { settle: l.source !== "demo", log: logLine });
    await radio.init();
    if (changes.length) await Writer.writeEdits(radio, changes, l.base, force, logLine, (p) => set({ busy: { label: p.step, done: p.done, total: p.total } }));
    if (l.contacts && l.contactsRaw && l.contactsStart !== null) {
      const nw = Contacts.apply(l.contactsRaw, l.contacts);
      const ch = Contacts.changedBlocks(l.contactsRaw, nw);
      if (ch.length) {
        if (!changes.length) { await radio.connect(); await radio.program(); }
        await Transfer.writeContactChanges(radio, l.contactsStart, l.contactsRaw, nw, ch, logLine, progress("Writing contacts"));
      }
    }
    // the radio now holds the edited data: that is the new baseline
    const img = new Image(work.raw, l.base.meta);
    const baseDoc = new Codeplug(img).export();
    const contactsRaw = l.contacts && l.contactsRaw ? Contacts.apply(l.contactsRaw, l.contacts) : l.contactsRaw;
    set({ history: [], loaded: { ...l, base: img, baseDoc, doc: clone(baseDoc), baseContacts: l.contacts, contactsRaw }, notice: "Written to the radio and verified by reading each block back." });
  });
  try { await (radio as Radio | null)?.close(); } catch { /* ignore */ }
}

export function backupBytes(): Uint8Array | null {
  const l = state.loaded;
  if (!l) return null;
  return Transfer.makeBundle(l.base, l.contactsRaw, l.contactsStart);
}

export { bytesEq, LinkError };

// ------------------------------------------------------------------ restore, start-up picture
import * as Splash from "./core/splash";

/** Restore a .dm32bak onto the connected radio: plan, ask, then write, all in one connection. */
export async function restoreFromBackup(file: File, withContacts: boolean) {
  let radio: Radio | null = null;
  await guarded("Restoring", async () => {
    const bundle = Transfer.openBundle(await unlock(new Uint8Array(await file.arrayBuffer()), file.name));
    const port = await WebSerialPort.open();
    radio = new Radio(port, { log: logLine });
    await radio.init();
    const plan = await Writer.restore(radio, bundle, { contacts: withContacts, dryRun: false, confirm: async (p) => {
      set({ busy: null });
      const body = p.changes.length || p.restoreContacts
        ? `${p.changes.length} block(s) of settings, channels and zones will be overwritten${p.restoreContacts ? ", and the contact list will be replaced" : ""}.\n\n${p.notes.join("\n") || "No further notes."}\n\nCalibration is never restored.`
        : "The radio already matches this backup.";
      return askUser("Restore this backup to the radio?", body, "Restore");
    } }, logLine, (p) => set({ busy: { label: p.step, done: p.done, total: p.total } }));
    set({ notice: plan.changes.length || plan.restoreContacts ? "Restored and verified. Read the radio again to continue editing." : "The radio already matches this backup.", loaded: null, history: [] });
  });
  try { await (radio as Radio | null)?.close(); } catch { /* ignore */ }
}

export async function readSplash(): Promise<Uint8Array | undefined> {
  let radio: Radio | null = null;
  const out = await guarded("Reading the start-up picture", async () => {
    const port = await WebSerialPort.open();
    radio = new Radio(port, { log: logLine });
    await radio.init(); await radio.connect(); await radio.program();
    return Splash.read(radio, progress("Reading the start-up picture"));
  });
  try { await (radio as Radio | null)?.close(); } catch { /* ignore */ }
  return out;
}

/** Write a new picture. `saveOld` receives the picture currently on the radio before anything is overwritten. */
export async function writeSplash(data: Uint8Array, saveOld: (old: Uint8Array) => void) {
  let radio: Radio | null = null;
  await guarded("Writing the start-up picture", async () => {
    const port = await WebSerialPort.open();
    radio = new Radio(port, { log: logLine });
    await radio.init(); await radio.connect(); await radio.program();
    const old = await Splash.read(radio);
    saveOld(old);
    await Splash.write(radio, data, progress("Writing the start-up picture"));
    set({ notice: "The picture was written and verified. Power-cycle the radio to see it." });
  });
  try { await (radio as Radio | null)?.close(); } catch { /* ignore */ }
}
