import { describe, expect, it } from "vitest";
import { Codeplug } from "../src/core/codeplug";
import { decodeFreq, decodeStr, decodeTone, encodeFreq, encodeStr, encodeTone } from "../src/core/codec";
import { Image } from "../src/core/image";
import * as Scn from "../src/core/scenarios";
import { b45decode, b45encode } from "../src/core/share";
import { CodecError, PlanError, hex, sha256hex, unhex } from "../src/core/util";
import { applyScenario, changedIds, deepEq, doc, image, json } from "./vectors";

const expected = json("expected.json");
const scenarios = json("scenarios.json");

describe("golden vectors (shared with the Python and Kotlin implementations)", () => {
  it("the synthetic image has the expected hash", () => expect(image().sha256()).toBe(expected.image_sha256));

  it("export matches the Python reference", () => {
    const mine = doc(), theirs = { ...expected.export_doc };
    delete mine.radio; delete theirs.radio;
    expect(deepEq(mine, theirs)).toEqual([]);
  });

  it("an unchanged export applies to an identical image", () => {
    const img = image(), cp = new Codeplug(img);
    cp.apply(cp.export());
    expect(changedIds(img)).toEqual([]);
    expect(img.sha256()).toBe(expected.image_sha256);
    expect(cp.check()).toEqual([]);
  });

  it("every scenario produces the same bytes as Python", () => {
    const failures: string[] = [];
    for (const sc of scenarios.scenarios) {
      const want = expected.scenarios[sc.name];
      if (!want) { failures.push(`${sc.name}: no expected result`); continue; }
      try {
        const img = applyScenario(sc.steps);
        if (JSON.stringify(changedIds(img)) !== JSON.stringify(want.changed_pages)) failures.push(`${sc.name}: changed pages ${changedIds(img)}, expected ${want.changed_pages}`);
        else if (img.sha256() !== want.result_sha256) failures.push(`${sc.name}: image hash differs`);
        else { const p = new Codeplug(img).check(); if (p.length) failures.push(`${sc.name}: check() ${p}`); }
      } catch (e) { failures.push(`${sc.name}: ${(e as Error).name}: ${(e as Error).message}`); }
    }
    expect(failures).toEqual([]);
  });

  it("every invalid scenario is rejected", () => {
    const rejected = new Set<string>(expected.errors);
    const failures: string[] = [];
    for (const sc of scenarios.errors) {
      if (!rejected.has(sc.name)) { failures.push(`${sc.name}: python did not reject it`); continue; }
      const img = image(), cp = new Codeplug(img), d = cp.export();
      try { Scn.run(d, sc.steps); cp.apply(d); failures.push(`${sc.name}: accepted`); }
      catch (e) { if (!(e instanceof PlanError || e instanceof CodecError)) failures.push(`${sc.name}: wrong exception ${(e as Error).name}: ${(e as Error).message}`); }
    }
    expect(failures).toEqual([]);
  });

  it("a failed apply leaves the caller's saved copy untouched", () => {
    const img = image(), keep = img.raw.slice();
    const work = new Image(img.raw, img.meta);
    const d = new Codeplug(work).export();
    d.channels[3].rx = 1000.0;
    expect(() => new Codeplug(work).apply(d)).toThrow(CodecError);
    expect(img.raw).toEqual(keep);
  });

  it("codec vectors", () => {
    const v = json("codecs.json");
    for (const [mhz, h] of v.freq) { expect(hex(encodeFreq(mhz))).toBe(h); expect(decodeFreq(unhex(h))).toBe(mhz); }
    expect(hex(encodeFreq(null))).toBe(v.freq_no_tx);
    for (const [t, h] of v.tone) { expect(hex(encodeTone(t))).toBe(h); expect(decodeTone(unhex(h))).toBe(t); }
    for (const [h, t] of v.tone_decode) expect(decodeTone(unhex(h))).toBe(t);
    for (const [s, h] of v.str16) expect(hex(encodeStr(s, 16, 0, false))).toBe(h);
    for (const [text, enc] of v.base45) {
      expect(b45encode(new TextEncoder().encode(text))).toBe(enc);
      expect(new TextDecoder().decode(b45decode(enc))).toBe(text);
    }
  });

  it("codecs reject garbage", () => {
    expect(() => encodeFreq(1000.0)).toThrow(CodecError);
    expect(() => encodeFreq(-1.0)).toThrow(CodecError);
    expect(() => encodeTone("D999N")).toThrow(CodecError);
    expect(() => encodeTone("D08N")).toThrow(CodecError);
    expect(() => encodeTone("abc")).toThrow(CodecError);
    expect(() => encodeTone(0.0)).toThrow(CodecError);
    expect(() => encodeStr("é", 16)).toThrow(CodecError);
    expect(() => encodeStr("1234567890123456", 16)).toThrow(CodecError);
    expect(decodeStr(encodeStr("1234567890123456", 16, 0, false))).toBe("1234567890123456");
    expect(() => decodeFreq(unhex("1a000000"))).toThrow(CodecError);
    expect(decodeTone(unhex("ff0a"))).toBe("raw:ff0a");
  });

  it("frequency round trip is exact at 10 Hz over the whole range", () => {
    for (let f = 0; f <= 99999999; f += 100) { const mhz = f / 100000; expect(decodeFreq(encodeFreq(mhz))).toBe(mhz); }
    expect(decodeFreq(encodeFreq(145.455))).toBe(145.455);
    expect(decodeFreq(encodeFreq(446.00625))).toBe(446.00625);
    expect(decodeFreq(encodeFreq("146.52"))).toBe(146.52);
  }, 30_000);

  it("sha256 matches the standard test vectors", () => {
    expect(sha256hex(new Uint8Array(0))).toBe("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
    expect(sha256hex(new TextEncoder().encode("abc"))).toBe("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    expect(sha256hex(new Uint8Array(1000).fill(0x61))).toBe("41edece42d63e8d9bf515a9ba6932e1c20cbc9f5a5d134645adb5db1b9737ea3");
  });
});
