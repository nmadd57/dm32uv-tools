import { zlibSync } from "fflate";
import { describe, expect, it } from "vitest";
import { Codeplug } from "../src/core/codeplug";
import * as Contacts from "../src/core/contacts";
import * as Share from "../src/core/share";
import { ContactError, PlanError } from "../src/core/util";
import { b64, deepEq, doc, image, json } from "./vectors";

const v = json("share.json");
const real = () => Contacts.decode(b64(json("contacts.json").inputs.real_style));

describe("share (QR) format", () => {
  it("decodes the codes produced by Python", () => {
    for (const key of ["codes", "codes_chunked"]) expect(deepEq(Share.decode(v[key]), v.payload)).toEqual([]);
    expect(v.codes_chunked.length).toBeGreaterThan(1);
  });
  it("parts may arrive in any order with duplicates; a missing part is refused", () => {
    const codes: string[] = v.codes_chunked;
    expect(deepEq(Share.decode([...codes].reverse().concat(codes[0])), v.payload)).toEqual([]);
    expect(() => Share.decode(codes.slice(0, -1))).toThrow(PlanError);
  });
  it("rejects malformed codes", () => {
    for (const bad of v.bad) expect(() => Share.decode([bad]), bad).toThrow(PlanError);
    expect(() => Share.decode([])).toThrow(PlanError);
  });
  it("encode then decode round-trips at several chunk sizes", () => {
    const d = doc();
    const nums = [...d.channels.filter((c: any) => c.mode === "digital").slice(0, 2), ...d.channels.filter((c: any) => c.mode === "analog").slice(0, 2)].map((c: any) => c.number);
    const payload = Share.exportChannels(d, nums);
    for (const chunk of [800, 150]) expect(deepEq(Share.decode(Share.encode(payload, chunk)), payload)).toEqual([]);
  });
  it("no part ever ends with a space (trimming tools would corrupt it)", () => {
    const d = doc();
    for (let n = 20; n < 200; n++) for (const p of Share.encode(Share.exportChannels(d, [1, 2, 3, 4]), n)) expect(p.endsWith(" ")).toBe(false);
  });
  it("imports deduplicate talk groups and apply cleanly", () => {
    const img = image(), d = new Codeplug(img).export();
    const tgBefore = d.talk_groups.length, n0 = d.channels.length, nums = [1, 3, 6, 27];
    const added = Share.importChannels(d, Share.decode(Share.encode(Share.exportChannels(d, nums))));
    expect(added).toEqual(nums.map((_, i) => n0 + 1 + i));
    expect(d.talk_groups.length).toBe(tgBefore);
    const cp = new Codeplug(img);
    cp.apply(d);
    expect(cp.check()).toEqual([]);
    const ch = cp.decodeChannels(cp.names());
    nums.forEach((src, i) => { for (const k of ["name", "mode", "rx", "tx", "rx_tone", "tx_tone", "power", "color_code", "timeslot", "tx_contact"]) expect(ch[added[i] - 1][k], `${src}.${k}`).toEqual(ch[src - 1][k]); });
  });
  it("export strips per-radio and secret fields", () => {
    const d = doc();
    Object.assign(d.channels[0], { encryption: true, encryption_key: 3 });
    for (const c of Share.exportChannels(d, [1]).ch) for (const k of Share.STRIP) expect(k in c).toBe(false);
  });
  it("import rejects unknown and forbidden fields", () => {
    for (const [k, val] of [["encryption_key", 5], ["bogus", 1], ["number", 3], ["radio_id_index", 0], ["__proto__", 1]] as const)
      expect(() => Share.importChannels({ channels: [] }, { v: 1, ch: [{ name: "x", rx: 146.0, [k]: val }] }), k).toThrow(PlanError);
  });
  it("imported invalid values still fail validation at apply", () => {
    const img = image(), d = new Codeplug(img).export();
    Share.importChannels(d, { v: 1, ch: [{ name: "café", rx: 146.0, mode: "analog" }] });
    expect(() => new Codeplug(img).apply(d)).toThrow();
  });
  it("a decompression bomb is refused", () => {
    const raw = new TextEncoder().encode("[" + "0,".repeat(200000) + "0]");
    const code = `${Share.PREFIX}1/1:` + Share.b45encode(zlibSync(raw, { level: 9 }));
    expect(() => Share.decode([code])).toThrow(PlanError);
  });
  it("a JSON payload that tries prototype pollution is refused", () => {
    const raw = new TextEncoder().encode('{"v":1,"ch":[{"name":"x","rx":146,"__proto__":{"polluted":1}}]}');
    const code = `${Share.PREFIX}1/1:` + Share.b45encode(zlibSync(raw));
    expect(() => Share.decode([code])).toThrow(PlanError);
    expect(({} as any).polluted).toBeUndefined();
  });
});

