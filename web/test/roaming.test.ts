import { describe, expect, it } from "vitest";
import { Codeplug, RC_BLOCK, RZ_BLOCK } from "../src/core/codeplug";
import * as Diff from "../src/core/diff";
import * as Ops from "../src/core/ops";
import { WRITABLE } from "../src/core/writer";
import { Doc, PlanError } from "../src/core/util";
import { image } from "./vectors";

const copy = (d: Doc): Doc => JSON.parse(JSON.stringify(d));
const hex = (s: string) => new Uint8Array(s.replace(/ /g, "").match(/../g)!.map((x) => parseInt(x, 16)));
const eq = (a: Uint8Array, b: Uint8Array) => Buffer.from(a).equals(Buffer.from(b));
const raw = (c: Codeplug, pid: number) => c.img.page(pid).bytes();
const roam = (d: Doc) => d.roaming as Doc;
const sec = (r: Diff.DiffResult, k: string) => r.sections.find((s) => s.key === k)!;

describe("roaming", () => {
  it("decodes the fictional setup", () => {
    const x = new Codeplug(image()).decodeRoaming();
    expect(x.auto_roaming).toBe(true); expect(x.timer).toBe(5); expect(x.zone).toBe(2);
    expect((x.channels as Doc[]).map((c) => c.name)).toEqual(["Site North", "Site South", "Site East"]);
    const c2 = (x.channels as Doc[])[1];
    expect([c2.rx, c2.tx, c2.color_code, c2.slot]).toEqual([439.7625, 434.7625, 2, 2]);
    expect(((x.zones as Doc[])[1].channels)).toEqual([3, 2, 1]);
  });

  it("the bytes match the mapped layout", () => {
    const c = new Codeplug(image()); const z = raw(c, RZ_BLOCK), ch = raw(c, RC_BLOCK);
    expect(Array.from(z.slice(0, 4))).toEqual([2, 1, 5, 2]);
    expect(z[0x20]).toBe(2); expect(Array.from(z.slice(0x21, 0x23))).toEqual([1, 2]);
    expect(z[0x41]).toBe(3); expect(Array.from(z.slice(0x42, 0x45))).toEqual([3, 2, 1]);
    expect(eq(ch.slice(16, 20), hex("00009543"))).toBe(true);
    expect(eq(ch.slice(42, 46), hex("50629743"))).toBe(true);
    expect([ch[24], ch[25], ch[50], ch[51], ch[0xff0]]).toEqual([1, 0, 2, 1, 3]);
  });

  it("a no-op round trip changes nothing", () => {
    const img = image(); const before = img.raw.slice(); const c = new Codeplug(img);
    c.apply(c.export());
    expect(eq(img.raw, before)).toBe(true);
  });

  it("an edit touches only the changed byte", () => {
    const c = new Codeplug(image()); const before = raw(c, RC_BLOCK);
    const d = copy(c.export()); (roam(d).channels as Doc[])[0].color_code = 9; c.apply(d);
    const after = raw(c, RC_BLOCK);
    expect(Array.from(after.keys()).filter((i) => after[i] !== before[i])).toEqual([24]);
  });

  it("unknown header bytes survive", () => {
    const c = new Codeplug(image()); const p = c.img.page(RZ_BLOCK); p.set(5, 0xab); p.set(0x0f, 0xcd);
    const d = copy(c.export()); roam(d).timer = 60; c.apply(d);
    const z = raw(c, RZ_BLOCK);
    expect([z[5], z[0x0f], z[2]]).toEqual([0xab, 0xcd, 60]);
  });

  it("a refused edit changes nothing", () => {
    const c = new Codeplug(image()); const a = raw(c, RZ_BLOCK), b = raw(c, RC_BLOCK);
    const d = copy(c.export()); (roam(d).channels as Doc[])[0].name = "Fine"; roam(d).timer = 300;
    expect(() => c.apply(d)).toThrow(PlanError);
    expect(eq(raw(c, RZ_BLOCK), a) && eq(raw(c, RC_BLOCK), b)).toBe(true);
  });

  it("removing a channel renumbers members and clears the entry", () => {
    const c = new Codeplug(image()); const d = copy(c.export());
    Ops.removeRoamingChannels(d, [2]);
    expect((roam(d).zones as Doc[]).map((z) => z.channels)).toEqual([[1], [2, 1]]);
    c.apply(d);
    const ch = raw(c, RC_BLOCK);
    expect(ch[0xff0]).toBe(2); expect(ch.slice(52, 78).every((x) => x === 0)).toBe(true);
  });

  it("removing the selected zone selects the first", () => {
    const d = copy(new Codeplug(image()).export()); Ops.removeRoamingZones(d, [2]);
    expect(roam(d).zone).toBe(1); expect((roam(d).zones as Doc[]).length).toBe(1);
  });

  it("a new zone is padded with ff", () => {
    const c = new Codeplug(image()); const d = copy(c.export()); Ops.addRoamingZone(d, "Region C", [1]); c.apply(d);
    const z = raw(c, RZ_BLOCK), o = 0x10 + 2 * 33;
    expect(z[0]).toBe(3); expect(String.fromCharCode(...z.slice(o, o + 8))).toBe("Region C"); expect(z[o + 16]).toBe(1);
    expect(Array.from(z.slice(o + 18, o + 33)).every((x) => x === 0xff)).toBe(true);
  });

  it("missing blocks decode empty and are created blank", () => {
    const img = image(); img.addr.delete(RZ_BLOCK); img.addr.delete(RC_BLOCK);
    const c = new Codeplug(img);
    const e = c.decodeRoaming();
    expect([e.auto_roaming, e.timer, (e.channels as Doc[]).length]).toEqual([false, 1, 0]);
    const d = copy(c.export()); Ops.addRoamingChannel(d, "First", 439.0, 434.0); Ops.addRoamingZone(d, "Zone", [1]); c.apply(d);
    expect((c.decodeRoaming().channels as Doc[])[0].name).toBe("First");
    expect(raw(c, RZ_BLOCK)[0xfff]).toBe(RZ_BLOCK);
  });

  it("check reports dangling members", () => {
    const c = new Codeplug(image()); c.img.page(RC_BLOCK).set(0xff0, 1);
    expect(c.check().some((p) => p.includes("roaming zone") && p.includes("channel 3"))).toBe(true);
  });

  it("the roaming blocks are writable", () => {
    expect(WRITABLE.has(0x65) && WRITABLE.has(0x66) && !WRITABLE.has(0x02)).toBe(true);
  });
});

