import re
import sys
from pathlib import Path

sys.stdout.reconfigure(encoding="utf-8")
raw = Path(sys.argv[1]).read_bytes()
if raw[:2] in (b"\xff\xfe", b"\xfe\xff"):
    dump = raw.decode("utf-16", errors="replace")
else:
    dump = raw.decode("utf-8", errors="replace")


def block(cls):
    i = dump.find(f"Class descriptor  : 'L{cls};'")
    if i < 0:
        return ""
    j = dump.find("Class descriptor  :", i + 10)
    return dump[i:j]


for cls in sys.argv[2:]:
    b = block(cls)
    print("==", cls, "found" if b else "MISSING")
    for m in re.finditer(r"name\s+: '([^']+)'\s+type\s+: '([^']+)'", b):
        print("  ", m.group(1), m.group(2))
