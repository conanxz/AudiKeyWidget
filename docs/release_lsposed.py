# -*- coding: utf-8 -*-
"""发布 LSPosed 仓库规范 tag: versionCode-versionName (10605-1.6.5)，新包名 APK。"""
import json, subprocess, urllib.request

REPO = "conanxz/AudiKeyWidget"
TAG = "10605-1.6.5"
APK = "app/build/outputs/apk/debug/app-debug.apk"
ASSET = "AudiKeyWidget-1.6.5.apk"

def get_token():
    p = subprocess.run(["git", "credential", "fill"], input="protocol=https\nhost=github.com\n\n",
                       capture_output=True, text=True)
    for line in p.stdout.splitlines():
        if line.startswith("password="):
            return line.split("=", 1)[1]
    raise SystemExit("no token")

def req(method, url, body, token, headers=None):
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
body = """配合奥智联 App（com.kdwl.audi）的 LSPosed 模块，不是独立 App，需 root + LSPosed。

**此版为新包名 io.github.conanxz.audikeywidget（LSPosed 官方仓库提交用），与旧版 com.audikey.widget 不兼容：需卸载旧版重装，桌面小部件要重新添加。**

功能与 1.6.5 相同：
- 桌面小部件：浅色/深色 × 4×2 / 2×2 共四款
- 不打开 App 查看车况：续航、油量、车外温度、电瓶电压、总里程、在线状态
- 一键解锁 / 上锁 / 寻车，蓝牙优先 + 云端兜底
- 进程被杀后点按钮自动补发指令（冷启动竞态修复）
- 油耗自动反推、加油检测、按钮自定义

个人自用项目，与奥智联官方无关。源码与说明见仓库 README。"""

rel = req("POST", f"https://api.github.com/repos/{REPO}/releases",
          {"tag_name": TAG, "name": "AudiKeyWidget 1.6.5 (LSPosed repo)", "body": body,
           "draft": False, "prerelease": False}, token)
print("Release:", rel["html_url"])
upload_url = rel["upload_url"].split("{")[0] + "?name=" + ASSET
apk = open(APK, "rb").read()
u = urllib.request.Request(upload_url, data=apk, method="POST")
u.add_header("Authorization", "Bearer " + token)
u.add_header("Content-Type", "application/vnd.android.package-archive")
u.add_header("Content-Length", str(len(apk)))
with urllib.request.urlopen(u, timeout=120) as resp:
    a = json.loads(resp.read())
    print("APK:", a["browser_download_url"], a["size"])
