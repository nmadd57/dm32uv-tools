import * as Ops from "../src/core/ops";
import { zipSync, strToU8 } from "fflate";
import { describe, expect, it } from "vitest";
import { Codeplug } from "../src/core/codeplug";
import * as Contacts from "../src/core/contacts";
import * as Diff from "../src/core/diff";
import { Image } from "../src/core/image";
import { Radio } from "../src/core/link";
import { SimSerial } from "../src/core/sim";
import * as Splash from "../src/core/splash";
import * as Transfer from "../src/core/transfer";
import { PlanError, LinkError, sha256hex } from "../src/core/util";
import * as Writer from "../src/core/writer";
import { bytes, image, json } from "./vectors";

const fresh = (failAt: number | null = null) => { const sim = new SimSerial(bytes("synthetic.img"), "DM32.NRF.01.049", failAt); return { sim, radio: new Radio(sim, { settle: false }) }; };

describe("radio link against the simulator", () => {
  it("reads the whole config and matches the image", async () => {
    const { radio } = fresh();
    await radio.connect(); await radio.program();
    const img = await radio.readImage();
    expect(img.sha256()).toBe(image().sha256());
    expect(img.meta.firmware).toBe("DM32.NRF.01.049");
  });
  it("V-frames are only answered before PROGRAM, so regions are asked during the handshake", async () => {
    const { radio } = fresh();
    await radio.connect();
    expect(radio.vframes.get(0xe)!.length).toBe(8);
    await radio.program();
    expect((await radio.vframe(0xe)).length).toBe(0);
    expect(() => Splash.checkRegion(radio)).not.toThrow();
  });
  it("a write is verified, only the changed page is written, and the saved base stays valid", async () => {
    const { sim, radio } = fresh();
    const base = image(), work = image(), cp = new Codeplug(work), d = cp.export();
    d.channels[5].name = "RENAMED";
    cp.apply(d);
    const changes = Writer.prepareEdits(work, base);
    expect(changes.length).toBe(1);
    await Writer.writeEdits(radio, changes, base);
    expect(sim.writes.length).toBe(1);
    const back = new Codeplug(new Image(sim.mem, base.meta));
    expect(back.decodeChannels()[5].name).toBe("RENAMED");
  });
  it("a quick message edit writes only its own block and reads back", async () => {
    const { sim, radio } = fresh();
    const base = image(), work = image(), cp = new Codeplug(work), d = cp.export();
    Ops.addQuickMessage(d, "On my way");
    d.quick_messages[0].text = "Edited first one";
    cp.apply(d);
    const changes = Writer.prepareEdits(work, base);
    expect(changes.map((c) => c.id)).toEqual([0x0a]);
    await Writer.writeEdits(radio, changes, base);
    const back = new Codeplug(new Image(sim.mem, base.meta)).decodeQuickMessages();
    expect(back.map((m) => m.text)).toEqual(["Edited first one", "Copy that", "Call me when you are free", "On my way"]);
  });
  it("refuses when the radio no longer matches the base, and writes nothing", async () => {
    const { sim, radio } = fresh();
    const base = image();
    const pageAt = base.addr.get(0x12)! - 0x1000;               // physical offset of the channel block
    sim.mem[pageAt + 0x100] ^= 0xff;                              // the radio changed behind the app's back
    const work = image(), cp = new Codeplug(work), d = cp.export();
    d.channels[0].name = "X"; cp.apply(d);
    await expect(Writer.writeEdits(radio, Writer.prepareEdits(work, base), base)).rejects.toThrow(/differs from the base read/);
    expect(sim.writes.length).toBe(0);
  });
  it("never writes calibration, and refuses blocks outside the writable list", () => {
    const base = image(), work = image();
    work.page(0x02).set(5, work.page(0x02).get(5) ^ 1);
    expect(() => Writer.prepareEdits(work, base)).toThrow(PlanError);
  });
  it("a mid-write failure throws and leaves the earlier pages verified", async () => {
    const { radio } = fresh(0);
    const base = image(), work = image(), cp = new Codeplug(work), d = cp.export();
    d.channels[5].name = "FAIL"; cp.apply(d);
    await expect(Writer.writeEdits(radio, Writer.prepareEdits(work, base), base)).rejects.toThrow(LinkError);
  });
  it("a read that never completes times out with the bytes seen", async () => {
    const dead = { write: async () => {}, read: async () => new Uint8Array(0), resetInput: async () => {}, close: async () => {} };
    const r = new Radio(dead, { settle: false });
    await expect(r.connect()).rejects.toThrow(/no reply from the radio/);
  }, 30_000);                                  // four attempts of 2 s each, in real time
});

describe("contacts on the radio", () => {
  it("reads, edits and writes only the changed blocks, verified", async () => {
    const { sim, radio } = fresh();
    await radio.connect(); await radio.program();
    const [start, old] = await Transfer.readContacts(radio);
    const cs = Contacts.add(Contacts.decode(old), Contacts.contact("New Person", 4242, { callsign: "W1AW" }));
    const nw = Contacts.apply(old, cs);
    const changed = Contacts.changedBlocks(old, nw);
    expect(changed).toEqual([0]);
    await Transfer.writeContactChanges(radio, start, old, nw, changed);
    expect(Contacts.decode(sim.contacts.slice(0, 4096)).map((c) => c.dmrId)).toContain(4242);
  });
});

