import { describe, expect, it } from "vitest";
import { Codeplug, DE_BASE, DE_BLOCK, DE_SIZE } from "../src/core/codeplug";
import { docs as diffDocs } from "../src/core/diff";
import { removeChannels, removeEmergencySystems } from "../src/core/ops";
import { Page } from "../src/core/codec";
import { Doc, PlanError } from "../src/core/util";
import { image } from "./vectors";

const cp = () => new Codeplug(image());
const page = (c: Codeplug) => c.img.page(DE_BLOCK).bytes();
const systems = (c: Codeplug) => c.decodeDigitalEmergency().systems as Doc[];
const edit = (c: Codeplug, rows: unknown): Codeplug => { c.applyDigitalEmergency({ systems: rows } as Doc); return c; };
const fresh = (name: string): Doc => ({ name, alarm_type: "none", alarm_mode: "emergency_call", revert_channel: 0, retries: 5, hot_mic: 10, alarm_call_number: 1, rx_duration: 10, auto_emergency_call: false });
const copyOf = (rows: Doc[]): Doc[] => rows.map((r) => ({ ...r }));
const changed = (a: Uint8Array, b: Uint8Array) => Array.from(a.keys()).filter((i) => a[i] !== b[i]);
function refused(c: Codeplug, rows: unknown) {
  const before = Array.from(page(c));
  expect(() => edit(c, rows)).toThrow(PlanError);
  expect(Array.from(page(c))).toEqual(before);
}

describe("digital emergency systems", () => {
  it("decodes the fictional systems", () => {
    const s = systems(cp());
    expect(s.map((e) => e.name)).toEqual(["Sys 1", "Field team", "Quiet"]);
    expect(s[0]).toMatchObject({ hot_mic: 40, rx_duration: 60, alarm_call_number: 5, auto_emergency_call: true });
    expect(s[1].hot_mic).toBe(120);
    expect(s[2].alarm_call_number).toBe(255);
  });

  it("stores the vendor bytes for each field", () => {
    const p = page(cp());
    expect(Array.from(p.slice(0, 5))).toEqual(Array.from("Sys 1").map((ch) => ch.charCodeAt(0)));
    expect([p[0x0a], p[0x0b], p[0x0e], p[0x10], p[0x11] & 1, p[0x12], p[0x13]]).toEqual([2, 2, 7, 3, 1, 5, 5]);
  });

  it("a round trip changes nothing", () => {
    const c = cp(); const before = page(c);
    c.applyDigitalEmergency(c.decodeDigitalEmergency());
    expect(Array.from(page(c))).toEqual(Array.from(before));
  });

  it("a one-field edit touches one byte", () => {
    const c = cp(); const before = page(c);
    const rows = copyOf(systems(c)); rows[1].retries = 9;
    edit(c, rows);
    expect(changed(before, page(c))).toEqual([DE_SIZE + 0x0e]);
  });

  it("never touches the keys or the analog region", () => {
    const c = cp();
    const p = c.img.page(DE_BLOCK);
    p.put(0x300, Uint8Array.from({ length: 48 }, (_, i) => i)); p.put(0x0ac, Uint8Array.from({ length: 36 }, (_, i) => i));
    const rows = copyOf(systems(c)); rows.push({ ...rows[0], name: "Another" }); rows.shift();
    edit(c, rows);
    const q = page(c);
    expect(Array.from(q.slice(0x300, 0x330))).toEqual(Array.from({ length: 48 }, (_, i) => i));
    expect(Array.from(q.slice(0x0ac, 0x0d0))).toEqual(Array.from({ length: 36 }, (_, i) => i));
  });

  it("keeps the other bits of the flag byte", () => {
    const c = cp();
    c.img.page(DE_BLOCK).set(DE_BASE + 0x11, 0xfe);
    const rows = copyOf(systems(c)); expect(rows[0].auto_emergency_call).toBe(false);
    rows[0].auto_emergency_call = true;
    edit(c, rows);
    expect(c.img.page(DE_BLOCK).get(DE_BASE + 0x11)).toBe(0xff);
  });

  it("adds with the vendor defaults and blanks a removed slot", () => {
    const c = cp();
    edit(c, [...copyOf(systems(c)), fresh("Sys 4")]);
    expect(Array.from(page(c).slice(3 * DE_SIZE, 4 * DE_SIZE))).toEqual([...Array.from("Sys 4").map((ch) => ch.charCodeAt(0)), 0, 0, 0, 0, 0, 0, 3, 0, 0, 5, 5, 0, 0, 1, 0]);
    const rows = copyOf(systems(c)); rows.splice(2, 1);
    edit(c, rows);
    expect(systems(c).length).toBe(3);
    expect(Array.from(page(c).slice(3 * DE_SIZE, 4 * DE_SIZE))).toEqual(new Array(DE_SIZE).fill(0xff));
  });

  it("refuses a ninth system", () => {
    const c = cp();
    edit(c, [...copyOf(systems(c)), ...Array.from({ length: 5 }, (_, i) => fresh(`X${i}`))]);
    refused(c, [...copyOf(systems(c)), fresh("Nine")]);
  });

  it("refuses bad values and changes nothing", () => {
    const cases: Array<[string, unknown]> = [["name", ""], ["name", "ELEVENCHARS"], ["name", "Quiet"], ["name", "\u00e9"], ["alarm_type", "loud"], ["alarm_mode", "x"],
      ["revert_channel", 999], ["revert_channel", true], ["revert_channel", 40], ["retries", 0], ["retries", 16], ["retries", true], ["hot_mic", 5], ["hot_mic", 15], ["hot_mic", 130],
      ["alarm_call_number", 0], ["alarm_call_number", 256], ["rx_duration", 0], ["rx_duration", 125], ["auto_emergency_call", 1]];
    for (const [f, v] of cases) { const c = cp(); const rows = copyOf(systems(c)); rows[0][f] = v; refused(c, rows); }
  });

  it("the revert channel must be a digital channel", () => {
    const c = cp();
    const analog = c.decodeChannels().find((ch) => ch.mode === "analog")!.number;
    const rows = copyOf(systems(c)); rows[1].revert_channel = analog;
    refused(c, rows);
  });

  it("keeps values the vendor cannot produce until they change", () => {
    const c = cp();
    c.img.page(DE_BLOCK).set(DE_BASE + 0x0e, 0);
    const rows = copyOf(systems(c)); expect(rows[0].retries).toBe("raw:0");
    rows[0].name = "Renamed";
    edit(c, rows);
    expect(c.img.page(DE_BLOCK).get(DE_BASE + 0x0e)).toBe(0);
  });

  it("never writes the unmapped byte", () => {
    const c = cp();
    c.img.page(DE_BLOCK).set(DE_BASE + 0x0f, 0x77);
    const rows = copyOf(systems(c)); rows[0].retries = 3; rows[0].hot_mic = 90; rows[0].alarm_call_number = 9;
    edit(c, rows);
    expect(c.img.page(DE_BLOCK).get(DE_BASE + 0x0f)).toBe(0x77);
  });

  it("removing a channel resets the revert channel", () => {
    const doc = cp().export();
    const first = ((doc.digital_emergency as Doc).systems as Doc[])[0].revert_channel as number;
    expect(first).toBeGreaterThan(0);
    removeChannels(doc, [first]);
    const s = (doc.digital_emergency as Doc).systems as Doc[];
    expect(s[0].revert_channel).toBe(0);
    expect(s[2].revert_channel).toBe(1);
  });

  it("the compare lists the changed system", () => {
    const a = cp(); const b = cp();
    const rows = copyOf(systems(b)); rows[0].retries = 2;
    edit(b, rows);
    const s = diffDocs(a.export(), b.export()).sections.find((x) => x.key === "digital_emergency")!;
    expect(s.items.length).toBe(1);
    expect(s.items[0].fields.some((f) => f.field.startsWith("system"))).toBe(true);
  });
});

