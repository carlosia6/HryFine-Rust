#!/usr/bin/env python3
"""Cliente de solo lectura/descarga de esferas gratuitas de HryFine.

Uso:
    python tools/hryfine_store.py --rid 10 --shape 1 --format-id 8 --binsize 73728 --free
    python tools/hryfine_store.py --detail 13438
    python tools/hryfine_store.py --download 13120 --out store

No usa cuentas personales. Para descargar una esfera gratuita abre una sesión
anónima (UUID aleatorio), reclama la esfera con coste 0 y descarga su .bin.
No envía telemetría ni descarga esferas de pago.
"""
from __future__ import annotations

import argparse
import base64
import hashlib
import json
import os
import random
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid

BASE = "https://dial.lhzl666.com/api/"
APPID = "hfa6481b99d"
BUNDLE_ID = "3"
SIGN_KEY = "5317efb0d5949ae2144d3c8040cafdbb"
UA = (
    "Mozilla/5.0 (Linux; Android 15; Infinix X6873) AppleWebKit/537.36 "
    "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
)


def make_sign(params: dict[str, str]) -> str:
    """Firma de la app: claves ordenadas, k=v&, omite vacíos y '0', MD5 en MAYÚSCULAS."""
    parts = [
        f"{key}={params[key]}&"
        for key in sorted(params)
        if params[key] not in ("", "0", None)
    ]
    raw = "".join(parts) + "key=" + SIGN_KEY
    return hashlib.md5(raw.encode("utf-8")).hexdigest().upper()


def call(method: str, path: str, params: dict[str, str], lang: str = "es") -> dict:
    params = {k: str(v) for k, v in params.items() if v is not None}
    params.update(
        appid=APPID,
        bundle_id=BUNDLE_ID,
        lang=lang,
        nonce=str(random.randint(0, 999_999)),
        timestamp=str(int(time.time())),
    )
    params["sign"] = make_sign(params)
    query = urllib.parse.urlencode(params)
    if method == "GET":
        req = urllib.request.Request(
            BASE + path + "?" + query,
            headers={"User-Agent": UA, "Accept": "application/json"},
        )
    else:
        req = urllib.request.Request(
            BASE + path,
            data=query.encode("utf-8"),
            method="POST",
            headers={
                "User-Agent": UA,
                "Accept": "application/json",
                "Content-Type": "application/x-www-form-urlencoded",
            },
        )
    try:
        with urllib.request.urlopen(req, timeout=30) as resp:
            return json.loads(resp.read().decode("utf-8", "replace"))
    except urllib.error.HTTPError as exc:
        body = exc.read().decode("utf-8", "replace")
        raise SystemExit(f"HTTP {exc.code} en {path}: {body[:200]}") from exc


def list_faces(args: argparse.Namespace) -> None:
    params = {
        "page": args.page,
        "limit": args.limit,
        "rid": args.rid,
        "shape": args.shape,
        "format_id": args.format_id,
        "feature": args.feature,
        "is_payment": "0" if args.free else "1",
        "binsize": args.binsize,
        "sort": args.sort,
    }
    data = call("GET", "dial/get_list", params, args.lang)
    if data.get("code") != "success":
        raise SystemExit(json.dumps(data, ensure_ascii=False, indent=2))
    payload = data["data"]
    print(
        f"total={payload.get('total')} pagina={payload.get('current_page')}/"
        f"{payload.get('last_page')} por_pagina={payload.get('per_page')}"
    )
    for item in payload.get("data", []):
        alias = item.get("alias_en") or item.get("alias") or ""
        print(
            f"{item.get('id'):>6}  {item.get('title',''):<18} {alias[:26]:<26} "
            f"precio={item.get('price','?'):<7} bytes={item.get('bin_file_size','?'):<8} "
            f"thumb={item.get('thumb','')}"
        )


def detail(args: argparse.Namespace) -> None:
    data = call("GET", "dial/get_detail", {"id": args.detail}, args.lang)
    print(json.dumps(data, ensure_ascii=False, indent=2))