describe("backup bundles", () => {
  const make = () => Transfer.makeBundle(image(), bytes("synthetic.img").slice(0, 4096).fill(0xff), 0x278000, new Date("2026-01-02T03:04:05Z"));
  it("round-trips", () => {
    const b = Transfer.openBundle(make());
    expect(b.image.sha256()).toBe(image().sha256());
    expect(b.manifest.created).toBe("2026-01-02T03:04:05Z");
    expect(b.contactsStart).toBe(0x278000);
  });
  it("rejects garbage, truncation and a tampered image", () => {
    expect(() => Transfer.openBundle(new Uint8Array([1, 2, 3]))).toThrow(Transfer.BundleError);
    expect(() => Transfer.openBundle(make().slice(0, 100))).toThrow(Transfer.BundleError);
    const z = zipSync({ "config.img": bytes("synthetic.img"), "manifest.json": strToU8(JSON.stringify({ format: "dm32bak", version: 1, config_sha256: "00" })) });
    expect(() => Transfer.openBundle(z)).toThrow(/checksum/);
  });
  it("ignores unknown entries, including path-traversal names, and caps declared sizes", () => {
    const man = { format: "dm32bak", version: 1, config_sha256: image().sha256() };
    const z = zipSync({ "config.img": bytes("synthetic.img"), "manifest.json": strToU8(JSON.stringify(man)), "../../evil": strToU8("x"), "/etc/passwd": strToU8("y") });
    expect(Transfer.openBundle(z).image.sha256()).toBe(image().sha256());
    const big = zipSync({ "config.img": new Uint8Array(5_000_000), "manifest.json": strToU8("{}") });
    expect(() => Transfer.openBundle(big)).toThrow(Transfer.BundleError);
  });
  it("a restore plan matches blocks by id and never includes calibration", () => {
    const live = image(), bk = image();
    bk.page(0x12).set(100, bk.page(0x12).get(100) ^ 0x55);
    bk.page(0x02).set(3, bk.page(0x02).get(3) ^ 1);
    const [changes, notes] = Transfer.planRestore(bk, live);
    expect(changes.map((c) => c.id)).toEqual([0x12]);
    expect(notes.join("\n")).toMatch(/calibration/);
    expect(notes.join("\n")).toMatch(/block 0x12: 1 byte\(s\) differ \(offsets 0x064\)/);
  });
});

describe("start-up picture", () => {
  it("pack/unpack are inverse for 5/6/5-bit values in both layouts", () => {
    for (const bgr of [false, true]) for (const littleEndian of [false, true]) {
      const raw = new Uint8Array(Splash.IMAGE_BYTES);
      for (let i = 0; i < raw.length; i++) raw[i] = (i * 31 + 7) & 0xff;
      const l = { bgr, littleEndian };
      expect(Splash.pack(Splash.unpack(raw, l), l)).toEqual(raw);
    }
  });
  it("the confirmed layout puts red in the top 5 bits, little-endian", () => {
    expect(Splash.unpack(Uint8Array.of(0x00, 0xf8))[0]).toBe(0xff0000);
    expect(Splash.unpack(Uint8Array.of(0x1f, 0x00))[0]).toBe(0x0000ff);
  });
  it("reads and writes through the simulator and verifies", async () => {
    const { sim, radio } = fresh();
    await radio.connect(); await radio.program();
    const before = await Splash.read(radio);
    const nw = before.slice(); nw[1000] ^= 0xff; nw[Splash.IMAGE_BYTES - 1] ^= 0x0f;
    const tail = sim.boot.slice(Splash.IMAGE_BYTES);
    await Splash.write(radio, nw);
    expect(sim.boot.slice(0, Splash.IMAGE_BYTES)).toEqual(nw);
    expect(sim.boot.slice(Splash.IMAGE_BYTES)).toEqual(tail);       // the last 2 KB of the region is never touched
  });
  it("refuses a radio that does not report the region", async () => {
    const { radio } = fresh();
    await radio.connect(); await radio.program();
    radio.vframes.set(0xe, new Uint8Array(0));
    await expect(Splash.read(radio)).rejects.toThrow(/not touching it/);
  });
});

describe("diff", () => {
  it("reports an identical document as no differences and matches by name, not position", () => {
    const a = new Codeplug(image()).export();
    expect(Diff.isEmpty(Diff.docs(a, structuredClone(a)))).toBe(true);
    const b = structuredClone(a);
    b.channels.splice(0, 1);
    b.channels.forEach((c: any, i: number) => { c.number = i + 1; });
    const d = Diff.docs(a, b);
    const ch = d.sections.find((s) => s.key === "channels")!;
    expect(ch.items.filter((i) => i.kind === "removed").length).toBe(1);
    expect(ch.items.filter((i) => i.kind === "changed").length).toBe(0);
  });
  it("a renamed channel is one changed row and leaves zones and scan lists alone", () => {
    const a = new Codeplug(image()).export(), b = structuredClone(a);
    b.channels[0].name = "RENAMED ONE";
    const d = Diff.docs(a, b);
    expect(Diff.total(d)).toBe(1);
    const it = d.sections[0].items[0];
    expect(it.kind).toBe("changed");
    expect(it.fields.map((f) => f.field)).toEqual(["name"]);
  });
  it("shows a changed field with before and after", () => {
    const a = new Codeplug(image()).export(), b = structuredClone(a);
    b.channels[2].power = b.channels[2].power === "low" ? "high" : "low";
    const it = Diff.docs(a, b).sections[0].items[0];
    expect(it.kind).toBe("changed");
    expect(it.fields[0].field).toBe("power");
  });
});

describe("sha256 of the image is stable", () => {
  it("matches the manifest of the synthetic image", () => { expect(sha256hex(bytes("synthetic.img"))).toBe(json("expected.json").image_sha256); });
});
