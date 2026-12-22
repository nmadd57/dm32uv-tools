import { describe, expect, it } from "vitest";
import { AC_BASE, AC_BLOCK, AC_COUNT, AC_ID_MAX, AC_MAX, AC_SIZE, Codeplug } from "../src/core/codeplug";
import { docs as diffDocs } from "../src/core/diff";
import { Doc, PlanError } from "../src/core/util";
import { image } from "./vectors";

const page = (c: Codeplug) => c.img.page(AC_BLOCK).bytes();
const at = (b: Uint8Array, o: number, n: number) => Array.from(b.slice(o, o + n));
const ff = (n: number) => new Array(n).fill(0xff);
const ascii = (s: string) => Array.from(s).map((ch) => ch.charCodeAt(0));
const contact = (name: unknown, id: unknown) => ({ name, id });
const entry = (b: Uint8Array, i: number) => at(b, AC_BASE + i * AC_SIZE, AC_SIZE);

/** The list as the vendor software creates it: one contact, "AContacts 1" with ID 1, and the rest 0xFF. */
function blank(): Codeplug {
  const c = new Codeplug(image());
  const p = c.img.page(AC_BLOCK);
  p.put(AC_COUNT, Uint8Array.from(ff(0xa00 - AC_COUNT)));
  p.set(AC_COUNT, 1);
  p.put(AC_BASE, Uint8Array.from([...ascii("AContacts 1"), 0, 0xff, 0xff, 0xff, 0xff, 1, ...ff(15)]));
  return c;
}

const edit = (c: Codeplug, rows: unknown): Codeplug => { c.applyAnalogContacts({ contacts: rows } as Doc); return c; };
function refused(rows: unknown, c = blank()) {
  const before = Array.from(page(c));
  expect(() => edit(c, rows)).toThrow(PlanError);
  expect(Array.from(page(c))).toEqual(before);
}
const changed = (a: Uint8Array, b: Uint8Array) => Array.from(a.keys()).filter((i) => a[i] !== b[i]);

