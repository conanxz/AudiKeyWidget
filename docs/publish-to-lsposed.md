# 发布到 LSPosed 官方模块仓库 · 操作手册

> 结论：官方仓库不是"上传 APK 的地方"，而是一组 GitHub 仓库。
> LSPosed 管理器「仓库」页从 `modules.lsposed.org` 读取
> `Xposed-Modules-Repo/<包名>` 仓库的 **Release**。
> 流程 = ① 提交申请 Issue → ② 官方建仓库并邀请你 → ③ 在自己仓库发 Release，官方自动同步。

## 〇、发布前检查清单（对照本项目现状）

| 官方要求 | 本项目现状 | 待办 |
|---|---|---|
| 包名符合 `io.github.<用户名>.*`（或自有域名 + TXT 验证） | `io.github.conanxz.audikeywidget` ✗ | **必须改包名**（见下） |
| 公开 GitHub 仓库，description 非空 | 代码只在本地 git | 解封后 `gh repo create` 并 push |
| ≥1 个 Release，tag = `versionCode-versionName`（如 `10605-1.6.5`），带 APK 资产 | 无 Release，当前只有 debug 签名 | 配 release 签名后发首个 Release |
| APK 用**固定 keystore** 签名（否则用户无法覆盖升级） | 未配置 signingConfig | 生成 keystore 并配置 |
| README.md（用途/安装/限制） | 已有（含效果图） | 可选：补英文简述 |
| module 元数据（xposedmodule 声明） | manifest 已有 | 无需改 |

## 一、改包名（一次性，趁还没外部用户现在做最便宜）

官方要求包名归你控制，二选一：

- **方案 A（推荐，标准通道）**：`io.github.<你的GitHub用户名>.audikeywidget`，无需额外验证，人工审核。
- **方案 B（快审通道）**：你有 `yyj.ac.cn`，可用 `cn.yyj.audikeywidget` 之类的自有域名包名，
  在域名根加 TXT 记录 `lsposed-modules-repo-verification=<GitHub用户名>` 可加速验证。

改法：`app/build.gradle` 的 `namespace` + `applicationId`，全项目 `io.github.conanxz.audikeywidget` 包名与
目录同步重命名（含 `xposed_init`、`HookEntry` 里的广播 action 字符串，注意 SettingsActivity 的
组件名也随 namespace 变）。**改包名 = 手机上卸载旧版重装**，新签名用固定 keystore 后不会再折腾。

## 二、固定签名 keystore

```bash
D:/AndroidDev/jdk-17.0.21.1+2/bin/keytool -genkeypair -v \
  -keystore app/audikey.keystore -alias audikey -keyalg RSA -keysize 2048 \
  -validity 10950
```

`app/build.gradle` 加（keystore 密码自行填，keystore 文件和密码务必备份）：

```gradle
signingConfigs {
    release {
        storeFile file('audikey.keystore')
        storePassword '<密码>'
        keyAlias 'audikey'
        keyPassword '<密码>'
    }
}
buildTypes {
    release {
        minifyEnabled false
        signingConfig signingConfigs.release
    }
}
```

> **丢 keystore = 丢用户**：以后所有人无法覆盖升级，只能卸载重装。

## 三、发首个 Release

```bash
# 假设版本已升到 versionCode=10605 / versionName=1.6.5
./gradlew assembleRelease
# 产物：app/build/outputs/apk/release/app-release.apk

git tag 10605-1.6.5
git push origin 10605-1.6.5
gh release create 10605-1.6.5 app/build/outputs/apk/release/app-release.apk \
  --title "1.6.5" --notes "修复进程被杀后点小部件无响应（送达确认补发）；新增效果图"
```

tag 必须是 `版本Code-版本名` 格式；**只替换 Release 附件不触发官方同步**，每次发版要新建 Release。

## 四、提交收录申请

1. 打开 <https://modules.lsposed.org/submission> → 选 **"I'd like to Submit a new package"**；
2. Package name 填新包名；Submit on GitHub 会跳到 `Xposed-Modules-Repo/submission` 的预填 Issue；
3. 在 Issue 里补充以下内容后提交（人工审核，一般数天到数周）：

```text
Package name: io.github.<你的GitHub用户名>.audikeywidget

Module name: AudiKeyWidget (奥智联车控小部件)

Description:
An LSPosed (Xposed API 82) module that adds home-screen widgets (4x2 / 2x2, light & dark)
for the "奥智联" digital key app (com.kdwl.audi). It runs inside the host app's process,
reuses its native BLE SDK via reflection, and lets users view car status (range, fuel,
battery voltage, mileage, online state) and trigger unlock / lock / locate / refresh
directly from widgets — no need to open the app. BLE-first with cloud fallback;
cold-start commands are protected by a delivery-confirmation resend.

Source: https://github.com/<你的GitHub用户名>/AudiKeyWidget
Latest release (APK attached): https://github.com/<你的GitHub用户名>/AudiKeyWidget/releases

Verified on Android 14 / MIUI, Audi A4L 2020 with com.kdwl.audi.
Scope: com.kdwl.audi (static). Personal-use project for my own car/account; source is open.
```

4. 审核通过后 XposedBot 会建 `Xposed-Modules-Repo/<包名>` 仓库并邮件邀请你，
   接受邀请即可成为该仓库维护者；去网页端把该仓库 **description 设为模块显示名**
   （空 description 会导致索引器跳过；**API token 权限不足，必须在网页改**）。
   官方权威说明见 <https://github.com/Xposed-Modules-Repo/submission#important-notes>
   与 <https://modules.lsposed.org/submission/>，不要靠邻仓时间反推。两条硬规则原文：
   - "If your repository is incomplete, it won't be shown" —— 仓库不完整（含 description 为空）就完全不显示；
   - "Update of your repository will automatically trigger build and be shown in 3 working days" ——
     3 个工作日是**兜底期限**，超过才需要去 Issue 追问，不是 requirement 说必须等这么久。
   实测（2026-12-03）：索引重建一般几十分钟一轮，description 设好后下一轮通常就收录。
   因此 **description 要在建仓后第一时间设好**，晚设几分钟跨过抓取窗口就要多等一轮。
   本项目 16:33 核实已收录：模块页 HTTP 200，module-list/1.json 第 1 页可见。

## 五、之后每次发版

只在自己的仓库发 Release（tag = `版本Code-版本名`、带 APK），官方机器人同步到
`Xposed-Modules-Repo/<包名>` 仓库，再由 `modules.lsposed.org` 定时重建索引。
首页直接标注 `generated from GitHub releases on <时间>`，可直接核对索引新鲜度。
`versionCode` 必须递增，否则不触发更新。发布到官方仓库≠立刻出现在 App，索引重建有延迟；
**不要只替换 Release 附件**（官方原话：editing only the release asset won't trigger the bot），
要改动 Release 内容或新建 Release。

## 六、常见坑

- 包名和签名一旦发布就**不能再换**——所以第一步（改包名 + 固定 keystore）要在上架前做完；
- beta 版：versionName 带 `-alpha` / `-beta` 的 Release 会被官方归入 beta 通道；
- 分发走官方 CDN（assets.lsposed.org），不用自己管带宽；
- 酷安/其他渠道与官方仓库无关，可并行发。
