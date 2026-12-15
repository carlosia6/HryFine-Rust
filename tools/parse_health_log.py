import re
import struct
import sys
from pathlib import Path

sys.stdout.reconfigure(encoding="utf-8")
raw = Path(r"D:\proyectos\HryFire\analysis\health-probe-log.txt").read_bytes()
log = raw.decode("utf-16", errors="replace") if raw[:2] in (b"\xff\xfe", b"\xfe\xff") else raw.decode("utf-8", errors="replace")


def date_str(b0, b1):
    year = 2000 + ((b0 & 0x7F) >> 1)
    month = ((b0 & 0x01) << 3) | ((b1 & 0xE0) >> 5)
    day = b1 & 0x1F
    return f"{year:04d}-{month:02d}-{day:02d}"


for m in re.finditer(r"DF cat=0x([0-9A-F]{2}) sub=0x([0-9A-F]{2}) len=(\d+) payload=\[([0-9A-F ]*)\]", log):
    cat, sub, ln = int(m.group(1), 16), int(m.group(2), 16), int(m.group(3))
    p = bytes.fromhex(m.group(4)) if m.group(4).strip() else b""
    print(f"== cat={cat:02X} sub={sub:02X} len={ln}")
    if cat != 5:
        continue
    if sub == 0x0C and len(p) >= 12:
        print("  total:", struct.unpack_from("<III", p, 0), "date?", date_str(p[0], p[1]))
    elif sub == 0x02 and len(p) >= 2:
        print("  date:", date_str(p[0], p[1]))
        slots = []
        for i in range(24):
            off = 2 + i * 8
            if off + 8 > len(p):
                break
            st, dist, cal = struct.unpack_from("<HHI", p, off)
            if st or dist or cal:
                slots.append((i, st, dist, cal))
        print("  non-empty slots:", slots)
    elif sub == 0x04 and len(p) >= 4:
        date, pad, count = p[0], p[1], p[3]
        print("  date:", date_str(p[0], p[1]), "pad:", pad, "count:", count)
        for i in range(count):
            off = 4 + i * 8
            if off + 8 > len(p):
                break
            secs = struct.unpack_from("<I", p, off)[0]
            print(f"    rec {i}: secs={secs} ({secs//3600:02d}:{(secs//60)%60:02d}:{secs%60:02d}) b4={p[off+4]:02X} b5={p[off+5]:02X} b6={p[off+6]:02X} bpm={p[off+7]}")
    elif sub == 0x05 and len(p) >= 4:
        date, count = p[0:2], p[3]
        print("  date:", date_str(p[0], p[1]), "count:", count)
        for i in range(count):
            off = 4 + i * 8
            if off + 8 > len(p):
                break
            secs = struct.unpack_from("<I", p, off)[0]
            print(f"    rec {i}: secs={secs} b4={p[off+4]:02X} b5={p[off+5]:02X} sys={p[off+6]} dia={p[off+7]}")
    elif sub == 0x09 and len(p) >= 12:
        vals = struct.unpack_from("<HHHHH", p, 2)
        print("  date:", date_str(p[0], p[1]), "start,light,deep,end,awake =", vals)
    else:
        print("  payload:", p.hex(" "))