describe("channel emergency settings", () => {
  const doc = () => cp().export();
  const chan = (d: Doc, n: number) => (d.channels as Doc[])[n - 1];
  const applied = (d: Doc) => { const c = cp(); c.apply(d); return c; };

  it("the fictional channels carry their settings", () => {
    const d = doc();
    expect([chan(d, 1).emergency_indicator, chan(d, 1).emergency_ack, chan(d, 1).emergency_system]).toEqual([true, true, 1]);
    expect(chan(d, 2).emergency_system).toBe(3);
    expect(chan(d, 3).emergency_system).toBe(0);
  });

  it("stores a system number in range", () => {
    const d = doc(); chan(d, 3).emergency_system = 2; chan(d, 3).emergency_indicator = true;
    expect(chan(applied(d).export(), 3).emergency_system).toBe(2);
  });

  it("keeps the unknown bit of the flag byte", () => {
    const c = cp();
    const rec = (c as unknown as { chRec(n: number): Page }).chRec(3);
    rec.set(0x1b, rec.get(0x1b) | 0x20);
    const d = c.export(); chan(d, 3).emergency_system = 2;
    c.apply(d);
    expect((c as unknown as { chRec(n: number): Page }).chRec(3).get(0x1b) & 0x20).toBe(0x20);
  });

  it("refuses bad systems", () => {
    for (const v of [4, -1, 32, true, 1.5, "1", null]) { const d = doc(); chan(d, 3).emergency_system = v; expect(() => applied(d)).toThrow(PlanError); }
    const a = doc(); chan(a, 5).emergency_system = 1; expect(() => applied(a)).toThrow(PlanError);      // channel 5 is analog
    const e = doc(); chan(e, 3).emergency_indicator = 1; expect(() => applied(e)).toThrow(PlanError);
  });

  it("a system and its channels can be added together", () => {
    const d = doc();
    const sys = (d.digital_emergency as Doc).systems as Doc[];
    sys.push({ ...sys[0], name: "Added" });
    chan(d, 3).emergency_system = 4;
    expect(chan(applied(d).export(), 3).emergency_system).toBe(4);
  });

  it("removing a system renumbers the channels", () => {
    const d = doc();
    removeEmergencySystems(d, [1]);
    expect(chan(d, 1).emergency_system).toBe(0);
    expect(chan(d, 2).emergency_system).toBe(2);
    expect(() => removeEmergencySystems(d, [9])).toThrow(PlanError);
  });

  it("check reports a channel on a missing system", () => {
    const c = cp();
    expect(c.check().some((p) => p.includes("emergency system"))).toBe(false);
    const rec = (c as unknown as { chRec(n: number): Page }).chRec(3);
    rec.set(0x1b, 7);
    expect(c.check().some((p) => p.includes("emergency system 7 does not exist"))).toBe(true);
  });
});

