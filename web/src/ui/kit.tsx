import { ComponentChildren } from "preact";
import { useEffect, useRef, useState } from "preact/hooks";
import { LABEL_HELP } from "../help";

/** Small building blocks shared by every screen. Everything is rendered through Preact, which escapes text. */

export function Info({ title, text }: { title: string; text: string }) {
  const [open, setOpen] = useState(false);
  return (
    <>
      <button type="button" class="info" aria-label={`About: ${title}`} onClick={(e) => { e.preventDefault(); e.stopPropagation(); setOpen(true); }}>i</button>
      {open && <Dialog title={title} onClose={() => setOpen(false)} actions={<button class="btn" onClick={() => setOpen(false)}>OK</button>}><div class="body">{text}</div></Dialog>}
    </>
  );
}

export function Dialog({ title, onClose, children, actions }: { title: string; onClose: () => void; children: ComponentChildren; actions?: ComponentChildren }) {
  const ref = useRef<HTMLDivElement>(null);
  useEffect(() => {
    const prev = document.activeElement as HTMLElement | null;
    ref.current?.querySelector<HTMLElement>("input,select,textarea,button")?.focus();
    const key = (e: KeyboardEvent) => { if (e.key === "Escape") onClose(); };
    document.addEventListener("keydown", key);
    return () => { document.removeEventListener("keydown", key); prev?.focus?.(); };
  }, []);
  return (
    <div class="scrim" onMouseDown={(e) => { if (e.target === e.currentTarget) onClose(); }}>
      <div class="dlg" role="dialog" aria-modal="true" aria-label={title} ref={ref}>
        <h2>{title}</h2>
        {children}
        {actions && <div class="acts">{actions}</div>}
      </div>
    </div>
  );
}

/** A button that asks before doing something that can't be undone. */
export function ConfirmButton({ label, title, body, ok, onYes, cls = "btn danger sm", disabled }: { label: string; title: string; body: string; ok?: string; onYes: () => void; cls?: string; disabled?: boolean }) {
  const [open, setOpen] = useState(false);
  return (
    <>
      <button type="button" class={cls} disabled={disabled} onClick={() => setOpen(true)}>{label}</button>
      {open && (
        <Dialog title={title} onClose={() => setOpen(false)} actions={<><button class="btn plain" onClick={() => setOpen(false)}>Cancel</button><button class="btn danger" onClick={() => { setOpen(false); onYes(); }}>{ok ?? label}</button></>}>
          <div class="body">{body}</div>
        </Dialog>
      )}
    </>
  );
}

export function Group({ title, sub, open, children, flat }: { title: ComponentChildren; sub?: string; open?: boolean; children: ComponentChildren; flat?: boolean }) {
  return (
    <details class={"grp" + (flat ? " flat" : "")} open={open}>
      <summary><span class="pm" aria-hidden="true" /><span class="grow"><span class="t">{title}</span>{sub && <span class="s"> · {sub}</span>}</span></summary>
      <div class="body">{children}</div>
    </details>
  );
}

export function Card({ title, info, children, cls = "" }: { title?: string; info?: string; children: ComponentChildren; cls?: string }) {
  return (
    <section class={"card " + cls}>
      {title && <h2 class="row" style="gap:.4rem">{title}{info && <Info title={title} text={info} />}</h2>}
      {children}
    </section>
  );
}

export function helpFor(label: string): string | undefined { return LABEL_HELP[label]; }

export function Field({ label, info, error, children }: { label: string; info?: string; error?: string | null; children: ComponentChildren }) {
  const help = info ?? helpFor(label);
  return (
    <label class="f">
      <span class="lab">{label}{help && <Info title={label} text={help} />}</span>
      {children}
      {error && <div class="err-text" role="alert">{error}</div>}
    </label>
  );
}

export function TextInput({ value, onInput, ...rest }: { value: string; onInput: (v: string) => void; maxLength?: number; placeholder?: string; type?: string; inputMode?: "text" | "decimal" | "numeric" }) {
  return <input type={rest.type ?? "text"} value={value} maxLength={rest.maxLength} placeholder={rest.placeholder} inputMode={rest.inputMode} autocomplete="off" spellcheck={false} onInput={(e) => onInput((e.target as HTMLInputElement).value)} />;
}

export function Select({ value, options, onChange }: { value: string; options: [string, string][]; onChange: (v: string) => void }) {
  return <select value={value} onChange={(e) => onChange((e.target as HTMLSelectElement).value)}>{options.map(([v, l]) => <option value={v} key={v}>{l}</option>)}</select>;
}

export function Switch({ label, info, checked, onChange }: { label: string; info?: string; checked: boolean; onChange: (v: boolean) => void }) {
  return (
    <div class="sw">
      <span class="lab">{label}</span>
      {info && <Info title={label} text={info} />}
      <input type="checkbox" aria-label={label} checked={checked} onChange={(e) => onChange((e.target as HTMLInputElement).checked)} />
    </div>
  );
}

export function Progress({ done, total }: { done: number; total: number }) {
  return total > 0 ? <div class="bar" role="progressbar" aria-valuenow={done} aria-valuemax={total}><i style={`width:${Math.round((100 * done) / total)}%`} /></div> : null;
}

/** Trigger a download of in-memory bytes. */
export function download(name: string, data: Uint8Array | string, type = "application/octet-stream") {
  const blob = new Blob([data as BlobPart], { type });
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = url; a.download = name; a.rel = "noopener";
  document.body.appendChild(a); a.click(); a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 10_000);
}

export const stamp = () => new Date().toISOString().slice(0, 16).replace(/[:T]/g, "-");
