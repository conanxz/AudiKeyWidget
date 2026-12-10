# -*- coding: utf-8 -*-
"""官方规则：LSPosed 模块仓库 (Xposed-Modules-Repo/<包名>) 的 release 必须直接建在这里，
机器人只负责纠正 tag，不存在从源仓库同步的机器人。
正确做法 = 在本仓库新建 release + 上传 APK 一次跑完（源仓库可另发一份给普通用户，互不相干）。"""
import json, subprocess, urllib.request

REPO = "Xposed-Modules-Repo/io.github.conanxz.audikeywidget"
TAG = "2026120701-1.8.2"
APK = "app/build/outputs/apk/debug/app-debug.apk"
ASSET = "AudiKeyWidget-1.8.2.apk"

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
body = """**1.8.2 更新：**
- 新增“历史采样记录”二级页：全部采样记录可滚动查看，设置页保持紧凑。
- 新增简算核对：全程净耗油 ÷ 全程里程，自动油耗可手工验证。
- 修复自动油耗虚高：油表为整数升，油量读数未变的短途段里程此前被整段剔除（例：14L/103km 曾被算成 17.7），现里程全量计入。
- versionCode 改用日期编码（yyyymmddNN，当天内第几次发布）。

**功能：**
- 桌面小部件：浅色/深色 × 4×2 / 2×2 共四款
- 不打开 App 查看车况：续航、油量、车外温度、电瓶电压、总里程、在线状态
- 一键解锁 / 上锁 / 寻车，蓝牙优先 + 云端兜底
- 油耗自动反推、加油检测、按钮自定义
- 小部件背景图自定义、车型名自定义、面板透明度可调"""

rel = req("POST", f"https://api.github.com/repos/{REPO}/releases",
          {"tag_name": TAG, "name": "1.8.2", "body": body,
           "draft": False, "prerelease": False}, token=token)
print("Release:", rel["html_url"])
upload_url = rel["upload_url"].split("{")[0] + "?name=" + ASSET
apk = open(APK, "rb").read()
a = req("POST", upload_url, token=token, raw_data=apk)
print("APK:", a["browser_download_url"], a["size"])
