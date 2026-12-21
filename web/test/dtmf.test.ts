import { describe, expect, it } from "vitest";
import { Codeplug, DT_BLOCK, DT_KEYS } from "../src/core/codeplug";
import * as Diff from "../src/core/diff";
import { WRITABLE } from "../src/core/writer";
import { Doc, PlanError } from "../src/core/util";
import { image } from "./vectors";

const copy = (d: Doc): Doc => JSON.parse(JSON.stringify(d));
const hex = (s: string) => Array.from(s.replace(/ /g, "").match(/../g)!.map((x) => parseInt(x, 16)));
const page = (c: Codeplug) => c.img.page(DT_BLOCK).bytes();
const at = (b: Uint8Array, o: number, n: number) => Array.from(b.slice(o, o + n));
const blanks = (n: number) => new Array(n).fill("");
const ALL16 = "0123456789ABCD*#";

const VENDOR: Doc = { side_tone: true, pre_carrier: 400, first_digit: 250, send_duration: 120, send_interval: 130, auto_reset: 16, self_id: "123", ptt_id_up: "4567", ptt_id_down: "89",
  stun_code: "0A", kill_code: "B", group_code: "C", interval_sign: "C", auto_answer: "alert_tone", ptt_id_pause: 8, dial_min_duration: 100, encode: ["1", "ABCD", ...blanks(13), "*#0"] };
const MAXIMUM: Doc = { side_tone: false, pre_carrier: 5000, first_digit: 1000, send_duration: 2000, send_interval: 2000, auto_reset: 255, self_id: "987", ptt_id_up: ALL16, ptt_id_down: ALL16,
  stun_code: ALL16, kill_code: ALL16, group_code: "#", interval_sign: "#", auto_answer: "alert_tone_and_ack", ptt_id_pause: 75, dial_min_duration: 2500, encode: [ALL16, ...blanks(15)] };
const MINIMUM: Doc = { side_tone: false, pre_carrier: 300, first_digit: 100, send_duration: 80, send_interval: 80, auto_reset: 1, self_id: "000", ptt_id_up: "", ptt_id_down: "", stun_code: "",
  kill_code: "", group_code: "off", interval_sign: "A", auto_answer: "off", ptt_id_pause: 0, dial_min_duration: 25, encode: ["1", ...blanks(15)] };