describe("channel APRS report channel", () => {
  const doc = () => cp().export();
  const chan = (d: Doc, n: number) => (d.channels as Doc[])[n - 1];
  const applied = (d: Doc) => { const c = cp(); c.apply(d); return c; };
  const rec = (c: unknown, n: number) => (c as { chRec(n: number): Page }).chRec(n);

  it("decodes and stores the raw value", () => {
    const d = doc();
    expect([chan(d, 1).aprs_report_channel, chan(d, 2).aprs_report_channel, chan(d, 3).aprs_report_channel]).toEqual([2, 7, 0]);
    expect("aprs_report_channel" in chan(d, 5)).toBe(false);
    chan(d, 3).aprs_report_channel = 5;
    const c = applied(d);
    expect(rec(c, 3).get(0x20)).toBe(5);
    expect(chan(c.export(), 3).aprs_report_channel).toBe(5);
  });

  it("refuses bad values and analog channels", () => {
    for (const v of [8, -1, 255, true, 1.5, "1", null]) { const d = doc(); chan(d, 3).aprs_report_channel = v; expect(() => applied(d)).toThrow(PlanError); }
    const a = doc(); chan(a, 5).aprs_report_channel = 1; expect(() => applied(a)).toThrow(PlanError);
  });

  it("keeps a value the vendor software cannot make through unrelated edits", () => {
    const c = cp(); rec(c, 3).set(0x20, 200);
    const d = c.export(); chan(d, 3).name = "Renamed";
    c.apply(d);
    expect(rec(c, 3).get(0x20)).toBe(200);
  });
});

describe("analog call keys", () => {
  const doc = () => cp().export();
  const rows = (d: Doc) => (d.one_key as Record<string, Doc[]>).analog_call;
  const applied = (d: Doc) => { const c = cp(); c.apply(d); return c; };

  it("decodes the fictional entries and the factory dump in [type][id] order", () => {
    expect(rows(doc()).map((r) => [r.call_type, r.call_id])).toEqual([["dtmf", 3], ["two_tone", 1], ["five_tone", 32], ["off", 0]]);
    const c = cp(); const p = c.img.page(0x04);
    [1, 1, 2, 1, 3, 1, 0, 0].forEach((b, i) => p.set(0x120 + i, b));
    expect(rows(c.export()).map((r) => [r.call_type, r.call_id])).toEqual([["dtmf", 1], ["two_tone", 1], ["five_tone", 1], ["off", 0]]);
  });

  it.each([["dtmf", 1, 16], ["two_tone", 2, 32], ["five_tone", 3, 32]])("stores %s and refuses an ID past %i", (typ, raw, mx) => {
    const d = doc(); Object.assign(rows(d)[3], { call_type: typ, call_id: mx });
    const c = applied(d); const p = c.img.page(0x04);
    expect([p.get(0x126), p.get(0x127)]).toEqual([raw, mx]);
    const bad = c.export(); rows(bad)[3].call_id = mx + 1;
    expect(() => c.apply(bad)).toThrow(PlanError);
    expect([p.get(0x126), p.get(0x127)]).toEqual([raw, mx]);
  });

  it("an off row needs ID 0, and only changed rows are checked", () => {
    const d = doc(); rows(d)[3].call_id = 1;
    expect(() => applied(d)).toThrow(PlanError);
    const c = cp(); const p = c.img.page(0x04); p.set(0x126, 0); p.set(0x127, 9);
    const e = c.export(); rows(e)[0].call_id = 4; c.apply(e);
    expect([p.get(0x126), p.get(0x127)]).toEqual([0, 9]);
  });

  it.each([-1, 256, true, "1", 1.5, null])("refuses the ID %s", (v) => {
    const d = doc(); rows(d)[0].call_id = v; expect(() => applied(d)).toThrow(PlanError);
  });
});
