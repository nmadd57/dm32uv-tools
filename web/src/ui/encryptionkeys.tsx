import { useEffect, useState } from "preact/hooks";
import { Codeplug, EK_KEYLEN, EK_MAX } from "../core/codeplug";
import * as Ops from "../core/ops";
import { Doc } from "../core/util";
import { edit, useStore } from "../store";
import { Draft } from "./inline";
import { ConfirmButton, Dialog, Field, Group, Select, TextInput } from "./kit";

const INFO = {
  keys: "The radio's encryption keys: up to 8 named slots, each with a type and a secret key. A digital channel picks one by its number. Nobody can decrypt a channel without the same key, so every radio on that channel needs the same key. Keys are secrets: this app never shows one unless you ask, and never puts one in an export, a share or a comparison.",
  name: "A label for this key slot, 1 to 10 plain characters, different from the other slots. It is only for you; the radio and other radios never see it.",
  type: "How the key is used. AES-256 is the strong choice. AES-128 is also strong. ARC4 and Custom are weak by today's standards: use them only to match an older system.",
  key: "The secret itself, as hex digits (0 to 9 and A to F). It must be exactly the right length for the type. Use Generate for a random key, then share it with the other radios some safe way.",
};
const TYPES: [string, string][] = [["aes256", "AES-256 (recommended)"], ["aes128", "AES-128"], ["arc4", "ARC4 (weak, 5 bytes)"], ["custom", "Custom (weak, 7 bytes)"]];
const typeLabel = (t: string) => (t === "none" ? "None" : (TYPES.find(([v]) => v === t)?.[1] ?? t));
const digits = (t: string) => 2 * (EK_KEYLEN.get(t) ?? 0);
const ek = (d: Doc): Doc[] => (d.encryption_keys as Doc).keys as Doc[];
const cleanHex = (t: string) => t.replace(/[^0-9a-fA-F]/g, "").toUpperCase();

/** A fresh random key from the browser's secure random source, as hex digits. */
export function generateKey(type: string): string {
  const b = new Uint8Array(EK_KEYLEN.get(type) ?? 0);
  crypto.getRandomValues(b);
  return Array.from(b, (x) => x.toString(16).padStart(2, "0")).join("").toUpperCase();
}

function KeyDialog({ title, name: name0, type: type0, lockType, takenNames, onSave, onClose }: {
  title: string; name?: string; type: string; lockType?: boolean; takenNames?: string[]; onSave: (r: { name: string; type: string; key: string }) => void; onClose: () => void;
}) {
  const [name, setName] = useState(name0 ?? "");
  const [type, setType] = useState(type0);
  const [key, setKey] = useState("");
  const [shown, setShown] = useState(false);
  const want = digits(type);
  const nameErr = name0 === undefined ? (name.length < 1 || name.length > 10 ? "1 to 10 characters." : takenNames?.includes(name) ? "Another slot already has this name." : null) : null;
  const keyErr = key.length === 0 ? "Enter or generate a key." : key.length !== want ? `${want} hex digits for this type (you have ${key.length}).` : null;
  useEffect(() => { setKey(""); }, [type]);
  return (
    <Dialog title={title} onClose={onClose} actions={<>
      <button class="btn alt" onClick={onClose}>Cancel</button>
      <button class="btn" disabled={!!nameErr || !!keyErr} onClick={() => { onSave({ name, type, key }); setKey(""); onClose(); }}>Save</button>
    </>}>
      {name0 === undefined && <Field label="Name" info={INFO.name} error={name ? nameErr : null}><TextInput value={name} maxLength={10} onInput={(v) => setName(v.replace(/[^\x20-\x7e]/g, "").slice(0, 10))} /></Field>}
      {!lockType && <Field label="Type" info={INFO.type}><Select value={type} options={TYPES} onChange={setType} /></Field>}
      <Field label="Key" info={INFO.key} error={key ? keyErr : null}>
        <TextInput value={key} type={shown ? "text" : "password"} maxLength={want} onInput={(v) => setKey(cleanHex(v).slice(0, want))} placeholder={`${want} hex digits`} />
      </Field>
      <div class="row">
        <button class="btn sm alt" onClick={() => setKey(generateKey(type))}>Generate</button>
        <button class="btn sm alt" onClick={() => setShown(!shown)}>{shown ? "Hide key" : "Show key"}</button>
      </div>
    </Dialog>
  );
}

/** The one place a key is shown: it closes by itself after 30 seconds and forgets the text. */
function RevealDialog({ hex, name, onClose }: { hex: string; name: string; onClose: () => void }) {
  const [left, setLeft] = useState(30);
  const [note, setNote] = useState("");
  useEffect(() => {
    const t = setInterval(() => setLeft((s) => { if (s <= 1) { onClose(); return 0; } return s - 1; }), 1000);
    return () => clearInterval(t);
  }, []);
  const copy = async () => { try { await navigator.clipboard.writeText(hex); setNote("Copied. Clear your clipboard when you have used it."); } catch { setNote("Copy is blocked here: select the text instead."); } };
  return (
    <Dialog title={`Key: ${name}`} onClose={onClose} actions={<>
      <button class="btn alt" onClick={copy}>Copy</button>
      <button class="btn" onClick={onClose}>Hide</button>
    </>}>
      <p class="small muted">Anyone who sees this can read the traffic of every channel that uses it. Hiding in {left} s.</p>
      <p class="mono" data-testid="revealed-key" style="word-break:break-all">{hex}</p>
      {note && <p class="small">{note}</p>}
    </Dialog>
  );
}

