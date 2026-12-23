"""dm32 - command-line programming tool for the Baofeng DM-32UV.

  dm32 info                         live radio identity (read-only)
  dm32 read -o radio.img            read the config region from the radio (read-only)
  dm32 export radio.img -o cp.yaml  decode an image to an editable YAML codeplug
  dm32 channels radio.img           table of channels
  dm32 apply radio.img cp.yaml -o new.img   patch an image from edited YAML (offline)
  dm32 diff radio.img new.img       what changed, field by field
  dm32 check new.img                cross-reference problems
  dm32 write new.img --base radio.img [--yes]   write only the changed pages (dry run unless --yes)

Use --port sim:<image> to run any live command against a simulated radio.
"""
import argparse, json, os, sys, time
import yaml

from . import __version__
from .codeplug import Codeplug, PlanError, SPEC_NOTES
from .codec import CodecError
from .image import Image, ImageError, SENTINEL
from .link import Radio, LinkError
from . import bands, codeplug, contacts, csvlists, ops, share, transfer, vault
from .transfer import write_pages

# Logical block ids this tool is allowed to write. Calibration (0x02) and anything
# not understood are never written.
WRITABLE = (set(range(0x12, 0x45)) | {0x03, 0x04, 0x06, 0x0A, 0x0F, 0x10, 0x11} | set(range(0x5C, 0x65)) | {0x65, 0x66, 0x67})
PROTECTED = {0x02}


def err(*a):
    print(*a, file=sys.stderr, flush=True)


def open_radio(port):
    if port.startswith("sim:"):
        from .sim import SimSerial
        img = Image.load(port[4:])
        r = Radio(serial_obj=SimSerial(img.raw), settle=False)
        r.sim = r.s
        return r
    return Radio(port)


def cmd_info(a):
    r = open_radio(a.port)
    try:
        model = r.connect()
        print(f"model:    {model}\nfirmware: {r.firmware}\nbuilt:    {r.vframes[3].decode()}\n"
              f"codeplug: {r.vframes[0xB].decode()}")
    finally:
        r.close()


def cmd_read(a):
    r = open_radio(a.port)
    try:
        r.connect(); r.program()
        t = time.time()
        img = r.read_image(progress=lambda i, n: err(f"  reading {i}/{n} pages"))
    finally:
        r.close()
    img.save(a.out)
    with open(os.path.join(os.path.dirname(a.out) or ".", "manifest.json"), "w") as f:
        json.dump(img.meta, f, indent=1)
    err(f"saved {a.out} ({img.sha256()[:12]}…) in {time.time() - t:.0f}s")


def load(path):
    try:
        return Image.load(path)
    except (OSError, ImageError) as e:
        sys.exit(f"{path}: {e}")


def cmd_export(a):
    doc = Codeplug(load(a.image)).export()
    text = "# DM-32UV codeplug. Edit, then: dm32 apply <image> <this file> -o new.img\n" \
           "# Notes: channels/zones are numbered by list position (keep 'number' == position).\n" \
           "# scan_lists are read-only in this version.\n" + \
           yaml.safe_dump(doc, sort_keys=False, width=100, allow_unicode=False)
    if a.out:
        open(a.out, "w").write(text)
        err(f"wrote {a.out}")
    else:
        sys.stdout.write(text)


def cmd_channels(a):
    cp = Codeplug(load(a.image))
    names = cp._names()
    print(f"{'#':>4} {'name':<16} {'mode':<13} {'rx':>10} {'tx':>10}  {'rx tone':<7} {'tx tone':<7} extra")
    for c in cp.decode_channels(names):
        tx = "--" if c["tx"] is None else (c["tx"] if isinstance(c["tx"], str) else f"{c['tx']:.5f}")
        rx = c["rx"] if isinstance(c["rx"], str) else f"{c['rx']:.5f}"
        extra = ""
        if c["mode"].endswith("digital"):
            extra = f"CC{c['color_code']} {c['timeslot']} tg={c.get('tx_contact')} rxg={c['rx_group']}"
        print(f"{c['number']:>4} {c['name']:<16} {c['mode']:<13} {rx:>10} {tx:>10}  "
              f"{str(c['rx_tone'] or ''):<7} {str(c['tx_tone'] or ''):<7} {extra}")


def load_yaml(path):
    try:
        doc = yaml.safe_load(open(path))
    except (OSError, yaml.YAMLError) as e:
        sys.exit(f"{path}: {e}")
    if not isinstance(doc, dict):
        sys.exit(f"{path}: expected a mapping at top level")
    return doc


def cmd_apply(a):
    img = load(a.image)
    doc = load_yaml(a.yaml)
    sha = (doc.get("radio") or {}).get("image_sha256")
    if sha and sha != img.sha256() and not a.force:
        sys.exit("this YAML was exported from a different image "
                 f"({sha[:12]}… vs {img.sha256()[:12]}…). Re-export, or use --force.")
    try:
        Codeplug(img).apply(doc)
    except (PlanError, CodecError) as e:
        sys.exit(f"error: {e}")
    base = load(a.image)
    changes = img.diff(base)
    if not changes:
        err("no changes")
    else:
        err("changed pages: " + ", ".join(f"0x{p:02X}" + ("(new)" if ad == SENTINEL else "") for p, ad, _ in changes))
    if a.out:
        img.save(a.out)
        err(f"wrote {a.out}")
    if changes and not a.out:
        err("(dry run: pass -o to save)")


def _flat(doc):
    out = {f"settings.{k}": v for k, v in doc.get("settings", {}).items()}
    for sec in ("radio_ids", "talk_groups", "rx_groups", "scan_lists"):
        for r in doc.get(sec, []):
            for k, v in r.items():
                out[f"{sec}[{r.get('index')}].{k}"] = v
    for sec in ("zones", "channels"):
        for r in doc.get(sec, []):
            for k, v in r.items():
                out[f"{sec}[{r.get('number')}].{k}"] = v
    return out


def cmd_diff(a):
    A, B = _flat(Codeplug(load(a.a)).export()), _flat(Codeplug(load(a.b)).export())
    n = 0
    for k in sorted(set(A) | set(B), key=lambda s: (s.split("[")[0].split(".")[0], int((s.split("[")[1].split("]")[0] or 0) if "[" in s else 0), s)):
        if A.get(k, "<absent>") != B.get(k, "<absent>"):
            print(f"{k}: {A.get(k, '<absent>')!r} -> {B.get(k, '<absent>')!r}")
            n += 1
    ia, ib = load(a.a), load(a.b)
    pages = ib.diff(ia)
    print(f"-- {n} field change(s); pages that differ: " +
          (", ".join(f"0x{p:02X}" for p, _, _ in pages) or "none"), file=sys.stderr)


def _qt_edit(a, fn):
    """Edit the quick text messages of an image (they are not part of the shared export document)."""
    img = load(a.image)
    cp = Codeplug(img)
    msgs = cp.decode_quick_messages()
    try:
        fn(msgs)
        cp.apply_quick_messages(msgs)
    except (PlanError, CodecError) as e:
        sys.exit(f"error: {e}")
    err("changed pages: " + (", ".join(f"0x{p:02X}" for p, _, _ in img.diff(load(a.image))) or "none"))
    if a.out:
        img.save(a.out)
        err(f"wrote {a.out}")
    else:
        err("(dry run: pass -o to save)")


def cmd_qt_ls(a):
    msgs = Codeplug(load(a.image)).decode_quick_messages()
    for m in msgs:
        print(f"{m['index']:2d}  {m['text']}")
    err(f"{len(msgs)} of 20 quick text message(s)")


def cmd_qt_add(a):
    def go(msgs):
        if len(msgs) >= 20:
            raise PlanError("all 20 quick message slots are used")
        msgs.append({"index": len(msgs) + 1, "text": a.text})
    _qt_edit(a, go)


def cmd_qt_set(a):
    def go(msgs):
        for m in msgs:
            if m["index"] == a.slot:
                m["text"] = a.text
                return
        raise PlanError(f"no quick message in slot {a.slot}")
    _qt_edit(a, go)


def cmd_qt_rm(a):
    def go(msgs):
        keep = [m for m in msgs if m["index"] != a.slot]
        if len(keep) == len(msgs):
            raise PlanError(f"no quick message in slot {a.slot}")
        msgs[:] = [{"index": i + 1, "text": m["text"]} for i, m in enumerate(keep)]   # later slots move up
    _qt_edit(a, go)


def _vfo_fmt(w, d):
    return (f"VFO {w.upper()}  {d['mode']:<14} rx {d['rx']}  tx {d['tx']}  power {d['power']}  bw {d['bandwidth']}  "
            f"rx_tone {d['rx_tone']}  tx_tone {d['tx_tone']}")


def cmd_vfo_show(a):
    for w, d in Codeplug(load(a.image)).decode_vfo().items():
        print(_vfo_fmt(w, d))


def _aprs_show(x):
    print(f"send interval: {str(x['send_interval']) + ' s' if x['send_interval'] else 'off'}   fixed beacon: {'on' if x['fixed_beacon'] else 'off'}")
    print(f"position: {x['latitude'] or '-'} {x['latitude_dir'] or '?'}, {x['longitude'] or '-'} {x['longitude_dir'] or '?'}")
    print(f"digital: repeater delay {str(x['repeater_delay']) + ' ms' if x['repeater_delay'] else 'off'}   call type {x['call_type']}   upload ID {x['upload_id']}")
    print("report channels: " + ", ".join(str(n) if n else "current" for n in x["report_channels"]))


def _dtmf_show(x):
    num = lambda k, unit: f"{x[k]} {unit}" if not isinstance(x[k], str) else x[k]
    print(f"side tone: {'on' if x['side_tone'] else 'off'}   pre-carrier {num('pre_carrier', 'ms')}   first digit {num('first_digit', 'ms')}   "
          f"duration {num('send_duration', 'ms')}   interval {num('send_interval', 'ms')}   auto reset {num('auto_reset', 's')}")
    print(f"self ID: {x['self_id'] or '-'}   PTT ID up: {x['ptt_id_up'] or '-'}   down: {x['ptt_id_down'] or '-'}   stun: {x['stun_code'] or '-'}   kill: {x['kill_code'] or '-'}")
    print(f"group code: {x['group_code']}   interval sign: {x['interval_sign']}   auto answer: {x['auto_answer']}   PTT ID pause: {x['ptt_id_pause']}   dial minimum: {num('dial_min_duration', 'ms')}")
    for i, e in enumerate(x["encode"], 1):
        if e:
            print(f"  encode {i:2d}: {e}")


def cmd_dtmf_show(a):
    x = Codeplug(load(a.image)).decode_dtmf()
    if not x:
        sys.exit("error: this image has no DTMF block (0x06)")
    _dtmf_show(x)


def cmd_dtmf_set(a):
    """DTMF settings and encode entries; codes use the characters 0-9, A-D, * and #."""
    def go(d):
        x = ops._dtmf(d)
        pairs = [("side_tone", None if a.side_tone is None else a.side_tone == "on"), ("pre_carrier", a.pre_carrier), ("first_digit", a.first_digit),
                 ("send_duration", a.send_duration), ("send_interval", a.send_interval), ("auto_reset", a.auto_reset), ("self_id", a.self_id),
                 ("ptt_id_up", a.ptt_up), ("ptt_id_down", a.ptt_down), ("stun_code", a.stun), ("kill_code", a.kill), ("group_code", a.group),
                 ("interval_sign", a.sign), ("auto_answer", a.answer), ("ptt_id_pause", a.pause), ("dial_min_duration", a.dial_min)]
        if all(v is None for _, v in pairs) and not a.code:
            sys.exit("error: nothing to change (see dm32 dtmf set --help)")
        for k, v in pairs:
            if v is not None:
                x[k] = v
        for item in a.code or []:
            n, _, digits = item.partition("=")
            if not (n.isdigit() and 1 <= int(n) <= 16 and "=" in item):
                sys.exit(f"error: --code takes N=DIGITS with N 1..16 (leave DIGITS empty to clear), not {item!r}")
            x["encode"][int(n) - 1] = digits
        return x
    _dtmf_show(edit(a, go))


