"""Generate golden vectors for porting dm32 (e.g. the Kotlin core) from the SYNTHETIC codeplug.

  python tools/make_vectors.py [OUTDIR=vectors]

Writes codecs.json, share.json, expected.json next to synthetic.img / scenarios.json. A port is
correct when, for every scenario, applying the same JSON steps to the same image gives the same changed
pages and final image SHA-256, every "errors" scenario is rejected, and codecs/share decode as listed.
Never point this at a real radio image: the output would contain a personal codeplug.
"""
import hashlib, json, os, sys
sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))
from dm32.image import Image
from dm32.codeplug import Codeplug, PlanError
from dm32.codec import CodecError
from dm32 import codec, share, scenarios, transfer, contacts as C, synthetic

out = sys.argv[1] if len(sys.argv) > 1 else "vectors"
img_path = f"{out}/synthetic.img"

vec = {"freq": [[f, codec.encode_freq(f).hex()] for f in (0, 87.5, 145.35, 146.52, 432.025, 440.0, 462.5625)],
       "freq_no_tx": "ffffffff",
       "tone": [[t, codec.encode_tone(t).hex()] for t in ("67.0", "100.0", "127.3", "203.5", "250.3", "D023N", "D023I", "D754N", "D754I")],
       "tone_decode": [["ffff", None], ["0000", None], ["7312", "127.3"], ["2380", "D023N"], ["54c7", "D754I"]],
       "str16": [[s, codec.encode_str(s, 16, terminate=False).hex()] for s in ("", "A", "Channel 1", "ABCDEFGHIJKLMNOP")],
       "base45": [["AB", "BB8"], ["Hello!!", "%69 VD92EX0"], ["base-45", "UJCLQE7W581"], ["ietf!", "QED8WEX0"]]}
json.dump(vec, open(f"{out}/codecs.json", "w"), indent=1)

doc = Codeplug(Image.load(img_path)).export()
payload = share.export_channels(doc, [1, 3, 6, 27])

# ---- v2 shares: talk groups, zones, contacts (decode is normative; the import effect on the synthetic codeplug is pinned)
def v2_case(name, payload):
    d = Codeplug(Image.load(img_path)).export()
    cs = C.decode(synthetic.contacts_realistic())
    n0 = len(d["channels"])
    rep = share.import_all(d, share.decode(share.encode(payload)))
    case = {"name": name, "payload": payload, "codes": share.encode(payload), "codes_chunked": share.encode(payload, 250),
            "report": rep, "after": {"talk_groups": d["talk_groups"], "zones": d["zones"], "new_channels": d["channels"][n0:]}}
    if payload.get("ct"):
        merged, crep = C.merge_shared(cs, payload["ct"])
        case["contacts_after"] = [{k: c[k] for k in ("name", "dmr_id", "callsign", "city", "state", "country", "remark", "flag")} for c in merged]
        case["contacts_report"] = crep
    return case


_d = Codeplug(Image.load(img_path)).export()
_cs = C.decode(synthetic.contacts_realistic())
v2_cases = [
    v2_case("talk_groups", {"v": 2, "tg": [{"name": "NEW TG", "id": 9001, "type": "group"},
                                            {"name": _d["talk_groups"][0]["name"], "id": _d["talk_groups"][0]["id"], "type": _d["talk_groups"][0]["type"]},
                                            {"name": "PRIV", "id": 9002, "type": "private"}]}),
    v2_case("zone_with_channels", share.export(_d, zones=[_d["zones"][0]["name"]])),
    v2_case("mixed", share.export(_d, channels=[1], talk_groups=[_d["talk_groups"][0]["index"]], zones=[_d["zones"][1]["name"]],
                                  contacts=[_cs[0], {"name": "NEW ONE", "dmr_id": 4242, "callsign": "W1AW", "city": "Newington", "state": "", "country": "", "remark": ""}])),
    v2_case("contacts_only", {"v": 2, "ct": [{"name": "AD", "dmr_id": 900001, "city": "Elsewhere"}, {"name": "ZZ", "dmr_id": 777}]}),
]
v2_bad = [{"v": 2}, {"v": 2, "ch": []}, {"v": 2, "tg": "x"}, {"v": 3, "ch": [{}]}, {"v": 2, "zn": [{"name": "Z", "members": [0]}]},
          {"v": 2, "ch": [{"name": "a"}], "zn": [{"name": "Z", "members": [True]}]},
          {"v": 2, "ch": [{"name": "a"}], "zn": [{"name": "Z", "members": [0], "x": 1}]},
          {"v": 2, "ct": [{"name": "a", "dmr_id": 1}] * 201},
          {"v": 2, "tg": [{"name": "a", "id": i, "type": "group"} for i in range(65)]},
          {"v": 2, "ch": [{"name": "a"}], "extra": 1}]
