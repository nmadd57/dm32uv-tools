import { describe, expect, it } from "vitest";
import * as C from "../src/core/contacts";
import { ContactError, sha256hex } from "../src/core/util";
import { b64, deepEq, json } from "./vectors";

const v = json("contacts.json");
const inputs: Record<string, Uint8Array> = Object.fromEntries(Object.entries(v.inputs).map(([k, s]) => [k, b64(s as string)]));

describe("contacts", () => {
  it("decodes every input like Python", () => {
    for (const [name, want] of Object.entries(v.decoded)) {
      const got = C.decode(inputs[name]).map((c) => ({ name: c.name, dmr_id: c.dmrId, callsign: c.callsign, city: c.city, state: c.state, country: c.country, remark: c.remark, flag: c.flag }));
      expect(deepEq(want, got, name)).toEqual([]);
    }
  });
  it("every edit case produces the same bytes", () => {
    expect(v.cases.length).toBeGreaterThanOrEqual(8);
    for (const c of v.cases) {
      const old = inputs[c.input];
      const nw = C.apply(old, C.runSteps(C.decode(old), c.steps));
      expect(nw.length, `${c.name} length`).toBe(c.length);
      expect(C.countOf(nw), `${c.name} count`).toBe(c.count);
      expect(C.changedBlocks(old, nw), `${c.name} blocks`).toEqual(c.changed_blocks);
      expect(sha256hex(nw), `${c.name} bytes`).toBe(c.sha256);
    }
  });
  it("every invalid edit is rejected", () => {
    expect(v.errors.length).toBeGreaterThanOrEqual(8);
    for (const c of v.errors) { const old = inputs[c.input]; expect(() => C.apply(old, C.runSteps(C.decode(old), c.steps)), c.name).toThrow(ContactError); }
  });
  it("an unchanged list is byte-identical", () => { for (const b of Object.values(inputs)) expect(C.apply(b, C.decode(b))).toEqual(b); });
  it("CSV quoting and export round trip", () => {
    expect(C.parseCsv('a,"b,c","d""e"\r\n\r\n1,2,3')).toEqual([["a", "b,c", 'd"e'], [""], ["1", "2", "3"]]);
    const [out, rep] = C.importCsv([], 'Radio ID,Callsign,Name,Remarks\n7,K1ABC,"Ann, Jr","say ""hi"""\n');
    expect(rep.added).toBe(1);
    expect(out[0].remark).toBe('say "hi"');
    expect(C.importCsv(out, C.exportCsv(out))[1].unchanged).toBe(1);
  });
  it("CSV export defuses spreadsheet formulas", () => {
    const csv = C.exportCsv([C.contact("Eve", 5, { remark: "=1+1", city: "@x" })]);
    expect(csv).toContain(",'=1+1");
    expect(csv).toContain(",'@x,");
  });
  it("a defused CSV imports back to the original values", () => {
    const cs = [C.contact("-Dash", 7, { city: "@here", remark: "=1+1" })];
    const [back, rep] = C.importCsv([], C.exportCsv(cs));
    expect([back[0].name, back[0].city, back[0].remark]).toEqual(["-Dash", "@here", "=1+1"]);
    expect(C.importCsv(back, C.exportCsv(cs))[1].unchanged).toBe(1);
    expect(rep.added).toBe(1);
  });
  it("a bad CSV row is rejected with its line number and the rest still imports", () => {
    const [out, rep] = C.importCsv([], "Radio ID,Name\n1,Ann\nx,Bad\n3,Cy\n");
    expect(out.map((c) => c.dmrId)).toEqual([1, 3]);
    expect(rep.rejected.map((r) => r[0])).toEqual([3]);
  });
  it("a blank region reads as no contacts", () => { expect(C.decode(new Uint8Array(4096).fill(0xff))).toEqual([]); });
  it("a count that exceeds the data is refused", () => {
    const d = new Uint8Array(4096); d[0] = 0xff; d[1] = 0xff;
    expect(() => C.decode(d)).toThrow(ContactError);
  });
});