describe("dtmf", () => {
  it("decodes the fictional setup", () => {
    const d = new Codeplug(image()).decodeDtmf();
    expect([d.side_tone, d.pre_carrier, d.first_digit, d.send_duration, d.send_interval, d.auto_reset, d.self_id, d.ptt_id_up, d.ptt_id_down]).toEqual([true, 350, 150, 100, 90, 12, "246", "135*", "79#"]);
    expect([d.stun_code, d.kill_code, d.group_code, d.interval_sign, d.auto_answer, d.ptt_id_pause, d.dial_min_duration]).toEqual(["A1B2", "0D", "B", "#", "alert_tone", 10, 50]);
    expect((d.encode as string[]).slice(0, 5)).toEqual(["1", "ABCD", "5551234", "", "*0#"]); expect((d.encode as string[])[15]).toBe(ALL16);
  });

  it("the bytes match what the vendor software wrote", () => {
    const c = new Codeplug(image()); c.apply({ dtmf: VENDOR }); const p = page(c);
    expect(at(p, 0x100, 16)).toEqual(hex("11 03 04 05 10 ff 01 02 03 0c 0c 01 08 ff 03 ff"));
    expect(at(p, 0, 2)).toEqual(hex("01 ff")); expect(at(p, 0x10, 4)).toEqual(hex("0a 0b 0c 0d")); expect(at(p, 0xf0, 3)).toEqual(hex("0e 0f 00"));
    expect(at(p, 0x110, 4)).toEqual(hex("04 05 06 07")); expect(at(p, 0x120, 2)).toEqual(hex("08 09")); expect(at(p, 0x130, 2)).toEqual(hex("00 0a")); expect(p[0x140]).toBe(0x0b);
    expect(at(p, 0x114, 12)).toEqual(new Array(12).fill(0xff));
  });

  it("the extremes match the vendor software", () => {
    let c = new Codeplug(image()); c.apply({ dtmf: MAXIMUM }); let p = page(c);
    expect(at(p, 0x100, 16)).toEqual(hex("6d 12 c0 c0 ff fe 09 08 07 0f 0f 02 4b ff 63 ff"));
    const seq = Array.from({ length: 16 }, (_, i) => i);
    expect(at(p, 0, 16)).toEqual(seq); expect(at(p, 0x110, 16)).toEqual(seq); expect(at(p, 0x140, 16)).toEqual(seq);
    c = new Codeplug(image()); c.apply({ dtmf: MINIMUM }); p = page(c);
    expect(at(p, 0x100, 16)).toEqual(hex("0f 00 00 00 01 fe 00 00 00 ff 0a 00 00 ff 00 ff"));
  });

  it("a code ends at the first byte above 0f", () => {
    const c = new Codeplug(image()); const p = c.img.page(DT_BLOCK);
    p.put(0x60, new Uint8Array(hex("ff 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00"))); p.put(0x70, new Uint8Array(hex("01 02 ff 05 06 ff ff ff ff ff ff ff ff ff ff ff")));
    const d = c.decodeDtmf();
    expect((d.encode as string[])[6]).toBe(""); expect((d.encode as string[])[7]).toBe("12");
  });

  it("a no-op round trip changes nothing", () => {
    const img = image(); const before = img.raw.slice(); const c = new Codeplug(img);
    c.apply({ dtmf: c.decodeDtmf() });
    expect(Buffer.from(img.raw).equals(Buffer.from(before))).toBe(true);
  });

  it("an edit touches only its bytes and keeps unknown ones", () => {
    const c = new Codeplug(image()); const p = c.img.page(DT_BLOCK);
    p.set(0x10d, 0xab); p.set(0x10f, 0xcd); p.set(0x150, 0xef); p.set(0x105, p.get(0x105) | 0x80);
    const before = page(c);
    const d = c.decodeDtmf(); d.side_tone = false; d.kill_code = "999"; (d.encode as string[])[3] = "*#";
    c.apply({ dtmf: d });
    const after = page(c);
    const changed = Array.from(after.keys()).filter((i) => after[i] !== before[i]);
    expect(changed.every((i) => [0x105, 0x140, 0x141, 0x142, 0x143, 0x30, 0x31, 0x32].includes(i)) && changed.includes(0x105)).toBe(true);
    expect([after[0x10d], after[0x10f], after[0x150]]).toEqual([0xab, 0xcd, 0xef]); expect(after[0x105] & 0xfe).toBe(before[0x105] & 0xfe);
  });

  it("values the vendor software cannot produce survive untouched", () => {
    const c = new Codeplug(image()); const p = c.img.page(DT_BLOCK); p.set(0x100, 0); p.set(0x109, 0x33); p.set(0x10c, 3);
    const d = c.decodeDtmf();
    expect([d.pre_carrier, d.group_code, d.ptt_id_pause]).toEqual(["raw:0", "raw:51", "raw:3"]);
    d.auto_reset = 30; c.apply({ dtmf: d });
    const a = page(c); expect([a[0x100], a[0x109], a[0x10c], a[0x104]]).toEqual([0, 0x33, 3, 30]);
  });

  const bad: [string, unknown][] = [["side_tone", 1], ["side_tone", "on"],
    ["pre_carrier", 250], ["pre_carrier", 5050], ["pre_carrier", 310], ["pre_carrier", true], ["pre_carrier", "300"], ["pre_carrier", 400.5],
    ["first_digit", 50], ["first_digit", 1050], ["first_digit", 125], ["send_duration", 70], ["send_duration", 2010], ["send_duration", 85],
    ["send_interval", 70], ["send_interval", 2010], ["send_interval", 85], ["auto_reset", 0], ["auto_reset", 256], ["auto_reset", -1], ["auto_reset", false],
    ["self_id", ""], ["self_id", "12"], ["self_id", "1234"], ["self_id", "12A"], ["self_id", 123], ["self_id", "١٢٣"],
    ["ptt_id_up", "01234567890123456"], ["ptt_id_up", "12E"], ["ptt_id_up", "a"], ["ptt_id_up", 5], ["ptt_id_down", "x"], ["stun_code", "1 2"], ["kill_code", null],
    ["group_code", "E"], ["group_code", "a"], ["group_code", null], ["group_code", 1], ["interval_sign", "off"], ["interval_sign", "E"], ["interval_sign", null],
    ["auto_answer", "ack"], ["auto_answer", 1], ["auto_answer", "Alert Tone"], ["ptt_id_pause", 1], ["ptt_id_pause", 4], ["ptt_id_pause", 76], ["ptt_id_pause", true],
    ["dial_min_duration", 0], ["dial_min_duration", 30], ["dial_min_duration", 2525], ["encode", blanks(15)], ["encode", blanks(17)], ["encode", "x"],
    ["encode", ["Z", ...blanks(15)]], ["encode", ["0123456789ABCD*#0", ...blanks(15)]], ["encode", [5, ...blanks(15)]]];
  it.each(bad)("refuses %s = %j and changes nothing", (k, v) => {
    const c = new Codeplug(image()); const before = page(c);
    const d = c.decodeDtmf(); d[k] = v;
    expect(() => c.apply({ dtmf: d })).toThrow(PlanError);
    expect(Buffer.from(page(c)).equals(Buffer.from(before))).toBe(true);
  });

  it("unknown fields and late errors leave the image alone", () => {
    const c = new Codeplug(image()); const before = page(c);
    expect(() => c.apply({ dtmf: { auto_reset: 20, bogus: 1 } })).toThrow(PlanError);
    const d = c.decodeDtmf(); d.auto_reset = 20; d.kill_code = "Q";
    expect(() => c.apply({ dtmf: d })).toThrow(PlanError);
    expect(Buffer.from(page(c)).equals(Buffer.from(before))).toBe(true);
  });

  it("the block is writable and calibration is not", () => {
    expect(WRITABLE.has(DT_BLOCK)).toBe(true); expect(WRITABLE.has(0x02)).toBe(false);
  });

  it("compare shows the changed settings and each changed entry", () => {
    const ref = new Codeplug(image()).export(); const cur = copy(ref);
    const d = cur.dtmf as Doc; d.auto_reset = 99; d.group_code = "D"; (d.encode as string[])[2] = "999";
    const s = Diff.docs(ref, cur).sections.find((x) => x.key === "dtmf")!;
    expect(s.items).toHaveLength(1);
    expect(s.items[0].fields.map((f) => f.field)).toEqual(["auto_reset", "group_code", "code 3"]);
  });

  it("has the documented set of keys", () => {
    expect(Object.keys(new Codeplug(image()).decodeDtmf()).sort()).toEqual([...DT_KEYS].sort());
  });
});
