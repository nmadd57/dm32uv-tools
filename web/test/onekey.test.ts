import { describe, expect, it } from "vitest";
import { Codeplug, SET_BLOCK } from "../src/core/codeplug";
import * as Diff from "../src/core/diff";
import * as Ops from "../src/core/ops";
import { Doc, PlanError } from "../src/core/util";
import { image } from "./vectors";

const rows = (d: Doc, t: string) => (d.one_key as Doc)[t] as Doc[];
const copy = (d: Doc): Doc => JSON.parse(JSON.stringify(d));
const hex = (s: string) => new Uint8Array(s.replace(/ /g, "").match(/../g)!.map((x) => parseInt(x, 16)));
const same = (a: Uint8Array, b: Uint8Array) => Buffer.from(a).equals(Buffer.from(b));

describe("One Touch Call and Fun+", () => {
  it("the spec's factory bytes decode to the documented values", () => {
    const img = image(); const p = img.page(SET_BLOCK);
    p.put(0x200, hex("0201000200 0202000304 0203000200 0101000000 0103000000"));
    p.put(0x230, hex("00000000000000 01010000000000 01020000000000 01030000000000 01040000000000 01050000000000 01060000000000 01070000000000 010c0000000000 010d0000000000"));
    const d = new Codeplug(img).decodeOneKey();
    expect((d.one_touch_call as Doc[]).map((r) => [r.call_type, r.digital_call_type])).toEqual([["digital", "group"], ["digital", "message"], ["digital", "group"], ["analog", "off"], ["analog", "off"]]);
    expect((d.one_touch_call as Doc[]).map((r) => r.call_object)).toEqual([1, 2, 3, 1, 3]);
    expect((d.fun_plus as Doc[]).map((r) => r.menu_select)).toEqual(["off", "sms", "new_sms", "shortcut_text", "inbox", "outbox", "contact_list", "manual_dial", "zone", "radio_setting"]);
  });

  it("an edit touches only its bytes and the call object is little-endian", () => {
    const img = image(); const before = img.raw.slice(); const cp = new Codeplug(img);
    cp.applyOneKey(cp.decodeOneKey());
    expect(same(img.raw, before)).toBe(true);
    const d = cp.decodeOneKey(); (d.one_touch_call as Doc[])[1].call_object = 0x1234;
    cp.applyOneKey(d);
    expect([img.page(SET_BLOCK).get(0x206), img.page(SET_BLOCK).get(0x207)]).toEqual([0x34, 0x12]);
    const n = before.reduce((c, b, i) => c + (b !== img.raw[i] ? 1 : 0), 0);
    expect(n >= 1 && n <= 2).toBe(true);
  });

  it("padding and neighbouring bytes are never written", () => {
    const img = image(); const p = img.page(SET_BLOCK); p.set(0x232, 0xab); p.set(0x219, 0xcd);
    const cp = new Codeplug(img); const d = cp.decodeOneKey();
    (d.fun_plus as Doc[]).forEach((r) => { r.menu_select = "sms"; }); (d.one_touch_call as Doc[]).forEach((r) => { r.sms = 9; });
    cp.applyOneKey(d);
    expect([p.get(0x232), p.get(0x219)]).toEqual([0xab, 0xcd]);
  });

  it("a partly bad edit changes nothing", () => {
    const img = image(); const before = img.raw.slice();
    const d = new Codeplug(img).decodeOneKey(); (d.one_touch_call as Doc[])[0].call_object = 77; (d.fun_plus as Doc[])[9].menu_select = "nonsense";
    expect(() => new Codeplug(img).applyOneKey(d)).toThrow(PlanError);
    expect(same(img.raw, before)).toBe(true);
  });

  it("the compare view lists the changes", () => {
    const ref = new Codeplug(image()).export(); const t = copy(ref);
    rows(t, "one_touch_call")[0].call_object = 9100; rows(t, "fun_plus")[4].operate_mode = "call"; rows(t, "fun_plus")[4].call_object = 200;
    const s = Diff.docs(ref, t).sections.find((x) => x.key === "one_key")!;
    expect(s.items.map((i) => i.key).sort()).toEqual(["fun_plus:5", "one_touch_call:1"]);
  });
});

describe("transmit block", () => {
  it("sets only the flag, keeps every frequency, and does nothing the second time", () => {
    const t = new Codeplug(image()).export();
    const before = (t.channels as Doc[]).map((c) => [c.rx, c.tx]);
    expect(Ops.blockTransmit(t, [3, 3, 5])).toBe(2);
    for (const n of [3, 5]) expect((t.channels as Doc[])[n - 1].forbid_tx).toBe(true);
    expect((t.channels as Doc[]).map((c) => [c.rx, c.tx])).toEqual(before);
    expect(Ops.blockTransmit(t, [3])).toBe(0);
    const img = image(); const cp = new Codeplug(img); cp.apply(t);
    expect(cp.decodeChannels()[2].forbid_tx).toBe(true); expect(cp.check()).toEqual([]);
  });
  it("a global block can be followed by manual allows", () => {
    const t = new Codeplug(image()).export();
    Ops.blockTransmit(t);
    expect((t.channels as Doc[]).every((c) => c.forbid_tx === true)).toBe(true);
    expect(Ops.allowTransmit(t, [2, 7])).toBe(2);
    expect((t.channels as Doc[]).filter((c) => c.forbid_tx === false).length).toBe(2);
    Ops.allowTransmit(t);
    expect((t.channels as Doc[]).every((c) => c.forbid_tx === false)).toBe(true);
  });
  it("refuses unknown channels before changing anything", () => {
    const t = new Codeplug(image()).export(); const snap = copy(t);
    for (const bad of [[1, 9999], ["x"], [true], [0]]) for (const fn of [Ops.blockTransmit, Ops.allowTransmit]) expect(() => fn(t, bad)).toThrow(PlanError);
    expect(t.channels).toEqual(snap.channels);
  });
});
