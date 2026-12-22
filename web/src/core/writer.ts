import { Codeplug } from "./codeplug";
import { Change, Image, SENTINEL } from "./image";
import { Radio } from "./link";
import * as Transfer from "./transfer";
import { PlanError, bytesEq, hex2 } from "./util";

/**
 * The safe write paths, shared by every front end. Every entry point either finishes with each page verified by
 * read-back, or throws; nothing is written before all preflight checks pass. The caller owns the radio and must close() it.
 */
export const PROTECTED = new Set([0x02]);
/** Blocks an edit may touch: channels, tx-contact tables, talk groups, settings, rx groups, scan lists, zones, radio ids. */
export const WRITABLE = new Set<number>([...Array.from({ length: 0x44 - 0x12 + 1 }, (_, i) => 0x12 + i), 0x03, 0x04, 0x06, 0x0a, 0x0f, 0x10, 0x11, ...Array.from({ length: 9 }, (_, i) => 0x5c + i), 0x65, 0x66, 0x67]);

export interface Progress { step: string; done: number; total: number }

export function prepareEdits(work: Image, base: Image, force = false): Change[] {
  const changes = work.diff(base);
  if (!changes.length) throw new PlanError("nothing to write: no changes");
  for (const c of changes) if (PROTECTED.has(c.id) || !WRITABLE.has(c.id)) throw new PlanError(`refusing to write block 0x${hex2(c.id)} (not on the writable list)`);
  const probs = new Codeplug(work).check();
  if (probs.length && !force) throw new PlanError("cross-reference problems (fix them or force):\n" + probs.join("\n"));
  return changes;
}

export async function writeEdits(r: Radio, changes: Change[], base: Image, force = false, log: (s: string) => void = () => {}, progress: (p: Progress) => void = () => {}): Promise<string> {
  const model = await r.connect();
  const fw = r.firmware;
  const baseFw = base.meta.firmware;
  if (baseFw && baseFw !== fw && !force) throw new PlanError(`firmware differs from the base read (${baseFw} vs ${fw}); read the radio again`);
  await r.program();
  log(`radio: ${model} ${fw}`);
  const ids = await r.scanIds();
  for (const c of changes) {
    if (c.addr === SENTINEL) {
      if (ids.has(c.id)) throw new PlanError(`block 0x${hex2(c.id)} already exists on the radio but not in the base read; read again`);
    } else if (ids.get(c.id) !== c.addr) throw new PlanError(`block 0x${hex2(c.id)} moved on the radio since the base read; read again`);
    else if (!bytesEq(await r.read(c.addr), base.page(c.id).bytes()) && !force)
      throw new PlanError(`block 0x${hex2(c.id)} on the radio differs from the base read: read again and redo the edit`);
  }
  await Transfer.writePages(r, changes, log, (d, t) => progress({ step: "writing", done: d, total: t }));
  return fw;
}

export interface Backup { image: Image; contacts: Uint8Array | null; contactsStart: number | null }

export async function backup(r: Radio, withContacts = true, log: (s: string) => void = () => {}, progress: (p: Progress) => void = () => {}): Promise<Backup> {
  await r.connect();
  await r.program();
  const img = await r.readImage((d, t) => progress({ step: "reading config", done: d, total: t }));
  if (!withContacts) return { image: img, contacts: null, contactsStart: null };
  const [start, data] = await Transfer.readContacts(r, log);
  return { image: img, contacts: data, contactsStart: start };
}

export interface RestorePlan { changes: Change[]; notes: string[]; restoreContacts: boolean }

/** Restore `bundle` onto the radio. With dryRun nothing is written and the plan is returned. */
export async function restore(r: Radio, bundle: Transfer.Bundle, o: { contacts?: boolean; includeCalibration?: boolean; force?: boolean; dryRun?: boolean; confirm?: (plan: RestorePlan) => Promise<boolean> } = {},
  log: (s: string) => void = () => {}, progress: (p: Progress) => void = () => {}): Promise<RestorePlan> {
  const { contacts = false, includeCalibration = false, force = false, dryRun = true } = o;
  const model = await r.connect();
  const bm = bundle.manifest.model;
  if (typeof bm === "string" && bm && bm !== model) throw new PlanError(`backup is for ${bm} but the radio is ${model}`);
  const bf = bundle.manifest.firmware;
  if (typeof bf === "string" && bf && bf !== r.firmware && !force) throw new PlanError(`backup firmware ${bf} differs from radio firmware ${r.firmware}; force to override`);
  await r.program();
  const live = await r.readImage((d, t) => progress({ step: "reading radio", done: d, total: t }));
  const [changes, notes] = Transfer.planRestore(bundle.image, live, includeCalibration);
  const withContacts = contacts && bundle.contacts !== null && bundle.contactsStart !== null;
  const plan: RestorePlan = { changes, notes, restoreContacts: withContacts };
  if (dryRun || (!changes.length && !withContacts)) return plan;
  if (o.confirm && !(await o.confirm(plan))) return { ...plan, changes: [], restoreContacts: false };
  await r.scanIds();
  await Transfer.writePages(r, changes, log, (d, t) => progress({ step: "restoring", done: d, total: t }));
  if (withContacts) await Transfer.writeContacts(r, bundle.contactsStart!, bundle.contacts!, log);
  return plan;
}
