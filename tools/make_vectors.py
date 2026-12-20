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
from dm32 import codec, share, scenarios, transfer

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
json.dump({"payload": payload, "codes": share.encode(payload), "codes_chunked": share.encode(payload, 200),
           "bad": ["", "hello", "DM32:2:1/1:ABC", "DM32:1:x/y:ABC", "DM32:1:1/1:!!!", "DM32:1:2/1:AAA"]},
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
print("vectors:", sorted(os.listdir(out)), len(exp["scenarios"]), "scenarios,", len(exp["errors"]), "error cases")
