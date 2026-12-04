# -*- coding: utf-8 -*-
"""通过 GitHub API 创建 1.8.0 Release 并上传 APK。只新增，不删旧版。"""
import json, subprocess, urllib.request

REPO = "conanxz/AudiKeyWidget"
TAG = "1.8.1"
APK = "app/build/outputs/apk/debug/app-debug.apk"
ASSET_NAME = "AudiKey-1.8.1.apk"

def get_token():
    p = subprocess.run(["git", "credential", "fill"], input="protocol=https\nhost=github.com\n\n",
                       capture_output=True, text=True)
    for line in p.stdout.splitlines():
        if line.startswith("password="):
            return line.split("=", 1)[1]
    raise SystemExit("no token")

def req(method, url, body=None, token=None, headers=None):
    data = json.dumps(body).encode() if body is not None else None
    r = urllib.request.Request(url, data=data, method=method)
    r.add_header("Authorization", "Bearer " + token)
    r.add_header("Accept", "application/vnd.github+json")
    if data: r.add_header("Content-Type", "application/json")
    for k, v in (headers or {}).items(): r.add_header(k, v)
    with urllib.request.urlopen(r, timeout=120) as resp:
        raw = resp.read()
        return json.loads(raw) if raw else None

token = get_token()
body = """LSPosed 模块，需 root + LSPosed，同包名覆盖安装即可。

**1.8.1 更新：**
- 声明 LSPosed 静态作用域：模块详情页显示"模块声明了静态作用域"，奥智联标记为推荐应用并默认勾选。
- 1.8.0 已包含背景图自定义与面板透明度可调。

**功能：**
- 桌面小部件：浅色/深色 × 4×2 / 2×2 共四款
- 不打开 App 查看车况：续航、油量、车外温度、电瓶电压、总里程、在线状态
- 一键解锁 / 上锁 / 寻车，蓝牙优先 + 云端兜底
- 油耗自动反推、加油检测、按钮自定义

源码与发布说明见仓库 README。个人自用项目，与官方无关。"""

rel = req("POST", f"https://api.github.com/repos/{REPO}/releases",
          {"tag_name": TAG, "name": "AudiKey " + TAG, "body": body,
           "draft": False, "prerelease": False}, token)
print("Release:", rel["html_url"])
upload_url = rel["upload_url"].split("{")[0] + "?name=" + ASSET_NAME
with open(APK, "rb") as f: apk_data = f.read()
upload_req = urllib.request.Request(upload_url, data=apk_data, method="POST")
upload_req.add_header("Authorization", "Bearer " + token)
upload_req.add_header("Content-Type", "application/vnd.android.package-archive")
upload_req.add_header("Content-Length", str(len(apk_data)))
with urllib.request.urlopen(upload_req, timeout=120) as resp:
    a = json.loads(resp.read())
    print("APK uploaded:", a["browser_download_url"], a["size"], "bytes")