describe("analog contacts", () => {
  it("decodes the vendor default", () => {
    expect(blank().decodeAnalogContacts().contacts).toEqual([contact("AContacts 1", 1)]);
  });

  it("decodes the bytes of the vendor software's six-contact session", () => {
    const c = blank();
    const p = c.img.page(AC_BLOCK);
    p.set(AC_COUNT, 6);
    const rows: [number[], number[]][] = [
      [[...ascii("Zed"), 0, ...ascii("tacts 1"), 0, 0xff, 0xff, 0xff, 0xff], [7, 0xff, 0xff, 0xff, 0xff]],
      [ascii("ABCDEFGHIJKLMNOP"), [1, 2, 3, 4, 5]], [ascii("ZYXWVUTSRQPONMLK"), [9, 8, 7, 6, 5]],
      [[...ascii("AContacts 4"), 0, 0xff, 0xff, 0xff, 0xff], [1, 0xff, 0xff, 0xff, 0xff]],
      [[...ascii("AContacts 5"), 0, 0xff, 0xff, 0xff, 0xff], [9, 9, 9, 9, 9]], [[...ascii("AContacts 6"), 0, 0xff, 0xff, 0xff, 0xff], [6, 5, 5, 3, 5]]];
    rows.forEach(([name, id], i) => { const o = AC_BASE + i * AC_SIZE; p.put(o, Uint8Array.from(name)); p.put(o + 16, Uint8Array.from(id)); });
    expect(c.decodeAnalogContacts().contacts).toEqual([contact("Zed", 7), contact("ABCDEFGHIJKLMNOP", 12345), contact("ZYXWVUTSRQPONMLK", 98765),
      contact("AContacts 4", 1), contact("AContacts 5", 99999), contact("AContacts 6", 65535)]);
  });

  it("a new contact writes the vendor layout and nothing past the ID digits", () => {
    const c = blank();
    const before = page(c).slice();
    edit(c, [contact("AContacts 1", 1), contact("Unit 7", 12345)]);
    const o = AC_BASE + AC_SIZE;
    expect(at(page(c), o, 21)).toEqual([...ascii("Unit 7"), ...new Array(10).fill(0), 1, 2, 3, 4, 5]);
    expect(page(c)[AC_COUNT]).toBe(2);
    expect(changed(before, page(c)).every((i) => i === AC_COUNT || (i >= o && i < o + 21))).toBe(true);
  });

  it("id limits", () => {
    for (const good of [1, 99999, 65535, 100]) edit(blank(), [contact("A", good)]);
    for (const bad of [0, -1, 100000, 1.5, "5", null, true, false]) refused([contact("A", bad)]);
  });

  it("name rules", () => {
    for (const good of ["A", "x".repeat(16), "A B,-z", " lead"]) edit(blank(), [contact(good, 1)]);
    for (const bad of ["", "x".repeat(17), "é", "tab\t", null, 5]) refused([contact(bad, 1)]);
  });

  it("names and ids must be unique", () => {
    refused([contact("A", 1), contact("A", 2)]);
    refused([contact("A", 1), contact("B", 1)]);
  });

  it("count limits", () => {
    edit(blank(), Array.from({ length: AC_MAX }, (_, i) => contact(`C${i}`, i + 1)));
    refused([]);
    refused(Array.from({ length: AC_MAX + 1 }, (_, i) => contact(`C${i}`, i + 1)));
  });

  it("removing shifts the rest up and blanks the vacated entry", () => {
    const c = new Codeplug(image());
    const rows = c.decodeAnalogContacts().contacts as Doc[];
    c.img.page(AC_BLOCK).put(AC_BASE + 4 * AC_SIZE + 21, new Uint8Array(11));
    const tail = entry(page(c), 3).slice(21);
    edit(c, [rows[0], rows[2], rows[3]]);
    const q = page(c);
    expect(c.decodeAnalogContacts().contacts).toEqual([rows[0], rows[2], rows[3]]);
    expect(q[AC_COUNT]).toBe(3);
    expect(entry(q, 3).slice(0, 21)).toEqual(ff(21));
    expect(entry(q, 3).slice(21)).toEqual(tail);
  });

  it("an edit leaves every other byte alone", () => {
    const c = new Codeplug(image());
    const before = page(c).slice();
    const rows = [...(c.decodeAnalogContacts().contacts as Doc[])];
    rows[1] = contact("Seven", 700);
    edit(c, rows);
    const o = AC_BASE + AC_SIZE;
    expect(changed(before, page(c)).every((i) => i >= o && i < o + 21)).toBe(true);
    expect((c.decodeAnalogContacts().contacts as Doc[])[1]).toEqual(contact("Seven", 700));
  });

  it("an unchanged list writes nothing and odd stored ids survive", () => {
    const c = new Codeplug(image());
    const o = AC_BASE + AC_SIZE;
    c.img.page(AC_BLOCK).put(o + 16, new Uint8Array(5));
    const x = c.decodeAnalogContacts();
    expect((x.contacts as Doc[])[1].id).toBe("raw:0000000000");
    const before = page(c).slice();
    c.applyAnalogContacts(x);
    expect(Array.from(page(c))).toEqual(Array.from(before));
    const rows = [...(x.contacts as Doc[])];
    rows[0] = contact("Renamed", rows[0].id);
    c.applyAnalogContacts({ contacts: rows });
    expect(at(page(c), o + 16, 5)).toEqual([0, 0, 0, 0, 0]);
    rows[1] = contact(rows[1].name, 8);
    c.applyAnalogContacts({ contacts: rows });
    expect(at(page(c), o + 16, 5)).toEqual([8, 0xff, 0xff, 0xff, 0xff]);
  });

  it("an unprogrammed count reads as empty", () => {
    const c = blank();
    c.img.page(AC_BLOCK).set(AC_COUNT, 0xff);
    expect(c.decodeAnalogContacts().contacts).toEqual([]);
  });

  it("unknown fields are refused and an empty doc does nothing", () => {
    const c = blank();
    const before = Array.from(page(c));
    expect(() => c.applyAnalogContacts({ contacts: [], extra: 1 } as Doc)).toThrow(PlanError);
    expect(() => edit(c, [{ name: "A", id: 1, x: 2 }])).toThrow(PlanError);
    c.applyAnalogContacts({});
    expect(Array.from(page(c))).toEqual(before);
  });

  it("a refused edit part way changes nothing", () => {
    refused([contact("AContacts 1", 1), contact("Good", 2), contact("Bad", 0)]);
  });

  it("export and apply round-trip", () => {
    const c = new Codeplug(image());
    const d = c.export();
    expect(((d.analog_contacts as Doc).contacts as Doc[])[2]).toEqual(contact("Everyone", AC_ID_MAX));
    const c2 = new Codeplug(image());
    c2.apply(d);
    expect(Array.from(page(c2))).toEqual(Array.from(page(c)));
  });

  it("the compare lists the changed contacts", () => {
    const a = new Codeplug(image()), b = new Codeplug(image());
    edit(b, [contact("Dispatch", 101), contact("Unit 7", 7)]);
    const s = diffDocs(a.export(), b.export()).sections.find((x) => x.key === "analog_contacts")!;
    expect(s.items.length).toBe(1);
    expect(s.items[0].fields.some((f) => f.field.startsWith("contact"))).toBe(true);
  });
});
