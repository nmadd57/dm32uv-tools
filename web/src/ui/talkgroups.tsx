import { useState } from "preact/hooks";
import { checkAscii } from "../core/codec";
import * as Ops from "../core/ops";
import { Doc, isInt } from "../core/util";
import { HELP } from "../help";
import { edit, useStore } from "../store";
import { Card, ConfirmButton, Dialog, Field, Group, Select, TextInput } from "./kit";
import { ShareDialog } from "./share";

export function TalkGroups() {
  const { loaded } = useStore();
  const [dlg, setDlg] = useState<Doc | "new" | null>(null);
  const [q, setQ] = useState("");
  if (!loaded) return <Card title="Talk groups">Read a radio or open a backup first (Radio tab).</Card>;
  const tgs: Doc[] = loaded.doc.talk_groups ?? [];
  const shown = tgs.filter((t) => !q || String(t.name).toLowerCase().includes(q.toLowerCase()) || String(t.id).includes(q));
  return (
    <div class="stack">
      <div class="row"><input type="search" class="grow" placeholder="Search talk groups" aria-label="Search talk groups" value={q} onInput={(e) => setQ((e.target as HTMLInputElement).value)} /><button class="btn sm" onClick={() => setDlg("new")}>+ Add</button></div>
      <p class="muted small">{tgs.length} talk groups. A talk group is who a DMR call is addressed to.</p>
      <Card><ul class="list">
        {shown.map((t) => <li class="btnrow" key={t.index} onClick={() => setDlg(t)}><span class="n">{t.index}</span><span class="main"><div class="l1">{t.name}</div><div class="l2">ID {t.id}</div></span><span class="pill">{t.type}</span></li>)}
        {!shown.length && <li class="muted">Nothing matches.</li>}
      </ul></Card>
      <QuickMessages />
      {dlg && <TgDialog tg={dlg === "new" ? null : dlg} onClose={() => setDlg(null)} />}
    </div>
  );
}

function TgDialog({ tg, onClose }: { tg: Doc | null; onClose: () => void }) {
  const [name, setName] = useState<string>(tg?.name ?? "");
  const [id, setId] = useState<string>(tg ? String(tg.id) : "");
  const [type, setType] = useState<string>(tg?.type ?? "group");
  const [share, setShare] = useState(false);
  let err: string | null = null;
  try { checkAscii(name, 16, "name"); if (!name) err = "Give the talk group a name."; const n = Number(id); if (!isInt(n) || n < 0 || n > 16777215 || id === "") err = "The DMR ID is a whole number up to 16777215."; } catch (e) { err = (e as Error).message; }
  const save = () => {
    const ok = edit((d) => {
      if (tg) { const t = (d.talk_groups as Doc[]).find((x) => x.index === tg.index)!; t.name = name; t.id = Number(id); t.type = type; }
      else Ops.findOrAddTalkGroup(d, name, Number(id), type);
    }, tg ? "Talk group changed." : `Added “${name}”.`);
    if (ok) onClose();
  };
  const del = () => { if (tg && edit((d) => { Ops.removeTalkGroup(d, tg.index, null); }, "Talk group deleted. Undo is in the top bar.")) onClose(); };
  return (
    <Dialog title={tg ? "Edit talk group" : "Add a talk group"} onClose={onClose} actions={<>
      {tg && <ConfirmButton label="Delete" title="Delete this talk group?" body="Channels that transmit to it must be changed first, otherwise the delete is refused." onYes={del} />}
      {tg && <button class="btn sm alt" onClick={() => setShare(true)}>Share via QR</button>}
      <span class="grow" /><button class="btn plain" onClick={onClose}>Cancel</button><button class="btn" disabled={!!err} onClick={save}>Save</button></>}>
      {share && tg && <ShareDialog initial={{ talkGroups: [tg.index] }} onClose={() => setShare(false)} />}
      <Field label="Talk group name" info={HELP.TALK_GROUP_NAME}><TextInput value={name} maxLength={16} onInput={setName} /></Field>
      <Field label="DMR ID" error={name && err ? err : null}><TextInput inputMode="numeric" value={id} onInput={setId} /></Field>
      <Field label="Call type"><Select value={type} options={[["group", "group"], ["private", "private"], ["all", "all"]]} onChange={setType} /></Field>
    </Dialog>
  );
}

const QT_MAX = 20, QT_MAXLEN = 127;

function QuickMessages() {
  const { loaded } = useStore();
  const [dlg, setDlg] = useState<Doc | "new" | null>(null);
  const msgs: Doc[] = loaded?.doc.quick_messages ?? [];
  return (
    <Group title="Quick text messages" sub={`${msgs.length} of ${QT_MAX}`}>
      <div class="stack">
        <p class="muted small">{HELP.QUICK_MESSAGES}</p>
        <div class="row"><button class="btn sm" disabled={msgs.length >= QT_MAX} onClick={() => setDlg("new")}>+ Add</button>{msgs.length >= QT_MAX && <span class="muted small">All {QT_MAX} slots are used.</span>}</div>
        <ul class="list">
          {msgs.map((m) => <li class="btnrow" key={m.index} onClick={() => setDlg(m)}><span class="n">{m.index}</span><span class="main"><div class="l1">{m.text}</div></span></li>)}
          {!msgs.length && <li class="muted">No messages yet.</li>}
        </ul>
      </div>
      {dlg && <QuickDialog msg={dlg === "new" ? null : dlg} onClose={() => setDlg(null)} />}
    </Group>
  );
}

function QuickDialog({ msg, onClose }: { msg: Doc | null; onClose: () => void }) {
  const [text, setText] = useState<string>(msg?.text ?? "");
  let err: string | null = null;
  try { checkAscii(text, QT_MAXLEN, "message"); if (!text.trim()) err = "Type a message."; else if (text !== text.trim()) err = "Leading and trailing spaces are not kept by the radio."; } catch (e) { err = (e as Error).message; }
  const save = () => {
    const ok = edit((d) => {
      if (msg) (d.quick_messages as Doc[]).find((x) => x.index === msg.index)!.text = text;
      else Ops.addQuickMessage(d, text);
    }, msg ? "Message changed." : "Message added.");
    if (ok) onClose();
  };
  const del = () => { if (msg && edit((d) => { Ops.removeQuickMessage(d, msg.index as number); }, "Message deleted. Undo is in the top bar.")) onClose(); };
  return (
    <Dialog title={msg ? `Edit message ${msg.index}` : "Add a quick message"} onClose={onClose} actions={<>
      {msg && <ConfirmButton label="Delete" title="Delete this message?" body="The messages after it move up one slot." onYes={del} />}
      <span class="grow" /><button class="btn plain" onClick={onClose}>Cancel</button><button class="btn" disabled={!!err} onClick={save}>Save</button></>}>
      <Field label="Message" info={HELP.QUICK_MESSAGE_TEXT} error={text && err ? err : null}><TextInput value={text} maxLength={QT_MAXLEN} onInput={setText} /></Field>
      <p class="muted small">{text.length} of {QT_MAXLEN} characters</p>
    </Dialog>
  );
}
