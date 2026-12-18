# -*- coding: utf-8 -*-
"""官方规则：LSPosed 模块仓库 (Xposed-Modules-Repo/<包名>) 的 release 必须直接建在这里，
机器人只负责纠正 tag，不存在从源仓库同步的机器人。
1.8.4：在本仓库新建 release + 上传 APK 一次跑完。"""
import json, subprocess, urllib.request

REPO = "Xposed-Modules-Repo/io.github.conanxz.audikeywidget"
TAG = "2026121801-1.8.4"
APK = "app/build/outputs/apk/debug/app-debug.apk"
ASSET = "AudiKeyWidget-1.8.4.apk"

def get_token():
    p = subprocess.run(["git", "credential", "fill"], input="protocol=https\nhost=github.com\n\n",
                       capture_output=True, text=True)
    for line in p.stdout.splitlines():
        if line.startswith("password="):
            return line.split("=", 1)[1]
    raise SystemExit("no token")

def req(method, url, body=None, token=None, raw_data=None):
    data = raw_data if raw_data is not None else (json.dumps(body).encode() if body is not None else None)
    r = urllib.request.Request(url, data=data, method=method)
    r.add_header("Authorization", "Bearer " + token)
    r.add_header("Accept", "application/vnd.github+json")
    if body is not None: r.add_header("Content-Type", "application/json")
    if raw_data is not None: r.add_header("Content-Type", "application/vnd.android.package-archive")
    with urllib.request.urlopen(r, timeout=180) as resp:
        r2 = resp.read()
        return json.loads(r2) if r2 else None

token = get_token()
body = """**1.8.4 更新：**
- 修复油耗采样记录条数不够：原上限 50 条（不到一箱油就记满），放宽到 300 条。
- 修复历史采样被悄悄删掉（50 条掉到 46 条）：14 天时间窗口现在只用于油耗计算，不再删除历史记录。
- 采样适当降频：距上一条记录里程增长不足 5km 不再新增，同样条数能覆盖更长里程。

**功能：**
- 桌面小部件：浅色/深色 × 4×2 / 2×2 共四款
- 不打开 App 查看车况：续航、油量、车外温度、电瓶电压、总里程、在线状态
- 一键解锁 / 上锁 / 寻车，蓝牙优先 + 云端兜底
- 油耗自动反推、加油检测、按钮自定义
- 小部件背景图自定义、车型名自定义、面板透明度可调"""

rel = req("POST", f"https://api.github.com/repos/{REPO}/releases",
          {"tag_name": TAG, "name": "1.8.4", "body": body,
           "draft": False, "prerelease": False}, token=token)
print("Release:", rel["html_url"])
upload_url = rel["upload_url"].split("{")[0] + "?name=" + ASSET
apk = open(APK, "rb").read()
a = req("POST", upload_url, token=token, raw_data=apk)
print("APK:", a["browser_download_url"], a["size"])
