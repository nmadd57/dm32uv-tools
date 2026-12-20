import { readFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { Codeplug } from "../src/core/codeplug";
import { Image } from "../src/core/image";
import * as Scn from "../src/core/scenarios";
import { Doc, same } from "../src/core/util";

const dir = join(dirname(fileURLToPath(import.meta.url)), "..", "..", "vectors");
export const json = (name: string): Doc => JSON.parse(readFileSync(join(dir, name), "utf8"));
export const bytes = (name: string) => new Uint8Array(readFileSync(join(dir, name)));
export const b64 = (s: string) => new Uint8Array(Buffer.from(s, "base64"));

export function image(): Image { return new Image(bytes("synthetic.img"), json("manifest.json")); }
export const doc = (img = image()): Doc => new Codeplug(img).export();

/** Deep equality that treats 146 and 146.0 as equal; returns a list of differences. */
export function deepEq(a: unknown, b: unknown, path = "", out: string[] = []): string[] {
  if (out.length >= 10) return out;
  if (Array.isArray(a) && Array.isArray(b)) {
    if (a.length !== b.length) out.push(`${path}: size ${a.length} vs ${b.length}`);
    else a.forEach((x, i) => deepEq(x, b[i], `${path}[${i}]`, out));
  } else if (a && b && typeof a === "object" && typeof b === "object" && !Array.isArray(a) && !Array.isArray(b)) {
    const A = a as Doc, B = b as Doc;
    for (const k of new Set([...Object.keys(A), ...Object.keys(B)])) {
      if (!(k in A)) out.push(`${path}.${k} missing on left`);
      else if (!(k in B)) out.push(`${path}.${k} missing on right`);
      else deepEq(A[k], B[k], `${path}.${k}`, out);
    }
  } else if (!same(a, b)) out.push(`${path}: ${JSON.stringify(a)} vs ${JSON.stringify(b)}`);
  return out;
}

export const changedIds = (img: Image) => img.changedPages().map((c) => c.id);

export function applyScenario(steps: unknown[]): Image {
  const img = image();
  const cp = new Codeplug(img);
  const d = cp.export();
  Scn.run(d, steps);
  cp.apply(d);
  return img;
}
