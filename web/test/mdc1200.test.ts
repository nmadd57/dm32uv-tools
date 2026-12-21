import { describe, expect, it } from "vitest";
import { Codeplug, MD_BLOCK, MD_KEYS } from "../src/core/codeplug";
import { docs as diffDocs } from "../src/core/diff";
import { Doc, PlanError } from "../src/core/util";
import { image } from "./vectors";

const hex = (s: string) => Array.from(s.replace(/ /g, "").match(/../g)!.map((x) => parseInt(x, 16)));
const page = (c: Codeplug) => c.img.page(MD_BLOCK).bytes();
const at = (b: Uint8Array, o: number, n: number) => Array.from(b.slice(o, o + n));
const ff = (n: number) => new Array(n).fill(0xff);
const contact = (name: string, type: string, id: string) => ({ name, type, id });
const ascii = (s: string) => Array.from(s).map((ch) => ch.charCodeAt(0));

/** The MDC1200 region as the vendor software creates it (the fictional image reset to the default setup). */
function blank(): Codeplug {
  const c = new Codeplug(image());
  const p = c.img.page(MD_BLOCK);
  p.put(0xa20, Uint8Array.from(ff(0xfff - 0xa20)));
  p.put(0xa20, Uint8Array.from(hex("0100 01e0 0f fc 00 01 00")));
  p.put(0xa90, Uint8Array.from(hex("01000100")));
  p.put(0xaa0, Uint8Array.from([...ascii("BDC Cotnacts 1"), 0, 0xff, ...hex("01e0ff01")]));
  return c;
}

function edit(c: Codeplug, kv: Doc): Codeplug {
  const x = c.decodeMdc1200();
  Object.assign(x, kv);
  c.applyMdc1200(x);
  return c;
}

function diff(a: Uint8Array, b: Uint8Array): Record<number, [number, number]> {
  const out: Record<number, [number, number]> = {};
  for (let i = 0; i < a.length; i++) if (a[i] !== b[i]) out[i] = [a[i], b[i]];
  return out;
}

const refused = (kv: Doc) => expect(() => edit(blank(), kv)).toThrow(PlanError);

