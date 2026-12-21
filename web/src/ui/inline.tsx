import { useEffect, useRef, useState } from "preact/hooks";
import { Field, TextInput } from "./kit";

const same = (t: string) => t;
/** Numbers compare by value: 500 and 500.0 and 0500 are one value. */
export const numNorm = (t: string) => (/^\d+(\.\d+)?$/.test(t) ? String(Number(t)) : t);

/**
 * A text field that edits the document as you type, like the other settings: a value that passes `check` is committed at
 * once; anything else stays a draft with a message and the document keeps its last good value. An undo puts the stored
 * value back into the field.
 */
export function Draft({ label, info, value, check, commit, clean, norm = same, maxLength, inputMode }: {
  label: string; info?: string; value: string; check: (t: string) => string | null; commit: (t: string) => void;
  clean?: (t: string) => string; norm?: (t: string) => string; maxLength?: number; inputMode?: "text" | "decimal" | "numeric";
}) {
  const [text, setText] = useState(value);
  const last = useRef(value);
  // `norm` makes equivalent spellings count as the same value (500 and 500.0), so typing is never rewritten under your fingers.
  useEffect(() => { if (value !== last.current) { last.current = value; if (norm(text) !== norm(value)) setText(value); } }, [value]);
  const changed = norm(text) !== norm(value);
  const err = changed ? check(text) : null;
  const onInput = (raw: string) => {
    const t = clean ? clean(raw) : raw;
    setText(t);
    if (norm(t) !== norm(value) && check(t) === null) commit(t);
  };
  return <Field label={label} info={info} error={err}><TextInput value={text} maxLength={maxLength} inputMode={inputMode} onInput={onInput} /></Field>;
}

/** A list option, with the radio's own value kept visible when the lists do not offer it. */
export const withCurrent = (opts: [string, string][], cur: string): [string, string][] =>
  opts.some(([v]) => v === cur) ? opts : [...opts, [cur, `(radio value ${cur.replace("raw:", "")})`]];

export const whole = (s: string, lo: number, hi: number, step = 1) => /^\d+$/.test(s) && Number(s) >= lo && Number(s) <= hi && Number(s) % step === 0;
