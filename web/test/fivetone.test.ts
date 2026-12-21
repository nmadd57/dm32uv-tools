import { describe, expect, it } from "vitest";
import { Codeplug, FT_KEYS, SECTIONS, TT_BLOCK } from "../src/core/codeplug";
import { Doc, PlanError } from "../src/core/util";
import { image } from "./vectors";

const hex = (s: string) => Array.from(s.replace(/ /g, "").match(/../g)!.map((x) => parseInt(x, 16)));
const page = (c: Codeplug) => c.img.page(TT_BLOCK).bytes();
const at = (b: Uint8Array, o: number, n: number) => Array.from(b.slice(o, o + n));
const ff = (n: number) => new Array(n).fill(0xff);
const zero = (n: number) => new Array(n).fill(0);
const ascii = (s: string, n = 16) => { const b = zero(n); for (let i = 0; i < s.length; i++) b[i] = s.charCodeAt(i); return b; };
const msg = (f: string, r: string, c: string) => ({ function: f, response: r, code: c });
const call = (call_type: string, other_side_code: string, delimiter: string, standard: string, tone_long: number, data_code: string, name: string) =>
  ({ call_type, other_side_code, delimiter, standard, tone_long, data_code, name });
const OFF = call("off", "1", "none", "zvei1", 30, "1", "1");

/** The Five Tone region as the vendor software creates it (the fictional image reset to the default setup). */
function blank(): Codeplug {
  const c = new Codeplug(image());
  const p = c.img.page(TT_BLOCK);
  p.put(0x730, new Uint8Array(0xe20 - 0x730));
  p.put(0x730, Uint8Array.from(hex("01020304 05 00 00 000000 0f 0a 01 00 01 00")));
  for (let i = 0; i < 8; i++) p.put(0x750 + i * 16, Uint8Array.from([i % 7, 0, i + 1, ...ff(11), 0, 0]));
  for (const a of [0x7d0, 0x7f0]) { p.put(a, Uint8Array.from(ff(16))); p.put(a + 0x10, Uint8Array.from([0, 7])); }
  for (let i = 0; i < 32; i++) p.put(0x820 + i * 0x30, Uint8Array.from([...hex("ff 01ffffffff 00 00 03"), ...zero(7), 1, ...ff(15), ...ascii("1")]));
  return c;
}

