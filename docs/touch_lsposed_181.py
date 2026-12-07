# -*- coding: utf-8 -*-
"""触发 LSPosed 同步机器人：PATCH 修改 10801-1.8.1 release 的 body。
官方规则：只改附件不触发机器人，必须改动 Release 内容。
做法：读取现 body，末尾追加一个换行，PATCH 回去（内容实质不变，只增不删）。"""
import json, subprocess, urllib.request

REPO = "conanxz/AudiKeyWidget"
TAG = "10801-1.8.1"

def get_token():
    p = subprocess.run(["git", "credential", "fill"], input="protocol=https\nhost=github.com\n\n",
                       capture_output=True, text=True)
    for line in p.stdout.splitlines():
        if line.startswith("password="):
            return line.split("=", 1)[1]
    raise SystemExit("no token")

def req(method, url, body=None, token=None):
    data = json.dumps(body).encode() if body is not None else None
    r = urllib.request.Request(url, data=data, method=method)
    r.add_header("Authorization", "Bearer " + token)
    r.add_header("Accept", "application/vnd.github+json")
    if data: r.add_header("Content-Type", "application/json")
    with urllib.request.urlopen(r, timeout=120) as resp:
        raw = resp.read()
        return json.loads(raw) if raw else None

token = get_token()
rels = req("GET", f"https://api.github.com/repos/{REPO}/releases", token=token)
rel = next(x for x in rels if x["tag_name"] == TAG)
print("release id:", rel["id"], "| body len:", len(rel["body"] or ""))

new_body = (rel["body"] or "") + "\n"
req("PATCH", f"https://api.github.com/repos/{REPO}/releases/{rel['id']}",
    {"body": new_body}, token=token)
print("PATCH ok, body len:", len(new_body))
