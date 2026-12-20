/**
 * Password protection for backup files, the "dm32enc" container (port of dm32/vault.py; the golden vector pins
 * the exact bytes). The whole backup bundle is encrypted as one piece:
 *
 *   8 bytes "DM32ENC1" | 4 bytes PBKDF2 iterations (big-endian) | 16 bytes salt | 12 bytes nonce |
 *   AES-256-GCM ciphertext + 16-byte tag, with the 36 header bytes authenticated as associated data
 *
 * The key is PBKDF2-HMAC-SHA256 of the NFC-normalised UTF-8 password. A wrong password and a damaged file both
 * fail the tag check and cannot be told apart. Uses the browser's WebCrypto, so it is asynchronous.
 */
export class VaultError extends Error {}

const MAGIC = new TextEncoder().encode("DM32ENC1");
export const ITERATIONS = 600_000;
export const MIN_ITERATIONS = 1_000, MAX_ITERATIONS = 10_000_000;
export const MIN_PASSWORD = 8;
const HEADER = 8 + 4 + 16 + 12;

export function isEncrypted(data: Uint8Array): boolean {
  return data.length >= MAGIC.length && MAGIC.every((b, i) => data[i] === b);
}

const sub = () => {
  const s = globalThis.crypto?.subtle;
  if (!s) throw new VaultError("this browser cannot do encryption here (it needs a secure https page)");
  return s;
};
const buf = (u: Uint8Array): ArrayBuffer => u.slice().buffer as ArrayBuffer;

async function aesKey(password: string, salt: Uint8Array, iterations: number, usage: KeyUsage): Promise<CryptoKey> {
  const pw = new TextEncoder().encode(password.normalize("NFC"));
  if (!pw.length) throw new VaultError("wrong password, or the backup file is damaged");
  const base = await sub().importKey("raw", buf(pw), "PBKDF2", false, ["deriveBits"]);
  const bits = await sub().deriveBits({ name: "PBKDF2", hash: "SHA-256", salt: buf(salt), iterations }, base, 256);
  return sub().importKey("raw", bits, "AES-GCM", false, [usage]);
}

const be32 = (v: number) => new Uint8Array([v >>> 24, (v >>> 16) & 255, (v >>> 8) & 255, v & 255]);

/** Encrypt `data`. salt and nonce are random unless given (only tests give them). */
export async function encrypt(data: Uint8Array, password: string, iterations = ITERATIONS, salt?: Uint8Array, nonce?: Uint8Array): Promise<Uint8Array> {
  if ([...password].length < MIN_PASSWORD) throw new VaultError(`the password needs at least ${MIN_PASSWORD} characters`);
  if (!(iterations >= MIN_ITERATIONS && iterations <= MAX_ITERATIONS)) throw new VaultError("iteration count out of range");
  const s = salt ?? crypto.getRandomValues(new Uint8Array(16)), n = nonce ?? crypto.getRandomValues(new Uint8Array(12));
  const header = new Uint8Array(HEADER);
  header.set(MAGIC, 0); header.set(be32(iterations), 8); header.set(s, 12); header.set(n, 28);
  const ct = new Uint8Array(await sub().encrypt({ name: "AES-GCM", iv: buf(n), additionalData: buf(header), tagLength: 128 }, await aesKey(password, s, iterations, "encrypt"), buf(data)));
  const out = new Uint8Array(HEADER + ct.length);
  out.set(header, 0); out.set(ct, HEADER);
  return out;
}

export async function decrypt(blob: Uint8Array, password: string): Promise<Uint8Array> {
  if (!isEncrypted(blob)) throw new VaultError("this is not a password-protected backup");
  if (blob.length < HEADER + 16) throw new VaultError("the backup file is truncated");
  const iterations = new DataView(blob.buffer, blob.byteOffset, blob.byteLength).getUint32(8, false);
  if (iterations < MIN_ITERATIONS || iterations > MAX_ITERATIONS) throw new VaultError("the backup file is damaged (bad iteration count)");
  const key = await aesKey(password, blob.slice(12, 28), iterations, "decrypt");
  try {
    return new Uint8Array(await sub().decrypt({ name: "AES-GCM", iv: buf(blob.slice(28, 40)), additionalData: buf(blob.slice(0, HEADER)), tagLength: 128 }, key, buf(blob.slice(HEADER))));
  } catch {
    throw new VaultError("wrong password, or the backup file is damaged");
  }
}
