# -*- coding: utf-8 -*-
"""通过 GitHub API 向 Xposed-Modules-Repo/submission 提交新模块申请 Issue。"""
import json, subprocess, urllib.request

REPO = "Xposed-Modules-Repo/submission"
TITLE = "[submission] io.github.conanxz.audikeywidget"

BODY = """## 模块信息

- **Package name**: `io.github.conanxz.audikeywidget`
- **Module name**: AudiKeyWidget · 奥智联车控小部件
- **Source**: https://github.com/conanxz/AudiKeyWidget
- **Latest release (APK attached)**: https://github.com/conanxz/AudiKeyWidget/releases/tag/10605-1.6.5
- **Target app**: `com.kdwl.audi`（奥智联，2020 款奥迪 A4L 数字钥匙）

## 简介 / Description (中文)

这是一个配合「奥智联」App 使用的 LSPosed 模块 + 桌面小部件，**不是独立 App**，需要 root + LSPosed，
并把作用域勾选「奥智联」。模块寄生在奥智联进程内，通过反射调用其原生蓝牙 SDK，
无需重新登录、无需抓包重放、不改动系统。

功能：
- 四款桌面小部件（浅/深 × 4×2/2×2），不打开 App 直接看车况：续航、油量、车外温度、电瓶电压、总里程、在线状态
- 一键解锁 / 上锁 / 寻车，蓝牙优先 + 云端兜底；进程被杀后点按钮会自动补发指令
- 油耗自动反推、加油检测、按钮自定义、点击刷新无感唤醒

蓝牙控车在断网环境真机实测通过（解锁/上锁/寻车均约 2.3 秒 onSuccess）。

## Description (English)

An LSPosed module for the "奥智联" digital-key app (`com.kdwl.audi`, Audi A4L 2020).
It is **not a standalone app**: root + LSPosed required, scope = `com.kdwl.audi`.
The module runs inside the host process and reflects into its native BLE SDK, so no
re-login, no packet replay, no system modification.

Features: four home-screen widgets (light/dark × 4x2/2x2) showing range, fuel, outside
temperature, battery voltage, mileage and online status without opening the app;
one-tap unlock / lock / locate over BLE with cloud fallback; auto fuel-consumption
estimation and refuel detection. BLE control verified on-device with network disabled.

## 验证环境 / Verification

- Android 14 / MIUI, 奥智联 `com.kdwl.audi`, 2020 Audi A4L
- Xposed API 82 (libs_xposed.jar compileOnly), minSdk 28 / targetSdk 35
- 源码、构建说明、真机截图均在主仓库 README
- 个人自用项目，与奥智联官方无关；仅用于本人车辆与账号

请审核收录，谢谢。
"""

def get_token():
    p = subprocess.run(["git", "credential", "fill"], input="protocol=https\nhost=github.com\n\n",
                       capture_output=True, text=True)
    for line in p.stdout.splitlines():
        if line.startswith("password="):
            return line.split("=", 1)[1]
    raise SystemExit("no token")

token = get_token()
data = json.dumps({"title": TITLE, "body": BODY}).encode()
r = urllib.request.Request(f"https://api.github.com/repos/{REPO}/issues", data=data, method="POST")
r.add_header("Authorization", "Bearer " + token)
r.add_header("Accept", "application/vnd.github+json")
r.add_header("Content-Type", "application/json")
with urllib.request.urlopen(r, timeout=60) as resp:
    issue = json.loads(resp.read())
    print("Issue 已提交:", issue["html_url"])
    print("编号:", issue["number"], "标题:", issue["title"])
