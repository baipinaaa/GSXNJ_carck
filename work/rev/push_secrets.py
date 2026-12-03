#!/usr/bin/env python3
"""把签名材料写入 GitHub 仓库 Secrets（libsodium sealed box 加密）。

用 GitHub 仓库公钥加密后上传，明文不会经过网络，也不会落进 git 历史。

用法（密码全部走环境变量，不硬编码）：
    export GH_PAT=github_pat_xxx
    export SIGNING_STORE_PASSWORD=...
    export SIGNING_KEY_PASSWORD=...
    export SIGNING_KEY_ALIAS=vpgcrack
    python push_secrets.py
"""
import base64
import json
import os
import sys
import urllib.request

import nacl.public

TOKEN = os.environ["GH_PAT"]
REPO = os.environ.get("GH_REPO", "baipinaaa/GSXNJ_carck")
API = "https://api.github.com"


def call(method, path, data=None):
    url = API + path
    body = json.dumps(data).encode() if data is not None else None
    req = urllib.request.Request(url, data=body, method=method)
    req.add_header("Authorization", "Bearer " + TOKEN)
    req.add_header("Accept", "application/vnd.github+json")
    req.add_header("X-GitHub-Api-Version", "2022-11-28")
    if body:
        req.add_header("Content-Type", "application/json")
    try:
        with urllib.request.urlopen(req) as r:
            raw = r.read()
            return r.status, (json.loads(raw) if raw else None)
    except urllib.error.HTTPError as e:
        return e.code, json.loads(e.read() or b"{}")


def put_secret(name, value):
    status, pk = call("GET", f"/repos/{REPO}/actions/secrets/public-key")
    if status != 200:
        print(f"!! 取公钥失败 {status} {pk}", file=sys.stderr)
        return False

    pub = nacl.public.PublicKey(base64.b64decode(pk["key"]))
    sealed = nacl.public.SealedBox(pub).encrypt(value.encode())
    payload = {
        "encrypted_value": base64.b64encode(sealed).decode(),
        "key_id": pk["key_id"],
    }
    status, resp = call("PUT", f"/repos/{REPO}/actions/secrets/{name}", payload)
    ok = status in (201, 204)
    print(f"{'OK ' if ok else '!! '}{name} -> HTTP {status}")
    return ok


def main():
    keystore_path = os.environ.get("SIGNING_KEYSTORE_B64_FILE", "release.jks.b64")
    keystore_b64 = open(keystore_path).read().strip()
    secrets = {
        "SIGNING_KEYSTORE_BASE64": keystore_b64,
        "SIGNING_STORE_PASSWORD": os.environ["SIGNING_STORE_PASSWORD"],
        "SIGNING_KEY_ALIAS": os.environ.get("SIGNING_KEY_ALIAS", "vpgcrack"),
        "SIGNING_KEY_PASSWORD": os.environ["SIGNING_KEY_PASSWORD"],
    }
    all_ok = True
    for k, v in secrets.items():
        all_ok &= put_secret(k, v)

    status, lst = call("GET", f"/repos/{REPO}/actions/secrets")
    if status == 200:
        print("\n当前仓库 Secrets:")
        for s in lst.get("secrets", []):
            print(f"  - {s['name']}  (更新于 {s['updated_at']})")
    return 0 if all_ok else 1


if __name__ == "__main__":
    sys.exit(main())