describe("share v2 (talk groups, contacts, zones)", () => {
  const cases = v.v2_cases as any[];
  it("decodes every case like Python", () => {
    expect(new Set(cases.map((c) => c.name))).toEqual(new Set(["talk_groups", "zone_with_channels", "mixed", "contacts_only"]));
    for (const c of cases) for (const key of ["codes", "codes_chunked"]) expect(deepEq(Share.decode(c[key]), c.payload), `${c.name} ${key}`).toEqual([]);
  });
  it("importing changes the document exactly like Python", () => {
    for (const c of cases) {
      const d = doc(), n0 = d.channels.length;
      const rep = Share.importAll(d, Share.decode(c.codes));
      expect(rep.channels, `${c.name} channels`).toEqual(c.report.channels);
      expect(rep.talkGroupsAdded).toBe(c.report.talk_groups_added);
      expect(rep.talkGroupsExisting).toBe(c.report.talk_groups_existing);
      expect(rep.zones).toEqual(c.report.zones);
      expect(deepEq(c.after.talk_groups, d.talk_groups)).toEqual([]);
      expect(deepEq(c.after.zones, d.zones)).toEqual([]);
      expect(deepEq(c.after.new_channels, d.channels.slice(n0))).toEqual([]);
      const img = image(), cp = new Codeplug(img);
      cp.apply(d);
      expect(cp.check(), c.name).toEqual([]);
    }
  });
  it("shared contacts merge like Python", () => {
    let checked = 0;
    for (const c of cases.filter((x) => "contacts_after" in x)) {
      const [merged, rep] = Contacts.mergeShared(real(), Share.decode(c.codes).ct);
      expect(merged.length).toBe(c.contacts_after.length);
      c.contacts_after.forEach((w: any, i: number) => { expect(merged[i].dmrId).toBe(w.dmr_id); expect(merged[i].name).toBe(w.name); expect(merged[i].callsign).toBe(w.callsign); expect(merged[i].city).toBe(w.city); expect(merged[i].flag).toBe(w.flag); });
      expect([rep.added, rep.updated, rep.unchanged]).toEqual([c.contacts_report.added, c.contacts_report.updated, c.contacts_report.unchanged]);
      checked++;
    }
    expect(checked).toBe(2);
  });
  it("export builds the same payload as Python", () => {
    const d = doc(), r = real();
    const mixed = cases.find((c) => c.name === "mixed").payload;
    const got = Share.exportShare(d, { channels: [1], talkGroups: [d.talk_groups[0].index], zones: [d.zones[1].name], contacts: [r[0], Contacts.contact("NEW ONE", 4242, { callsign: "W1AW", city: "Newington" })] });
    expect(deepEq(mixed, got)).toEqual([]);
    expect(deepEq(cases.find((c) => c.name === "zone_with_channels").payload, Share.exportShare(d, { zones: [d.zones[0].name] }))).toEqual([]);
    expect(deepEq(Share.exportChannels(d, [1, 3]), Share.exportShare(d, { channels: [1, 3] }))).toEqual([]);
    expect(() => Share.exportShare(d, {})).toThrow(PlanError);
  });
  it("malformed shares are rejected", () => {
    expect(v.v2_bad.length).toBeGreaterThanOrEqual(10);
    for (const b of v.v2_bad) expect(() => Share.decode(b)).toThrow(PlanError);
    expect(v.v2_bad_import.length).toBeGreaterThanOrEqual(12);
    for (const b of v.v2_bad_import) {
      const p = Share.decode(b);
      let err: unknown = null;
      try { Share.importAll(doc(), p); Contacts.mergeShared([], p.ct ?? []); } catch (e) { err = e; }
      expect(err instanceof PlanError || err instanceof ContactError, JSON.stringify(p)).toBe(true);
    }
  });
});