v2_bad_import = [{"v": 2, "tg": [t]} for t in (
    {"name": "a", "id": "1", "type": "group"}, {"name": "a", "id": 1, "type": "bogus"}, {"name": "a", "id": 1},
    {"name": 5, "id": 1, "type": "group"}, {"name": "a", "id": 1, "type": "group", "x": 1})] + [
    {"v": 2, "ct": [c]} for c in (
    {"name": "a"}, {"dmr_id": 5}, {"name": "a", "dmr_id": "5"}, {"name": "a", "dmr_id": 5, "flag": 3},
    {"name": "a", "dmr_id": 5, "city": 3}, {"name": "", "dmr_id": 5}, {"name": "a", "dmr_id": 0})]
json.dump({"payload": payload, "codes": share.encode(payload), "codes_chunked": share.encode(payload, 200),
           "bad": ["", "hello", "DM32:2:1/1:ABC", "DM32:1:x/y:ABC", "DM32:1:1/1:!!!", "DM32:1:2/1:AAA"],
           "v2_cases": v2_cases, "v2_bad": [share.encode(b) for b in v2_bad], "v2_bad_import": [share.encode(b) for b in v2_bad_import]},
          open(f"{out}/share.json", "w"), indent=1)

spec = json.load(open(f"{out}/scenarios.json"))
base = Image.load(img_path)
exp = {"image_sha256": base.sha256(), "export_doc": Codeplug(base).export(), "scenarios": {}, "errors": []}
for sc in spec["scenarios"]:
    img = Image.load(img_path)
    cp = Codeplug(img); d = cp.export()
    scenarios.run(d, sc["steps"]); cp.apply(d)
    exp["scenarios"][sc["name"]] = {"changed_pages": [p for p, _, _ in img.changed_pages()], "result_sha256": img.sha256()}
for sc in spec["errors"]:
    img = Image.load(img_path)
    cp = Codeplug(img); d = cp.export()
    try:
        scenarios.run(d, sc["steps"]); cp.apply(d)
    except (PlanError, CodecError):
        exp["errors"].append(sc["name"])
    else:
        sys.exit(f"error scenario {sc['name']!r} was NOT rejected")
json.dump(exp, open(f"{out}/expected.json", "w"), indent=1)
# ---- CSV lists: the exact export text (a port must match it character for character) and its report on re-import
from dm32 import csvlists
_cd = Codeplug(Image.load(img_path)).export()
_rt = Codeplug(Image.load(img_path)).export()
json.dump({"channels_csv": csvlists.channels_to_csv(_cd), "zones_csv": csvlists.zones_to_csv(_cd),
           "channels_roundtrip": csvlists.channels_from_csv(_rt, csvlists.channels_to_csv(_cd)),
           "zones_roundtrip": csvlists.zones_from_csv(_rt, csvlists.zones_to_csv(_cd)), "roundtrip_unchanged": _rt == _cd},
          open(f"{out}/csvlists.json", "w"), indent=1)

# ---- band profiles: the table, the result per profile on the fictional codeplug, and exact boundary cases
from dm32 import bands
_edges = [{"profile": p, "tx": t, "inside": bands.inside(t, p)}
          for p in bands.PROFILES for t in (136.0, 143.99999, 144.0, 146.0, 146.00001, 148.0, 148.00001, 174.0, 174.00001,
                                            222.0, 225.0, 225.00001, 400.0, 420.0, 430.0, 440.0, 440.00001, 450.0, 450.00001, 470.0, 470.00001)]
json.dump({"profiles": {k: {"label": v[0], "ranges": v[1]} for k, v in bands.PROFILES.items()},
           "outside": {p: [c["number"] for c in bands.check(_cd, p)] for p in bands.PROFILES}, "edges": _edges},
          open(f"{out}/bands.json", "w"), indent=1)

