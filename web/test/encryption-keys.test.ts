import { describe, expect, it } from "vitest";
import { Codeplug, EK_BASE, EK_BLOCK, EK_SIZE } from "../src/core/codeplug";
import { docs as diffDocs } from "../src/core/diff";
import { removeEncryptionKeys } from "../src/core/ops";
import { Doc, PlanError, unhex } from "../src/core/util";
import { image } from "./vectors";

const K256 = "5A4B3C2D1E0F5A4B3C2D1E0F9A8B7C6D5E4F9A8B7C6D5E4F0123456789ABCDEF";
const K128 = "FEDCBA98765432100123456789ABCDEF";
const cp = () => new Codeplug(image());
const page = (c: Codeplug) => c.img.page(EK_BLOCK).bytes();
const entry = (c: Codeplug, n: number) => page(c).slice(EK_BASE + (n - 1) * EK_SIZE, EK_BASE + n * EK_SIZE);
const keys = (c: Codeplug) => c.decodeEncryptionKeys().keys as Doc[];
const ekeys = (d: Doc) => (d.encryption_keys as Doc).keys as Doc[];

describe("encryption keys", () => {
  it("decodes the fictional keys and carries no key bytes", () => {
    const c = cp(); const k = keys(c);
    expect(k.map((x) => [x.name, x.type, x.has_key])).toEqual([["Net Alpha", "aes256", true], ["Net Beta", "aes128", true], ["Legacy", "arc4", true]]);
    expect(k[0].fingerprint).toBeTruthy(); expect(k[1].fingerprint).toBeTruthy(); expect(k[2].fingerprint).toBeNull();      // a weak key gets no fingerprint
    const text = JSON.stringify(c.export()).toLowerCase();
    for (const secret of ["a1b2c3d4e5f6", "00112233445566778899", "1f2e3d4c5b"]) expect(text).not.toContain(secret);
  });

  it("decodes and reveals the byte layouts observed in the vendor software", () => {
    const c = cp(); const p = c.img.page(EK_BLOCK);
    const put = (n: number, name: string, typ: number, at: number, payload: Uint8Array) => {
      const o = EK_BASE + (n - 1) * EK_SIZE;
      p.put(o, new Uint8Array(EK_SIZE)); p.set(o, n); p.put(o + 1, new TextEncoder().encode(name)); p.set(o + 0x0b, typ); p.put(o + at, payload);
    };
    put(1, "A256", 4, 0x0c, unhex("1000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1"));
    put(2, "A256s", 4, 0x2c - 9, unhex("01abcdef1234567890"));
    put(3, "A128s", 3, 0x1c - 3, unhex("01abcd"));
    put(4, "RC4", 2, 0x0c, unhex("1c0c1c2c3c"));
    put(5, "Cust", 1, 0x0c, unhex("1d0d1d2d3d4d5d"));
    expect(keys(c).map((x) => x.type)).toEqual(["aes256", "aes256", "aes128", "arc4", "custom"]);
    expect(keys(c).every((x) => x.has_key === true)).toBe(true);
    expect(c.revealEncryptionKey(1)).toBe("1000102030405060708090A0B0C0D0E0F101112131415161718191A1B1C1D1E1");
    expect(c.revealEncryptionKey(2)).toBe("00".repeat(23) + "01ABCDEF1234567890");
    expect(c.revealEncryptionKey(3)).toBe("00".repeat(13) + "01ABCD");
    expect(c.revealEncryptionKey(4)).toBe("1C0C1C2C3C"); expect(c.revealEncryptionKey(5)).toBe("1D0D1D2D3D4D5D");
    expect(() => c.revealEncryptionKey(6)).toThrow(PlanError);
  });

  it("writes a new key where the vendor software puts it and nothing else moves", () => {
    const c = cp(); const before = page(c); const doc = c.export();
    ekeys(doc).push({ name: "Net Gamma", type: "aes128", key: K128 });
    c.apply(doc);
    const after = page(c); const o = EK_BASE + 3 * EK_SIZE;
    expect(after[o]).toBe(4); expect(new TextDecoder().decode(after.slice(o + 1, o + 10))).toBe("Net Gamma"); expect(after[o + 0x0b]).toBe(3);
    expect(Array.from(after.slice(o + 0x0c, o + 0x1c))).toEqual(Array.from(unhex(K128))); expect(Array.from(after.slice(o + 0x1c, o + EK_SIZE))).toEqual(new Array(16).fill(0));
    const changed = Array.from(after.keys()).filter((i) => after[i] !== before[i]);
    expect(Math.min(...changed)).toBeGreaterThanOrEqual(o); expect(Math.max(...changed)).toBeLessThan(o + EK_SIZE);
  });

  it.each([["aes256", K256, 32], ["aes128", K128, 16], ["arc4", "A1B2C3D4E5", 5], ["custom", "0A1B2C3D4E5F60", 7]] as [string, string, number][])(
    "writes a %s key from the first key byte", (typ, key, span) => {
      const c = cp(); const doc = c.export(); Object.assign(ekeys(doc)[2], { type: typ, key });
      c.apply(doc);
      const e = entry(c, 3);
      expect(Array.from(e.slice(0x0c, 0x0c + span))).toEqual(Array.from(unhex(key)));
      expect(Array.from(e.slice(0x0c + span))).toEqual(new Array(0x2c - 0x0c - span).fill(0));
      expect(c.revealEncryptionKey(3)).toBe(key.toUpperCase());
    });

  it("keeps the key on a rename and clears it when the type becomes none", () => {
    const c = cp(); const old = entry(c, 1); const doc = c.export();
    ekeys(doc)[0].name = "Renamed"; c.apply(doc);
    let e = entry(c, 1);
    expect(Array.from(e.slice(0x0b))).toEqual(Array.from(old.slice(0x0b))); expect(new TextDecoder().decode(e.slice(1, 8))).toBe("Renamed");
    const d2 = c.export(); ekeys(d2)[0].type = "none"; c.apply(d2);
    e = entry(c, 1);
    expect(e[0x0b]).toBe(0); expect(Array.from(e.slice(0x0c))).toEqual(new Array(0x2c - 0x0c).fill(0));
  });

  it("moves later keys with their bytes on removal and fixes the channels", () => {
    const c = cp(); const key2 = c.revealEncryptionKey(2), key3 = c.revealEncryptionKey(3); const doc = c.export();
    removeEncryptionKeys(doc, [1]);
    expect(ekeys(doc).some((e) => "key" in e)).toBe(false);
    c.apply(doc);
    expect(keys(c).map((x) => x.name)).toEqual(["Net Beta", "Legacy"]);
    expect(c.revealEncryptionKey(1)).toBe(key2); expect(c.revealEncryptionKey(2)).toBe(key3);
    expect(Array.from(entry(c, 3))).toEqual(new Array(EK_SIZE).fill(0)); expect(entry(c, 1)[0]).toBe(1); expect(entry(c, 2)[0]).toBe(2);
    const ch = new Map(c.decodeChannels().map((x) => [x.number, x]));
    expect([ch.get(3)!.encryption, ch.get(3)!.encryption_key]).toEqual([false, 0]);
    expect([ch.get(4)!.encryption, ch.get(4)!.encryption_key]).toEqual([true, 1]);
    expect(c.check()).toEqual([]);
  });

  it("leaves everything alone on a refused edit and keeps odd slots through unrelated edits", () => {
    const c = cp(); const before = Array.from(page(c));
    for (const bad of [[{ name: "X", type: "aes256", key: "AB" }], [{ name: "X", type: "aes128" }], [{ name: "Net Alpha", type: "none", key: K128 }]]) {
      expect(() => c.applyEncryptionKeys({ keys: bad } as Doc)).toThrow(PlanError);
      expect(Array.from(page(c))).toEqual(before);
    }
    const p = c.img.page(EK_BLOCK); const o = EK_BASE + 4 * EK_SIZE, o4 = EK_BASE + 3 * EK_SIZE;
    const erased = new Uint8Array(EK_SIZE).fill(0xff); erased[0] = 0; p.put(o, erased);                       // an erased slot as real radios hold them
    const fifth = new Uint8Array(EK_SIZE); fifth[0] = 4; fifth.set(new TextEncoder().encode("Fifth"), 1); fifth[0x0b] = 1; fifth.set(unhex("D0D1D2D3D4D5D6"), 0x0c); p.put(o4, fifth);
    const snap = page(c); const doc = c.export(); ekeys(doc)[0].name = "Alpha"; c.apply(doc);
    expect(Array.from(page(c).slice(o4, o + EK_SIZE))).toEqual(Array.from(snap.slice(o4, o + EK_SIZE)));
  });

  it("reports a channel that uses a key slot that does not exist", () => {
    const c = cp(); const doc = c.export(); (doc.channels as Doc[])[2].encryption_key = 7; c.apply(doc);
    expect(c.check().some((p) => p.includes("encryption key 7 does not exist"))).toBe(true);
  });

  it("never shows a pending key in a comparison", () => {
    const left = cp().export(); const right = cp().export();
    ekeys(right)[1].key = "112233445566778899AABBCCDDEEFF00"; ekeys(right)[0].name = "Alpha";
    const sec = diffDocs(left, right).sections.find((x) => x.key === "encryption_keys")!;
    expect(sec.items.length).toBe(1);
    const shown = JSON.stringify(sec.items).toLowerCase();
    expect(shown).toContain("new key"); expect(shown).not.toContain("112233445566778899");
  });

  it("shows a moved key in a comparison", () => {
    const left = cp().export(); const right = cp().export();
    removeEncryptionKeys(right, [1]);
    const shown = JSON.stringify(diffDocs(left, right).sections.find((x) => x.key === "encryption_keys")!.items);
    expect(shown).toContain("moved from slot 2"); expect(shown).toContain("moved from slot 3");
  });
});