def _tt_show(x):
    num = lambda k, unit: f"{x[k]} {unit}" if not isinstance(x[k], str) else x[k]
    print(f"pre-carrier {num('pre_carrier', 'ms')}   first tone {num('first_tone', 'ms')}   second tone {num('second_tone', 'ms')}   long tone {num('long_tone', 'ms')}   "
          f"interval {num('interval', 'ms')}   polite wait {num('polite_wait', 'ms')}")
    print("tones: " + "   ".join(f"{k[-1].upper()} {x[k]} Hz" for k in ("freq_a", "freq_b", "freq_c", "freq_d")) +
          f"   idle ack {'on' if x['idle_ack'] else 'off'}   side tone {'on' if x['side_tone'] else 'off'}   auto reset {num('auto_reset', 's')}")
    for i, r in enumerate(x["decode"], 1):
        print(f"  decode {i}: {r['format']:7s} {r['call_type']:17s} reply {r['reply']}")
    for i, e in enumerate(x["encode"], 1):
        print(f"  encode {i:2d}: {e['name']:16s} {e['type']:6s} {e['first']} Hz" + (f" + {e['second']} Hz" if e["type"] == "dual" else ""))


def cmd_tt_show(a):
    x = Codeplug(load(a.image)).decode_two_tone()
    if not x:
        sys.exit("error: this image has no Two Tone block (0x03)")
    _tt_show(x)


def cmd_tt_set(a):
    """Two Tone timing, tone frequencies, decode table rows and encode entries."""
    def go(d):
        x = ops._two_tone(d)
        pairs = [("pre_carrier", a.pre_carrier), ("first_tone", a.first_tone), ("second_tone", a.second_tone), ("long_tone", a.long_tone),
                 ("interval", a.interval), ("polite_wait", a.polite_wait), ("freq_a", a.freq_a), ("freq_b", a.freq_b), ("freq_c", a.freq_c),
                 ("freq_d", a.freq_d), ("auto_reset", a.auto_reset), ("idle_ack", None if a.idle_ack is None else a.idle_ack == "on"),
                 ("side_tone", None if a.side_tone is None else a.side_tone == "on")]
        if all(v is None for _, v in pairs) and not (a.decode or a.encode or a.encode_rm):
            sys.exit("error: nothing to change (see dm32 two-tone set --help)")
        for k, v in pairs:
            if v is not None:
                x[k] = v
        for item in a.decode or []:
            n, _, rest = item.partition("=")
            parts = rest.split(",")
            if not (n.isdigit() and 1 <= int(n) <= 4 and "=" in item and len(parts) == 3):
                sys.exit(f"error: --decode takes N=FORMAT,CALLTYPE,REPLY with N 1..4, not {item!r}")
            x["decode"][int(n) - 1] = {"format": parts[0], "call_type": parts[1], "reply": parts[2]}
        for item in a.encode or []:
            n, _, rest = item.partition("=")
            parts = rest.split(",")
            try:
                if not (n.isdigit() and 1 <= int(n) <= len(x["encode"]) + 1 and "=" in item and len(parts) == 4):
                    raise ValueError
                e = {"name": parts[0], "type": parts[1], "first": float(parts[2]), "second": float(parts[3])}
            except ValueError:
                sys.exit(f"error: --encode takes N=NAME,TYPE,FIRST,SECOND with N 1..{len(x['encode']) + 1} (the next free entry adds one), not {item!r}")
            if int(n) == len(x["encode"]) + 1:
                x["encode"].append(e)
            else:
                x["encode"][int(n) - 1] = e
        for n in sorted(set(a.encode_rm or []), reverse=True):
            if not 1 <= n <= len(x["encode"]):
                sys.exit(f"error: --encode-rm {n}: there are {len(x['encode'])} entries")
            del x["encode"][n - 1]
        return x
    _tt_show(edit(a, go))


def _ft_show(x):
    num = lambda k, unit: f"{x[k]} {unit}" if not isinstance(x[k], str) else x[k]
    print(f"self id {x['self_id'] or '-'}   decode {x['decode_standard']}, response {x['decode_response']}")
    print(f"pre-carrier {num('pre_carrier', 'ms')}   auto reset {num('auto_reset', 's')}   delay after send {num('delay_after_send', 'ms')}   "
          f"PTT ID pause {num('ptt_id_pause', 's')}")
    for i, m in enumerate(x["messages"], 1):
        print(f"  message {i}: {m['function']:16s} {m['response']:20s} {m['code'] or '-'}")
    for k in ("bot", "eot"):
        e = x[k]
        print(f"  PTT ID {k.upper()}: {e['id'] or '-':16s} {e['standard']} {e['tone_long']} ms")
    for i, c in enumerate(x["special_calls"], 1):
        if c["call_type"] != "off":
            print(f"  special {i:2d}: {c['name'] or '-':16s} {c['call_type']:5s} other {c['other_side_code'] or '-'}  delimiter {c['delimiter']}  "
                  f"{c['standard']} {c['tone_long']} ms  data {c['data_code'] or '-'}")


def cmd_ft_show(a):
    x = Codeplug(load(a.image)).decode_five_tone()
    if not x:
        sys.exit("error: this image has no Five Tone block (0x03)")
    _ft_show(x)


def cmd_ft_set(a):
    """Five Tone settings, message codes, PTT ID start/end and special calls."""
    def go(d):
        x = ops._five_tone(d)
        pairs = [("self_id", a.self_id), ("decode_standard", a.decode_standard), ("decode_response", a.decode_response),
                 ("pre_carrier", a.pre_carrier), ("auto_reset", a.auto_reset), ("delay_after_send", a.delay_after_send), ("ptt_id_pause", a.ptt_id_pause)]
        if all(v is None for _, v in pairs) and not (a.message or a.bot or a.eot or a.special):
            sys.exit("error: nothing to change (see dm32 five-tone set --help)")
        for k, v in pairs:
            if v is not None:
                x[k] = v
        for item in a.message or []:
            n, _, rest = item.partition("=")
            parts = rest.split(",")
            if not (n.isdigit() and 1 <= int(n) <= 8 and "=" in item and len(parts) == 3):
                sys.exit(f"error: --message takes N=FUNCTION,RESPONSE,CODE with N 1..8, not {item!r}")
            x["messages"][int(n) - 1] = {"function": parts[0], "response": parts[1], "code": parts[2]}
        for key, item in (("bot", a.bot), ("eot", a.eot)):
            if item:
                parts = item.split(",")
                if len(parts) != 3 or not parts[2].isdigit():
                    sys.exit(f"error: --{key} takes ID,STANDARD,TONE_MS, not {item!r}")
                x[key] = {"id": parts[0], "standard": parts[1], "tone_long": int(parts[2])}
        for item in a.special or []:
            n, _, rest = item.partition("=")
            parts = rest.split(",")
            if not (n.isdigit() and 1 <= int(n) <= 32 and "=" in item and len(parts) == 7 and parts[4].isdigit()):
                sys.exit(f"error: --special takes N=TYPE,OTHER,DELIMITER,STANDARD,TONE_MS,DATA,NAME with N 1..32, not {item!r}")
            x["special_calls"][int(n) - 1] = {"call_type": parts[0], "other_side_code": parts[1], "delimiter": parts[2], "standard": parts[3],
                                              "tone_long": int(parts[4]), "data_code": parts[5], "name": parts[6]}
        return x
    _ft_show(edit(a, go))


def _md_show(x):
    num = lambda k, unit: f"{x[k]} {unit}" if not isinstance(x[k], str) else x[k]
    flag = lambda k: "on" if x[k] else "off"
    print(f"personal id {x['personal_id']}   group id {x['group_id']}   PTT beep tone {flag('ptt_beep_tone')}   PTT ID decode {flag('ptt_id_decode')}")
    print(f"pre-carrier {num('pre_carrier', 'ms')}   bit sync length {x['bit_sync_length']}   auto reset {num('auto_reset', 's')}   "
          f"PTT ID pause {num('ptt_id_pause', 's')}")
    for i, c in enumerate(x["contacts"], 1):
        print(f"  contact {i:2d}: {c['name'] or '-':16s} {c['type']:8s} {c['id']}")


def cmd_md_show(a):
    x = Codeplug(load(a.image)).decode_mdc1200()
    if not x:
        sys.exit("error: this image has no MDC1200 block (0x06)")
    _md_show(x)


def cmd_md_set(a):
    """MDC1200 IDs, timing and contact table."""
    def go(d):
        x = ops._mdc1200(d)
        onoff = lambda v: None if v is None else v == "on"
        pairs = [("personal_id", a.personal_id), ("group_id", a.group_id), ("ptt_beep_tone", onoff(a.beep)), ("ptt_id_decode", onoff(a.id_decode)),
                 ("pre_carrier", a.pre_carrier), ("bit_sync_length", a.bit_sync), ("auto_reset", a.auto_reset), ("ptt_id_pause", a.ptt_id_pause)]
        if all(v is None for _, v in pairs) and not (a.contact or a.contact_rm):
            sys.exit("error: nothing to change (see dm32 mdc1200 set --help)")
        for k, v in pairs:
            if v is not None:
                x[k] = v
        for item in a.contact or []:
            n, _, rest = item.partition("=")
            parts = rest.split(",")
            if not (n.isdigit() and "=" in item and len(parts) == 3 and 1 <= int(n) <= len(x["contacts"]) + 1):
                sys.exit(f"error: --contact takes N=NAME,TYPE,ID with N 1..{len(x['contacts']) + 1}, not {item!r}")
            e = {"name": parts[0], "type": parts[1], "id": parts[2]}
            if int(n) == len(x["contacts"]) + 1:
                x["contacts"].append(e)
            else:
                x["contacts"][int(n) - 1] = e
        for n in sorted(set(a.contact_rm or []), reverse=True):
            if not 1 <= n <= len(x["contacts"]):
                sys.exit(f"error: there is no contact {n}")
            del x["contacts"][n - 1]
        return x
    _md_show(edit(a, go))


def _ac_show(x):
    for i, c in enumerate(x["contacts"], 1):
        print(f"  contact {i:2d}: {c['name'] or '-':16s} {c['id']}")
    print(f"{len(x['contacts'])} of {codeplug.AC_MAX} contacts")


def cmd_ac_show(a):
    x = Codeplug(load(a.image)).decode_analog_contacts()
    if not x:
        sys.exit("error: this image has no analog contact block (0x06)")
    _ac_show(x)


def cmd_ac_set(a):
    """Analog contact list."""
    def go(d):
        x = ops._analog_contacts(d)
        if not (a.contact or a.contact_rm):
            sys.exit("error: nothing to change (see dm32 analog-contacts set --help)")
        for item in a.contact or []:
            n, _, rest = item.partition("=")
            name, _, cid = rest.rpartition(",")
            if not (n.isdigit() and "=" in item and "," in rest and cid.isdigit() and 1 <= int(n) <= len(x["contacts"]) + 1):
                sys.exit(f"error: --contact takes N=NAME,ID with N 1..{len(x['contacts']) + 1} and a whole-number ID, not {item!r}")
            e = {"name": name, "id": int(cid)}
            if int(n) == len(x["contacts"]) + 1:
                x["contacts"].append(e)
            else:
                x["contacts"][int(n) - 1] = e
        for n in sorted(set(a.contact_rm or []), reverse=True):
            if not 1 <= n <= len(x["contacts"]):
                sys.exit(f"error: there is no contact {n}")
            del x["contacts"][n - 1]
        return x
    _ac_show(edit(a, go))


