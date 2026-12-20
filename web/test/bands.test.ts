import { describe, expect, it } from "vitest";
import * as B from "../src/core/bands";
import { doc, json } from "./vectors";

const v = json("bands.json");

describe("band profiles", () => {
  it("the table matches Python", () => {
    expect(B.PROFILES.map((p) => p.id)).toEqual(Object.keys(v.profiles));
    for (const p of B.PROFILES) {
      expect(p.label).toBe(v.profiles[p.id].label);
      expect(p.ranges).toEqual(v.profiles[p.id].ranges);
    }
  });
  it("every boundary case agrees to the hertz", () => {
    expect(v.edges.length).toBeGreaterThan(100);
    for (const e of v.edges) expect(B.inside(e.tx, e.profile), `${e.profile} ${e.tx}`).toBe(e.inside);
  });
  it("the fictional codeplug gives the same channels outside each profile", () => {
    const d = doc();
    for (const [id, want] of Object.entries(v.outside)) expect(B.check(d, id).map((c) => c.number), id).toEqual(want);
  });
  it("skips receive-only channels and refuses an unknown profile", () => {
    const d = doc();
    for (const c of d.channels) c.forbid_tx = true;
    expect(B.check(d, "v3")).toEqual([]);
    expect(() => B.check(d, "nope")).toThrow(/unknown profile/);
  });
});
