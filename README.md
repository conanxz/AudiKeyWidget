# AudiKeyWidget · 奥智联数字钥匙 LSPosed 模块

> **这是一个配合「奥智联」App 使用的 LSPosed（Xposed）模块，不是一个独立 App。**
> 仓库名里的 "AudiKeyWidget" 只是历史命名；它必须依赖已安装的奥智联（`com.kdwl.audi`）
> 并通过 LSPosed 激活后才能工作。手机需要 root + LSPosed 框架。

给「奥智联」数字钥匙（`com.kdwl.audi`，2020 款奥迪 A4L）做的 LSPosed 模块 + 桌面小部件：
**不打开 App，直接在桌面看车况、一键解锁/上锁/寻车。**

模块寄生在奥智联自己的进程里，调用它原生层已有的蓝牙 SDK，所以不需要重新登录、不需要抓包重放、
也不改动系统。蓝牙控车不依赖网络；蓝牙不可用时才走云端。

> 没有 root 的设备暂时用不了本模块。若日后要覆盖无 root 场景，可考虑做独立 App
> （需自行实现原 SDK 的原生蓝牙通信层，属另一项目）。

---

## 为什么做这个

- 官方 App 每次看车况都要：解锁手机 → 找到 App → 等启动 → 等广告 → 点车况，太慢
- 蓝牙控车是基础功能（不依赖网络），远程控车是会员功能（到期时间 2028-06）
- 所以模块优先走蓝牙，蓝牙不可用才走云端，两条路都不依赖对方

## 功能

| 组件 | 内容 |
|---|---|
| 4×2 小部件（浅 / 深两套） | 续航 / 油量 / 车外温度 / 电瓶电压 / 总里程 + 解锁、锁车、寻车、更多 四个按钮 |
| 2×2 小部件（浅 / 深两套） | 续航 + 油量 + 解锁 / 锁车（紧凑数据框） |
| 标题状态点 | 绿点 = 车在线，灰点 = 离线 |
| 右上角徽章 | 每次操作的实时结果：`解锁·蓝牙 成功 0.9s` / `锁车·转网络 发送中` |

共 4 个款式：浅色 4×2、浅色 2×2、深色 4×2、深色 2×2，在桌面添加小部件时按需选择。
第二行用「电瓶电压」而非车内温度：车内温度熄火时原生层恒为 0（官方 App 自己也置空），
而电瓶电压（官方算法 `batteryVolta/10 + "V"`）熄火后仍有真实读数，低于 12.0V 会标红提醒亏电。

数据来源：优先读奥智联本地库里缓存的 `nowCarObd`（秒出），再后台用网络刷一遍最新值。

## 指令决策链

```
点按钮
  ├─ 蓝牙已连接 ────────────────→ 发蓝牙
  ├─ 蓝牙未连接
  │    ├─ 模块自己用 machineId + secret 发起 BLE 连接（有网等 2.5s / 无网等 5s）
  │    ├─ 连上 ────────────────→ 发蓝牙
  │    └─ 连不上
  │         ├─ 有网络 ──────────→ 发云端
  │         └─ 没网络 ──────────→ 直接报失败，不干等超时
  └─ 蓝牙回执 3901/3103（链接根本没建立）→ 网络补发一次
```

蓝牙报文写法已在真机确认（2026-12-01，断网纯蓝牙下锁车/寻车均 2.3 秒 onSuccess）：
明文 `btCmd`（如 `610101`）+ `netDict` 传 JSON 字符串 + `verifyPwd=true` + 不带 `nextCmd`，
与官方 App 自己点击时的报文完全一致。此写法设为默认，无需试错；
若将来官方改版导致失败，仍会自动依次尝试其余 3 种写法兜底。

## 关键实现

| 位置 | 说明 |
|---|---|
| `HookEntry.java` | 注入入口、广播接收、指令构造、蓝牙/网络双通道、车况推送 |
| `CarWidgetProvider.java` | 4×2 小部件与按钮点击 |
| `CarWidgetSmallProvider.java` | 2×2 小部件 |
| `res/layout/widget_4x2.xml` | 4×2 版式（车图 centerCrop + 圆角裁剪 + 半透明信息面板） |

技术要点：

- **Hook 入口**：`assets/xposed_init` + `AndroidManifest` 的 `xposedmodule` 声明，只对 `com.kdwl.audi` 生效
- **指令构造**：反射调 `SdkCmdConfig.getLock(boolean)` / `getCarOBD()` 拿官方指令，不硬编码报文
- **蓝牙发送**：反射调 `KDManager.sendCMD(Map, IKDBleCallBack)`，用动态代理实现回调
- **蓝牙连接**：反射调 `KDManager.contentWithMachineId(machineId, secret, callback)`
- **凭据来源**：奥智联的 uni storage 明文落在 `DCStorage` 库（`token` / `nowCarInfo.machineId` / `blueToothSecret`），模块在进程内直接读，不需要重新登录
- **数据字段的坑**：`carLocation` 实际是总里程、`realTimeOilLevel` 单位是升、`currentMileage` 恒为 0、熄火时 `interiorTemperature` 恒为 0
- **日志**：写手机本地文件而不是只靠 logcat（车和电脑不在一起，logcat 环形缓冲几分钟就冲掉）

## 构建

需要 JDK 17、Android SDK 35、Gradle 8.9。

```bash
export JAVA_HOME=/path/to/jdk-17
./gradlew assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk
```

`app/libs_xposed.jar` 是编译期依赖（Xposed API 82），运行时由 LSPosed 提供，不会打进 APK。
需要自己放到 `app/` 目录下，或改成：

```gradle
compileOnly 'de.robv.android.xposed:api:82'
```

## 安装

1. 安装 APK（模块本身没有图标，这是正常的）
2. LSPosed 里启用模块，作用域勾选「奥智联」
3. 强制停止奥智联后重新打开
4. 长按桌面 → 小部件 → 添加「奥智联车控」下的四个款式之一：
   `4×2 浅色` / `2×2 浅色` / `4×2 深色` / `2×2 深色`

## 状态

功能可用且已在真机实测：
- 蓝牙通道在断网环境下实测通过（解锁 / 上锁 / 寻车，均 2.3 秒 onSuccess），报文写法与官方 App 一致并设为默认
- 双通道：蓝牙不可用且有网络时自动走云端，两者都没有时明确报错不空等
- 四款小部件（浅/深 × 4×2/2×2）均已在桌面添加并核对渲染；车况字段：续航 614km、油量 54L(93%)、
  车外 12.5°、电瓶 12.7V、总里程 63092km、在线状态绿点，均与官方 App 一致

## 声明

个人自用项目，与奥智联官方无关。只在自己的车和自己的账号上使用。
