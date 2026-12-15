import sys
from pathlib import Path

sys.stdout.reconfigure(encoding="utf-8")
path = Path(sys.argv[1])
needle = sys.argv[2]
ctx = int(sys.argv[3]) if len(sys.argv) > 3 else 3
lines = path.read_text(encoding="utf-16" if path.read_bytes()[:2] in (b"\xff\xfe", b"\xfe\xff") else "utf-8", errors="replace").split("\n")
count = 0
for i, line in enumerate(lines):
    if needle in line:
        print("----", i + 1)
        for j in range(max(0, i - ctx), min(len(lines), i + ctx + 1)):
            print(lines[j][:220])
        count += 1
        if count >= 12:
            break
print("matches shown:", count)
