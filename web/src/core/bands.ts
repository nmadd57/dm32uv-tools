import { Doc, PlanError } from "./util";

/**
 * Advisory check of channel TX frequencies against a band profile (port of dm32/bands.py). The profiles are the
 * vendor software's five model variants; every variant receives anywhere. The radio's own variant is not known
 * to the programming protocol, so the user picks one and the result is only a warning. Frequencies are compared
 * in whole hertz so every implementation agrees exactly.
 */
export interface Profile { id: string; label: string; ranges: [number, number][] }

export const PROFILES: Profile[] = [
  { id: "v1", label: "Variant 1: 144-148, 222-225, 420-450 MHz", ranges: [[144, 148], [222, 225], [420, 450]] },
  { id: "v2", label: "Variant 2: 144-148, 430-450 MHz", ranges: [[144, 148], [430, 450]] },
  { id: "v3", label: "Variant 3: 144-146, 430-440 MHz", ranges: [[144, 146], [430, 440]] },
  { id: "v4", label: "Variant 4: 144-148, 430-440 MHz", ranges: [[144, 148], [430, 440]] },
  { id: "v5", label: "Variant 5: 136-174, 400-470 MHz", ranges: [[136, 174], [400, 470]] },
];

export interface Outside { number: number; name: string; tx: number }

const hz = (mhz: number) => Math.floor(mhz * 1e6 + 0.5);
const profile = (id: string) => PROFILES.find((p) => p.id === id) ?? (() => { throw new PlanError(`unknown profile '${id}'`); })();

export function inside(txMhz: number, id: string): boolean {
  const h = hz(txMhz);
  return profile(id).ranges.some(([lo, hi]) => hz(lo) <= h && h <= hz(hi));
}

/** Channels whose TX frequency is outside the profile (receive-only channels are skipped), in channel order. */
export function check(doc: Doc, id: string): Outside[] {
  profile(id);
  return ((doc.channels ?? []) as Doc[])
    .filter((c) => c.tx !== null && c.tx !== undefined && !c.forbid_tx && !inside(c.tx as number, id))
    .map((c) => ({ number: c.number as number, name: c.name as string, tx: c.tx as number }));
}
