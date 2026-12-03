# -*- coding: utf-8 -*-
"""通过 GitHub API 创建 1.6.5 Release 并上传 APK（github.com 被 DNS 污染，走 API + uploads）。"""
import json, subprocess, urllib.request, urllib.error

REPO = "conanxz/AudiKeyWidget"
TAG = "1.6.5"
APK = "app/build/outputs/apk/debug/app-debug.apk"
ASSET_NAME = "AudiKey-1.6.5.apk"

def get_token():
    p = subprocess.run(["git", "credential", "fill"], input="protocol=https\nhost=github.com\n\n",
                       capture_output=True, text=True)
    for line in p.stdout.splitlines():
        if line.startswith("password="):
            return line.split("=", 1)[1]
    raise SystemExit("无法获取 token")

def req(method, url, body=None, token=None, headers=None):
    data = json.dumps(body).encode() if body is not None else None
    r = urllib.request.Request(url, data=data, method=method)
    r.add_header("Authorization", "Bearer " + token)
    r.add_header("Accept", "application/vnd.github+json")
    if data: r.add_header("Content-Type", "application/json")
    for k, v in (headers or {}).items(): r.add_header(k, v)
    with urllib.request.urlopen(r, timeout=60) as resp:
        raw = resp.read()
        return json.loads(raw) if raw else None

token = get_token()
body = """配合奥智联 App（com.kdwl.audi）的 LSPosed 模块，不是独立 App，需 root + LSPosed。

**1.6.5 更新：**
- 修复「奥智联进程被杀后点小部件解锁/锁车无反应」：进程冷启动期间广播接收器尚未注册，指令被静默丢弃；现在 4 秒内没收到模块回执会自动补发一次，只在确认丢失时补发，不会双重执行。
- README 换上真机截图（浅/深 × 4×2/2×2 四款）。

**功能：**
- 桌面小部件：浅色/深色 × 4×2 / 2×2 共四款
- 不打开 App 查看车况：续航、油量、车外温度、电瓶电压、总里程、在线状态
- 一键解锁 / 上锁 / 寻车，蓝牙优先 + 云端兜底
- 油耗自动反推、加油检测、按钮自定义

源码与发布说明见仓库 README。个人自用项目，与奥智联官方无关。"""

rel = req("POST", f"https://api.github.com/repos/{REPO}/releases",
          {"tag_name": TAG, "name": "AudiKey 1.6.5", "body": body,
           "draft": False, "prerelease": False}, token)
print("Release 创建:", rel["html_url"])
upload_url = rel["upload_url"].split("{")[0] + "?name=" + ASSET_NAME
with open(APK, "rb") as f: apk_data = f.read()
upload_req = urllib.request.Request(upload_url, data=apk_data, method="POST")
upload_req.add_header("Authorization", "Bearer " + token)
upload_req.add_header("Content-Type", "application/vnd.android.package-archive")
upload_req.add_header("Content-Length", str(len(apk_data)))
with urllib.request.urlopen(upload_req, timeout=120) as resp:
    a = json.loads(resp.read())
    print("APK 上传成功:", a["browser_download_url"], a["size"], "bytes")
