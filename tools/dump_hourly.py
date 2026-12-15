import re
import sys
from pathlib import Path

sys.stdout.reconfigure(encoding="utf-8")
raw = Path(r"D:\proyectos\HryFire\analysis\health-probe-log.txt").read_bytes()
log = raw.decode("utf-16", errors="replace") if raw[:2] in (b"\xff\xfe", b"\xfe\xff") else raw.decode("utf-8", errors="replace")

for m in re.finditer(r"DF cat=0x([0-9A-F]{2}) sub=0x([0-9A-F]{2}) len=(\d+) payload=\[([0-9A-F ]*)\]", log):
    cat, sub, ln = int(m.group(1), 16), int(m.group(2), 16), int(m.group(3))
    p = bytes.fromhex(m.group(4)) if m.group(4).strip() else b""
    if cat == 5 and sub == 0x02:
        print("len", len(p))
        for off in range(0, len(p), 16):
            print(f"{off:3d}: {p[off:off+16].hex(' ')}")
        print("-- grouped from offset 2 (8 bytes each):")
        for i in range(24):
            off = 2 + i * 8
            chunk = p[off:off + 8]
            if off + 8 <= len(p):
                print(i, chunk.hex(" "))
    elif cat == 5 and sub == 0x09:
        print("sleep hex:", p.hex(" "))