describe("mdc1200", () => {
  it("decodes the fictional setup", () => {
    const x = new Codeplug(image()).decodeMdc1200();
    expect([x.personal_id, x.group_id, x.ptt_beep_tone, x.ptt_id_decode, x.pre_carrier, x.bit_sync_length, x.auto_reset, x.ptt_id_pause])
      .toEqual(["1A2B", "3C4", false, true, 450, 12, 20, 15]);
    expect(x.contacts).toEqual([contact("Dispatch", "group", "E010"), contact("Unit 7", "private", "0007"), contact("Everyone", "all", "EFFF"),
      contact("Night shift", "group", "E123")]);
  });

  it("the default setup decodes to the vendor defaults", () => {
    expect(blank().decodeMdc1200()).toEqual({ personal_id: "0001", group_id: "001", ptt_beep_tone: false, ptt_id_decode: false, pre_carrier: 300,
      bit_sync_length: 0, auto_reset: 1, ptt_id_pause: 0, contacts: [contact("BDC Cotnacts 1", "group", "E001")] });
  });

  it("distinct values write the bytes the vendor software wrote", () => {
    const c = blank(), before = page(c);
    edit(c, { ptt_beep_tone: true, ptt_id_decode: true, pre_carrier: 450, bit_sync_length: 3, auto_reset: 5, ptt_id_pause: 6 });
    expect(diff(before, page(c))).toEqual({ 0xa24: [0x0f, 0x12], 0xa25: [0xfc, 0xff], 0xa26: [0, 3], 0xa27: [1, 5], 0xa28: [0, 6] });
    const d = blank(), b2 = page(d); edit(d, { ptt_beep_tone: true });
    expect(diff(b2, page(d))).toEqual({ 0xa25: [0xfc, 0xfd] });
    const e = blank(), b3 = page(e); edit(e, { ptt_id_decode: true });
    expect(diff(b3, page(e))).toEqual({ 0xa25: [0xfc, 0xfe] });
  });

  it("extreme values match the vendor software", () => {
    const c = blank(), before = page(c);
    edit(c, { personal_id: "9999", group_id: "999", pre_carrier: 5000, bit_sync_length: 96, auto_reset: 255, ptt_id_pause: 75 });
    expect(diff(before, page(c))).toEqual({ 0xa20: [1, 0x99], 0xa21: [0, 0x99], 0xa22: [1, 0x99], 0xa23: [0xe0, 0xe9], 0xa24: [0x0f, 0x6d],
      0xa26: [0, 0x60], 0xa27: [1, 0xff], 0xa28: [0, 0x4b] });
    const d = blank(), b2 = page(d); edit(d, { group_id: "000" });
    expect(diff(b2, page(d))).toEqual({ 0xa22: [1, 0] });
  });

  it("the personal ID is little-endian and limited", () => {
    const c = blank(), before = page(c);
    edit(c, { personal_id: "1234" });
    expect(diff(before, page(c))).toEqual({ 0xa20: [1, 0x34], 0xa21: [0, 0x12] });
    edit(c, { personal_id: "DEEE" });
    expect(at(page(c), 0xa20, 2)).toEqual(hex("ee de"));
    for (const bad of ["DEEF", "E000", "FFFF", "0000", "123", "12345", "12G4", 1234, null]) refused({ personal_id: bad });
  });

  it("the group ID uses twelve bits and keeps the high nibble", () => {
    const c = blank(), before = page(c);
    edit(c, { group_id: "9FF" });
    expect(diff(before, page(c))).toEqual({ 0xa22: [1, 0xff], 0xa23: [0xe0, 0xe9] });
    edit(c, { group_id: "EEE" });
    expect(at(page(c), 0xa22, 2)).toEqual(hex("ee ee"));
    for (const bad of ["EEF", "F00", "FFF", "12", "1234", "XYZ"]) refused({ group_id: bad });
    const d = blank();
    d.img.page(MD_BLOCK).set(0xa23, 0);                    // a radio that holds 0 in the high nibble keeps it
    edit(d, { group_id: "123" });
    expect(at(page(d), 0xa22, 2)).toEqual(hex("23 01"));
  });

  it("other ranges are refused", () => {
    for (const [k, bad] of [["pre_carrier", 299], ["pre_carrier", 325], ["pre_carrier", 5050], ["pre_carrier", "300"], ["bit_sync_length", 97], ["bit_sync_length", -1],
      ["auto_reset", 0], ["auto_reset", 256], ["ptt_id_pause", 4], ["ptt_id_pause", 76], ["ptt_beep_tone", 1], ["ptt_id_decode", "on"]] as const) refused({ [k]: bad });
  });

  it("contacts are added, edited and removed like the vendor software does", () => {
    const c = blank(), before = page(c);
    const x = c.decodeMdc1200();
    x.contacts.push(contact("BDC Cotnacts 2", "group", "E002"));
    c.applyMdc1200(x);
    const want: Record<number, [number, number]> = { 0xa90: [1, 2], 0xac3: [0xff, 0], 0xac4: [0xff, 2], 0xac5: [0xff, 0xe0], 0xac7: [0xff, 1] };
    [...ascii("BDC Cotnacts 2"), 0].forEach((b, i) => { want[0xab4 + i] = [0xff, b]; });
    expect(diff(before, page(c))).toEqual(want);
    for (const [t, i, d] of [["private", "0001", { 0xab1: [0xe0, 0], 0xab3: [1, 0] }], ["all", "EFFF", { 0xab0: [1, 0xff], 0xab1: [0xe0, 0xef], 0xab3: [1, 2] }],
      ["private", "1234", { 0xab0: [1, 0x34], 0xab1: [0xe0, 0x12], 0xab3: [1, 0] }], ["group", "E123", { 0xab0: [1, 0x23], 0xab1: [0xe0, 0xe1] }]] as const) {
      const e = blank(), b = page(e);
      edit(e, { contacts: [contact("BDC Cotnacts 1", t, i)] });
      expect(diff(b, page(e))).toEqual(d);
    }
  });

  it("names hold 16 characters and are zero padded", () => {
    const c = blank();
    edit(c, { contacts: [contact("ABCDEFGHIJKLMNOP", "group", "E001")] });
    expect(at(page(c), 0xaa0, 16)).toEqual(ascii("ABCDEFGHIJKLMNOP"));
    edit(c, { contacts: [contact("Alpha", "group", "E001")] });
    expect(at(page(c), 0xaa0, 16)).toEqual([...ascii("Alpha"), ...new Array(11).fill(0)]);
  });

  it("removing a contact shifts the rest up and blanks the vacated slot", () => {
    const c = blank();
    const x = c.decodeMdc1200();
    x.contacts = [contact("A", "group", "E001"), contact("B", "private", "0002"), contact("C", "all", "EFFF")];
    c.applyMdc1200(x);
    expect(page(c)[0xa90]).toBe(3);
    x.contacts = [x.contacts[0], x.contacts[2]];
    c.applyMdc1200(x);
    expect(c.decodeMdc1200().contacts.map((e: Doc) => e.name)).toEqual(["A", "C"]);
    expect(page(c)[0xa90]).toBe(2);
    expect(at(page(c), 0xaa0 + 40, 20)).toEqual(at(page(c), 0xaa0 + 63 * 20, 20));
  });

  it("refuses the bad contacts", () => {
    const ok = contact("X", "group", "E001");
    const bad: unknown[] = [{ ...ok, name: "" }, { ...ok, name: "A".repeat(17) }, { ...ok, name: "caf\u00e9" }, { ...ok, type: "everyone" },
      { ...ok, type: "private", id: "E001" }, { ...ok, type: "private", id: "0000" }, { ...ok, type: "private", id: "DEEF" }, { ...ok, id: "0001" }, { ...ok, id: "F000" },
      { ...ok, type: "all", id: "E001" }, { ...ok, id: "E00" }, { ...ok, id: 1 }, { ...ok, x: 1 }, { name: "X", type: "group" }];
    for (const e of bad) refused({ contacts: [e] });
    for (const b of [[], new Array(65).fill(ok), "no", null]) refused({ contacts: b });
    edit(blank(), { contacts: [{ ...ok, id: "E000" }, { ...ok, type: "private", id: "0001" }, { ...ok, type: "all", id: "EFFF" }, ...new Array(61).fill(ok)] });
  });

  it("a refused edit changes nothing", () => {
    const c = blank(), before = page(c);
    const x = c.decodeMdc1200();
    x.personal_id = "1234"; x.contacts = [contact("X", "group", "F000")];
    expect(() => c.applyMdc1200(x)).toThrow(PlanError);
    expect(Array.from(page(c))).toEqual(Array.from(before));
  });

  it("unchanged and odd values survive", () => {
    const c = blank();
    const p = c.img.page(MD_BLOCK);
    p.put(0xa20, Uint8Array.from([0xff, 0xff])); p.set(0xa24, 3); p.set(0xa26, 0xc8); p.set(0xa28, 3); p.set(0xab3, 7);
    const before = page(c);
    const x = c.decodeMdc1200();
    expect([x.personal_id, x.pre_carrier, x.bit_sync_length, x.ptt_id_pause]).toEqual(["raw:65535", "raw:3", "raw:200", "raw:3"]);
    expect(x.contacts[0].type).toBe("raw:7");
    c.applyMdc1200(x);
    expect(Array.from(page(c))).toEqual(Array.from(before));
    c.applyMdc1200({ auto_reset: 33 });
    expect(diff(before, page(c))).toEqual({ 0xa27: [1, 33] });
  });

  it("an unprogrammed region decodes without error", () => {
    const c = blank();
    c.img.page(MD_BLOCK).put(0xa20, Uint8Array.from(ff(0xfff - 0xa20)));
    const x = c.decodeMdc1200();
    expect(x.contacts).toEqual([]);
    expect(String(x.personal_id).startsWith("raw:")).toBe(true);
  });

  it("unknown bytes are never written", () => {
    const c = blank(), before = page(c);
    edit(c, { personal_id: "2222", group_id: "333", ptt_beep_tone: true, ptt_id_decode: true, pre_carrier: 1000, bit_sync_length: 9, auto_reset: 9, ptt_id_pause: 9 });
    for (const i of Object.keys(diff(before, page(c))).map(Number)) expect(i >= 0xa20 && i <= 0xa28).toBe(true);
    expect(at(page(c), 0xa91, 3)).toEqual(at(before, 0xa91, 3));
    expect(at(page(c), 0xa29, 0xa90 - 0xa29)).toEqual(at(before, 0xa29, 0xa90 - 0xa29));
    expect(page(c)[0xa25] & 0xfc).toBe(0xfc);
  });

  it("export and apply round-trip, and the section is listed", () => {
    const c = new Codeplug(image());
    const d = c.export();
    expect(Object.keys(d.mdc1200).sort()).toEqual([...MD_KEYS].sort());
    const c2 = new Codeplug(image());
    c2.apply(d);
    expect(Array.from(c2.img.page(MD_BLOCK).bytes())).toEqual(Array.from(c.img.page(MD_BLOCK).bytes()));
    expect(() => c.applyMdc1200({ nonsense: 1 })).toThrow(PlanError);
  });

  it("the compare lists the changed settings and contacts", () => {
    const a = new Codeplug(image()), b = new Codeplug(image());
    edit(b, { group_id: "ABC", contacts: b.decodeMdc1200().contacts.slice(1) });
    const s = diffDocs(a.export(), b.export()).sections.find((x) => x.key === "mdc1200")!;
    expect(s.items.length).toBe(1);
    expect(s.items[0].fields.some((f) => f.field === "group_id") && s.items[0].fields.some((f) => f.field.startsWith("contact"))).toBe(true);
  });
});
