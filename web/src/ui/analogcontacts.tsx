import { AC_ID_MAX, AC_MAX } from "../core/codeplug";
import { Doc } from "../core/util";
import { edit, useStore } from "../store";
import { Draft, numNorm } from "./inline";
import { ConfirmButton, Group } from "./kit";

const INFO = {
  contacts: "The analog quick-call list: people the radio can call on an analog channel by name. Each has a name of 1 to 16 plain characters and a number from 1 to 99999. Names must be different from each other, and so must the numbers. There can be 1 to 64.",
  name: "The name shown for this contact, 1 to 16 plain characters. No two contacts can share a name.",
  id: "The contact's number, from 1 to 99999 (digits only). No two contacts can share a number.",
};
const ac = (d: Doc): Doc => d.analog_contacts as Doc;
const idClean = (x: string) => x.replace(/[^0-9]/g, "").slice(0, 5);

/** Analog Contacts: the quick-call list of up to 64 names and numbers (block 0x06). */
export function AnalogContactsGroup() {
  const { loaded } = useStore();
  if (!loaded || !loaded.doc.analog_contacts || Object.keys(loaded.doc.analog_contacts as Doc).length === 0) return null;
  const contacts = ac(loaded.doc).contacts as Doc[];
  const setContact = (i: number, patch: Doc) => edit((x) => { Object.assign((ac(x).contacts as Doc[])[i], patch); });
  const add = () => edit((x) => {
    const list = ac(x).contacts as Doc[];
    const ids = new Set(list.map((c) => c.id)), names = new Set(list.map((c) => c.name));
    let id = 1; while (ids.has(id) && id < AC_ID_MAX) id++;
    let n = list.length + 1; while (names.has(`Contact ${n}`)) n++;
    list.push({ name: `Contact ${n}`.slice(0, 16), id });
  });
  return (
    <Group title="Analog Contacts" sub={`${contacts.length} contact${contacts.length === 1 ? "" : "s"}`}>
      <p class="small muted">{INFO.contacts} Numbers the radio holds that this app does not recognise are shown as they are and kept unless you change that field.</p>
      <Group title="Contacts" sub={`${contacts.length} of ${AC_MAX}`}>
        {contacts.map((c, i) => (
          <Group key={i} title={`Contact ${i + 1}`} sub={`${c.name}`}>
            <Draft label="Name" info={INFO.name} maxLength={16} value={String(c.name)} clean={(x) => x.replace(/[^\x20-\x7e]/g, "").slice(0, 16)}
              check={(t) => (t.length < 1 || t.length > 16 ? "1 to 16 characters." : contacts.some((o, j) => j !== i && o.name === t) ? "Another contact already has this name." : null)}
              commit={(t) => setContact(i, { name: t })} />
            <Draft label="Number" info={INFO.id} inputMode="numeric" norm={numNorm} maxLength={5} value={String(c.id)} clean={idClean}
              check={(t) => (!/^\d{1,5}$/.test(t) || Number(t) < 1 || Number(t) > AC_ID_MAX ? `1 to ${AC_ID_MAX}, digits only.` : contacts.some((o, j) => j !== i && o.id === Number(t)) ? "Another contact already has this number." : null)}
              commit={(t) => setContact(i, { id: Number(t) })} />
            <div class="row"><ConfirmButton label="Remove" title={`Remove contact ${i + 1}?`} body="The contact is removed from the list and the ones after it move up. Undo brings it back until you write." ok="Remove"
              disabled={contacts.length <= 1} onYes={() => edit((x) => { (ac(x).contacts as Doc[]).splice(i, 1); })} /></div>
          </Group>
        ))}
        <div class="row"><button class="btn sm alt" disabled={contacts.length >= AC_MAX} onClick={add}>Add contact</button></div>
      </Group>
    </Group>
  );
}
