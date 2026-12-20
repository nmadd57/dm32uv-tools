import { useState } from "preact/hooks";
import { MIN_PASSWORD } from "../core/vault";
import { PasswordAsk } from "../store";
import { Dialog, Field, TextInput } from "./kit";

/** Asks for a password. When choosing one ("confirm") it asks twice and requires the minimum length. */
export function PasswordDialog({ ask }: { ask: PasswordAsk }) {
  const [a, setA] = useState(""), [b, setB] = useState(""), [show, setShow] = useState(false);
  const tooShort = ask.confirm && [...a].length < MIN_PASSWORD;
  const mismatch = ask.confirm && a !== b;
  const ok = a.length > 0 && !tooShort && !mismatch;
  const go = () => { if (ok) ask.resolve(a); };
  const field = (value: string, set: (v: string) => void, label: string) => (
    <div onKeyDown={(e) => { if ((e as KeyboardEvent).key === "Enter") go(); }}>
      <Field label={label}><TextInput type={show ? "text" : "password"} value={value} onInput={set} /></Field>
    </div>
  );
  return (
    <Dialog title={ask.title} onClose={() => ask.resolve(null)}
      actions={<><button class="btn plain" onClick={() => ask.resolve(null)}>Cancel</button><button class="btn" disabled={!ok} onClick={go}>{ask.confirm ? "Encrypt" : "Unlock"}</button></>}>
      <p class="small">{ask.body}</p>
      {field(a, setA, ask.confirm ? "New password" : "Password")}
      {ask.confirm && field(b, setB, "Type it again")}
      <label class="sw"><input type="checkbox" checked={show} onChange={() => setShow(!show)} /> <span class="small">Show the password</span></label>
      {ask.confirm && a.length > 0 && tooShort && <div class="err-text">At least {MIN_PASSWORD} characters.</div>}
      {ask.confirm && !tooShort && b.length > 0 && mismatch && <div class="err-text">The two entries differ.</div>}
    </Dialog>
  );
}
