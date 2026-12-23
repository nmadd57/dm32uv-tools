import * as CsvLists from "./csvlists";
import * as Ops from "./ops";
import { Doc, arr, asInt, obj } from "./util";

/** Language-neutral edit scenarios (vectors/scenarios.json), identical to dm32/scenarios.py. */
function walk(doc: unknown, path: unknown[]): unknown {
  let cur = doc;
  for (const p of path) cur = typeof p === "string" ? obj(cur)[p] : arr(cur)[asInt(p)!];
  return cur;
}
const ints = (v: unknown) => arr(v).map((x) => asInt(x)!);

export function run(doc: Doc, steps: unknown[]) {
  for (const x of steps) {
    const st = obj(x);
    if ("set" in st) {
      const path = arr(st.set);
      const target = walk(doc, path.slice(0, -1));
      const last = path[path.length - 1];
      if (typeof last === "string") obj(target)[last] = st.value; else arr(target)[asInt(last)!] = st.value;
    } else if ("update" in st) {
      const t = obj(walk(doc, arr(st.update)));
      if (st.values) Object.assign(t, st.values);
      if (st.remove) for (const k of arr(st.remove)) delete t[k as string];
    } else if (st.op === "__pop_first_channel") arr(doc.channels).shift();
    else if ("op" in st) dispatch(doc, st.op as string, (st.args ?? {}) as Doc);
    else throw new Error(`bad step ${JSON.stringify(st)}`);
  }
}

function dispatch(doc: Doc, op: string, a: Doc) {
  const rest = (...known: string[]) => Object.fromEntries(Object.entries(a).filter(([k]) => !known.includes(k)));
  switch (op) {
    case "add_channel": Ops.addChannel(doc, a.name, a.rx, a.tx ?? null, rest("name", "rx", "tx")); break;
    case "add_dmr_channel":
      Ops.addDmrChannel(doc, a.name, a.rx, a.tx ?? null, {
        colorCode: asInt(a.color_code) ?? 1, timeslot: a.timeslot ?? "TS1", tgName: a.tg_name ?? null, tgId: asInt(a.tg_id),
        tgType: a.tg_type ?? "group", tg: a.tg, rxGroup: a.rx_group,
        fields: rest("name", "rx", "tx", "color_code", "timeslot", "tg_name", "tg_id", "tg_type", "tg", "rx_group"),
      });
      break;
    case "remove_channels": Ops.removeChannels(doc, ints(a.numbers)); break;
    case "remove_emergency_systems": Ops.removeEmergencySystems(doc, ints(a.numbers)); break;
    case "add_encryption_key": Ops.addEncryptionKey(doc, a.name as string, a.type_ as string, (a.key as string | undefined) ?? null); break;
    case "set_encryption_key": Ops.setEncryptionKey(doc, a.number as number, a.key as string); break;
    case "remove_encryption_keys": Ops.removeEncryptionKeys(doc, ints(a.numbers)); break;
    case "find_or_add_talk_group": Ops.findOrAddTalkGroup(doc, a.name, asInt(a.dmr_id)!, a.call_type ?? "group"); break;
    case "remove_talk_group": Ops.removeTalkGroup(doc, a.ref, a.reassign ?? null); break;
    case "import_channels_csv": CsvLists.channelsFromCsv(doc, a.text, !!a.replace); break;
    case "import_zones_csv": CsvLists.zonesFromCsv(doc, a.text, !!a.replace); break;
    case "block_transmit": Ops.blockTransmit(doc, a.numbers ?? null); break;
    case "allow_transmit": Ops.allowTransmit(doc, a.numbers ?? null); break;
    case "add_quick_message": Ops.addQuickMessage(doc, a.text); break;
    case "remove_quick_message": Ops.removeQuickMessage(doc, a.slot); break;
    case "add_zone": Ops.addZone(doc, a.name, ints(a.channels ?? [])); break;
    case "zone_add_channels": Ops.zoneAddChannels(doc, a.ref, ints(a.channels)); break;
    case "remove_zone": Ops.removeZone(doc, a.ref); break;
    case "add_roaming_channel": Ops.addRoamingChannel(doc, a.name, a.rx, a.tx ?? null, a.color_code ?? 0, a.slot ?? 1); break;
    case "remove_roaming_channels": Ops.removeRoamingChannels(doc, arr(a.numbers)); break;
    case "add_roaming_zone": Ops.addRoamingZone(doc, a.name, arr(a.channels ?? [])); break;
    case "remove_roaming_zones": Ops.removeRoamingZones(doc, arr(a.numbers)); break;
    case "add_scan_list": Ops.addScanList(doc, a.name, ints(a.channels ?? [])); break;
    default: throw new Error(`unknown op ${op}`);
  }
}