describe("five tone", () => {
  it("decodes the fictional setup", () => {
    const x = new Codeplug(image()).decodeFiveTone();
    expect([x.self_id, x.decode_standard, x.pre_carrier, x.ptt_id_pause]).toEqual(["24680", "ccir1", 500, 15]);
    expect(x.messages[3]).toEqual(msg("stun", "alert_tone_and_ack", "ABCDEF123456"));
    expect(x.eot.id).toBe("02468ACE02468ACE");
    expect(x.special_calls[1].data_code).toBe("0123456789ABCDEF");
    expect(x.special_calls[2].name).toBe("");
    expect([x.messages.length, x.special_calls.length]).toEqual([8, 32]);
  });

  it("the default block decodes like the vendor default", () => {
    const x = blank().decodeFiveTone();
    expect([x.self_id, x.decode_standard, x.decode_response, x.pre_carrier, x.auto_reset, x.delay_after_send, x.ptt_id_pause]).toEqual(["12345", "zvei1", "none", 300, 10, 10, 0]);
    expect(x.messages[0]).toEqual(msg("squelch", "none", "1"));
    expect(x.bot).toEqual({ id: "", standard: "zvei1", tone_long: 70 });
    expect(x.special_calls[0]).toEqual(OFF);
  });

  it("the bytes match what the vendor software wrote", () => {
    const c = blank();
    const x = c.decodeFiveTone();
    Object.assign(x, { self_id: "54321", decode_standard: "zvei2", decode_response: "alert_tone_and_ack", pre_carrier: 450, auto_reset: 14, delay_after_send: 60, ptt_id_pause: 10 });
    x.messages[0] = msg("squelch", "none", "1AB12"); x.messages[1] = msg("all_call", "none", "2"); x.messages[3] = msg("stun", "alert_tone_and_ack", "4");
    x.messages[4] = msg("kill", "alert_tone_and_ack", "5"); x.messages[5] = msg("wake_up", "alert_tone_and_ack", "6"); x.messages[6] = msg("group_call", "none", "7");
    x.messages[7] = msg("squelch", "alert_tone", "8");
    x.bot = { id: "9876", standard: "zvei2", tone_long: 90 }; x.eot = { id: "1357", standard: "zvei2", tone_long: 100 };
    x.special_calls[0] = call("ani", "11234", "A", "zvei3", 60, "1", "1Alpha");
    x.special_calls[1] = call("data", "1", "none", "zvei2", 50, "1", "1Beta");
    c.applyFiveTone(x);
    const p = page(c);
    expect(at(p, 0x730, 14)).toEqual(hex("05 04 03 02 01 01 02 00 00 00 12 0e 06 0a"));
    expect(p[0x73f]).toBe(0);
    expect(at(p, 0x750, 16)).toEqual(hex("00 00 01 0a 0b 01 02 ff ff ff ff ff ff ff 00 00"));
    expect(at(p, 0x750 + 3 * 16, 16)).toEqual([...hex("03 02 04"), ...ff(11), 0, 0]);
    expect(at(p, 0x750 + 6 * 16, 16)).toEqual([...hex("06 00 07"), ...ff(11), 0, 0]);
    expect(at(p, 0x750 + 7 * 16, 16)).toEqual([...hex("00 01 08"), ...ff(11), 0, 0]);
    expect(at(p, 0x7d0, 18)).toEqual([...hex("09 08 07 06"), ...ff(12), ...hex("01 09")]);
    expect(at(p, 0x7f0, 18)).toEqual([...hex("01 03 05 07"), ...ff(12), ...hex("01 0a")]);
    expect(at(p, 0x820, 0x30)).toEqual([...hex("00 01 01 02 03 04 01 02 06"), ...zero(7), 1, ...ff(15), ...ascii("1Alpha")]);
    expect(at(p, 0x850, 0x30)).toEqual([...hex("01 01 ff ff ff ff 00 01 05"), ...zero(7), 1, ...ff(15), ...ascii("1Beta")]);
    expect(c.decodeFiveTone()).toEqual(x);
  });

  it("the extremes match the vendor software", () => {
    const c = blank();
    c.applyFiveTone({ self_id: "12345", decode_standard: "eia", decode_response: "alert_tone_and_ack", pre_carrier: 5000, auto_reset: 255, delay_after_send: 2550, ptt_id_pause: 75 });
    expect(at(page(c), 0x730, 14)).toEqual(hex("01 02 03 04 05 07 02 00 00 00 6d ff ff 4b"));
    const d = blank();
    d.applyFiveTone({ decode_standard: "zvei1", decode_response: "none", pre_carrier: 300, auto_reset: 1, delay_after_send: 10, ptt_id_pause: 0 });
    expect(at(page(d), 0x730, 14)).toEqual(hex("01 02 03 04 05 00 00 00 00 00 0f 01 01 00"));
    const e = blank();
    const x = e.decodeFiveTone();
    x.messages[0] = msg("squelch", "alert_tone_and_ack", "10123456789A");
    x.bot = { id: "9876543210987654", standard: "eia", tone_long: 100 }; x.eot = { id: "1122334455667788", standard: "eia", tone_long: 100 };
    x.special_calls[0] = call("ani", "19876", "F", "eia", 100, "1", "1ABCDEFGHIJKLMNO");
    e.applyFiveTone(x);
    const p = page(e);
    expect(at(p, 0x750, 16)).toEqual([...hex("00 02"), ...hex("01 00 01 02 03 04 05 06 07 08 09 0a"), 0, 0]);
    expect(at(p, 0x7d0, 18)).toEqual(hex("09 08 07 06 05 04 03 02 01 00 09 08 07 06 05 04 07 0a"));
    expect(at(p, 0x7f0, 18)).toEqual(hex("01 01 02 02 03 03 04 04 05 05 06 06 07 07 08 08 07 0a"));
    expect(at(p, 0x820, 0x30)).toEqual([...hex("00 01 09 08 07 06 06 07 0a"), ...zero(7), 1, ...ff(15), ...ascii("1ABCDEFGHIJKLMNO")]);
  });

  it("every standard and delimiter round trips", () => {
    const c = blank();
    ["zvei1", "zvei2", "zvei3", "ccir1", "ccir2", "ccir3", "eea", "eia"].forEach((s, n) => {
      c.applyFiveTone({ decode_standard: s });
      expect(page(c)[0x735]).toBe(n); expect(c.decodeFiveTone().decode_standard).toBe(s);
    });
    ["none", "A", "B", "C", "D", "E", "F"].forEach((d, n) => {
      const x = c.decodeFiveTone();
      x.special_calls[4].delimiter = d;
      c.applyFiveTone({ special_calls: x.special_calls });
      expect(page(c)[0x820 + 4 * 0x30 + 6]).toBe(n);
    });
  });

  it("a no-op round trip changes nothing", () => {
    const c = new Codeplug(image());
    const before = page(c);
    c.applyFiveTone(c.decodeFiveTone());
    expect(page(c)).toEqual(before);
  });

  it("an edit touches only its bytes and never the shared byte", () => {
    const c = new Codeplug(image());
    c.img.page(TT_BLOCK).set(0x73e, 0x55);
    const before = page(c);
    const x = c.decodeFiveTone();
    x.messages[2].code = "7F"; x.special_calls[5].name = "Zed";
    c.applyFiveTone({ auto_reset: 33, messages: x.messages, special_calls: x.special_calls, pre_carrier: 5000, ptt_id_pause: 75 });
    const after = page(c);
    const changed = Array.from(before).map((b, i) => (b !== after[i] ? i : -1)).filter((i) => i >= 0);
    const allowed = new Set([0x73a, 0x73b, 0x73d]);
    for (let i = 0x750 + 2 * 16 + 2; i < 0x750 + 2 * 16 + 14; i++) allowed.add(i);
    for (let i = 0x820 + 5 * 0x30 + 0x20; i < 0x820 + 6 * 0x30; i++) allowed.add(i);
    expect(changed).toContain(0x73b);
    expect(changed.every((i) => allowed.has(i))).toBe(true);
    expect(after[0x73e]).toBe(0x55);
    expect(c.decodeFiveTone().messages[2].code).toBe("7F");
    expect(c.decodeFiveTone().special_calls[5].name).toBe("Zed");
  });

  it("values the vendor software cannot produce survive untouched", () => {
    const c = blank();
    const p = c.img.page(TT_BLOCK);
    p.set(0x736, 0xf1); p.set(0x73c, 0); p.set(0x751, 0xf1); p.put(0x752, Uint8Array.from(hex("01f0"))); p.set(0x820, 7); p.set(0x829, 0);
    const x = c.decodeFiveTone();
    expect([x.decode_response, x.delay_after_send, x.messages[0].response]).toEqual(["raw:241", "raw:0", "raw:241"]);
    expect(x.messages[0].code.startsWith("raw:")).toBe(true);
    expect(x.special_calls[0].call_type).toBe("raw:7");
    const before = page(c);
    x.auto_reset = 11;
    c.applyFiveTone(x);
    const after = page(c);
    expect(Array.from(before).map((b, i) => (b !== after[i] ? i : -1)).filter((i) => i >= 0)).toEqual([0x73b]);
  });

  it("an unprogrammed region reads without error and round trips", () => {
    const c = blank();
    c.img.page(TT_BLOCK).put(0x730, Uint8Array.from(ff(0xe20 - 0x730)));
    const x = c.decodeFiveTone();
    expect([x.self_id, x.special_calls[0].name, x.special_calls[0].call_type, x.decode_standard, x.pre_carrier]).toEqual(["", "", "off", "raw:255", "raw:255"]);
    const before = page(c);
    c.applyFiveTone(x);
    expect(page(c)).toEqual(before);
  });

  const m8 = (m: Doc) => Array.from({ length: 8 }, () => ({ ...m }));
  const s32 = (m: Doc) => Array.from({ length: 32 }, () => ({ ...m }));
  const ptt = (id: string, standard: string, tone_long: number) => ({ id, standard, tone_long });
  const BAD: [string, unknown][] = [
    ["self_id", ""], ["self_id", "123456"], ["self_id", "12G"], ["self_id", 12345], ["decode_standard", "zvei4"], ["decode_standard", 0], ["decode_response", "ack"],
    ["pre_carrier", 250], ["pre_carrier", 5050], ["pre_carrier", 310], ["pre_carrier", true], ["pre_carrier", 450.5], ["auto_reset", 0], ["auto_reset", 256],
    ["delay_after_send", 5], ["delay_after_send", 2560], ["delay_after_send", 15], ["ptt_id_pause", 3], ["ptt_id_pause", 76], ["ptt_id_pause", -1],
    ["messages", []], ["messages", m8({})], ["messages", "x"], ["messages", m8(msg("squelch", "none", "1")).slice(0, 7)],
    ["messages", m8(msg("ring", "none", "1"))], ["messages", m8(msg("squelch", "yes", "1"))], ["messages", m8(msg("squelch", "none", ""))],
    ["messages", m8(msg("squelch", "none", "1".repeat(13)))], ["messages", m8(msg("squelch", "none", "1a"))],
    ["bot", ptt("1".repeat(17), "zvei1", 70)], ["bot", ptt("1", "zvei9", 70)], ["bot", ptt("1", "zvei1", 20)], ["bot", ptt("1", "zvei1", 75)], ["bot", { id: "1" }],
    ["eot", ptt("1", "zvei1", 110)], ["eot", "x"],
    ["special_calls", []], ["special_calls", s32({})], ["special_calls", s32(OFF).slice(0, 31)],
    ["special_calls", s32(call("ring", "1", "none", "zvei1", 30, "1", "1"))], ["special_calls", s32(call("ani", "123456", "none", "zvei1", 30, "1", "1"))],
    ["special_calls", s32(call("ani", "1", "G", "zvei1", 30, "1", "1"))], ["special_calls", s32(call("ani", "1", "none", "zvei1", 30, "1".repeat(17), "1"))],
    ["special_calls", s32(call("ani", "1", "none", "zvei1", 30, "1", "A".repeat(17)))], ["special_calls", s32(call("ani", "1", "none", "zvei1", 30, "1", "é"))],
  ];
  it.each(BAD)("refuses %s = %j and changes nothing", (key, value) => {
    const c = new Codeplug(image());
    const before = page(c);
    expect(() => c.applyFiveTone({ [key]: value })).toThrow(PlanError);
    expect(page(c)).toEqual(before);
  });

  it("unknown fields and late errors leave the image alone", () => {
    const c = new Codeplug(image());
    const before = page(c);
    expect(() => c.applyFiveTone({ auto_reset: 33, bogus: 1 })).toThrow(PlanError);
    const x = c.decodeFiveTone();
    x.special_calls[31].name = "A".repeat(17);
    expect(() => c.applyFiveTone({ auto_reset: 33, special_calls: x.special_calls })).toThrow(PlanError);
    expect(page(c)).toEqual(before);
  });

  it("the section is exported and keys are the documented set", () => {
    const c = new Codeplug(image());
    expect(new Set(Object.keys(c.decodeFiveTone()))).toEqual(new Set(FT_KEYS));
    expect(c.export().five_tone).toEqual(c.decodeFiveTone());
    expect(SECTIONS).toContain("five_tone");
  });

  it("two tone and five tone do not disturb each other", () => {
    const c = new Codeplug(image());
    const tt = c.decodeTwoTone();
    c.applyFiveTone({ auto_reset: 99 });
    expect(c.decodeTwoTone()).toEqual(tt);
    const ft = c.decodeFiveTone();
    c.applyTwoTone({ auto_reset: 77 });
    expect(c.decodeFiveTone()).toEqual(ft);
  });
});
