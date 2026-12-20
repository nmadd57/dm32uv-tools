import { describe, expect, it } from "vitest";
import { Codeplug, VFO_PAGE } from "../src/core/codeplug";
import * as Diff from "../src/core/diff";
import { Image } from "../src/core/image";
import { Doc, PlanError } from "../src/core/util";
import { image } from "./vectors";

const vfo = (d: Doc, w: string) => (d.vfo as Doc)[w] as Doc;
const copy = (d: Doc): Doc => JSON.parse(JSON.stringify(d));

describe("VFO A / VFO B", () => {
  it("the export has both VFOs and applies back unchanged", () => {
    const img = image(); const before = img.raw.slice();
    const cp = new Codeplug(img);
    const d = cp.export();
    expect(Object.keys(d.vfo as Doc).sort()).toEqual(["a", "b"]);
    for (const k of ["name", "number", "tx_contact"]) expect(k in vfo(d, "a")).toBe(false);
    cp.apply(d);
    expect(Buffer.from(img.raw).equals(Buffer.from(before))).toBe(true);
  });

  it("an edit changes only the VFO block", () => {
    const img = image(); const ref = new Image(img.raw.slice(), img.meta);
    const d = new Codeplug(img).export();
    vfo(d, "a").rx = 147.435; vfo(d, "a").tx = 147.435; vfo(d, "b").power = "low";
    new Codeplug(img).apply(d);
    expect(img.diff(ref).map((c) => c.id)).toEqual([VFO_PAGE]);
    const back = new Codeplug(img).decodeVfo();
    expect((back.a as Doc).rx).toBe(147.435); expect((back.b as Doc).power).toBe("low");
  });

  it("switching mode in a full export ignores the unchanged old fields", () => {
    const img = image(); const cp = new Codeplug(img);
    const d = cp.export(); vfo(d, "b").mode = "analog";        // B is digital: its export still carries color_code, timeslot ...
    cp.apply(d);
    expect((cp.decodeVfo().b as Doc).mode).toBe("analog"); expect("timeslot" in (cp.decodeVfo().b as Doc)).toBe(false);
    const e = cp.export(); vfo(e, "b").mode = "digital";
    cp.apply(e);
    expect((cp.decodeVfo().b as Doc).mode).toBe("digital"); expect((cp.decodeVfo().b as Doc).color_code).toBe(1);
  });

  it("a real change to a field the new mode lacks is refused and changes nothing", () => {
    const img = image(); const before = img.raw.slice();
    const d = new Codeplug(img).export(); vfo(d, "b").mode = "analog"; vfo(d, "b").timeslot = "TS2"; vfo(d, "a").rx = 146.0;
    expect(() => new Codeplug(img).apply(d)).toThrow(PlanError);
    expect(Buffer.from(img.raw).equals(Buffer.from(before))).toBe(true);
  });

  it("the name and the talk group are refused", () => {
    for (const [k, v] of [["name", "X"], ["tx_contact", 1]] as const) {
      const img = image(); const d = new Codeplug(img).export(); vfo(d, "a")[k] = v;
      expect(() => new Codeplug(img).apply(d), k).toThrow(PlanError);
    }
  });

  it("the talk group slots in block 0x43 are never touched", () => {
    const img = image(); const tail = img.page(0x43).bytes(0xff8, 8);
    const d = new Codeplug(img).export(); vfo(d, "a").mode = "digital"; vfo(d, "a").rx = 440.0; vfo(d, "b").mode = "analog";
    new Codeplug(img).apply(d);
    expect(Buffer.from(img.page(0x43).bytes(0xff8, 8)).equals(Buffer.from(tail))).toBe(true);
  });

  it("the compare view lists VFO changes", () => {
    const ref = new Codeplug(image()).export(); const t = copy(ref);
    vfo(t, "a").rx = 146.0; vfo(t, "a").power = "low"; vfo(t, "b").bandwidth = "25k";
    const s = Diff.docs(ref, t).sections.find((x) => x.key === "vfo")!;
    expect(s.items.length).toBe(2);
    expect(s.items.find((i) => i.key === "a")!.fields.map((f) => f.field).sort()).toEqual(["power", "rx"]);
  });
});
