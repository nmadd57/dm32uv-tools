import { describe, expect, it } from "vitest";
import { AP_KEYS, Codeplug, SET_BLOCK } from "../src/core/codeplug";
import * as Diff from "../src/core/diff";
import * as Ops from "../src/core/ops";
import { Doc, PlanError } from "../src/core/util";
import { image } from "./vectors";

const copy = (d: Doc): Doc => JSON.parse(JSON.stringify(d));
const hex = (s: string) => Array.from(s.replace(/ /g, "").match(/../g)!.map((x) => parseInt(x, 16)));
const ascii = (s: string) => Array.from(s, (c) => c.charCodeAt(0));
const raw = (c: Codeplug) => c.img.page(SET_BLOCK).bytes();
const at = (b: Uint8Array, o: number, n: number) => Array.from(b.slice(o, o + n));

const VENDOR: Doc = { send_interval: 90, fixed_beacon: true, latitude: "12.345678", latitude_dir: "S", longitude: "123.45678", longitude_dir: "W",
  repeater_delay: 700, call_type: "group", upload_id: 1234567, report_channels: [3, 1, 0, 0, 0, 0, 0, 0] };

describe("aprs", () => {
  it("decodes the fictional setup", () => {
    const a = new Codeplug(image()).decodeAprs();
    expect(a.send_interval).toBe(120); expect(a.fixed_beacon).toBe(true); expect(a.call_type).toBe("group");
    expect([a.latitude, a.latitude_dir, a.longitude, a.longitude_dir]).toEqual(["10.500000", "N", "20.250000", "E"]);
    expect([a.upload_id, a.repeater_delay]).toEqual([2400001, 300]); expect(a.report_channels).toEqual([2, 5, 0, 0, 0, 0, 0, 0]);
  });

  it("the bytes match what the vendor software wrote", () => {
    const c = new Codeplug(image()); c.apply({ aprs: VENDOR });
    const b = raw(c);
    expect(b[0x301]).toBe(3); expect(b[0x302] & 1).toBe(1);
    expect(at(b, 0x306, 9)).toEqual(ascii("12.345678")); expect(b[0x30f]).toBe("S".charCodeAt(0));
    expect(at(b, 0x310, 9)).toEqual(ascii("123.45678")); expect(b[0x319]).toBe("W".charCodeAt(0));
    expect(at(b, 0x320, 4)).toEqual(hex("0300 0100"));
    expect(at(b, 0x330, 5)).toEqual(hex("07 01 87d612"));
  });

  it("a radio's factory bytes decode", () => {
    const c = new Codeplug(image()); const p = c.img.page(SET_BLOCK);
    p.put(0x301, new Uint8Array(hex("0001"))); p.put(0x306, new Uint8Array([...ascii("23.000000"), 0])); p.put(0x310, new Uint8Array([...ascii("118.00000"), 0]));
    p.put(0x332, new Uint8Array(hex("c80100")));
    const a = c.decodeAprs();
    expect([a.send_interval, a.fixed_beacon, a.latitude, a.latitude_dir, a.longitude, a.longitude_dir, a.upload_id]).toEqual([0, true, "23.000000", null, "118.00000", null, 456]);
  });

  it("a no-op round trip changes nothing", () => {
    const img = image(); const before = img.raw.slice(); const c = new Codeplug(img);
    c.apply({ aprs: c.decodeAprs() });
    expect(Buffer.from(img.raw).equals(Buffer.from(before))).toBe(true);
  });

  it("an edit touches only its bytes and keeps unknown ones", () => {
    const c = new Codeplug(image()); const p = c.img.page(SET_BLOCK);
    p.set(0x303, 0xab); p.set(0x31a, 0xcd); p.set(0x302, p.get(0x302) | 0x80);
    const before = raw(c);
    const d = c.decodeAprs(); d.fixed_beacon = false; d.repeater_delay = 500;
    c.apply({ aprs: d });
    const after = raw(c);
    expect(Array.from(after.keys()).filter((i) => after[i] !== before[i])).toEqual([0x302, 0x330]);
    expect([after[0x302], after[0x303], after[0x31a]]).toEqual([0x80, 0xab, 0xcd]);
  });

  const bad: [string, unknown][] = [
    ["send_interval", 15], ["send_interval", 7230], ["send_interval", -30], ["send_interval", true], ["send_interval", "30"],
    ["fixed_beacon", 1], ["fixed_beacon", "on"],
    ["latitude", ""], ["latitude", "91"], ["latitude", "90.000001"], ["latitude", "12.3456789"], ["latitude", "1e5"], ["latitude", "-12.5"], ["latitude", 12.5],
    ["longitude", "181"], ["longitude", "123.456789"], ["longitude", "180.5"], ["longitude", "12,5"], ["longitude", null],
    ["latitude_dir", "E"], ["latitude_dir", null], ["latitude_dir", "n"], ["longitude_dir", "N"], ["longitude_dir", null],
    ["repeater_delay", 50], ["repeater_delay", 1100], ["repeater_delay", 1000.5], ["repeater_delay", false],
    ["call_type", "all"], ["call_type", 1], ["call_type", null],
    ["upload_id", -1], ["upload_id", 16777216], ["upload_id", true], ["upload_id", "5"], ["upload_id", 1.5],
    ["report_channels", new Array(7).fill(0)], ["report_channels", new Array(9).fill(0)], ["report_channels", "x"],
    ["report_channels", [999, 0, 0, 0, 0, 0, 0, 0]], ["report_channels", [-1, 0, 0, 0, 0, 0, 0, 0]],
    ["report_channels", [true, 0, 0, 0, 0, 0, 0, 0]], ["report_channels", ["1", 0, 0, 0, 0, 0, 0, 0]],
  ];
  it.each(bad)("refuses %s = %j and changes nothing", (k, v) => {
    const c = new Codeplug(image()); const before = raw(c);
    const d = c.decodeAprs(); d[k] = v;
    expect(() => c.apply({ aprs: d })).toThrow(PlanError);
    expect(Buffer.from(raw(c)).equals(Buffer.from(before))).toBe(true);
  });

  it("unknown fields and late errors leave the image alone", () => {
    const c = new Codeplug(image()); const before = raw(c);
    expect(() => c.apply({ aprs: { send_interval: 60, bogus: 1 } })).toThrow(PlanError);
    const d = c.decodeAprs(); d.send_interval = 60; d.upload_id = -5;
    expect(() => c.apply({ aprs: d })).toThrow(PlanError);
    expect(Buffer.from(raw(c)).equals(Buffer.from(before))).toBe(true);
  });

  it("removing a channel updates the report channels", () => {
    const c = new Codeplug(image()); const d = copy(c.export());
    Ops.removeChannels(d, [3]);
    expect((d.aprs as Doc).report_channels.slice(0, 3)).toEqual([2, 4, 0]);
    Ops.removeChannels(d, [2]);
    expect((d.aprs as Doc).report_channels.slice(0, 3)).toEqual([0, 3, 0]);
    c.apply(d); expect(c.check()).toEqual([]);
  });

  it("check reports a dangling report channel", () => {
    const c = new Codeplug(image()); const p = c.img.page(SET_BLOCK); p.set(0x320, 0xe7); p.set(0x321, 0x03);
    expect(c.check().some((x) => x.includes("APRS report channel 1"))).toBe(true);
  });

  it("compare shows the changed settings, with report channels by name", () => {
    const ref = new Codeplug(image()).export(); const cur = copy(ref);
    const a = cur.aprs as Doc; a.send_interval = 600; a.latitude = "11.250000"; a.report_channels = [3, 5, 0, 0, 0, 0, 0, 0];
    const s = Diff.docs(ref, cur).sections.find((x) => x.key === "aprs")!;
    expect(s.items).toHaveLength(1);
    expect(s.items[0].fields.map((f) => f.field)).toEqual(["send_interval", "latitude", "report_channels"]);
  });

  it("has the documented set of keys", () => {
    expect(Object.keys(new Codeplug(image()).decodeAprs()).sort()).toEqual([...AP_KEYS].sort());
  });
});
