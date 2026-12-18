# -*- coding: utf-8 -*-
"""发布 1.8.3 正式版，tag = versionCode-versionName（yyyymmddNN-1.8.3）。
必须一次跑完：建 release + 传 APK。只增不删。"""
import json, subprocess, urllib.request

REPO = "conanxz/AudiKeyWidget"
TAG = "2026121014-1.8.3"
APK = "app/build/outputs/apk/debug/app-debug.apk"
ASSET = "AudiKeyWidget-1.8.3.apk"

def get_token():
    p = subprocess.run(["git", "credential", "fill"], input="protocol=https\nhost=github.com\n\n",
                       capture_output=True, text=True)
    for line in p.stdout.splitlines():
        if line.startswith("password="):
            return line.split("=", 1)[1]
    raise SystemExit("no token")

def req(method, url, body=None, token=None, headers=None, raw_data=None):
    data = raw_data if raw_data is not None else (json.dumps(body).encode() if body is not None else None)
    r = urllib.request.Request(url, data=data, method=method)
    r.add_header("Authorization", "Bearer " + token)
    r.add_header("Accept", "application/vnd.github+json")
    if body is not None: r.add_header("Content-Type", "application/json")
    if raw_data is not None: r.add_header("Content-Type", "application/vnd.android.package-archive")
    for k, v in (headers or {}).items(): r.add_header(k, v)
    with urllib.request.urlopen(r, timeout=180) as resp:
        r2 = resp.read()
        return json.loads(r2) if r2 else None

token = get_token()
body = """LSPosed 模块，需 root + LSPosed，同包名覆盖安装即可。

**1.8.3 更新：**
- 控车彻底无感：点小部件不再打开 App。App 在后台时完全不拉起，进程被杀时只唤醒进程、不启动界面。
- 网络和蓝牙都没成功时，小部件提示“请按更多打开App”，由你自己打开 App 操作，不再自动把界面弹出来。
- 小部件面板透明度可调；背景图可自定义、可一键恢复默认。
- 声明静态作用域，LSPosed 中显示为推荐应用。
- 修复续航/油量跳回几天前的旧快照（79% / 705km 那个问题）。
- 修复自动油耗虚高：14L/103km 曾被算成 17.7，现按全程里程计算。

**功能：**
- 桌面小部件：浅色/深色 × 4×2 / 2×2 共四款
- 不打开 App 查看车况：续航、油量、车外温度、电瓶电压、总里程、在线状态
- 一键解锁 / 上锁 / 寻车，蓝牙优先 + 云端兜底
- 油耗自动反推、加油检测、按钮自定义
- 小部件背景图自定义、车型名自定义、面板透明度可调

源码与发布说明见仓库 README。个人自用项目，与官方无关。"""

rel = req("POST", f"https://api.github.com/repos/{REPO}/releases",
          {"tag_name": TAG, "name": "AudiKey 1.8.3", "body": body,
           "draft": False, "prerelease": False}, token=token)
print("Release:", rel["html_url"])
upload_url = rel["upload_url"].split("{")[0] + "?name=" + ASSET
apk = open(APK, "rb").read()
a = req("POST", upload_url, token=token, raw_data=apk)
print("APK:", a["browser_download_url"], a["size"])
