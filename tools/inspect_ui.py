import re
import sys
from pathlib import Path

sys.stdout.reconfigure(encoding="utf-8")
for name in sys.argv[1:]:
    p = Path(name)
    s = p.read_text(encoding="utf-8", errors="replace")
    print("==", p.name, len(s))
    for node in re.findall(r"<node[^>]*>", s):
        fields = dict(re.findall(r'([a-zA-Z-]+)="([^"]*)"', node))
        t = fields.get("text", "")
        cls = fields.get("class", "")
        rid = fields.get("resource-id", "")
        if t or "WebView" in cls:
            print(repr(t)[:150], cls[-45:], rid, fields.get("bounds", ""))