def decode_dial(raw: str) -> bytes:
    """StringUtils.decodeInfo + Base64Utils.decodeToBytes de HryFine 3.8.26."""
    s = raw.strip()
    # La app ofusca '=', '+' y '/' con hashes MD5 concretos antes del base64.
    for token, replacement in (("ZZ22", "="), ("Z22Z", "+"), ("XGHJ", "/")):
        s = s.replace(hashlib.md5(token.encode()).hexdigest(), replacement)
    return base64.b64decode("".join(s.split()))


def download_free(dial_id: int, out_dir: str, lang: str = "es") -> str:
    detail_data = call("GET", "dial/get_detail", {"id": str(dial_id)}, lang)
    if detail_data.get("code") != "success":
        raise SystemExit(json.dumps(detail_data, ensure_ascii=False))
    info = detail_data["data"]
    price = str(info.get("price", "1"))
    if price not in ("0.00", "0"):
        raise SystemExit(f"La esfera {dial_id} es de pago ({price}); este cliente solo descarga gratuitas.")

    login = call(
        "POST",
        "login_anonymous/login",
        {"uuid": uuid.uuid4().hex, "pid": ""},
        lang,
    )
    if login.get("code") != "success":
        raise SystemExit(f"No se pudo abrir sesión anónima: {login}")
    auth = login["data"]["authcode"]

    def with_auth(extra: dict[str, str]) -> dict[str, str]:
        p = dict(extra)
        p["authcode"] = auth
        return p

    order = call(
        "POST",
        "order/create_order_by_now",
        with_auth({"buy_num": "1", "dial_id": str(dial_id), "client": "Smartwatch"}),
        lang,
    )
    owner = call("GET", "order/get_owner_detail", with_auth({"dail_id": str(dial_id)}), lang)
    if owner.get("code") != "success":
        raise SystemExit(
            f"No se pudo obtener la esfera gratuita: {owner}. Pedido: {order.get('code')} {order.get('msg')}"
        )
    owned = owner["data"]
    url = owned.get("bin_file") or ""
    if not url:
        raise SystemExit("La tienda no devolvió bin_file.")
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=60) as resp:
        raw = resp.read().decode("ascii", "replace")
    data = decode_dial(raw)
    os.makedirs(out_dir, exist_ok=True)
    name = f"dial-{dial_id}-{owned.get('title') or info.get('title')}.bin"
    path = os.path.join(out_dir, name)
    with open(path, "wb") as fh:
        fh.write(data)
    print(
        f"OK id={dial_id} code={owned.get('title')} alias={owned.get('alias_en') or owned.get('alias')} "
        f"decoded={len(data)} bytes -> {path}"
    )
    return path


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--rid", default="10", help="deviceResolutionRatio (0-15)")
    parser.add_argument("--shape", default="1", help="deviceScreenShape (>0)")
    parser.add_argument("--format-id", default="8", help="'8' u '2' (PlatformUtils)")
    parser.add_argument("--feature", default="1F", help="'1F' o '3F' (con temperatura)")
    parser.add_argument("--binsize", default="73728", help="tamaño máximo de esfera en bytes")
    parser.add_argument("--sort", default="add_time")
    parser.add_argument("--page", default="1")
    parser.add_argument("--limit", default="20")
    parser.add_argument("--lang", default="es")
    parser.add_argument("--free", action="store_true", help="listar solo esferas gratuitas")
    parser.add_argument("--detail", type=int, help="consultar dial/get_detail de una esfera")
    parser.add_argument("--download", type=int, help="descargar una esfera gratuita y decodificar su .bin")
    parser.add_argument("--out", default="store", help="carpeta de salida para --download")
    args = parser.parse_args()

    if args.download is not None:
        download_free(args.download, args.out, args.lang)
    elif args.detail is not None:
        detail(args)
    else:
        list_faces(args)


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    main()