describe("roaming compare and ops", () => {
  const doc = () => new Codeplug(image()).export();
  it("identical documents have no roaming differences", () => {
    const r = Diff.docs(doc(), copy(doc()));
    for (const k of ["roaming", "roaming_channels", "roaming_zones"]) expect(sec(r, k).items).toEqual([]);
  });
  it("setup, channel and zone changes are reported per item", () => {
    const ref = doc(), cur = copy(ref);
    roam(cur).timer = 30; roam(cur).zone = 1;
    (roam(cur).channels as Doc[])[0].color_code = 9;
    (roam(cur).zones as Doc[])[1].channels = [3, 1];
    const r = Diff.docs(ref, cur);
    const setup = sec(r, "roaming").items[0];
    expect(setup.fields.map((f) => f.field)).toEqual(["timer", "zone"]);
    expect(setup.fields[1]).toMatchObject({ from: "Region B", to: "Region A" });
    expect(sec(r, "roaming_channels").items.map((i) => i.kind)).toEqual(["changed"]);
    expect(sec(r, "roaming_zones").items[0].fields[0]).toMatchObject({ field: "channels (members)", from: "Site South" });
  });
  it("ops refuse bad input", () => {
    const d = doc();
    expect(() => Ops.removeRoamingChannels(d, [0])).toThrow(PlanError);
    expect(() => Ops.removeRoamingZones(d, [true])).toThrow(PlanError);
  });
});
