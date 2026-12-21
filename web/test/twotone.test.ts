import { describe, expect, it } from "vitest";
import { Codeplug, TT_BLOCK, TT_KEYS } from "../src/core/codeplug";
import { WRITABLE } from "../src/core/writer";
import { Doc, PlanError } from "../src/core/util";
import { image } from "./vectors";

const hex = (s: string) => Array.from(s.replace(/ /g, "").match(/../g)!.map((x) => parseInt(x, 16)));
const page = (c: Codeplug) => c.img.page(TT_BLOCK).bytes();
const at = (b: Uint8Array, o: number, n: number) => Array.from(b.slice(o, o + n));
const utf16 = (s: string, n = 32) => { const b = new Array(n).fill(0); for (let i = 0; i < s.length; i++) b[2 * i] = s.charCodeAt(i); return b; };
const row = (format: string, call_type = "none", reply = "no") => ({ format, call_type, reply });
const ent = (name: string, type: string, first: number, second: number) => ({ name, type, first, second });

/** A Two Tone block as the vendor software creates it: the fictional image reset to the default setup. */
function blank(): Codeplug {
  const c = new Codeplug(image());
  const p = c.img.page(TT_BLOCK);
  p.put(0, new Uint8Array(0xfff));
  p.set(1, 1);
  p.put(0x30, Uint8Array.from(hex("05050505 000000"))); p.put(0x37, Uint8Array.from(hex("910c 4124 ca17 d64f"))); p.put(0x3f, Uint8Array.from(hex("0101")));
  for (let r = 0; r < 4; r++) p.put(0x41 + r * 4, Uint8Array.from(hex("ff000000")));
  p.put(0x220, Uint8Array.from(utf16("Encode 1"))); p.put(0x242, Uint8Array.from(hex("8813 1027")));
  return c;
}

const VENDOR: Doc = { pre_carrier: 700, first_tone: 800, second_tone: 900, long_tone: 1000, interval: 600, polite_wait: 700,
  freq_a: 400.5, freq_b: 1000, freq_c: 700.5, freq_d: 1500, idle_ack: false, side_tone: true, auto_reset: 3,
  decode: [row("A-B", "select_call", "yes"), row("B-C", "call_alert", "yes"), row("C-A", "voice_call_alert", "no"), row("A-C", "select_call", "yes")],
  encode: [ent("ToneOnekeyReturn", "dual", 600.1, 1200), ent("Beta", "single", 888.8, 1000)] };

