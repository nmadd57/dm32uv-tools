"""Language-neutral edit scenarios: JSON step lists executed against an exported document.

Used to generate golden vectors; the Kotlin port runs the very same JSON (vectors/scenarios.json).
Step forms:
  {"set": [path...], "value": v}              set doc[path...] = v   (path items: str keys / int list indexes)
  {"update": [path...], "values": {...}, "remove": [keys]}
  {"op": name, "args": {...}}                  call a function from dm32.ops (name -> same-named function)
"""
from . import ops


def _walk(doc, path):
    for p in path:
        doc = doc[p]
    return doc


def run(doc, steps):
    for st in steps:
        if "set" in st:
            *head, last = st["set"]
            _walk(doc, head)[last] = st["value"]
        elif "update" in st:
            t = _walk(doc, st["update"])
            t.update(st.get("values", {}))
            for k in st.get("remove", []):
                t.pop(k, None)
        elif st.get("op") == "__pop_first_channel":      # delete a channel WITHOUT renumbering (must be refused)
            doc["channels"].pop(0)
        elif "op" in st:
            getattr(ops, st["op"])(doc, **st.get("args", {}))
        else:
            raise ValueError(f"bad step {st}")