# ---- password-protected backups: fixed salt and nonce make the bytes reproducible, so every port must match exactly
from dm32 import vault
_plain = bytes((i * 7 + 3) % 256 for i in range(777))
_pw = "p\u00e4ssw\u00f6rd \u2713 0123"
_salt, _nonce = bytes(range(16)), bytes(range(100, 112))
_enc = vault.encrypt(_plain, _pw, iterations=1000, salt=_salt, nonce=_nonce)
json.dump({"password": _pw, "iterations": 1000, "salt_hex": _salt.hex(), "nonce_hex": _nonce.hex(),
           "plain_hex": _plain.hex(), "encrypted_hex": _enc.hex(),
           "decomposed_password": __import__("unicodedata").normalize("NFD", _pw)},
          open(f"{out}/vault.json", "w"), indent=1)
# ---- contacts: inputs, edit cases with expected results, must-reject cases
import base64
b64 = lambda b: base64.b64encode(b).decode()
CSV = ("Radio ID,Callsign,Name,City,State,Country,Remarks\n900002,TT,Tango,Austin,TX,USA,renamed\n"
       "424242,W1AW,Hiram,Newington,CT,USA,\n7,K1ABC,Ann,,,,hello\nbad,K1XYZ,Nope,,,,\n")
inputs = {"blank": synthetic.contacts_blank(), "real_style": synthetic.contacts_realistic(), "hundred": synthetic.contacts_hundred()}
cases = [
    ("noop", "real_style", []),
    ("noop_blank", "blank", []),
    ("add_one", "real_style", [{"op": "add", "name": "NEW", "dmr_id": 5551234, "callsign": "W1AW", "city": "Newington"}]),
    ("add_to_blank", "blank", [{"op": "add", "name": "ONLY", "dmr_id": 42}]),
    ("remove_by_id_and_name", "hundred", [{"op": "rm", "refs": [100010, "C50"]}]),
    ("remove_all_but_one", "real_style", [{"op": "rm", "refs": ["AD", 900003]}]),
    ("grow_across_block", "hundred", [{"op": "add", "name": f"G{i}", "dmr_id": 200000 + i} for i in range(40)]),
    ("csv_merge", "real_style", [{"op": "csv", "text": CSV}]),
    ("csv_replace", "hundred", [{"op": "csv", "text": CSV.replace("bad,K1XYZ,Nope,,,,\n", ""), "replace": True}]),
]
errors = [
    ("empty_name", "real_style", [{"op": "add", "name": "", "dmr_id": 5}]),
    ("name_too_long", "real_style", [{"op": "add", "name": "x" * 16, "dmr_id": 5}]),
    ("id_zero", "real_style", [{"op": "add", "name": "z", "dmr_id": 0}]),
    ("id_too_big", "real_style", [{"op": "add", "name": "z", "dmr_id": 1 << 24}]),
    ("duplicate_id", "real_style", [{"op": "add", "name": "dup", "dmr_id": 900001}]),
    ("non_ascii", "real_style", [{"op": "add", "name": "caf\u00e9", "dmr_id": 5}]),
    ("unknown_removal", "real_style", [{"op": "rm", "refs": [123]}]),
    ("csv_no_header", "real_style", [{"op": "csv", "text": "foo,bar\n1,2\n"}]),
]
cv = {"inputs": {k: b64(v) for k, v in inputs.items()},
      "decoded": {k: C.decode(v) for k, v in inputs.items()},
      "cases": [], "errors": []}
for name, inp, steps in cases:
    old = inputs[inp]
    new = C.apply(old, C.run_steps(C.decode(old), steps))
    cv["cases"].append({"name": name, "input": inp, "steps": steps, "length": len(new), "count": C.count_of(new),
                        "changed_blocks": C.changed_blocks(old, new), "sha256": hashlib.sha256(new).hexdigest()})
for name, inp, steps in errors:
    old = inputs[inp]
    try:
        C.apply(old, C.run_steps(C.decode(old), steps))
    except C.ContactError:
        cv["errors"].append({"name": name, "input": inp, "steps": steps})
    else:
        sys.exit(f"contact error case {name!r} was NOT rejected")
json.dump(cv, open(f"{out}/contacts.json", "w"), indent=1)
print("vectors:", sorted(os.listdir(out)), len(exp["scenarios"]), "scenarios,", len(exp["errors"]), "error cases")