describe("two tone", () => {
  it("decodes the fictional setup", () => {
    const x = new Codeplug(image()).decodeTwoTone();
    expect([x.pre_carrier, x.freq_a, x.side_tone, x.idle_ack]).toEqual([700, 400.5, true, false]);
    expect(x.decode[1]).toEqual(row("B-C", "call_alert", "yes"));
    expect(x.encode.map((e: Doc) => e.name)).toEqual(["Alpha", "Beta", "Gamma"]);
    expect(x.encode[1].type).toBe("single");
  });

  it("the default block decodes like the vendor default", () => {
    const x = blank().decodeTwoTone();
    expect([x.pre_carrier, x.first_tone, x.interval, x.freq_a, x.freq_d, x.auto_reset]).toEqual([500, 500, 0, 321.7, 2043.8, 1]);
    expect(x.decode[0]).toEqual(row("none"));
    expect(x.encode).toEqual([ent("Encode 1", "dual", 500, 1000)]);
  });

  it("the bytes match what the vendor software wrote", () => {
    const c = blank(); c.apply({ two_tone: VENDOR }); const p = page(c);
    expect(at(p, 0x30, 17)).toEqual(hex("07 08 09 0a 06 00 07 a5 0f 10 27 5d 1b 98 3a 02 03"));
    expect(at(p, 0x41, 16)).toEqual(hex("01 03 01 00 12 01 01 00 20 02 00 00 02 03 01 00"));
    expect(at(p, 0x220, 80)).toEqual([...utf16("ToneOnekeyReturn"), ...hex("0000 7117 e02e 0000"), ...utf16("Beta"), ...hex("0100 b822 1027 0000")]);
    expect(p[1]).toBe(2);
    expect(c.decodeTwoTone()).toEqual(VENDOR);
  });

  it("the extremes match the vendor software", () => {
    let c = blank();
    c.apply({ two_tone: { pre_carrier: 5000, first_tone: 4000, second_tone: 4000, long_tone: 10000, interval: 2000, polite_wait: 5000, freq_a: 3106.8, freq_b: 3106.8,
      freq_c: 3106.8, freq_d: 3106.8, idle_ack: true, side_tone: false, auto_reset: 255 } });
    expect(at(page(c), 0x30, 17)).toEqual(hex("32 28 28 64 14 00 32 5c 79 5c 79 5c 79 5c 79 01 ff"));
    c = blank();
    c.apply({ two_tone: { pre_carrier: 0, first_tone: 500, second_tone: 500, long_tone: 500, interval: 0, polite_wait: 0, freq_a: 288.5, freq_b: 288.5,
      freq_c: 288.5, freq_d: 288.5, idle_ack: true, side_tone: false, auto_reset: 1 } });
    expect(at(page(c), 0x30, 17)).toEqual(hex("00 05 05 05 00 00 00 45 0b 45 0b 45 0b 45 0b 01 01"));
  });

  it("the last vendor decode option is long D", () => {
    const c = blank(); c.apply({ two_tone: { decode: [0, 1, 2, 3].map(() => row("long_d", "select_call", "yes")) } });
    expect(at(page(c), 0x41, 16)).toEqual([...hex("3f 03 01 00"), ...hex("3f 03 01 00"), ...hex("3f 03 01 00"), ...hex("3f 03 01 00")]);
  });

  it("all twelve letter pairs round trip", () => {
    const c = blank();
    const pairs = [...("ABCD")].flatMap((a) => [..."ABCD"].filter((b) => b !== a).map((b) => `${a}-${b}`));
    for (let i = 0; i < 12; i += 4) {
      c.apply({ two_tone: { decode: pairs.slice(i, i + 4).map((f) => row(f)) } });
      expect(c.decodeTwoTone().decode.map((r: Doc) => r.format)).toEqual(pairs.slice(i, i + 4));
    }
  });

  it("a no-op round trip changes nothing", () => {
    const c = new Codeplug(image()); const before = page(c);
    c.apply({ two_tone: JSON.parse(JSON.stringify(c.decodeTwoTone())) });
    expect(page(c)).toEqual(before);
  });

  it("an edit touches only its bytes", () => {
    const c = new Codeplug(image()); const before = page(c); const enc = c.decodeTwoTone().encode;
    c.apply({ two_tone: { interval: 800, encode: [enc[0], enc[1], ent("Gamma", "single", 321.7, 928.1)] } });
    const after = page(c);
    expect(Array.from(before.keys()).filter((i) => before[i] !== after[i])).toEqual([0x34, 0x220 + 2 * 40 + 32]);
  });

  it("adding and removing entries moves the count and blanks the slot", () => {
    const c = blank(); const enc = c.decodeTwoTone().encode; enc.push(ent("Second", "single", 400, 500));
    c.apply({ two_tone: { encode: enc } });
    expect(page(c)[1]).toBe(2); expect(c.decodeTwoTone().encode[1].name).toBe("Second");
    const pad = at(page(c), 0x220 + 31 * 40, 40);
    c.apply({ two_tone: { encode: [enc[0]] } });
    expect(page(c)[1]).toBe(1); expect(at(page(c), 0x220 + 40, 40)).toEqual(pad);
  });

  it("a full list can be shrunk", () => {
    const c = blank(); const full = Array.from({ length: 32 }, (_, i) => ent(`E${i}`, "dual", 500, 1000));
    c.apply({ two_tone: { encode: full } }); expect(page(c)[1]).toBe(32);
    c.apply({ two_tone: { encode: full.slice(0, 3) } });
    expect(page(c)[1]).toBe(3); expect(at(page(c), 0x220 + 3 * 40, 29 * 40)).toEqual(new Array(29 * 40).fill(0));
  });

  it("values the vendor software cannot produce survive untouched", () => {
    const c = new Codeplug(image()); const p = c.img.page(TT_BLOCK);
    p.set(0x30, 0x99); p.put(0x37, Uint8Array.from([1, 0])); p.set(0x43, 7); p.set(0x41, 0x77); p.set(0x220 + 32, 5);
    const x = c.decodeTwoTone();
    expect([x.pre_carrier, x.freq_a]).toEqual(["raw:153", "raw:1"]);
    expect([x.decode[0].reply, x.decode[0].format, x.encode[0].type]).toEqual(["raw:7", "raw:119", "raw:5"]);
    const before = page(c); x.interval = 700; c.apply({ two_tone: x }); const after = page(c);
    expect(Array.from(before.keys()).filter((i) => before[i] !== after[i])).toEqual([0x34]);
  });

  it("a radio that pads with ff reads as the vendor values", () => {
    const c = blank(); const p = c.img.page(TT_BLOCK); p.set(0x43, 0xff); p.put(0x220 + 32, Uint8Array.from([0xfe, 0xff]));
    const x = c.decodeTwoTone();
    expect([x.decode[0].reply, x.encode[0].type]).toEqual(["no", "dual"]);
    const before = page(c); c.apply({ two_tone: x }); expect(page(c)).toEqual(before);
  });

  const bad = (r: string, c: string, rep: string) => [row(r, c, rep), row("none"), row("none"), row("none")];
  const cases: [string, unknown][] = [
    ["pre_carrier", 750], ["pre_carrier", 5100], ["pre_carrier", -100], ["pre_carrier", true], ["pre_carrier", 800.5], ["first_tone", 400],
    ["long_tone", 10100], ["interval", 2100], ["polite_wait", 5100], ["freq_a", 288.4], ["freq_a", 3106.9], ["freq_b", 400.55], ["freq_c", "400"],
    ["freq_d", true], ["idle_ack", 1], ["side_tone", "on"], ["auto_reset", 0], ["auto_reset", 256], ["auto_reset", 1.5],
    ["decode", []], ["decode", [{}, {}, {}, {}]], ["decode", bad("A-A", "none", "no")], ["decode", bad("A-B", "ring", "no")], ["decode", bad("A-B", "none", "maybe")],
    ["decode", bad("long_a", "none", "no")], ["encode", []], ["encode", "x"], ["encode", Array(33).fill(ent("A", "dual", 500, 1000))],
    ["encode", [ent("", "dual", 500, 1000)]], ["encode", [ent("A".repeat(17), "dual", 500, 1000)]], ["encode", [ent("é", "dual", 500, 1000)]],
    ["encode", [ent("A", "triple", 500, 1000)]], ["encode", [ent("A", "dual", 100, 1000)]], ["encode", [{ name: "A", type: "dual", first: 500 }]],
  ];
  it.each(cases)("refuses %s = %j and changes nothing", (key, value) => {
    const c = new Codeplug(image()); const before = page(c);
    expect(() => c.apply({ two_tone: { [key]: value } })).toThrow(PlanError);
    expect(page(c)).toEqual(before);
  });

  it("unknown fields and late errors leave the image alone", () => {
    const c = new Codeplug(image()); const before = page(c);
    expect(() => c.apply({ two_tone: { interval: 800, bogus: 1 } })).toThrow(PlanError);
    expect(() => c.apply({ two_tone: { interval: 800, auto_reset: 0 } })).toThrow(PlanError);
    expect(page(c)).toEqual(before);
  });

  it("the block is writable and protected blocks are not", () => { expect(WRITABLE.has(TT_BLOCK)).toBe(true); expect(WRITABLE.has(0x02)).toBe(false); });
  it("keys are the documented set", () => { expect(Object.keys(new Codeplug(image()).decodeTwoTone()).sort()).toEqual([...TT_KEYS].sort()); });
});
