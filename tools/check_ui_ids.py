import re
from pathlib import Path

ui = Path(r"D:\proyectos\HryFire\apps\hryfire\ui")
html = (ui / "index.html").read_text(encoding="utf-8")
js = (ui / "app.js").read_text(encoding="utf-8")
ids = set(re.findall(r'id="([^"]+)"', html))
used = set(re.findall(r"\$\('([^']+)'\)", js))
print("used not in html:", sorted(used - ids))
print("html ids:", len(ids), "used:", len(used))
