import { describe, expect, it } from "vitest";
import * as V from "../src/core/vault";
import { json } from "./vectors";

const v = json("vault.json");
const hex = (s: string) => new Uint8Array(s.match(/../g)!.map((h) => parseInt(h, 16)));
const toHex = (b: Uint8Array) => [...b].map((x) => x.toString(16).padStart(2, "0")).join("");
const plain = hex(v.plain_hex), enc = hex(v.encrypted_hex);

describe("password-protected backups", () => {
  it("decrypts the bytes Python produced", async () => {
    expect(toHex(await V.decrypt(enc, v.password))).toBe(v.plain_hex);
  });
  it("produces exactly the bytes Python produces for the same salt and nonce", async () => {
    const got = await V.encrypt(plain, v.password, v.iterations, hex(v.salt_hex), hex(v.nonce_hex));
    expect(toHex(got)).toBe(v.encrypted_hex);
  });
  it("a decomposed (NFD) password opens the same file", async () => {
    expect(v.decomposed_password).not.toBe(v.password);
    expect(toHex(await V.decrypt(enc, v.decomposed_password))).toBe(v.plain_hex);
  });
  it("refuses a wrong password, any flipped byte, truncation and plain files", async () => {
    await expect(V.decrypt(enc, v.password + "x")).rejects.toThrow(/wrong password/);
    await expect(V.decrypt(enc, "")).rejects.toThrow(/wrong password/);
    for (const i of [0, 9, 14, 30, 45, enc.length - 1]) { const t = enc.slice(); t[i] ^= 1; await expect(V.decrypt(t, v.password), `byte ${i}`).rejects.toThrow(V.VaultError); }
    for (const cut of [0, 7, 8, 39, 40, 55]) await expect(V.decrypt(enc.slice(0, cut), v.password), `cut ${cut}`).rejects.toThrow(V.VaultError);
    await expect(V.decrypt(new TextEncoder().encode("PK\x03\x04 plain zip"), v.password)).rejects.toThrow(/not a password-protected/);
  });
  it("refuses hostile iteration counts before doing any work", async () => {
    for (const bad of [0, 999, 10_000_001, 4_294_967_295]) {
      const t = enc.slice(); new DataView(t.buffer).setUint32(8, bad, false);
      await expect(V.decrypt(t, v.password), String(bad)).rejects.toThrow(/iteration/);
    }
  });
  it("refuses short passwords and uses the documented default cost", async () => {
    for (const bad of ["", "short", "1234567"]) await expect(V.encrypt(plain, bad, 1000)).rejects.toThrow(/at least 8/);
    expect(V.ITERATIONS).toBe(600_000);
    const blob = await V.encrypt(new Uint8Array([1, 2, 3]), "correct horse battery");
    expect(new DataView(blob.buffer).getUint32(8, false)).toBe(600_000);
    expect([...(await V.decrypt(blob, "correct horse battery"))]).toEqual([1, 2, 3]);
  });
});