def _de_show(x):
    for i, e in enumerate(x["systems"], 1):
        if e.get("slot") == "unused":
            print(f"  system {i}: (unused slot)")
            continue
        print(f"  system {i}: {e['name']:10s} type {e['alarm_type']}, mode {e['alarm_mode']}, revert channel {e['revert_channel'] or 'none'}, "
              f"retries {e['retries']}, hot mic {e['hot_mic']} s, alarm calls {e['alarm_call_number']}, rx {e['rx_duration']} s, "
              f"auto call {'on' if e['auto_emergency_call'] else 'off'}")
    print(f"{len(x['systems'])} of {codeplug.DE_MAX} emergency systems")


def cmd_de_show(a):
    x = Codeplug(load(a.image)).decode_digital_emergency()
    if not x:
        sys.exit("error: this image has no emergency block (0x10)")
    _de_show(x)


def cmd_de_set(a):
    """Digital emergency systems."""
    def go(d):
        x = ops._digital_emergency(d)
        s = x["systems"]
        if a.add:
            s.append({"name": a.add, "alarm_type": "none", "alarm_mode": "emergency_call", "revert_channel": 0, "retries": 5, "hot_mic": 10,
                      "alarm_call_number": 1, "rx_duration": 10, "auto_emergency_call": False})
        if a.remove:
            for n in set(a.remove):
                if not 1 <= n <= len(s):
                    sys.exit(f"error: there is no emergency system {n}")
            ops.remove_emergency_systems(d, a.remove)          # channels that used a removed system go to none; later ones follow up
            s = x["systems"] = d["digital_emergency"]["systems"]
        changes = {"name": a.name, "alarm_type": a.alarm_type, "alarm_mode": a.alarm_mode, "revert_channel": a.revert_channel, "retries": a.retries,
                   "hot_mic": a.hot_mic, "alarm_call_number": a.alarm_calls, "rx_duration": a.rx_duration,
                   "auto_emergency_call": None if a.auto_call is None else a.auto_call == "on"}
        todo = {k: v for k, v in changes.items() if v is not None}
        if todo:
            if a.system is None:
                sys.exit("error: say which system with --system N")
            if not 1 <= a.system <= len(s):
                sys.exit(f"error: there is no emergency system {a.system}")
            s[a.system - 1].update(todo)
            s[a.system - 1].pop("slot", None)
        if not (a.add or a.remove or todo):
            sys.exit("error: nothing to change (see dm32 emergency set --help)")
        return x
    _de_show(edit(a, go))


def _ek_show(x):
    for i, e in enumerate(x["keys"], 1):
        if e.get("slot") == "unused":
            print(f"  key {i}: (unused)")
            continue
        fp = f", fingerprint {e['fingerprint']}" if e.get("fingerprint") else ""
        state = "key set" if e.get("has_key", "key" in e) else ("NO KEY" if e["type"] != "none" else "no key needed")
        print(f"  key {i}: {e['name']:10s} type {e['type']}, {state}{fp}")
    print(f"{len(x['keys'])} of {codeplug.EK_MAX} key slots (key bytes are never shown; use 'keys reveal')")


def cmd_keys_show(a):
    x = Codeplug(load(a.image)).decode_encryption_keys()
    if not x:
        sys.exit("error: this image has no key block (0x10)")
    _ek_show(x)


