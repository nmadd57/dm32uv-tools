import json, os, sys
sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))
from dm32 import synthetic
out = sys.argv[1] if len(sys.argv) > 1 else "vectors"
raw, meta = synthetic.build()
os.makedirs(out, exist_ok=True)
open(f"{out}/synthetic.img", "wb").write(raw)
json.dump(meta, open(f"{out}/manifest.json", "w"), indent=1)
print("wrote", out)
