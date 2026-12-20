import { describe, expect, it } from "vitest";
import * as L from "../src/core/csvlists";
import { Doc } from "../src/core/util";
import { doc as vectorDoc, json } from "./vectors";

const v = json("csvlists.json");
const copy = (d: Doc): Doc => JSON.parse(JSON.stringify(d));

describe("channel and zone CSV", () => {
  it("exports match the Python reference character for character", () => {
    const d = vectorDoc();
    expect(L.channelsToCsv(d)).toBe(v.channels_csv);
    expect(L.zonesToCsv(d)).toBe(v.zones_csv);
  });
  it("a round trip changes nothing", () => {
    const d = vectorDoc(), before = JSON.stringify(d);
    const ch = L.channelsFromCsv(d, L.channelsToCsv(d)), zn = L.zonesFromCsv(d, L.zonesToCsv(d));
    expect(v.roundtrip_unchanged).toBe(true);
    expect(JSON.stringify(d)).toBe(before);
    expect(ch.unchanged).toBe(v.channels_roundtrip.unchanged);
    expect(zn.unchanged).toBe(v.zones_roundtrip.unchanged);
  });
  it("a rejected import leaves the document untouched", () => {
    const d = vectorDoc(), before = JSON.stringify(d);
    expect(() => L.channelsFromCsv(d, "Channel Name,RX Frequency[MHz]\nGOOD,146.5\nBAD,x\n")).toThrow(/row 3/);
    expect(() => L.zonesFromCsv(d, "Zone Name,Channel Members\nZ,NO SUCH CHANNEL\n")).toThrow(/no channel/);
    expect(JSON.stringify(d)).toBe(before);
  });
  it("accepts loose headers and reports unknown columns", () => {
    const d = copy(vectorDoc());
    const rep = L.channelsFromCsv(d, "\uFEFF  channel  NAME ,rx frequency[mhz], Favourite colour\nREPEATER 01,145.455,red\n");
    expect(rep.updated).toBe(1);
    expect(rep.ignored_columns).toEqual(["Favourite colour"]);
  });
  it("defuses spreadsheet formulas on export and restores them on import", () => {
    const d = copy(vectorDoc());
    d.channels[0].name = "=HYPERLINK";
    const t = L.channelsToCsv(d);
    expect(t).toContain("'=HYPERLINK");
    L.channelsFromCsv(d, t);
    expect(d.channels[0].name).toBe("=HYPERLINK");
  });
});