def _read_key(a, type_, label="key"):
    """A key comes from --generate, --key-file (first line) or the DM32_KEY variable, else a hidden prompt: never from an argument."""
    n = 2 * codeplug.EK_KEYLEN[type_]
    if getattr(a, "generate", False):
        import secrets
        k = secrets.token_hex(n // 2).upper()
        err(f"generated {type_} {label} (shown once, keep it safe): {k}")
        return k
    if getattr(a, "key_file", None):
        with open(a.key_file) as f:
            return f.readline().strip()
    if os.environ.get("DM32_KEY"):
        return os.environ["DM32_KEY"].strip()
    import getpass
    return getpass.getpass(f"{label} for {type_} ({n} hex digits): ").strip()


def cmd_keys_set(a):
    """Encryption key slots: add, replace a key, rename, retype, remove."""
    def go(d):
        x = d.get("encryption_keys") or sys.exit("error: this image has no key block (0x10)")
        s = x["keys"]
        if a.remove:
            ops.remove_encryption_keys(d, a.remove)
            s = x = d["encryption_keys"]; s = x["keys"]
        if a.add:
            if not a.type:
                sys.exit("error: --add needs --type")
            ops.add_encryption_key(d, a.add, a.type, None if a.type == "none" else _read_key(a, a.type))
        if a.slot is not None:
            if not 1 <= a.slot <= len(s) or s[a.slot - 1].get("slot") == "unused":
                sys.exit(f"error: there is no key in slot {a.slot}")
            e = s[a.slot - 1]
            if a.name:
                e["name"] = a.name
            if a.type and a.type != e["type"]:
                e["type"] = a.type
                if a.type != "none":
                    e["key"] = _read_key(a, a.type)
            elif a.new_key:
                if e["type"] not in codeplug.EK_KEYLEN:
                    sys.exit("error: this slot has no key type")
                e["key"] = _read_key(a, e["type"])
            e.pop("fingerprint", None)
        if not (a.add or a.remove or a.slot is not None):
            sys.exit("error: nothing to change (see dm32 keys set --help)")
        return d["encryption_keys"]
    _ek_show(edit(a, go))


def cmd_keys_reveal(a):
    try:
        print(Codeplug(load(a.image)).reveal_encryption_key(a.slot))
    except PlanError as e:
        sys.exit(f"error: {e}")


def cmd_aprs_show(a):
    x = Codeplug(load(a.image)).decode_aprs()
    if not x:
        sys.exit("error: this image has no settings block")
    _aprs_show(x)


def cmd_aprs_set(a):
    """APRS settings; position fields are text such as 12.345678."""
    def go(d):
        x = ops._aprs(d)
        pairs = [("send_interval", a.send), ("fixed_beacon", None if a.beacon is None else a.beacon == "on"), ("latitude", a.lat), ("latitude_dir", a.lat_dir),
                 ("longitude", a.lon), ("longitude_dir", a.lon_dir), ("repeater_delay", a.delay), ("call_type", a.call), ("upload_id", a.upload_id)]
        if all(v is None for _, v in pairs) and not a.report:
            sys.exit("error: nothing to change (see dm32 aprs set --help)")
        for k, v in pairs:
            if v is not None:
                x[k] = v
        for item in a.report or []:
            slot, _, ch = item.partition("=")
            if not (slot.isdigit() and ch.isdigit() and 1 <= int(slot) <= 8):
                sys.exit(f"error: --report takes SLOT=CHANNEL with SLOT 1..8 and CHANNEL 0 for the current channel, not {item!r}")
            x["report_channels"][int(slot) - 1] = int(ch)
        return x
    _aprs_show(edit(a, go))


def _roam_show(r):
    print(f"auto roaming: {'on' if r['auto_roaming'] else 'off'}   timer: {r['timer']} min   selected zone: {r['zone']}")
    print(f"{len(r['zones'])} roaming zone(s):")
    for z in r["zones"]:
        print(f"  {z['index']:>2}  {z['name']:<16}  channels: {','.join(map(str, z['channels'])) or '-'}")
    print(f"{len(r['channels'])} roaming channel(s):")
    for c in r["channels"]:
        print(f"  {c['index']:>3}  {c['name']:<16}  rx {c['rx']}  tx {c['tx']}  cc {c['color_code']}  slot {c['slot']}")


def cmd_roam_show(a):
    _roam_show(Codeplug(load(a.image)).decode_roaming())


def _roam_edit(a, fn):
    def go(d):
        r = ops._roam(d)
        fn(r)
        return r
    _roam_show(edit(a, go))


def cmd_roam_set(a):
    """Auto roaming, timer and the selected zone."""
    def go(r):
        if a.auto is not None:
            r["auto_roaming"] = a.auto == "on"
        if a.timer is not None:
            r["timer"] = a.timer
        if a.zone is not None:
            r["zone"] = a.zone
        if a.auto is None and a.timer is None and a.zone is None:
            sys.exit("error: nothing to change (use --auto, --timer or --zone)")
    _roam_edit(a, go)


def _roam_item(r, key, n, what):
    for it in r[key]:
        if it["index"] == n:
            return it
    sys.exit(f"error: no {what} {n}")


def cmd_roam_ch_add(a):
    _roam_edit(a, lambda r: ops.add_roaming_channel({"roaming": r}, a.name, a.rx, a.tx, a.cc, a.slot))


def cmd_roam_ch_set(a):
    def go(r):
        c = _roam_item(r, "channels", a.number, "roaming channel")
        for key, val in (("name", a.name), ("rx", a.rx), ("tx", a.tx), ("color_code", a.cc), ("slot", a.slot)):
            if val is not None:
                c[key] = val
    _roam_edit(a, go)


def cmd_roam_ch_rm(a):
    _roam_edit(a, lambda r: ops.remove_roaming_channels({"roaming": r}, parse_numbers(a.numbers)))


def cmd_roam_zone_add(a):
    _roam_edit(a, lambda r: ops.add_roaming_zone({"roaming": r}, a.name, parse_numbers(a.channels) if a.channels else []))


def cmd_roam_zone_set(a):
    def go(r):
        z = _roam_item(r, "zones", a.number, "roaming zone")
        if a.name is not None:
            z["name"] = a.name
        if a.channels is not None:
            z["channels"] = parse_numbers(a.channels) if a.channels else []
    _roam_edit(a, go)


def cmd_roam_zone_rm(a):
    _roam_edit(a, lambda r: ops.remove_roaming_zones({"roaming": r}, parse_numbers(a.numbers)))


def cmd_vfo_set(a):
    """Change a VFO's frequencies, mode, power, bandwidth or tones (its other bytes are kept)."""
    img = load(a.image)
    cp = Codeplug(img)
    d = {}
    for key, val in (("rx", a.rx), ("tx", a.tx), ("mode", a.mode), ("power", a.power), ("bandwidth", a.bandwidth)):
        if val is not None:
            d[key] = val
    for key, val in (("rx_tone", a.rx_tone), ("tx_tone", a.tx_tone)):
        if val is not None:
            d[key] = None if val.lower() == "none" else val
    if not d:
        sys.exit("error: nothing to change (use --rx, --tx, --mode, --power, --bandwidth, --rx-tone or --tx-tone)")
    try:
        cp.apply_vfo({a.which: d})
    except (PlanError, CodecError) as e:
        sys.exit(f"error: {e}")
    print(_vfo_fmt(a.which, cp.decode_vfo()[a.which]))
    err("changed pages: " + (", ".join(f"0x{p:02X}" for p, _, _ in img.diff(load(a.image))) or "none"))
    if a.out:
        img.save(a.out)
        err(f"wrote {a.out}")
    else:
        err("(dry run: pass -o to save)")


def cmd_check(a):
    probs = Codeplug(load(a.image)).check()
    for p in probs:
        print("WARN", p)
    print(f"{len(probs)} problem(s)" if probs else "ok")
    sys.exit(1 if probs else 0)


def cmd_write(a):
    new, base = load(a.image), load(a.base)
    changes = new.diff(base)
    if not changes:
        sys.exit("nothing to write: image is identical to base")
    for pid, _, _ in changes:
        if pid in PROTECTED or pid not in WRITABLE:
            sys.exit(f"refusing to write block 0x{pid:02X} (not on the writable list)")
    probs = Codeplug(new).check()
    if probs:
        err("cross-reference warnings:")
        for p in probs:
            err("  WARN", p)
        if not a.force:
            sys.exit("fix these or pass --force")
    r = open_radio(a.port)
    try:
        model = r.connect()
        fw = r.firmware
        if base.meta.get("firmware") and base.meta["firmware"] != fw and not a.force:
            sys.exit(f"firmware differs from base image ({base.meta['firmware']} vs {fw}); use --force to override")
        r.program()
        err(f"radio: {model} {fw}")
        ids = r.scan_ids()
        for pid, addr, data in changes:
            if addr == SENTINEL:
                if pid in ids:
                    sys.exit(f"block 0x{pid:02X} already exists on the radio but not in the base image; re-read first")
            elif ids.get(pid) != addr:
                sys.exit(f"block 0x{pid:02X} is at {ids.get(pid) and hex(ids[pid])} on the radio, base image says "
                         f"0x{addr:06X}: the radio changed since the base read. Re-read.")
            elif r.read(addr) != bytes(base.page(pid)) and not a.force:
                sys.exit(f"block 0x{pid:02X} on the radio differs from the base image: re-read and re-apply (or --force)")
        print(f"{len(changes)} page(s) to write:")
        for pid, addr, data in changes:
            print(f"  block 0x{pid:02X} -> " + ("(new page)" if addr == SENTINEL else f"0x{addr:06X}"))
        if not a.yes:
            print("dry run; pass --yes to write")
            return
        write_pages(r, changes, err)
        print("done. Power-cycle the radio to apply changes.")
    finally:
        r.close()


# ======================================================================= offline edit commands
def parse_numbers(spec):
    out = []
    for part in str(spec).split(","):
        part = part.strip()
        if not part:
            continue
        if "-" in part:
            lo, hi = part.split("-", 1)
            out += range(int(lo), int(hi) + 1)
        else:
            out.append(int(part))
    return out


def edit(a, fn):
    """Load image -> export document -> fn(doc) -> validate+patch -> save to -o (or dry run)."""
    img = load(a.image)
    cp = Codeplug(img)
    doc = cp.export()
    try:
        result = fn(doc)
        cp.apply(doc)
    except (PlanError, CodecError) as e:
        sys.exit(f"error: {e}")
    changes = img.diff(load(a.image))
    err("changed pages: " + (", ".join(f"0x{p:02X}" for p, _, _ in changes) or "none"))
    probs = cp.check()
    for p in probs:
        err("WARN", p)
    if a.out:
        img.save(a.out)
        err(f"wrote {a.out}")
    else:
        err("(dry run: pass -o to save)")
    return result


def freq(v):
    try:
        return float(v)
    except ValueError:
        sys.exit(f"bad frequency {v!r}")


def _read_csv(path):
    try:
        with open(path, encoding="utf-8-sig", newline="") as f:
            return f.read()
    except OSError as e:
        sys.exit(f"cannot read {path}: {e}")


def _write_text(path, text):
    if path:
        with open(path, "w", encoding="utf-8", newline="") as f:
            f.write(text)
        err(f"wrote {path}")
    else:
        sys.stdout.write(text)


def cmd_ch_export(a):
    _write_text(a.out, csvlists.channels_to_csv(Codeplug(load(a.image)).export()))


def cmd_ch_import(a):
    text = _read_csv(a.file)
    rep = edit(a, lambda d: csvlists.channels_from_csv(d, text, a.replace))
    err(f"channels: {rep['added']} added, {rep['updated']} updated, {rep['unchanged']} unchanged"
        + (f"; ignored columns: {', '.join(rep['ignored_columns'])}" if rep["ignored_columns"] else ""))


def cmd_ch_bands(a):
    doc = Codeplug(load(a.image)).export()
    if a.profile == "list":
        for k, (label, _) in bands.PROFILES.items():
            print(f"{k}  {label}")
        return
    try:
        bad = bands.check(doc, a.profile)
    except ValueError as e:
        sys.exit(f"error: {e}")
    print(f"{bands.PROFILES[a.profile][0]}")
    for c in bad:
        print(f"  channel {c['number']} {c['name']!r}: TX {c['tx']:.5f} MHz is outside the profile")
    print(f"{len(bad)} of {len(doc['channels'])} channels transmit outside this profile (advisory only)")
    if bad and a.strict:
        sys.exit(1)


def cmd_zone_export(a):
    _write_text(a.out, csvlists.zones_to_csv(Codeplug(load(a.image)).export()))


def cmd_zone_import(a):
    text = _read_csv(a.file)
    rep = edit(a, lambda d: csvlists.zones_from_csv(d, text, a.replace))
    err(f"zones: {rep['added']} added, {rep['updated']} updated, {rep['unchanged']} unchanged")


def cmd_ch_add(a):
    extra = {k: v for k, v in dict(rx_tone=a.rx_tone, tx_tone=a.tx_tone, power=a.power, bandwidth=a.bandwidth,
                                   squelch=a.squelch).items() if v is not None}
    n = edit(a, lambda d: ops.add_channel(d, a.name, freq(a.rx), None if a.tx is None else freq(a.tx), **extra))
    err(f"added channel {n}: {a.name}")


def cmd_ch_rm(a):
    names = edit(a, lambda d: ops.remove_channels(d, parse_numbers(a.numbers)))
    err(f"removed: {', '.join(names)}")


def _tx_flag(a, fn, what):
    if sum(bool(x) for x in (a.numbers, a.zone, a.all)) != 1:
        sys.exit("error: give exactly one of: channel numbers (e.g. 3,5-7), --zone, or --all")

    def go(d):
        if a.all:
            nums = None
        else:
            nums = parse_numbers(a.numbers) if a.numbers else ops.zone_by(d, a.zone)["channels"]
        return fn(d, nums)
    n = edit(a, go)
    err(f"{n} channel(s) {what}")


def cmd_ch_emergency(a):
    """Emergency indicator, acknowledge and system of channels. A dry run without -o."""
    if sum(bool(x) for x in (a.numbers, a.zone, a.all)) != 1:
        sys.exit("error: give exactly one of: channel numbers (e.g. 3,5-7), --zone, or --all")
    if a.indicator is None and a.ack is None and a.system is None:
        sys.exit("error: nothing to change (see dm32 ch emergency --help)")

    def go(d):
        nums = None if a.all else parse_numbers(a.numbers) if a.numbers else ops.zone_by(d, a.zone)["channels"]
        return ops.set_channel_emergency(d, nums, None if a.indicator is None else a.indicator == "on", None if a.ack is None else a.ack == "on", a.system)
    n = edit(a, go)
    err(f"{n} channel(s) changed")


def cmd_ch_block_tx(a):
    """Set the forbid-transmit flag (frequencies are kept). A dry run without -o."""
    _tx_flag(a, ops.block_transmit, "now forbid transmit")


def cmd_ch_allow_tx(a):
    """Clear the forbid-transmit flag again."""
    _tx_flag(a, ops.allow_transmit, "allowed to transmit")


def _onekey_name(a):
    return {"otc": "one_touch_call", "fun": "fun_plus", "ac": "analog_call"}[a.table]


def cmd_onekey_show(a):
    for name, rows in Codeplug(load(a.image)).decode_one_key().items():
        print(f"{name}:")
        for r in rows:
            print("  " + "  ".join(f"{k}={v}" for k, v in r.items()))


def cmd_onekey_set(a):
    """Change fields of one One Touch Call or Fun+ entry, e.g. `onekey set IMG otc 2 call_type=digital call_object=91`."""
    changes = {}
    for kv in a.fields:
        if "=" not in kv:
            sys.exit(f"error: '{kv}' is not KEY=VALUE")
        k, v = kv.split("=", 1)
        changes[k] = int(v) if v.lstrip("-").isdigit() else v

    def go(d):
        rows = d.get("one_key", {}).get(_onekey_name(a))
        if not rows or not 1 <= a.number <= len(rows):
            raise PlanError(f"no {_onekey_name(a)} entry {a.number}")
        rows[a.number - 1].update(changes)
    edit(a, go)


def cmd_dmr_add(a):
    def go(d):
        n = ops.add_dmr_channel(d, a.name, freq(a.rx), None if a.tx is None else freq(a.tx), color_code=a.cc,
                                timeslot=f"TS{a.slot}", tg_name=a.tg_name, tg_id=a.tg_id, tg_type=a.tg_type,
                                tg=a.tg, rx_group=a.rx_group, power=a.power)
        if a.zone:
            try:
                ops.zone_by(d, a.zone)
            except PlanError:
                ops.add_zone(d, a.zone)
            ops.zone_add_channels(d, a.zone, [n])
        return n
    n = edit(a, go)
    err(f"added DMR channel {n}: {a.name}")


def cmd_tg_add(a):
    def go(d):
        return ops.find_or_add_talk_group(d, a.name, a.id, a.type)
    err(f"talk group index {edit(a, go)}")


def cmd_tg_rm(a):
    n = edit(a, lambda d: ops.remove_talk_group(d, int(a.ref) if a.ref.isdigit() else a.ref,
                                                reassign=a.reassign))
    err(f"removed talk group ({n} channel(s) reassigned)")


def cmd_zone(a):
    if a.zcmd == "add":
        edit(a, lambda d: ops.add_zone(d, a.name, parse_numbers(a.channels or "")))
    elif a.zcmd == "rm":
        edit(a, lambda d: ops.remove_zone(d, int(a.ref) if a.ref.isdigit() else a.ref))
    elif a.zcmd == "addch":
        edit(a, lambda d: ops.zone_add_channels(d, int(a.ref) if a.ref.isdigit() else a.ref, parse_numbers(a.channels)))


# ======================================================================= sharing
def cmd_share_export(a):
    doc = Codeplug(load(a.image)).export()
    try:
        chosen = []
        if a.contact:
            if not a.contacts_file:
                sys.exit("error: --contact needs --contacts-file")
            allc = contacts.decode(_load_contacts(a.contacts_file, a))
            refs = [_ref(x) for x in a.contact.split(",")]
            for r in refs:
                hit = [c for c in allc if (isinstance(r, int) and c["dmr_id"] == r) or (isinstance(r, str) and c["name"] == r)]
                if not hit:
                    sys.exit(f"error: no contact {r!r}")
                chosen += hit
        payload = share.export(doc, parse_numbers(a.channels) if a.channels else [],
                               [_ref(x) for x in a.tg.split(",")] if a.tg else [],
                               [_ref(x) for x in a.zones.split(",")] if a.zones else [], chosen)
    except (PlanError, contacts.ContactError) as e:
        sys.exit(f"error: {e}")
    codes = share.encode(payload, a.max_chunk)
    if a.png or a.terminal:
        import segno
    for i, c in enumerate(codes, 1):
        print(c)
        if a.png:
            path = f"{a.png}-{i}.png" if len(codes) > 1 else f"{a.png}.png"
            segno.make(c, error="l", mode="alphanumeric").save(path, scale=6, border=4)
            err(f"wrote {path}")
        if a.terminal:
            segno.make(c, error="l", mode="alphanumeric").terminal(compact=True)
    err(f"{len(payload.get('ch', []))} channel(s), {len(payload.get('tg', []))} talk group(s), "
        f"{len(payload.get('zn', []))} zone(s), {len(payload.get('ct', []))} contact(s) in {len(codes)} code(s)")


def cmd_share_import(a):
    codes = list(a.code or [])
    if a.file:
        codes += [ln.rstrip("\r\n") for ln in open(a.file) if ln.strip()]
    try:
        payload = share.decode(codes)
    except PlanError as e:
        sys.exit(f"error: {e}")
    def run(d):
        rep = share.import_all(d, payload)
        if a.zone and rep["channels"]:
            ops.zone_add_channels(d, a.zone, rep["channels"])
        return rep
    if any(payload.get(k) for k in ("ch", "tg", "zn")):
        rep = edit(a, run)
        err(f"imported channel(s) {rep['channels']}, talk groups +{rep['talk_groups_added']} "
            f"({rep['talk_groups_existing']} already present), zone(s) {rep['zones']}")
    if payload.get("ct"):
        if not (a.contacts and a.contacts_out):
            err(f"this share has {len(payload['ct'])} contact(s); pass --contacts FILE --contacts-out FILE to import them")
            return
        old = _load_contacts(a.contacts, a)
        try:
            merged, crep = contacts.merge_shared(contacts.decode(old), payload["ct"])
            new = contacts.apply(old, merged)
        except (PlanError, contacts.ContactError) as e:
            sys.exit(f"error: {e}")
        open(a.contacts_out, "wb").write(new)
        err(f"contacts: added {crep['added']}, updated {crep['updated']}, unchanged {crep['unchanged']} -> {a.contacts_out}")


# ======================================================================= backup / restore
def _password(a, confirm=False, what="backup password"):
    """The password for an encrypted backup. Never taken from the command line (it would sit in the shell history
    and the process list): a file given with --password-file, the DM32_BACKUP_PASSWORD variable, or a prompt."""
    f = getattr(a, "password_file", None)
    if f:
        try:
            return open(f, encoding="utf-8").readline().rstrip("\r\n")
        except OSError as e:
            sys.exit(f"cannot read the password file: {e}")
    if os.environ.get("DM32_BACKUP_PASSWORD"):
        return os.environ["DM32_BACKUP_PASSWORD"]
    import getpass
    pw = getpass.getpass(f"{what}: ")
    if confirm and getpass.getpass("again: ") != pw:
        sys.exit("the two passwords differ")
    return pw


def _read_bundle(a, path):
    """Bytes of a .dm32bak, decrypted first when it is password-protected."""
    raw = open(path, "rb").read()
    if vault.is_encrypted(raw):
        try:
            raw = vault.decrypt(raw, _password(a, what=f"password for {path}"))
        except vault.VaultError as e:
            sys.exit(f"{path}: {e}")
    return raw


def _seal(a, data):
    """Encrypt `data` when --encrypt was asked for."""
    if not getattr(a, "encrypt", False):
        return data
    try:
        return vault.encrypt(data, _password(a, confirm=not (getattr(a, "password_file", None) or os.environ.get("DM32_BACKUP_PASSWORD"))))
    except vault.VaultError as e:
        sys.exit(f"error: {e}")


def cmd_backup(a):
    r = open_radio(a.port)
    try:
        r.connect(); r.program()
        img = r.read_image(progress=lambda i, n: err(f"  config {i}/{n} pages"))
        contacts = start = None
        if a.contacts:
            start, contacts = transfer.read_contacts(r, err)
    finally:
        r.close()
    data = _seal(a, transfer.make_bundle(img, contacts, start))
    open(a.out, "wb").write(data)
    err(f"wrote {a.out} ({len(data) // 1024} KiB, config {img.sha256()[:12]}…{', password-protected' if vault.is_encrypted(data) else ''})")


def _load_picture(path, layout, fit):
    """A raw 153,600-byte picture, or any image file (needs Pillow), as raw picture bytes in `layout`."""
    from . import splash
    data = open(path, "rb").read()
    if len(data) == splash.IMAGE_BYTES:
        return data
    try:
        from PIL import Image as PILImage
    except ImportError:
        raise SystemExit("converting an image needs Pillow (pip install pillow); or pass a raw "
                         f"{splash.IMAGE_BYTES}-byte picture file")
    im = PILImage.open(path).convert("RGB")
    W, H = splash.W, splash.H
    if fit == "stretch":
        im = im.resize((W, H), PILImage.LANCZOS)
    else:
        k = max(W / im.width, H / im.height) if fit == "cover" else min(W / im.width, H / im.height)
        sized = im.resize((max(1, round(im.width * k)), max(1, round(im.height * k))), PILImage.LANCZOS)
        canvas = PILImage.new("RGB", (W, H), (0, 0, 0))
        canvas.paste(sized, ((W - sized.width) // 2, (H - sized.height) // 2))
        im = canvas
    return splash.pack(im.tobytes(), layout)


def cmd_splash_read(a):
    from . import splash
    r = open_radio(a.port)
    try:
        r.connect(); r.program()
        data = splash.read(r, progress=lambda i, n: err(f"  picture {i}/{n}"))
    finally:
        r.close()
    open(a.out, "wb").write(data)
    endian, sure = splash.detect_endian(data)
    err(f"wrote {a.out} ({len(data)} bytes); byte order looks {endian}-endian" + ("" if sure else " (not certain: the picture is flat or blank)"))
    if a.png:
        open(a.png, "wb").write(splash.png(splash.unpack(data, (a.order, a.endian or endian))))
        err(f"wrote {a.png}")


def cmd_splash_show(a):
    from . import splash
    data = open(a.file, "rb").read()
    if len(data) != splash.IMAGE_BYTES:
        raise SystemExit(f"{a.file} is not a start-up picture ({len(data)} bytes, expected {splash.IMAGE_BYTES})")
    endian, sure = splash.detect_endian(data)
    open(a.png, "wb").write(splash.png(splash.unpack(data, (a.order, a.endian or endian))))
    err(f"wrote {a.png} (byte order {a.endian or endian}-endian{'' if a.endian or sure else ', not certain'})")


def cmd_splash_write(a):
    from . import splash
    import time as _t
    r = open_radio(a.port)
    try:
        r.connect(); r.program()
        old = splash.read(r, progress=lambda i, n: err(f"  reading current picture {i}/{n}"))
        endian, sure = splash.detect_endian(old)
        layout = (a.order, a.endian or endian)
        new = _load_picture(a.file, layout, a.fit)
        if new == old and not a.force:
            err("the radio already shows this picture; nothing to do (--force rewrites it anyway, to test the write path)"); return
        backup = a.backup or f"splash-backup-{_t.strftime('%Y%m%d-%H%M%S')}.bin"
        if not a.yes:
            err(f"dry run: would save the current picture to {backup}, then replace it with {a.file} "
                f"(layout {layout[0]}565 {layout[1]}-endian{'' if a.endian or sure else ', byte order not certain'}). Add --yes to do it.")
            return
        open(backup, "wb").write(old)
        err(f"saved the current picture to {backup}")
        splash.write(r, new, progress=lambda i, n: err(f"  writing picture {i}/{n}"))
        err("written and verified. Power-cycle the radio to see it.")
    finally:
        r.close()


def cmd_restore(a):
    try:
        man, backup, contacts = transfer.open_bundle(_read_bundle(a, a.bundle))
    except (ValueError, OSError, KeyError) as e:
        sys.exit(f"{a.bundle}: {e}")
    r = open_radio(a.port)
    try:
        model = r.connect()
        if man.get("model") and man["model"] != model:
            sys.exit(f"backup is for {man['model']} but the radio is {model}")
        if man.get("firmware") and man["firmware"] != r.firmware and not a.force:
            sys.exit(f"backup firmware {man['firmware']} differs from radio {r.firmware}; --force to override")
        r.program()
        live = r.read_image(progress=lambda i, n: err(f"  reading radio {i}/{n}"))
        changes, notes = transfer.plan_restore(backup, live, a.include_calibration)
        for n in notes:
            err("note:", n)
        if not changes and not (a.contacts and contacts):
            print("radio already matches the backup")
            return
        print(f"{len(changes)} page(s) differ from the backup:")
        for pid, addr, _ in changes:
            print(f"  block 0x{pid:02X} -> " + ("(new page)" if addr == SENTINEL else f"0x{addr:06X}"))
        if a.contacts and contacts:
            print(f"  + contacts region ({len(contacts) // 4096} block(s))")
        elif contacts:
            print("  (backup contains contacts; pass --contacts to restore them)")
        if not a.yes:
            print("dry run; pass --yes to restore")
            return
        r.scan_ids()
        write_pages(r, changes, err)
        if a.contacts and contacts:
            transfer.write_contacts(r, man["contacts"]["start"], contacts, err)
        print("done. Power-cycle the radio to apply changes.")
    finally:
        r.close()


# ---------------------------------------------------------------- DMR contact database
def _load_contacts(path, a=None):
    """A raw contacts file, or the contacts inside a .dm32bak (password-protected ones are decrypted first)."""
    raw = open(path, "rb").read()
    if vault.is_encrypted(raw):
        try:
            raw = vault.decrypt(raw, _password(a if a is not None else argparse.Namespace(), what=f"password for {path}"))
        except vault.VaultError as e:
            sys.exit(f"{path}: {e}")
    if raw[:4] == b"PK\x03\x04":
        _, _, c = transfer.open_bundle(raw)
        if c is None:
            sys.exit(f"{path} has no contacts (back up with --contacts)")
        return c
    return raw


def _save_contacts(a, new):
    if not a.out:
        err("dry run (no -o): nothing saved"); return
    open(a.out, "wb").write(new)
    err(f"wrote {a.out}")


def _ref(x):
    return int(x) if x.isdigit() else x


def cmd_contacts_read(a):
    r = open_radio(a.port)
    try:
        r.connect(); r.program()
        start, data = transfer.read_contacts(r, err)
    finally:
        r.close()
    open(a.out, "wb").write(data)
    err(f"wrote {a.out}: {contacts.count_of(data)} contact(s) from 0x{start:06X}")


def cmd_contacts_ls(a):
    cs = contacts.decode(_load_contacts(a.file, a))
    if a.csv:
        sys.stdout.write(contacts.export_csv(cs)); return
    q = (a.search or "").lower()
    for i, c in enumerate(cs, 1):
        if q in (c["name"] + c["callsign"] + str(c["dmr_id"]) + c["city"]).lower():
            print(f"{i:>6}  {c['dmr_id']:>8}  {c['name']:<15}  {c['callsign']:<7}  {c['city']}")
    print(f"{len(cs)} contact(s)", file=sys.stderr)


def cmd_contacts_add(a):
    old = _load_contacts(a.file, a)
    new = contacts.apply(old, contacts.add(contacts.decode(old), a.name, a.id, callsign=a.callsign or "", city=a.city or "",
                                           state=a.state or "", country=a.country or "", remark=a.remark or ""))
    err(f"{contacts.count_of(old)} -> {contacts.count_of(new)} contacts; blocks changed: {contacts.changed_blocks(old, new)}")
    _save_contacts(a, new)


def cmd_contacts_rm(a):
    old = _load_contacts(a.file, a)
    new = contacts.apply(old, contacts.remove(contacts.decode(old), [_ref(x) for x in a.refs]))
    err(f"{contacts.count_of(old)} -> {contacts.count_of(new)} contacts; blocks changed: {contacts.changed_blocks(old, new)}")
    _save_contacts(a, new)


def cmd_contacts_import(a):
    old = _load_contacts(a.file, a)
    merged, rep = contacts.import_csv(contacts.decode(old), open(a.csv, encoding="utf-8-sig").read(), replace=a.replace)
    err(f"added {rep['added']}, updated {rep['updated']}, unchanged {rep['unchanged']}, rejected {len(rep['rejected'])}")
    for ln, why in rep["rejected"][:20]:
        err(f"  line {ln}: {why}")
    if rep["rejected"] and not a.skip_invalid:
        sys.exit("some rows were rejected; fix them or pass --skip-invalid")
    new = contacts.apply(old, merged)
    err(f"{contacts.count_of(old)} -> {contacts.count_of(new)} contacts; blocks changed: {len(contacts.changed_blocks(old, new))}")
    _save_contacts(a, new)


def cmd_contacts_write(a):
    new, base = _load_contacts(a.file, a), _load_contacts(a.base, a)
    ch = contacts.changed_blocks(base, new)
    if not ch:
        sys.exit("nothing to write: identical to base")
    contacts.decode(new)                                    # validates the structure
    err(f"{contacts.count_of(base)} -> {contacts.count_of(new)} contacts; {len(ch)} block(s) to write: {ch}")
    if not a.yes:
        err("dry run: pass --yes to write"); return
    r = open_radio(a.port)
    try:
        r.connect(); r.program()
        start, _ = transfer.contacts_range(r)
        contacts.write_changes(r, start, base, new, err)
    finally:
        r.close()
    err("done")


def cmd_bundle_encrypt(a):
    raw = open(a.bundle, "rb").read()
    if vault.is_encrypted(raw):
        sys.exit(f"{a.bundle} is already password-protected")
    try:
        transfer.open_bundle(raw)
    except (ValueError, OSError) as e:
        sys.exit(f"{a.bundle}: {e}")
    a.encrypt = True
    out = _seal(a, raw)
    open(a.out, "wb").write(out)
    err(f"wrote {a.out} (password-protected). Keep the password: there is no way to recover the backup without it.")


def cmd_bundle_decrypt(a):
    raw = open(a.bundle, "rb").read()
    if not vault.is_encrypted(raw):
        sys.exit(f"{a.bundle} is not password-protected")
    try:
        data = vault.decrypt(raw, _password(a, what=f"password for {a.bundle}"))
        transfer.open_bundle(data)
    except (vault.VaultError, ValueError) as e:
        sys.exit(f"{a.bundle}: {e}")
    open(a.out, "wb").write(data)
    err(f"wrote {a.out} (NOT password-protected: anyone with the file can read it)")


def cmd_bundle_info(a):
    try:
        man, img, contacts = transfer.open_bundle(_read_bundle(a, a.bundle))
    except (ValueError, OSError) as e:
        sys.exit(f"{a.bundle}: {e}")
    print(json.dumps(man, indent=1))


def main(argv=None):
    ap = argparse.ArgumentParser(prog="dm32", description=__doc__,
                                 formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--version", action="version", version=f"dm32 {__version__}")
    ap.add_argument("--port", default="/dev/ttyUSB0", help="serial port, or sim:<image> (default %(default)s)")
    sub = ap.add_subparsers(dest="cmd", required=True)
    s = sub.add_parser("info"); s.set_defaults(f=cmd_info)
    s = sub.add_parser("read"); s.add_argument("-o", "--out", required=True); s.set_defaults(f=cmd_read)
    sp = sub.add_parser("splash", help="the start-up picture: read, convert, replace")
    spx = sp.add_subparsers(dest="splash_cmd", required=True)
    def _layout(x):
        x.add_argument("--order", choices=("bgr", "rgb"), default="rgb", help="colour order of the 16-bit value (default %(default)s)")
        x.add_argument("--endian", choices=("le", "be"), help="byte order (default: detected from the picture on the radio)")
    x = spx.add_parser("read", help="read the picture (read-only)"); x.add_argument("-o", "--out", required=True); x.add_argument("--png"); _layout(x); x.set_defaults(f=cmd_splash_read)
    x = spx.add_parser("show", help="turn a saved picture file into a PNG"); x.add_argument("file"); x.add_argument("png"); _layout(x); x.set_defaults(f=cmd_splash_show)
    x = spx.add_parser("write", help="replace the picture (saves the old one first; dry run without --yes)")
    x.add_argument("file", help="a raw 153,600-byte picture, or an image file (needs Pillow)")
    x.add_argument("--fit", choices=("cover", "contain", "stretch"), default="cover")
    x.add_argument("--backup", help="where to save the current picture first"); x.add_argument("--yes", action="store_true")
    x.add_argument("--force", action="store_true", help="write even if the radio already shows this exact picture"); _layout(x); x.set_defaults(f=cmd_splash_write)

    s = sub.add_parser("export"); s.add_argument("image"); s.add_argument("-o", "--out"); s.set_defaults(f=cmd_export)
    s = sub.add_parser("channels"); s.add_argument("image"); s.set_defaults(f=cmd_channels)
    s = sub.add_parser("apply"); s.add_argument("image"); s.add_argument("yaml")
    s.add_argument("-o", "--out"); s.add_argument("--force", action="store_true"); s.set_defaults(f=cmd_apply)
    s = sub.add_parser("diff"); s.add_argument("a"); s.add_argument("b"); s.set_defaults(f=cmd_diff)
    s = sub.add_parser("check"); s.add_argument("image"); s.set_defaults(f=cmd_check)
    s = sub.add_parser("write"); s.add_argument("image"); s.add_argument("--base", required=True)
    s.add_argument("--yes", action="store_true", help="actually write (default is a dry run)")
    s.add_argument("--force", action="store_true"); s.set_defaults(f=cmd_write)

    # --- offline edits
    def edit_parser(name, helptext, **kw):
        s = sub.add_parser(name, help=helptext)
        s.add_argument("image"); s.add_argument("-o", "--out", help="output image (omit for a dry run)")
        return s
    chp = sub.add_parser("ch", help="channel operations").add_subparsers(dest="chcmd", required=True)
    s = chp.add_parser("list"); s.add_argument("image"); s.set_defaults(f=cmd_channels)
    s = chp.add_parser("add"); s.add_argument("image"); s.add_argument("-o", "--out")
    s.add_argument("--name", required=True); s.add_argument("--rx", required=True); s.add_argument("--tx")
    s.add_argument("--rx-tone"); s.add_argument("--tx-tone"); s.add_argument("--power")
    s.add_argument("--bandwidth"); s.add_argument("--squelch", type=int); s.set_defaults(f=cmd_ch_add)
    s = chp.add_parser("bands", help="warn about channels whose TX frequency is outside a band profile (advisory)"); s.add_argument("image")
    s.add_argument("profile", help="v1..v5, or list to show them"); s.add_argument("--strict", action="store_true", help="exit 1 when any channel is outside"); s.set_defaults(f=cmd_ch_bands)
    s = chp.add_parser("export", help="write the channels as a CSV (vendor column names)"); s.add_argument("image"); s.add_argument("-o", "--out"); s.set_defaults(f=cmd_ch_export)
    s = chp.add_parser("import", help="merge a channel CSV, matching on channel name (dry run without -o)"); s.add_argument("image"); s.add_argument("file")
    s.add_argument("--replace", action="store_true", help="remove the existing channels first"); s.add_argument("-o", "--out"); s.set_defaults(f=cmd_ch_import)
    for cmd, fn, helptext in (("block-tx", cmd_ch_block_tx, "set the forbid-transmit flag (frequencies are kept); --all blocks every channel"),
                              ("allow-tx", cmd_ch_allow_tx, "clear the forbid-transmit flag again, e.g. on a few channels after a global block")):
        s = chp.add_parser(cmd, help=helptext); s.add_argument("image"); s.add_argument("numbers", nargs="?", help="e.g. 3,5-7")
        s.add_argument("--zone", help="all channels of this zone (name or number)"); s.add_argument("--all", action="store_true", help="every channel")
        s.add_argument("-o", "--out"); s.set_defaults(f=fn)
    s = chp.add_parser("emergency", help="set a channel's emergency indicator, acknowledge and system (digital channels only for a system)")
    s.add_argument("image"); s.add_argument("numbers", nargs="?", help="e.g. 3,5-7"); s.add_argument("--zone", help="all channels of this zone (name or number)")
    s.add_argument("--all", action="store_true", help="every channel"); s.add_argument("--indicator", choices=["on", "off"], help="emergency indicator")
    s.add_argument("--ack", choices=["on", "off"], help="emergency acknowledge"); s.add_argument("--system", type=int, metavar="N", help="0 (none) or the number of a digital emergency system")
    s.add_argument("-o", "--out"); s.set_defaults(f=cmd_ch_emergency)
    s = chp.add_parser("rm"); s.add_argument("image"); s.add_argument("numbers", help="e.g. 3,5-7")
    s.add_argument("-o", "--out"); s.set_defaults(f=cmd_ch_rm)
    dmr = sub.add_parser("dmr", help="DMR channel operations").add_subparsers(dest="dcmd", required=True)
    s = dmr.add_parser("add"); s.add_argument("image"); s.add_argument("-o", "--out")
    s.add_argument("--name", required=True); s.add_argument("--rx", required=True); s.add_argument("--tx")
    s.add_argument("--cc", type=int, default=1); s.add_argument("--slot", type=int, choices=(1, 2), default=1)
    s.add_argument("--tg", help="existing talk group (name or number)")
    s.add_argument("--tg-name"); s.add_argument("--tg-id", type=int)
    s.add_argument("--tg-type", choices=("group", "private", "all"), default="group")
    s.add_argument("--rx-group", help="existing RX group name/number"); s.add_argument("--power")
    s.add_argument("--zone", help="add to this zone (created if missing)"); s.set_defaults(f=cmd_dmr_add)
    s = dmr.add_parser("rm"); s.add_argument("image"); s.add_argument("numbers"); s.add_argument("-o", "--out")
    s.set_defaults(f=cmd_ch_rm)
    tg = sub.add_parser("tg", help="talk group operations").add_subparsers(dest="tcmd", required=True)
    s = tg.add_parser("add"); s.add_argument("image"); s.add_argument("-o", "--out")
    s.add_argument("--name", required=True); s.add_argument("--id", type=int, required=True)
    s.add_argument("--type", choices=("group", "private", "all"), default="group"); s.set_defaults(f=cmd_tg_add)
    s = tg.add_parser("rm"); s.add_argument("image"); s.add_argument("ref", help="name or number")
    s.add_argument("-o", "--out"); s.add_argument("--reassign", type=int, help="move its channels to this talk group number")
    s.set_defaults(f=cmd_tg_rm)
    qt = sub.add_parser("qt", help="quick text messages (the canned messages the radio can send)").add_subparsers(dest="qcmd", required=True)
    s = qt.add_parser("ls", help="list them"); s.add_argument("image"); s.set_defaults(f=cmd_qt_ls)
    s = qt.add_parser("add", help="add one in the next free slot"); s.add_argument("image"); s.add_argument("text"); s.add_argument("-o", "--out"); s.set_defaults(f=cmd_qt_add)
    s = qt.add_parser("set", help="change the text in a slot"); s.add_argument("image"); s.add_argument("slot", type=int); s.add_argument("text"); s.add_argument("-o", "--out"); s.set_defaults(f=cmd_qt_set)
    s = qt.add_parser("rm", help="remove a slot (later ones move up)"); s.add_argument("image"); s.add_argument("slot", type=int); s.add_argument("-o", "--out"); s.set_defaults(f=cmd_qt_rm)
    vf = sub.add_parser("vfo", help="VFO A / VFO B (the radio's two free-tuning channels)").add_subparsers(dest="vcmd", required=True)
    s = vf.add_parser("show", help="print both VFOs"); s.add_argument("image"); s.set_defaults(f=cmd_vfo_show)
    s = vf.add_parser("set", help="change one VFO"); s.add_argument("image"); s.add_argument("which", choices=["a", "b"])
    s.add_argument("--rx", type=float, metavar="MHZ"); s.add_argument("--tx", type=float, metavar="MHZ")
    s.add_argument("--mode", choices=["analog", "digital"]); s.add_argument("--power", choices=["low", "mid", "high"]); s.add_argument("--bandwidth", choices=["12.5k", "25k"])
    s.add_argument("--rx-tone", metavar="TONE|none"); s.add_argument("--tx-tone", metavar="TONE|none"); s.add_argument("-o", "--out"); s.set_defaults(f=cmd_vfo_set)
    dt = sub.add_parser("dtmf", help="DTMF signalling settings and encode entries").add_subparsers(dest="dtcmd", required=True)
    s = dt.add_parser("show", help="print the DTMF settings"); s.add_argument("image"); s.set_defaults(f=cmd_dtmf_show)
    s = dt.add_parser("set", help="change DTMF settings (dry run unless -o)"); s.add_argument("image")
    s.add_argument("--side-tone", choices=["on", "off"])
    s.add_argument("--pre-carrier", type=int, metavar="MS", help="300 to 5000 in steps of 50")
    s.add_argument("--first-digit", type=int, metavar="MS", help="100 to 1000 in steps of 50")
    s.add_argument("--send-duration", type=int, metavar="MS", help="80 to 2000 in steps of 10")
    s.add_argument("--send-interval", type=int, metavar="MS", help="80 to 2000 in steps of 10")
    s.add_argument("--auto-reset", type=int, metavar="SECONDS", help="1 to 255")
    s.add_argument("--self-id", metavar="DIGITS", help="exactly three digits")
    for opt, h in (("--ptt-up", "PTT ID up code"), ("--ptt-down", "PTT ID down code"), ("--stun", "stun code"), ("--kill", "kill code")):
        s.add_argument(opt, metavar="CODE", help=h + ", up to 16 characters from 0-9 A-D * #")
    s.add_argument("--group", choices=["off", "A", "B", "C", "D", "*", "#"]); s.add_argument("--sign", choices=["A", "B", "C", "D", "*", "#"], help="interval sign")
    s.add_argument("--answer", choices=["off", "alert_tone", "alert_tone_and_ack"]); s.add_argument("--pause", type=int, metavar="SECONDS", help="PTT ID pause: 0 (off) or 5 to 75")
    s.add_argument("--dial-min", type=int, metavar="MS", help="dial code minimum duration: 25 to 2500 in steps of 25")
    s.add_argument("--code", action="append", metavar="N=CODE", help="encode entry N (1..16); empty CODE clears it; repeatable")
    s.add_argument("-o", "--out"); s.set_defaults(f=cmd_dtmf_set)
    tt = sub.add_parser("two-tone", help="Two Tone signalling settings, decode table and encode entries").add_subparsers(dest="ttcmd", required=True)
    s = tt.add_parser("show", help="print the Two Tone settings"); s.add_argument("image"); s.set_defaults(f=cmd_tt_show)
    s = tt.add_parser("set", help="change Two Tone settings (dry run unless -o)"); s.add_argument("image")
    for opt, h in (("--pre-carrier", "0 to 5000"), ("--first-tone", "500 to 4000"), ("--second-tone", "500 to 4000"), ("--long-tone", "500 to 10000"),
                   ("--interval", "0 to 2000"), ("--polite-wait", "0 to 5000")):
        s.add_argument(opt, type=int, metavar="MS", help=h + " in steps of 100")
    for opt in ("--freq-a", "--freq-b", "--freq-c", "--freq-d"):
        s.add_argument(opt, type=float, metavar="HZ", help="288.5 to 3106.8 in steps of 0.1")
    s.add_argument("--auto-reset", type=int, metavar="SECONDS", help="1 to 255")
    s.add_argument("--idle-ack", choices=["on", "off"]); s.add_argument("--side-tone", choices=["on", "off"])
    s.add_argument("--decode", action="append", metavar="N=FORMAT,CALLTYPE,REPLY", help="decode row N (1..4); FORMAT none, A-B .. D-C or long_d; CALLTYPE none, call_alert, voice_call_alert, select_call; REPLY no or yes; repeatable")
    s.add_argument("--encode", action="append", metavar="N=NAME,TYPE,FIRST,SECOND", help="set encode entry N (1..32, the next free number adds one); TYPE dual or single; repeatable")
    s.add_argument("--encode-rm", action="append", type=int, metavar="N", help="remove encode entry N; repeatable")
    s.add_argument("-o", "--out"); s.set_defaults(f=cmd_tt_set)
    ft = sub.add_parser("five-tone", help="Five Tone signalling settings, message codes, PTT IDs and special calls").add_subparsers(dest="ftcmd", required=True)
    s = ft.add_parser("show", help="print the Five Tone settings"); s.add_argument("image"); s.set_defaults(f=cmd_ft_show)
    s = ft.add_parser("set", help="change Five Tone settings (dry run unless -o)"); s.add_argument("image")
    s.add_argument("--self-id", metavar="DIGITS", help="1 to 5 symbols from 0-9 and A-F")
    s.add_argument("--decode-standard", metavar="STD", help="zvei1, zvei2, zvei3, ccir1, ccir2, ccir3, eea or eia")
    s.add_argument("--decode-response", metavar="R", help="none, alert_tone or alert_tone_and_ack")
    s.add_argument("--pre-carrier", type=int, metavar="MS", help="300 to 5000 in steps of 50")
    s.add_argument("--auto-reset", type=int, metavar="SECONDS", help="1 to 255")
    s.add_argument("--delay-after-send", type=int, metavar="MS", help="10 to 2550 in steps of 10")
    s.add_argument("--ptt-id-pause", type=int, metavar="SECONDS", help="0 (off) or 5 to 75")
    s.add_argument("--message", action="append", metavar="N=FUNCTION,RESPONSE,CODE", help="message code N (1..8); FUNCTION squelch, all_call, emergency_alarm, stun, kill, wake_up or group_call; repeatable")
    s.add_argument("--bot", metavar="ID,STANDARD,TONE_MS", help="PTT ID start; ID up to 16 symbols (may be empty), TONE_MS 30 to 100 in steps of 10")
    s.add_argument("--eot", metavar="ID,STANDARD,TONE_MS", help="PTT ID end, same format")
    s.add_argument("--special", action="append", metavar="N=TYPE,OTHER,DELIMITER,STANDARD,TONE_MS,DATA,NAME", help="special call N (1..32); TYPE off, ani or data; DELIMITER none or A..F; repeatable")
    s.add_argument("-o", "--out"); s.set_defaults(f=cmd_ft_set)
    md = sub.add_parser("mdc1200", help="MDC1200 IDs, timing and contacts (called BDC1200 in the vendor software)").add_subparsers(dest="mdcmd", required=True)
    s = md.add_parser("show", help="print the MDC1200 settings and contacts"); s.add_argument("image"); s.set_defaults(f=cmd_md_show)
    s = md.add_parser("set", help="change MDC1200 settings (dry run unless -o)"); s.add_argument("image")
    s.add_argument("--personal-id", metavar="HEX4", help="four hex digits, 0001 to DEEE")
    s.add_argument("--group-id", metavar="HEX3", help="three hex digits, 000 to EEE")
    s.add_argument("--beep", choices=["on", "off"], help="PTT beep tone"); s.add_argument("--id-decode", choices=["on", "off"], help="PTT ID decode")
    s.add_argument("--pre-carrier", type=int, metavar="MS", help="300 to 5000 in steps of 50")
    s.add_argument("--bit-sync", type=int, metavar="N", help="bit sync length, 0 to 96")
    s.add_argument("--auto-reset", type=int, metavar="SECONDS", help="1 to 255")
    s.add_argument("--ptt-id-pause", type=int, metavar="SECONDS", help="0 (off) or 5 to 75")
    s.add_argument("--contact", action="append", metavar="N=NAME,TYPE,ID", help="set contact N (1..64, the next free number adds one); TYPE private (ID 0001-DEEE), group (E000-EFFF) or all (EFFF); repeatable")
    s.add_argument("--contact-rm", action="append", type=int, metavar="N", help="remove contact N (at least one must remain); repeatable")
    s.add_argument("-o", "--out"); s.set_defaults(f=cmd_md_set)
    ac = sub.add_parser("analog-contacts", help="the analog quick-call contact list (name and ID)").add_subparsers(dest="accmd", required=True)
    s = ac.add_parser("show", help="print the analog contacts"); s.add_argument("image"); s.set_defaults(f=cmd_ac_show)
    s = ac.add_parser("set", help="change the analog contacts (dry run unless -o)"); s.add_argument("image")
    s.add_argument("--contact", action="append", metavar="N=NAME,ID", help="set contact N (1..64, the next free number adds one); NAME 1-16 printable ASCII characters, ID 1 to 99999; names and IDs must be unique; repeatable")
    s.add_argument("--contact-rm", action="append", type=int, metavar="N", help="remove contact N (at least one must remain); repeatable")
    s.add_argument("-o", "--out"); s.set_defaults(f=cmd_ac_set)
    de = sub.add_parser("emergency", help="digital emergency systems").add_subparsers(dest="decmd", required=True)
    s = de.add_parser("show", help="print the emergency systems"); s.add_argument("image"); s.set_defaults(f=cmd_de_show)
    s = de.add_parser("set", help="change the emergency systems (dry run unless -o)"); s.add_argument("image")
    s.add_argument("--add", metavar="NAME", help="add a system (up to 8) with the vendor software's defaults")
    s.add_argument("--remove", action="append", type=int, metavar="N", help="remove system N; repeatable")
    s.add_argument("--system", type=int, metavar="N", help="the system the options below change")
    s.add_argument("--name", metavar="NAME", help="1 to 10 printable ASCII characters, unique")
    s.add_argument("--alarm-type", choices=list(codeplug.DE_ALARM_TYPES.values()))
    s.add_argument("--alarm-mode", choices=list(codeplug.DE_ALARM_MODES.values()))
    s.add_argument("--revert-channel", type=int, metavar="N", help="0 (none) or the number of a digital channel")
    s.add_argument("--retries", type=int, metavar="N", help="1 to 15")
    s.add_argument("--hot-mic", type=int, metavar="SECONDS", help="10 to 120 in steps of 10")
    s.add_argument("--alarm-calls", type=int, metavar="N", help="alarm call number, 1 to 255")
    s.add_argument("--rx-duration", type=int, metavar="SECONDS", help="10 to 120 in steps of 10")
    s.add_argument("--auto-call", choices=["on", "off"], help="auto emergency call")
    s.add_argument("-o", "--out"); s.set_defaults(f=cmd_de_set)
    ke = sub.add_parser("keys", help="encryption key slots (key bytes are never printed except by 'reveal')").add_subparsers(dest="kcmd", required=True)
    s = ke.add_parser("show", help="print the key slots: name, type, whether a key is set, and an AES fingerprint"); s.add_argument("image"); s.set_defaults(f=cmd_keys_show)
    s = ke.add_parser("set", help="add, replace, rename, retype or remove key slots (dry run unless -o)"); s.add_argument("image")
    s.add_argument("--add", metavar="NAME", help="add a slot (up to 8); needs --type"); s.add_argument("--remove", action="append", type=int, metavar="N", help="remove slot N; repeatable")
    s.add_argument("--slot", type=int, metavar="N", help="the slot the options below change")
    s.add_argument("--name", metavar="NAME", help="1 to 10 printable ASCII characters, unique")
    s.add_argument("--type", choices=list(codeplug.EK_TYPES.values()), help="none, custom (7 bytes), arc4 (5), aes128 (16), aes256 (32)")
    s.add_argument("--new-key", action="store_true", help="replace the key of --slot (read as below)")
    s.add_argument("--generate", action="store_true", help="make a random key with the system's secure generator and print it once on stderr")
    s.add_argument("--key-file", metavar="FILE", help="read the key (hex digits, first line) from FILE; otherwise DM32_KEY, otherwise a hidden prompt")
    s.add_argument("-o", "--out"); s.set_defaults(f=cmd_keys_set)
    s = ke.add_parser("reveal", help="print the stored key of one slot as hex (use deliberately)"); s.add_argument("image"); s.add_argument("slot", type=int); s.set_defaults(f=cmd_keys_reveal)
    apr = sub.add_parser("aprs", help="APRS beacon, position and digital report settings").add_subparsers(dest="apcmd", required=True)
    s = apr.add_parser("show", help="print the APRS settings"); s.add_argument("image"); s.set_defaults(f=cmd_aprs_show)
    s = apr.add_parser("set", help="change APRS settings (dry run unless -o)"); s.add_argument("image")
    s.add_argument("--send", type=int, metavar="SECONDS", help="send interval: 0 (off) or 30 to 7200 in steps of 30")
    s.add_argument("--beacon", choices=["on", "off"], help="fixed beacon")
    s.add_argument("--lat", metavar="DEG", help="latitude as text, e.g. 12.345678"); s.add_argument("--lat-dir", choices=["N", "S"])
    s.add_argument("--lon", metavar="DEG", help="longitude as text, e.g. 123.45678"); s.add_argument("--lon-dir", choices=["E", "W"])
    s.add_argument("--delay", type=int, metavar="MS", help="repeater active delay: 0 (off) or 100 to 1000 in steps of 100")
    s.add_argument("--call", choices=["private", "group"]); s.add_argument("--upload-id", type=int, metavar="DMR_ID")
    s.add_argument("--report", action="append", metavar="SLOT=CHANNEL", help="report channel slot 1..8 = channel number (0 = current channel); repeatable")
    s.add_argument("-o", "--out"); s.set_defaults(f=cmd_aprs_set)
    rm = sub.add_parser("roam", help="roaming zones and channels").add_subparsers(dest="rcmd", required=True)
    s = rm.add_parser("show", help="print the roaming setup"); s.add_argument("image"); s.set_defaults(f=cmd_roam_show)
    s = rm.add_parser("set", help="auto roaming, timer and selected zone"); s.add_argument("image"); s.add_argument("--auto", choices=["on", "off"])
    s.add_argument("--timer", type=int, metavar="MIN"); s.add_argument("--zone", type=int, metavar="N"); s.add_argument("-o", "--out"); s.set_defaults(f=cmd_roam_set)
    rc = rm.add_parser("ch", help="roaming channels").add_subparsers(dest="rccmd", required=True)
    s = rc.add_parser("add"); s.add_argument("image"); s.add_argument("name"); s.add_argument("rx", type=float, metavar="RX_MHZ"); s.add_argument("--tx", type=float, metavar="MHZ")
    s.add_argument("--cc", type=int, default=0, metavar="0-15"); s.add_argument("--slot", type=int, default=1, choices=[1, 2]); s.add_argument("-o", "--out"); s.set_defaults(f=cmd_roam_ch_add)
    s = rc.add_parser("set"); s.add_argument("image"); s.add_argument("number", type=int); s.add_argument("--name"); s.add_argument("--rx", type=float); s.add_argument("--tx", type=float)
    s.add_argument("--cc", type=int); s.add_argument("--slot", type=int, choices=[1, 2]); s.add_argument("-o", "--out"); s.set_defaults(f=cmd_roam_ch_set)
    s = rc.add_parser("rm", help="remove channels (later ones move up, zones follow)"); s.add_argument("image"); s.add_argument("numbers", help="e.g. 2,4-5")
    s.add_argument("-o", "--out"); s.set_defaults(f=cmd_roam_ch_rm)
    rz = rm.add_parser("zone", help="roaming zones").add_subparsers(dest="rzcmd", required=True)
    s = rz.add_parser("add"); s.add_argument("image"); s.add_argument("name"); s.add_argument("--channels", help="roaming channel numbers, in order, e.g. 1,3"); s.add_argument("-o", "--out"); s.set_defaults(f=cmd_roam_zone_add)
    s = rz.add_parser("set"); s.add_argument("image"); s.add_argument("number", type=int); s.add_argument("--name"); s.add_argument("--channels", help="replace the member list (empty string clears it)")
    s.add_argument("-o", "--out"); s.set_defaults(f=cmd_roam_zone_set)
    s = rz.add_parser("rm", help="remove zones (later ones move up)"); s.add_argument("image"); s.add_argument("numbers"); s.add_argument("-o", "--out"); s.set_defaults(f=cmd_roam_zone_rm)
    ok = sub.add_parser("onekey", help="One Touch Call, Fun+ and Analog Call (the one-key operation tables)").add_subparsers(dest="okcmd", required=True)
    s = ok.add_parser("show", help="print the tables"); s.add_argument("image"); s.set_defaults(f=cmd_onekey_show)
    s = ok.add_parser("set", help="change fields of one entry"); s.add_argument("image"); s.add_argument("table", choices=["otc", "fun", "ac"])
    s.add_argument("number", type=int); s.add_argument("fields", nargs="+", metavar="KEY=VALUE"); s.add_argument("-o", "--out"); s.set_defaults(f=cmd_onekey_set)
    zn = sub.add_parser("zone", help="zone operations").add_subparsers(dest="zcmd", required=True)
    s = zn.add_parser("add"); s.add_argument("image"); s.add_argument("-o", "--out"); s.add_argument("--name", required=True)
    s.add_argument("--channels"); s.set_defaults(f=cmd_zone)
    s = zn.add_parser("export", help="write the zones as a CSV"); s.add_argument("image"); s.add_argument("-o", "--out"); s.set_defaults(f=cmd_zone_export)
    s = zn.add_parser("import", help="merge a zone CSV, matching on zone name (dry run without -o)"); s.add_argument("image"); s.add_argument("file")
    s.add_argument("--replace", action="store_true", help="remove the existing zones first"); s.add_argument("-o", "--out"); s.set_defaults(f=cmd_zone_import)
    s = zn.add_parser("rm"); s.add_argument("image"); s.add_argument("ref"); s.add_argument("-o", "--out"); s.set_defaults(f=cmd_zone)
    s = zn.add_parser("addch"); s.add_argument("image"); s.add_argument("ref"); s.add_argument("channels")
    s.add_argument("-o", "--out"); s.set_defaults(f=cmd_zone)
    sh = sub.add_parser("share", help="share channels as QR codes").add_subparsers(dest="scmd", required=True)
    s = sh.add_parser("export"); s.add_argument("image"); s.add_argument("-c", "--channels", help="channel numbers, e.g. 1,3-5")
    s.add_argument("--tg", help="talk groups (index or name, comma separated)"); s.add_argument("--zones", help="zones (number or name); their channels travel along")
    s.add_argument("--contacts-file"); s.add_argument("--contact", help="DMR IDs or exact names from --contacts-file")
    s.add_argument("--png", help="write QR image(s) with this path prefix"); s.add_argument("--terminal", action="store_true")
    s.add_argument("--max-chunk", type=int, default=800); s.set_defaults(f=cmd_share_export)
    s = sh.add_parser("import"); s.add_argument("image"); s.add_argument("-o", "--out")
    s.add_argument("--code", nargs="*"); s.add_argument("--file"); s.add_argument("--zone")
    s.add_argument("--contacts", help="contacts file to merge shared contacts into"); s.add_argument("--contacts-out")
    s.set_defaults(f=cmd_share_import)
    # --- live backup / restore
    s = sub.add_parser("backup", help="back up the radio to one .dm32bak file (read-only)")
    s.add_argument("-o", "--out", required=True); s.add_argument("--contacts", action="store_true")
    s.add_argument("--encrypt", action="store_true", help="protect the file with a password (prompted, or --password-file, or DM32_BACKUP_PASSWORD)")
    s.add_argument("--password-file", help="read the password from the first line of this file"); s.set_defaults(f=cmd_backup)
    s = sub.add_parser("restore", help="restore a .dm32bak (dry run unless --yes)")
    s.add_argument("bundle"); s.add_argument("--yes", action="store_true"); s.add_argument("--contacts", action="store_true")
    s.add_argument("--include-calibration", action="store_true", help="DANGEROUS: also restore factory calibration")
    s.add_argument("--force", action="store_true"); s.add_argument("--password-file", help="password of a protected backup (first line of this file)"); s.set_defaults(f=cmd_restore)
    s = sub.add_parser("bundle-info", help="show a backup bundle's manifest"); s.add_argument("bundle")
    s.add_argument("--password-file", help="password of a protected backup (first line of this file)"); s.set_defaults(f=cmd_bundle_info)
    s = sub.add_parser("bundle-encrypt", help="protect an existing backup with a password"); s.add_argument("bundle"); s.add_argument("-o", "--out", required=True)
    s.add_argument("--password-file", help="read the password from the first line of this file"); s.set_defaults(f=cmd_bundle_encrypt)
    s = sub.add_parser("bundle-decrypt", help="remove the password protection from a backup"); s.add_argument("bundle"); s.add_argument("-o", "--out", required=True)
    s.add_argument("--password-file", help="password of the backup (first line of this file)"); s.set_defaults(f=cmd_bundle_decrypt)
    cp = sub.add_parser("contacts", help="DMR contact database").add_subparsers(dest="ccmd", required=True)
    s = cp.add_parser("read", help="read the contact database from the radio"); s.add_argument("-o", "--out", required=True)
    s.set_defaults(f=cmd_contacts_read)
    s = cp.add_parser("ls", help="list contacts"); s.add_argument("file"); s.add_argument("--search"); s.add_argument("--csv", action="store_true")
    s.set_defaults(f=cmd_contacts_ls)
    s = cp.add_parser("add"); s.add_argument("file"); s.add_argument("-o", "--out")
    s.add_argument("--name", required=True); s.add_argument("--id", type=int, required=True)
    for k in ("callsign", "city", "state", "country", "remark"): s.add_argument("--" + k)
    s.set_defaults(f=cmd_contacts_add)
    s = cp.add_parser("rm", help="remove by DMR ID or exact name"); s.add_argument("file"); s.add_argument("refs", nargs="+")
    s.add_argument("-o", "--out"); s.set_defaults(f=cmd_contacts_rm)
    s = cp.add_parser("import", help="merge a CSV (Radio ID, Callsign, Name, City, State, Country, Remarks)")
    s.add_argument("file"); s.add_argument("--csv", required=True); s.add_argument("-o", "--out")
    s.add_argument("--replace", action="store_true", help="replace the whole list instead of merging")
    s.add_argument("--skip-invalid", action="store_true"); s.set_defaults(f=cmd_contacts_import)
    s = cp.add_parser("write", help="write changed contact blocks to the radio (dry run unless --yes)")
    s.add_argument("file"); s.add_argument("--base", required=True); s.add_argument("--yes", action="store_true")
    s.set_defaults(f=cmd_contacts_write)
    a = ap.parse_args(argv)
    try:
        a.f(a)
    except (LinkError, ImageError, contacts.ContactError) as e:
        sys.exit(f"error: {e}")


if __name__ == "__main__":
    main()
