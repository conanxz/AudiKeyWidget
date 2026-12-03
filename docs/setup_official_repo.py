# -*- coding: utf-8 -*-
"""一次性填充 LSPosed 官方索引仓库：description / README.md / SUMMARY / SOURCE_URL / Release APK。
仓库结构参照已收录模块（Xposed-Modules-Repo/<包名>）：只放元数据 + Release，不放源码。
可重复运行：已存在的概念文件会更新（带 sha），已存在的 Release tag 会跳过。
"""
import json, subprocess, urllib.request, urllib.error, base64

REPO = "Xposed-Modules-Repo/io.github.conanxz.audikeywidget"
DESC = "AudiKeyWidget · 奥智联车控小部件"
TAG = "10605-1.6.5"
APK = "app/build/outputs/apk/debug/app-debug.apk"
ASSET = "AudiKeyWidget-1.6.5.apk"
IMG = "https://raw.githubusercontent.com/conanxz/AudiKeyWidget/main/docs/img/widgets_real.png"
SOURCE = "https://github.com/conanxz/AudiKeyWidget"

SUMMARY = "奥智联数字钥匙桌面小部件：不打开 App 看车况、一键解锁/上锁/寻车（蓝牙优先，云端兜底）。"

README = f"""# AudiKeyWidget · 奥智联车控小部件

> 配合「奥智联」数字钥匙（`com.kdwl.audi`，2020 款奥迪 A4L）的 **LSPosed 模块**，不是独立 App。
> 需 root + LSPosed 激活，仅对奥智联生效。

**不打开 App，直接在桌面看车况、一键解锁 / 上锁 / 寻车。**

![四款小部件 · 真机截图]({IMG})

模块寄生在奥智联自己的进程里，反射调用它原生层的蓝牙 SDK，不需重新登录、不抓包重放、不改系统。
蓝牙控车不依赖网络；蓝牙不可用时才走云端。

## 功能

| 组件 | 内容 |
|---|---|
| 4×2 小部件（浅 / 深） | 续航 / 油量 / 车外温度 / 电瓶电压 / 总里程 + 解锁、锁车、寻车、更多 |
| 2×2 小部件（浅 / 深） | 续航 + 油量 + 解锁 / 锁车 |
| 标题状态点 | 绿点 = 在线，灰点 = 离线 |
| 右上角徽章 | 实时操作结果，如 `解锁·蓝牙 成功 0.9s` |

指令决策链：蓝牙直连 → 模块自连 BLE → 云端兜底 → 蓝牙回执失败时网络补发。
进程被杀后点按钮会自动拉起奥智联并补发指令（冷启动竞态修复）。

## 安装

1. 安装本模块 APK（无图标，正常）
2. LSPosed 里启用模块，作用域勾选「奥智联」
3. 强制停止奥智联后重新打开
4. 长按桌面 → 小部件 → 添加「奥智联车控」四款之一

> 新包名 `io.github.conanxz.audikeywidget` 与旧版 `com.audikey.widget` 不兼容：需卸载旧版重装，小部件重新添加。

## 源码 / 反馈

[{SOURCE}]({SOURCE})

个人自用项目，与奥智联官方无关。
"""


def get_token():
    p = subprocess.run(["git", "credential", "fill"],
                       input="protocol=https\nhost=github.com\n\n",
                       capture_output=True, text=True)
    for line in p.stdout.splitlines():
        if line.startswith("password="):
            return line.split("=", 1)[1]
    raise SystemExit("no token")


TOKEN = get_token()


def api(method, path, body=None, allow_404=False):
    url = "https://api.github.com" + path
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(url, data=data, method=method)
    req.add_header("Authorization", "Bearer " + TOKEN)
    req.add_header("Accept", "application/vnd.github+json")
    if data:
        req.add_header("Content-Type", "application/json")
    try:
        with urllib.request.urlopen(req, timeout=120) as resp:
            out = resp.read()
            return json.loads(out) if out else None
    except urllib.error.HTTPError as e:
        if allow_404 and e.code == 404:
            return None
        raise SystemExit(f"API {method} {path} 失败: {e.code} {e.read().decode()[:300]}")


# 1. description（空 description 会导致索引器跳过该模块；需 admin 权限，token 只有 maintain 则跳过并提示）
try:
    api("PATCH", f"/repos/{REPO}", {"description": DESC})
    print("description:", DESC)
except SystemExit as e:
    print("!! description 设置失败（token 无 admin 权限），请在网页端手动设置：", DESC)

# 2. 元数据文件（存在则更新，需带 sha）
for path, content in [("README.md", README), ("SUMMARY", SUMMARY), ("SOURCE_URL", SOURCE + "\n")]:
    body = {"message": "docs: module metadata", "content": base64.b64encode(content.encode()).decode(), "branch": "main"}
    cur = api("GET", f"/repos/{REPO}/contents/{path}", allow_404=True)
    if cur:
        body["sha"] = cur["sha"]
    api("PUT", f"/repos/{REPO}/contents/{path}", body)
    print(f"[{'UPD' if cur else 'NEW'}] {path} ({len(content)} chars)")

# 3. Release APK（tag = versionCode-versionName）
rels = api("GET", f"/repos/{REPO}/releases")
if any(r["tag_name"] == TAG for r in rels):
    print("Release 已存在，跳过:", TAG)
else:
    rel = api("POST", f"/repos/{REPO}/releases", {
        "tag_name": TAG, "name": "AudiKeyWidget 1.6.5",
        "body": "修复进程被杀后点小部件无响应（送达确认补发）；新增真机效果图。新包名版。",
        "draft": False, "prerelease": False})
    print("Release:", rel["html_url"])
    upload_url = rel["upload_url"].split("{")[0] + "?name=" + ASSET
    with open(APK, "rb") as f:
        apk = f.read()
    u = urllib.request.Request(upload_url, data=apk, method="POST")
    u.add_header("Authorization", "Bearer " + TOKEN)
    u.add_header("Content-Type", "application/vnd.android.package-archive")
    u.add_header("Content-Length", str(len(apk)))
    with urllib.request.urlopen(u, timeout=120) as resp:
        a = json.loads(resp.read())
        print("APK:", a["browser_download_url"], a["size"], "bytes")