/** Encryption keys: up to 8 named key slots (block 0x10). A key is written from a write-only field and is never part of the document. */
export function EncryptionKeysGroup() {
  const { loaded } = useStore();
  const [adding, setAdding] = useState(false);
  const [rekey, setRekey] = useState<number | null>(null);
  const [reveal, setReveal] = useState<{ hex: string; name: string } | null>(null);
  if (!loaded || !loaded.doc.encryption_keys || Object.keys(loaded.doc.encryption_keys as Doc).length === 0) return null;
  const keys = ek(loaded.doc);
  const chans = (loaded.doc.channels as Doc[]) ?? [];
  const users = (n: number) => chans.filter((c) => c.encryption_key === n && (c.mode === "digital" || c.mode === "fixed_digital")).length;
  const stateOf = (e: Doc) => (e.slot === "unused" ? "unused" : Object.prototype.hasOwnProperty.call(e, "key") ? "new key (not written yet)" : e.type === "none" ? "no key needed" : e.has_key ? (e.fingerprint ? `key set, fingerprint ${e.fingerprint}` : "key set") : "NO KEY");
  const revealHex = (i: number): string | null => {
    const e = keys[i];
    if (typeof e.key === "string") return e.key.toUpperCase();
    try { return new Codeplug(loaded.base).revealEncryptionKey(typeof e.from === "number" ? e.from : i + 1); } catch { return null; }
  };
  const used = keys.filter((e) => e.slot !== "unused").length;
  return (
    <Group title="Encryption keys" sub={`${used} of ${EK_MAX} slots`}>
      <p class="small muted">{INFO.keys}</p>
      {keys.map((e, i) => e.slot === "unused" ? null : (
        <Group key={i} title={`Key ${i + 1}`} sub={`${e.name} · ${typeLabel(String(e.type))}`}>
          <Draft label="Name" info={INFO.name} maxLength={10} value={String(e.name)} clean={(x) => x.replace(/[^\x20-\x7e]/g, "").slice(0, 10)}
            check={(t) => (t.length < 1 || t.length > 10 ? "1 to 10 characters." : keys.some((o, j) => j !== i && o.name === t) ? "Another slot already has this name." : null)}
            commit={(t) => edit((x) => { ek(x)[i].name = t; })} />
          <p class="small">Type: <b>{typeLabel(String(e.type))}</b> · {stateOf(e)}{users(i + 1) ? ` · used by ${users(i + 1)} channel${users(i + 1) === 1 ? "" : "s"}` : ""}</p>
          <div class="row">
            <button class="btn sm alt" onClick={() => setRekey(i)}>New key…</button>
            <ConfirmButton label="Show key" title="Show this key?" body="The key is shown on screen for 30 seconds. Anyone who can see your screen can read the traffic that uses it." ok="Show" cls="btn sm alt"
              disabled={e.type === "none"} onYes={() => { const h = revealHex(i); if (h) setReveal({ hex: h, name: String(e.name) }); }} />
            <ConfirmButton label="Remove" title={`Remove key ${i + 1}?`}
              body={users(i + 1) ? `${users(i + 1)} channel(s) use this key. They will stop encrypting (key none, encryption off) and channels on later keys move up. Undo brings it back until you write.` : "The key is removed and later keys move up. Undo brings it back until you write."}
              ok="Remove" onYes={() => edit((x) => { Ops.removeEncryptionKeys(x, [i + 1]); })} />
          </div>
        </Group>
      ))}
      <div class="row"><button class="btn sm alt" disabled={keys.length >= EK_MAX} onClick={() => setAdding(true)}>Add key…</button></div>
      {adding && <KeyDialog title="Add key" type="aes256" takenNames={keys.map((k) => String(k.name))} onClose={() => setAdding(false)}
        onSave={(r) => edit((x) => { Ops.addEncryptionKey(x, r.name, r.type, r.key); })} />}
      {rekey !== null && <KeyDialog title={`New key for ${keys[rekey]?.name ?? ""}`} name={String(keys[rekey]?.name ?? "")} type={String(keys[rekey]?.type) === "none" ? "aes256" : String(keys[rekey]?.type)} onClose={() => setRekey(null)}
        onSave={(r) => edit((x) => { const t = ek(x)[rekey]; t.type = r.type; t.key = r.key; })} />}
      {reveal && <RevealDialog hex={reveal.hex} name={reveal.name} onClose={() => setReveal(null)} />}
    </Group>
  );
}
