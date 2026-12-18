package io.github.conanxz.audikeywidget;

import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static de.robv.android.xposed.XposedHelpers.findClass;

/**
 * LSPosed 模块入口 —— 奥智联(com.kdwl.audi) 控车增强。
 *
 * v4.0：蓝牙是基础通道（官方本来就支持纯蓝牙控车，不依赖网络），网络只是 VIP 远程通道。
 *       所以蓝牙必须能真正发出去，不能靠网络兜底混过去。
 *
 * 决策链（一次只发一条指令）：
 *   ① 查蓝牙状态：连着 → 蓝牙发
 *   ② 没连 → 模块自己用 machineId + secret 直连（最多 2.8s，状态显示"连接蓝牙中"）
 *   ③ 连上 → 蓝牙发；连不上 → 有网络走网络，没网络直接报失败（不干等超时）
 *   ④ 蓝牙报文有 4 种可能写法，发失败会自动换下一种重试（最多 4 次），成功的那次记下来
 *      长期用；回执 code=3901/3103（根本没连上）才补发网络，其余错误只报告不重发网络
 *
 * 报文写法依据官方 App 实测抓到的 Map（11:05:40）：
 *   {btCmd=610100 明文, netDict={"flag":0} 字符串, verifyPwd=true, cmdType=97, 无 nextCmd}
 *   原生 KDUniManagersUtil.sendCommand 里会把 btCmd 丢给 SdkCmdConfig.getDecryptData 做比对，
 *   但真正下发用的是 map 原值；字段类型不对会抛 InvocationTargetException（v3.x 踩过）。
 *
 * 日志落盘：/data/data/com.kdwl.audi/files/audikey.log
 *          /sdcard/Android/data/com.kdwl.audi/files/audikey.log（无需 root，adb 直接取）
 */
public class HookEntry implements IXposedHookLoadPackage {

    public static final String TAG = "AudiKey";
    private static final String PKG = "com.kdwl.audi";
    public static final String ACTION_CMD = "io.github.conanxz.audikeywidget.CMD";
    public static final String ACTION_STATUS = "io.github.conanxz.audikeywidget.STATUS";

    private static final String LOG_DIR = "/data/data/com.kdwl.audi/files";
    private static final String LOG_FILE = LOG_DIR + "/audikey.log";
    private static final String LOG_NAME = "audikey.log";

    private static final String API_BASE = "https://kds.askdwl.com/";

    private static final int FUEL_TANK_L = 58;
    private static final float FUEL_PER_100KM = 8.8f; // 出厂默认兜底油耗
    public static final String ACTION_CONFIG = "io.github.conanxz.audikeywidget.CONFIG";
    private static final String SP_CFG = "audikey_cfg"; // 奥智联进程内保存配置的私有 SP
    /** 兜底/手填油耗：由设置页通过 CONFIG 广播同步过来，进程重启后从 SP_CFG 读回 */
    private static volatile float sFuelPer100km = FUEL_PER_100KM;
    /** false=自动从历史采样反推（手填值仅作兜底）；true=固定用手填值 */
    private static volatile boolean sFuelModeManual = false;
    /** 最近一次自动油耗的证据档位：0=样本不足落兜底；1=初步估计(本轮烧油3~5L)；2=真实反推(≥5L) */
    private static volatile int sFuelTier = 0;
    /** 上一轮（加油前那一轮）算出的平均油耗，作为新一轮样本不足时的过渡值 */
    private static volatile float sLastRoundFuel = 0f;
    /** 最近一次有效融合估计（L/100km），作为新周期证据不足时的融合基线 */
    private static volatile float sLastValidRate = 0f;
    private static final String BLE_NAME = "AD6848";

    // ---- 真实油耗估算：从历史 (里程, 油量) 采样反推百公里油耗 ----
    private static final String SP_FUEL = "audikey_fuel_samples";
    private static final String KEY_FUEL_SAMPLES = "samples";
    private static final int MAX_FUEL_SAMPLES = 300; // 采样条数上限（1.8.4：50 连一箱油都不够，放宽到 300）
    private static final int FUEL_WINDOW_DAYS = 14;   // 时间窗口：只作用于油耗计算，不再裁剪/删除历史记录
    private static final int SAMPLE_MIN_DELTA_KM = 5; // 采样降频：距上一条样本里程增长不足此值不新增采样（省条数配额）
    private static final int MIN_DELTA_KM = 1;        // 里程增量小于此值视为原地/加油，跳过
    private static final int REFUEL_MIN_L = 2;        // 残差检测下限：实测油量比预期高≥此值进疑似加油
    private static final float FUEL_MIN_OIL = 3f;     // 累计烧油≥此值(L)才出初步估计（低置信）
    private static final float FUEL_REAL_OIL = 5f;    // 累计烧油≥此值(L)才标"真实反推"（评审共识）
    private static final float BASELINE_K = 8f;       // 基线慢EMA常数 alpha=烧油/(烧油+8)，只在加油结算时更新
    private static final float FUEL_MIN = 3.5f;       // 平均油耗合理性下限 L/100km（绝对物理下限，漏检加油探针，不依赖基线）
    private static final float FUEL_MAX = 25.0f;      // 平均油耗合理性上限 L/100km

    private static ClassLoader sCl;
    private static boolean sReceiverRegistered = false;
    private static Context sAppCtx;
    private static volatile boolean sBleConnected = false;
    /** 本次进程内是否已把官方界面拉起过（防止网络失败回退时重复顶到前台） */
    private static volatile boolean sAudiBroughtUp = false;
    /** BLE 连接串行化：后台预热与按需连接不能并发，否则官方 SDK 直接回 CONNECTING_ERR */
    private static final Object sBleLock = new Object();
    private static volatile boolean sBleWarming = false;

    /** 报文写法：0=官方写法（明文 btCmd + netDict 字符串 + verifyPwd=true + 无 nextCmd），车边实测锁车/寻车/解锁全成功 */
    private static volatile int sVariant = 0;
    private static final AtomicBoolean sProbing = new AtomicBoolean(false);
    private static volatile long sProbeFailUntil = 0L;
    /** 正在执行用户指令，避免探针和指令抢同一条 BLE 链路 */
    private static final AtomicBoolean sBusy = new AtomicBoolean(false);
    /** 是否已给官方 SDK 补过 initWithPrefix 等价初始化（修 activitys=null 的 NPE） */
    private static volatile boolean sSdkInited = false;

    @Override
    public void handleLoadPackage(final XC_LoadPackage.LoadPackageParam lp) {
        if (!PKG.equals(lp.packageName)) return;
        sCl = lp.classLoader;

        log("========== 模块注入奥智联进程 (v4.0) 进程=" + lp.processName + " 目标蓝牙=" + BLE_NAME + " ==========");

        if (PKG.equals(lp.processName)) {
            try { hookAppOnCreate(lp); } catch (Throwable t) { log("hookAppOnCreate 失败: " + t); }
        }
        try { hookAudiBackgroundLaunch(lp); } catch (Throwable t) { log("hookAudiBackgroundLaunch 失败: " + t); }
        try { hookNativeSendCmd(lp); } catch (Throwable t) { log("hookNativeSendCmd 失败: " + t); }
        try { hookBleLinkMethods(lp); } catch (Throwable t) { log("hookBleLinkMethods 失败: " + t); }
        try { hookSendPipeline(lp); } catch (Throwable t) { log("hookSendPipeline 失败: " + t); }
    }

    // ==================== 广播触发 ====================

    /**
     * 后台拉起（2026-12-10 泳杰酱要求：按按钮不能变成"打开 App"）。
     * 冷启动要连蓝牙，必须让官方 App 自己走完首页初始化；但用户不希望界面被顶到前台。
     * 做法：中转页拉起时带 audikey_bg 标记，官方首页 onResume 一结束就 moveTaskToBack，
     * 界面不占前台，JS 与原生蓝牙初始化照常跑完。
     */
    private void hookAudiBackgroundLaunch(final XC_LoadPackage.LoadPackageParam lp) {
        String[] names = {"io.dcloud.PandoraEntryActivity", "io.dcloud.PandoraEntry"};
        for (final String n : names) {
            try {
                Class<?> cls = de.robv.android.xposed.XposedHelpers.findClass(n, lp.classLoader);
                XposedBridge.hookAllMethods(cls, "onResume", new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam p) {
                        try {
                            final android.app.Activity a = (android.app.Activity) p.thisObject;
                            final android.content.Intent it = a.getIntent();
                            if (it == null || !it.getBooleanExtra("audikey_bg", false)) return;
                            it.removeExtra("audikey_bg");
                            new android.os.Handler(android.os.Looper.getMainLooper())
                                    .postDelayed(new Runnable() {
                                        @Override public void run() {
                                            try {
                                                a.moveTaskToBack(true);
                                                log("[BG] 已退到后台，界面不占前台");
                                            } catch (Throwable ignored) { }
                                        }
                                    }, 150);
                            log("[BG] 命中后台拉起标记: " + n);
                        } catch (Throwable ignored) { }
                    }
                });
                log("[BG] hooked " + n + ".onResume");
            } catch (Throwable t) {
                log("[BG] hook " + n + " 跳过: " + causeOf(t));
            }
        }
    }

    private void hookAppOnCreate(final XC_LoadPackage.LoadPackageParam lp) {
        XposedBridge.hookAllMethods(Application.class, "onCreate", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                try {
                    Context ctx = (Context) p.thisObject;
                    registerCmdReceiver(ctx);
                } catch (Throwable t) { log("registerCmdReceiver 失败: " + t); }
            }
        });
        log("hook 成功: Application.onCreate");
    }

    private void registerCmdReceiver(Context ctx) {
        if (sReceiverRegistered) return;
        sAppCtx = ctx;
        // 进程重启后从奥智联私有 SP 读回用户设置的油耗与模式
        try {
            android.content.SharedPreferences cfg =
                    ctx.getSharedPreferences(SP_CFG, Context.MODE_PRIVATE);
            float saved = cfg.getFloat("fuel", FUEL_PER_100KM);
            if (saved > 0 && saved <= 40) sFuelPer100km = saved;
            sFuelModeManual = "manual".equals(cfg.getString("fuel_mode", "auto"));
            float lr = cfg.getFloat("last_round_fuel", 0f);
            if (lr >= FUEL_MIN && lr <= FUEL_MAX) sLastRoundFuel = lr;
            float lv = cfg.getFloat("last_valid_rate", 0f);
            if (lv >= FUEL_MIN && lv <= FUEL_MAX) sLastValidRate = lv;
        } catch (Throwable ignored) { }

        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                String action = i.getAction();
                // 设置页同步过来的配置：油耗 + 模式
                if (ACTION_CONFIG.equals(action)) {
                    String fuel = i.getStringExtra("fuel");
                    String mode = i.getStringExtra("mode");
                    applyFuelConfig(c, fuel, mode);
                    return;
                }
                final String cmd = i.getStringExtra("cmd");
                // 来自中转页的指令：App 已由中转页拉起，标记好，回退蓝牙时不再重复顶到前台
                if (i.getBooleanExtra("waitBle", false)) sAudiBroughtUp = true;
                // 有序广播回执：中转页据此判断第一次是否送达，没送达才补发，绝不双发指令
                try { setResultCode(1); setResultData("got"); } catch (Throwable ignored) { }
                // 每次交互都带上当前油耗/模式，作为广播丢失时的兜底同步
                String fuel = i.getStringExtra("fuel");
                String mode = i.getStringExtra("mode");
                if (fuel != null) applyFuelConfig(c, fuel, mode);
                log("[CMD] ◀ 收到小部件指令: " + cmd);
                new Thread(new Runnable() {
                    @Override public void run() {
                        try { handleCmd(cmd); }
                        catch (Throwable t) { log("[CMD] 执行失败: " + causeOf(t)); }
                    }
                }, "audikey-cmd").start();
            }
        };
        IntentFilter filter = new IntentFilter(ACTION_CMD);
        filter.addAction(ACTION_CONFIG);
        try {
            ctx.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
        } catch (Throwable t) {
            ctx.registerReceiver(receiver, filter);
        }
        sReceiverRegistered = true;
        log("[CMD] 广播接收器已注册 action=" + ACTION_CMD + " / " + ACTION_CONFIG
                + " 当前兜底油耗=" + sFuelPer100km);
        log("[LOG] 外部日志: " + extLogPath());

        // 车况刷新：注入后立即推一次，此后进程存活期间每 15 分钟自驱刷新一次。
        // 系统 updatePeriodMillis 最短 30 分钟且常被 MIUI 拦截，这里在奥智联进程内自驱更可靠；
        // 进程被彻底杀掉时定时器自然失效，此时靠下次打开 App 重新注入恢复。
        final android.os.Handler refreshH =
                new android.os.Handler(android.os.Looper.getMainLooper());
        refreshH.postDelayed(new Runnable() {
            @Override public void run() {
                // 先推缓存（秒出、不断网也能显示上次真实车况），再拉网络刷新；
                // 顺序无碍——缓存来自我们自己上次成功的网络数据，不再是奥智联旧快照。
                pushCarDataToWidget();
                refreshObdFromNet();
                refreshH.postDelayed(this, 15 * 60 * 1000L);
            }
        }, 1500);
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                new Runnable() { @Override public void run() { maybeProbeBle(); } }, 3000);
    }

    /** 应用设置页同步来的油耗与模式，持久化到奥智联私有 SP */
    private void applyFuelConfig(Context c, String fuel, String mode) {
        try {
            android.content.SharedPreferences cfg = c.getSharedPreferences(SP_CFG, Context.MODE_PRIVATE);
            android.content.SharedPreferences.Editor ed = cfg.edit();
            boolean changed = false;
            if (fuel != null) {
                float f = Float.parseFloat(fuel.trim());
                if (f > 0 && f <= 40 && Math.abs(f - sFuelPer100km) >= 0.01f) {
                    sFuelPer100km = f;
                    ed.putFloat("fuel", f);
                    changed = true;
                }
            }
            if (mode != null) {
                boolean manual = "manual".equals(mode);
                if (manual != sFuelModeManual) {
                    sFuelModeManual = manual;
                    changed = true;
                }
                ed.putString("fuel_mode", manual ? "manual" : "auto");
            }
            if (changed) ed.apply();
            log("[CFG] 油耗=" + String.format(java.util.Locale.US, "%.1f", sFuelPer100km)
                    + " L/100km 模式=" + (sFuelModeManual ? "手填固定" : "自动反推"));
            // 手填值/模式变化后立刻用当前缓存车况重推一次（2026-12-10 修手填后数据卡死）：
            // 之前只改内存不重推，widget 续航一直用旧油耗算、油量/里程也不刷新，
            // 必须等手动点"刷新车况数据"才更新。重推用 nowCarObd 缓存+新油耗重算，
            // sampleAndEstimateFuel 在里程不增长时跳过写采样，不会污染历史。
            if (changed) {
                log("[CFG] 配置变化，重推 widget 续航/油量/里程");
                pushCarDataToWidget();
            }
        } catch (Throwable ignored) { }
    }

    // ==================== 指令 ====================

    private static class Cmd {
        String tag;
        String label;
        String hint;
        String btCmd;        // Base64
        String netCmd;
        String netDictJson;
        int cmdType;
        int safeType;
    }

    private void handleCmd(String cmd) throws Throwable {
        if (cmd == null) { log("[CMD] cmd 为空"); return; }

        if ("clearlog".equals(cmd)) { clearLog(); return; }
        if ("bletest".equals(cmd)) { bleTest(); return; }
        if ("probe".equals(cmd)) { probeFormats(); return; }
        if ("data".equals(cmd)) {
            pushCarDataToWidget();
            refreshObdFromNet();
            return;
        }

        final Cmd c = buildCmd(cmd);
        if (c == null) { log("[CMD] 未知指令: " + cmd); notifyStatus("未知指令"); return; }

        // 并发拦截（2026-12-09 连点事故）：上一条指令还在执行时，新的锁/解锁点击直接丢弃。
        // 之前真实指令入口不检查 sBusy，连点 N 次 = N 条指令同时塞进 BLE 通道，
        // 既把回调拖慢到 5~6s，又让车收到一串指令。响应快慢取决于通道里只有一条指令。
        if (sBusy.get()) {
            log("[CMD] ⊘ 上一条仍在执行，丢弃本次 " + cmd);
            notifyStatus(shorten(c.label + "·上一条执行中，稍后再按", 24));
            return;
        }

        final long t0 = System.currentTimeMillis();
        boolean hasNetCmd = c.netCmd != null && c.netCmd.length() > 0;

        // ★ 通道策略（2026-12-10 二版，泳杰酱设计的"快慢分层"）：
        // 实测（12-10 日志）：蓝牙已连上时 2328/2334ms，网络 2691/4221ms —— 蓝牙更快，
        // 网络的优势是"确定性"（不看进程/GATT 状态，有明确 HTTP 回执），不是速度。
        // 所以分两层：
        //   ① 蓝牙已在连着（官方进程活着、GATT 没断）→ 直走 BLE，2.3s 最快路径；
        //   ② 蓝牙没连 → 网络优先（稳定），失败再回退 BLE；成功后顺手后台预热连接，
        //      下次按就能走 ① 的 2.3s。
        //   ③ 纯无网 → 只能 BLE。
        boolean bleReady = isBleConnected();
        log("[CH] 指令=" + c.label + "(" + c.tag + ") 蓝牙连接=" + bleReady
                + " 网络=" + networkAvailable());
        if (bleReady && hasNetCmd) {
            sendViaBle(c, t0);   // 已连：跳过连接等待，直接发，实测 2.3s
            return;
        }

        if (hasNetCmd && networkAvailable()) {
            sBusy.set(true); // 网络发送期间也锁，防连点发一串指令到车
            // ★ 2026-12-10 四版（泳杰酱：无感，别每次点都开 App）：
            //   这里**不再拉起官方界面**。网络能成就结束；网络失败回退蓝牙时，
            //   才由 sendViaBle 走"后台调官方 SDK 连接"，仍然不拉界面。
            notifyStatus(c.label + "·网络 发送中");
            sendNet(c, true);
            return;
        }

        // 无网络指令（obd）：直接拉取车况（纯网络 HTTP）
        if (!hasNetCmd) {
            notifyStatus(c.label + "·网络 拉取中");
            refreshObdFromNet();
            return;
        }

        // 到这里 = 无网络但有 netCmd → 唯一出路 BLE
        sendViaBle(c, t0);
    }

    /** BLE 兜底通道：连接（已连则跳过）→ 发送。网络优先失败回退、纯无网场景共用。 */
    private void sendViaBle(final Cmd c, final long t0) {
        boolean ble = isBleConnected();
        log("[CH] 指令=" + c.label + "(" + c.tag + ") 蓝牙连接=" + ble
                + " btCmd=" + c.btCmd + " netCmd=" + c.netCmd);
        if (!ble) {
            // ★ 2026-12-10 四版（泳杰酱：无感启动，不许点一次弹一次 App）：
            //   官方进程此刻必然活着（这段代码就跑在它里面），直接在后台调官方 SDK 的
            //   connect 建 GATT —— 调的是官方代码、官方适配器，不是自写蓝牙协议；
            //   全程不启动 Activity，用户看不到任何东西。
            //   只有连续失败到阈值才打开 App 并停留，交给用户手动点（见下）。
            String[] cred = readCreds();
            if (cred[1] != null && cred[2] != null) {
                notifyStatus(c.label + "·连接蓝牙中");
                log("[CH] 蓝牙未连 → 后台调官方 SDK connect（无感，不拉界面）");
                try {
                    ble = connectBleGuarded(cred[0], cred[1], cred[2], BLE_BG_CONNECT_MS);
                } catch (Throwable t) {
                    log("[CH] 后台连接异常: " + causeOf(t));
                }
                log("[CH] 后台连接 → " + (ble ? "成功" : "失败"));
            } else {
                log("[CH] 缺 machineId/secret，无法后台连接");
            }

            if (!ble) {
                int streak = bumpBleFail();
                log("[CH] 蓝牙连续失败 " + streak + "/" + BLE_FAIL_TO_OPEN_APP);
                if (streak >= BLE_FAIL_TO_OPEN_APP) {
                    resetBleFail();
                    // ★ 2026-12-10 五版（泳杰酱）：绝不自动把界面顶到用户面前。
                    //   网络和蓝牙都不成，就明确提示他自己按"更多"打开奥智联——
                    //   人在车边，App 一起来功能就都正常了。
                    log("[CH] 网络+蓝牙均失败 → 提示用户按'更多'打开奥智联");
                    notifyStatus(c.label + "·请按更多打开App");
                    sBusy.set(false);
                    return;
                }
            }
        }
        if (ble) {
            resetBleFail();   // 连上了就清零，下次失败重新计数
            sBusy.set(true);
            notifyStatus(c.label + "·蓝牙 发送中");
            mainPost(new Runnable() {
                @Override public void run() { sendBle(c, t0, false, realOrder(), 0); }
            });
            return; // sBusy 由 sendBle 的回调/看门狗释放
        }
        sBusy.set(false);
        log("[CH] ✗ 蓝牙连不上，指令放弃");
        notifyStatus(c.label + "·请按更多打开App");
    }

    /**
     * 尝试把奥智联界面拉到前台。
     * 正常路径是小部件按钮 → BridgeActivity（模块进程前台）→ 官方 App，
     * 那条路系统不拦。这里是兜底：指令若从广播进来（危险指令无网场景），
     * 官方进程直接 startActivity 在 Android 10+ 可能被拒，失败只记录、不阻断等待。
     */
    private void tryStartAudiUi() {
        if (sAppCtx == null) return;
        // 已经由中转页拉起过（或本进程本次已拉过）就不再重复拉起，
        // 否则网络失败回退时会把用户已经退到后台的 App 又顶到前台
        if (sAudiBroughtUp) {
            log("[CH] 官方界面已在拉起/运行中，不重复拉起");
            return;
        }
        sAudiBroughtUp = true;
        try {
            android.content.Intent i = new android.content.Intent();
            i.setComponent(new android.content.ComponentName("com.kdwl.audi", "io.dcloud.PandoraEntry"));
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                    | android.content.Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            i.putExtra("audikey_bg", true);   // 让官方首页自己退回后台，别顶到用户面前
            sAppCtx.startActivity(i);
            log("[CH] 已请求拉起奥智联界面");
        } catch (Throwable t) {
            log("[CH] 拉起界面失败(后台启动限制，走中转页即可绕过): " + causeOf(t));
        }
    }

    /**
     * 兜底：连续失败后打开奥智联并**停留在前台**，让操作的人自己用 App 里的按键，
     * 或检查 App 里蓝牙/网络到底连通没有（泳杰酱 2026-12-10 要求）。
     * 与正常路径的区别：这里不 goHome、不打后台标记，界面留在用户面前。
     */
    private void openAudiAndStay() {
        if (sAppCtx == null) return;
        try {
            android.content.Intent i = new android.content.Intent();
            i.setComponent(new android.content.ComponentName("com.kdwl.audi", "io.dcloud.PandoraEntry"));
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                    | android.content.Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
                    | android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP);
            sAppCtx.startActivity(i);
            log("[CH] 已打开奥智联并停留（请用户手动操作）");
        } catch (Throwable t) {
            // Android 10+ 后台启动界面可能被拦：记日志即可，用户下次点按钮会再走一遍
            log("[CH] 打开奥智联失败(后台启动限制): " + causeOf(t));
        }
    }

    /** 轮询官方连接状态，等官方 App 自己把 GATT 建起来（官方建的连接，官方通道不被顶） */
    private boolean waitOfficialBle() {
        long end = System.currentTimeMillis() + BLE_WAIT_OFFICIAL_MS;
        while (System.currentTimeMillis() < end) {
            if (isBleConnected()) return true;
            try { Thread.sleep(250); }
            catch (InterruptedException e) { return false; }
        }
        return isBleConnected();
    }

    private Cmd buildCmd(String cmd) throws Throwable {
        Cmd c = new Cmd();
        c.tag = cmd;
        Class<?> cfgCls = findClass("com.kdwl.ble_plugin.utils.cmdencrypt.SdkCmdConfig", sCl);
        Object cfg = cfgCls.getDeclaredConstructor().newInstance();

        if ("unlock".equals(cmd)) {
            c.label = "解锁"; c.netCmd = "CMD_LOCK"; c.cmdType = 97; c.safeType = 1;
            c.hint = "拉动车门时请注意侧面车距，防止车门刮伤";
            c.btCmd = beanBtCmd(cfgCls, cfg, "getLock", true);
            c.netDictJson = "{\"flag\":0}";
        } else if ("lock".equals(cmd)) {
            c.label = "锁车"; c.netCmd = "CMD_LOCK"; c.cmdType = 97; c.safeType = 1;
            c.hint = "锁车";
            c.btCmd = beanBtCmd(cfgCls, cfg, "getLock", false);
            c.netDictJson = "{\"flag\":1}";
        } else if ("obd".equals(cmd)) {
            c.label = "车况"; c.netCmd = ""; c.cmdType = 65; c.safeType = 0;
            c.hint = "车况";
            c.btCmd = beanBtCmd(cfgCls, cfg, "getCarOBD", null);
            c.netDictJson = "{}";
        } else if ("search".equals(cmd)) {
            c.label = "寻车"; c.netCmd = "CMD_SEARCHCAR"; c.cmdType = 105; c.safeType = 0;
            c.hint = "寻车";
            c.btCmd = "NjkwMTAw";                 // Base64("690100")
            c.netDictJson = "{\"search_status\":0}";
        } else if ("stop".equals(cmd)) {
            // 远程熄火：官方 flameout()，报文表 65020000（官方 JS 反编译核实）
            c.label = "熄火"; c.netCmd = "CMD_ENGINE"; c.cmdType = 101; c.safeType = 0;
            c.hint = "远程熄火";
            c.btCmd = "NjUwMjAwMDA=";             // Base64("65020000")
            c.netDictJson = "{\"flag\":0,\"engine_time\":0}";
        } else if ("start".equals(cmd)) {
            // 远程启动：官方 startUp(flag=1, engineTime=10分钟, temperature=160=16.0℃)，
            // 即启动弹窗"不开空调"路径（开空调时 flag=3）。报文表 6504|01|0a|00a0。
            c.label = "启动"; c.netCmd = "CMD_ENGINE"; c.cmdType = 101; c.safeType = 0;
            c.hint = "远程启动车辆（10分钟后自动熄火）";
            c.btCmd = "NjUwNDAxMGEwMGEw";         // Base64("6504010a00a0")
            c.netDictJson = "{\"flag\":1,\"engine_time\":10,\"temperature\":160}";
        } else if ("ac_on".equals(cmd)) {
            // 开空调：报文表 660101，未实测
            c.label = "开空调"; c.netCmd = "CMD_AC"; c.cmdType = 102; c.safeType = 0;
            c.hint = "开空调";
            c.btCmd = "NjYwMTAx";                 // Base64("660101")
            c.netDictJson = "{\"flag\":1}";
        } else if ("ac_off".equals(cmd)) {
            // 关空调：报文表 660100，未实测
            c.label = "关空调"; c.netCmd = "CMD_AC"; c.cmdType = 102; c.safeType = 0;
            c.hint = "关空调";
            c.btCmd = "NjYwMTAw";                 // Base64("660100")
            c.netDictJson = "{\"flag\":0}";
        } else {
            return null;
        }
        return c;
    }

    /** 拿 SdkCmdConfig.getXxx 的 EncryptionDataBean.btCmd（Base64） */
    private String beanBtCmd(Class<?> cfgCls, Object cfg, String method, Boolean boolArg) throws Throwable {
        Method m;
        Object bean;
        if (boolArg != null) {
            m = cfgCls.getDeclaredMethod(method, boolean.class);
            m.setAccessible(true);
            bean = m.invoke(cfg, boolArg);
        } else {
            m = cfgCls.getDeclaredMethod(method);
            m.setAccessible(true);
            bean = m.invoke(cfg);
        }
        if (bean == null) return null;
        Method g = bean.getClass().getMethod("getBtCmd");
        Object val = g.invoke(bean);
        if (val == null) return null;
        String s = String.valueOf(val).replace("\n", "").replace("\r", "").trim();
        return s.isEmpty() ? null : s;
    }

    // ==================== 通道 1：蓝牙 ====================

    private static final long BLE_WATCHDOG_MS = 3500;
    private static final long BLE_RETRY_GAP_MS = 600;
    /** 官方 App 从被拉起 → 首页 JS 跑完 → 自己建好 GATT，实测约 4~8s，给 12s 余量 */
    private static final long BLE_WAIT_OFFICIAL_MS = 12000;

    /** 后台无感连接的超时：扫描 1~3s + 握手 2s，给 8s 余量（界面不拉起，失败也不打扰用户） */
    private static final long BLE_BG_CONNECT_MS = 8000;
    /** 连续失败几次后，才打开 App 停留让用户手动点（泳杰酱要的兜底） */
    private static final int BLE_FAIL_TO_OPEN_APP = 2;
    /** 蓝牙连续失败计数（进程内有效；成功一次即清零） */
    private static int sBleFailStreak = 0;

    private static synchronized int bumpBleFail() { return ++sBleFailStreak; }
    private static synchronized void resetBleFail() { sBleFailStreak = 0; }

    /**
     * 报文写法（按官方 App 实测顺序）：
     *   0 = btCmd 明文 + netDict 字符串 + verifyPwd=true   ← App 原样，默认
     *   1 = btCmd 明文 + netDict 字符串 + verifyPwd=false
     *   2 = btCmd Base64 + netDict 字符串 + verifyPwd=false
     *   3 = btCmd Base64 + netDict Map + nextCmd（v3.0 旧写法）
     */
    private static final int[] ALL_VARIANTS = {0, 1, 2, 3};
    private static final int[] PROBE_VARIANTS = {0, 2, 3};
    private static final char[] VARIANT_NAME = {'A', 'B', 'C', 'D'};

    /** 真实指令的尝试顺序：先试已验证过的写法，再依次试其余的 */
    private static int[] realOrder() {
        int first = sVariant < 0 ? 0 : sVariant;
        int[] r = new int[ALL_VARIANTS.length];
        r[0] = first;
        int k = 1;
        for (int v : ALL_VARIANTS) if (v != first) r[k++] = v;
        return r;
    }

    private HashMap<String, Object> buildBleMap(Cmd c, int variant) {
        HashMap<String, Object> m = new HashMap<>();
        m.put("name", c.label);
        m.put("hint", c.hint == null ? c.label : c.hint);
        m.put("safeType", c.safeType);
        m.put("showTost", 1);
        m.put("loading", false);
        m.put("cmdType", c.cmdType);
        m.put("btCmd", variant <= 1 ? plainText(c.btCmd) : c.btCmd);
        m.put("netCmd", c.netCmd == null ? "" : c.netCmd);
        if (variant == 3) {
            m.put("netDict", netDictOf(c.netDictJson));
            m.put("nextCmd", null);
            m.put("verifyPwd", false);
        } else {
            m.put("netDict", c.netDictJson == null ? "{}" : c.netDictJson);
            m.put("verifyPwd", variant == 0);
        }
        return m;
    }

    /** Base64 蓝牙码 → 明文字面值（App 实测传的是 "610100" 这种） */
    private static String plainText(String base64) {
        try {
            if (base64 == null) return null;
            byte[] b = android.util.Base64.decode(base64, android.util.Base64.NO_WRAP);
            return new String(b, java.nio.charset.StandardCharsets.UTF_8).trim();
        } catch (Throwable t) {
            return base64;
        }
    }

    /**
     * 发一次蓝牙指令。失败会按 variants 顺序换写法重试，只发一条真正生效的指令。
     */
    private void sendBle(final Cmd c, final long t0, final boolean netFallback,
                         final int[] variants, final int idx) {
        if (idx >= variants.length) {
            sBusy.set(false);
            notifyStatus(c.label + "·蓝牙 全部写法失败");
            return;
        }
        final int variant = variants[idx];
        final boolean last = idx == variants.length - 1;

        try {
            Class<?> mgrCls = findClass("com.kdwl.ble_plugin.KDManager", sCl);
            Class<?> cbCls = findClass("com.kdwl.ble_plugin.callback.IKDBleCallBack", sCl);
            final HashMap<String, Object> map = buildBleMap(c, variant);
            final AtomicBoolean finished = new AtomicBoolean(false);

            Object cb = java.lang.reflect.Proxy.newProxyInstance(
                    sCl, new Class<?>[]{cbCls},
                    new java.lang.reflect.InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method m, Object[] args) {
                            boolean ok = "onSuccess".equals(m.getName());
                            int code = 0;
                            String detail = "";
                            if (args != null && args.length > 0 && args[0] instanceof Map) {
                                Map<?, ?> rm = (Map<?, ?>) args[0];
                                Object cd = rm.get("code");
                                if (cd != null) { code = parseIntSafe(cd); detail = "code=" + code; }
                                Object msg = rm.get("message");
                                if (msg != null && String.valueOf(msg).length() > 0) {
                                    detail += (detail.isEmpty() ? "" : " ") + msg;
                                }
                            }
                            long dt = System.currentTimeMillis() - t0;
                            log("[BLE " + c.tag + "/" + VARIANT_NAME[variant] + "] ◀ " + m.getName()
                                    + " " + detail + " 累计=" + dt + "ms");

                            if (!finished.compareAndSet(false, true)) return null;

                            if (ok) {
                                sBleConnected = true;
                                if (sVariant != variant) {
                                    sVariant = variant;
                                }
                                log("[BLE " + c.tag + "] ★ 写法" + VARIANT_NAME[variant] + " 成功，累计=" + (System.currentTimeMillis() - t0) + "ms");
                                sBusy.set(false);
                                notifyStatus(shorten(c.label + "·蓝牙 成功 " + (dt / 1000.0) + "s", 24));
                                if ("obd".equals(c.tag)) {
                                    new android.os.Handler(android.os.Looper.getMainLooper())
                                            .postDelayed(new Runnable() {
                                                @Override public void run() { pushCarDataToWidget(); }
                                            }, 800);
                                }
                                return null;
                            }

                            // 3901/3103：链接根本没建立，指令没出去 → 网络补发，不再换写法
                            boolean canNet = c.netCmd != null && c.netCmd.length() > 0;
                            if (netFallback && canNet && networkAvailable() && (code == 3901 || code == 3103)) {
                                sBleConnected = false;
                                log("[CH] 蓝牙没连上 code=" + code + " → 网络补发");
                                sBusy.set(false);
                                notifyStatus(c.label + "·转网络 发送中");
                                sendNet(c);
                                return null;
                            }

                            // 其它失败：可能是写法不对，换下一种
                            if (!last) {
                                log("[CH] 写法" + VARIANT_NAME[variant] + " 失败(" + detail
                                        + ")，换写法" + VARIANT_NAME[variants[idx + 1]] + " 重试");
                                new android.os.Handler(android.os.Looper.getMainLooper())
                                        .postDelayed(new Runnable() {
                                            @Override public void run() {
                                                sendBle(c, System.currentTimeMillis(), netFallback, variants, idx + 1);
                                            }
                                        }, BLE_RETRY_GAP_MS);
                                return null;
                            }

                            sBusy.set(false);
                            notifyStatus(shorten(c.label + "·蓝牙 失败 " + detail, 24));
                            return null;
                        }
                    });

            Method sendCMD = null;
            for (Method m : mgrCls.getDeclaredMethods()) {
                if ("sendCMD".equals(m.getName())) { sendCMD = m; break; }
            }
            if (sendCMD == null) { sBusy.set(false); notifyStatus("模块异常"); return; }
            sendCMD.setAccessible(true);
            log("[BLE " + c.tag + "/" + VARIANT_NAME[variant] + "] ▶ btCmd=" + map.get("btCmd")
                    + " netDict=" + map.get("netDict") + " verifyPwd=" + map.get("verifyPwd")
                    + " nextCmd=" + (map.containsKey("nextCmd") ? "有" : "无"));
            invokeMaybeStatic(mgrCls, sendCMD, new Object[]{map, cb});

            // 看门狗（2026-12-09 事故修复）：回调慢 ≠ 指令没发出去。实测 onSuccess 要 5~6s，
            // 旧的 3500ms 一到就换写法重发，导致车实际收到 A/B/C/D 多条指令、越重发越慢。
            // 现在超时只标记"已发送·待车辆回执"，绝不重发；迟到的 onSuccess/onFailure
            // 因 finished 已置位会被回调里的 compareAndSet 自动忽略，不会重复通知。
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(new Runnable() {
                @Override public void run() {
                    if (finished.compareAndSet(false, true)) {
                        log("[BLE " + c.tag + "/" + VARIANT_NAME[variant] + "] ◷ "
                                + BLE_WATCHDOG_MS + "ms 无回调，指令已发不再重发");
                        sBusy.set(false);
                        notifyStatus(shorten(c.label + "·已发送 待车辆回执", 24));
                    }
                }
            }, BLE_WATCHDOG_MS);

        } catch (Throwable t) {
            log("[BLE " + c.tag + "/" + VARIANT_NAME[variant] + "] 抛异常: " + causeOf(t));
            if (!last) {
                new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(new Runnable() {
                    @Override public void run() {
                        sendBle(c, System.currentTimeMillis(), netFallback, variants, idx + 1);
                    }
                }, BLE_RETRY_GAP_MS);
            } else {
                if (netFallback && c.netCmd != null && c.netCmd.length() > 0 && networkAvailable()) {
                    log("[CH] 蓝牙全部写法异常 → 网络补发");
                    sBusy.set(false);
                    sendNet(c);
                } else {
                    sBusy.set(false);
                    notifyStatus(c.label + "·蓝牙 异常");
                }
            }
        }
    }

    /** 把 {"flag":0} 这类 JSON 还原成 Map（只有旧写法 3 用） */
    private static HashMap<String, Object> netDictOf(String json) {
        HashMap<String, Object> m = new HashMap<>();
        if (json == null || json.length() == 0) return m;
        try {
            JSONObject o = new JSONObject(json);
            java.util.Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String k = it.next();
                m.put(k, o.get(k));
            }
        } catch (Throwable ignored) { }
        return m;
    }

    private boolean isBleConnected() {
        try {
            Class<?> cls = findClass("com.kdwl.ble_plugin.KDManager", sCl);
            Object v = callMaybeStatic(cls, "getConnectStatus", new Class<?>[0], new Object[0]);
            log("[BLE] getConnectStatus() = " + v);
            if (v instanceof Boolean) {
                sBleConnected = (Boolean) v;
                return sBleConnected;
            }
        } catch (Throwable t) {
            log("[BLE] getConnectStatus 不可用: " + causeOf(t));
        }
        return sBleConnected;
    }

    /** 蓝牙一连上就在后台用只读车况试写法，不碰车门；只跑一次 */
    private void maybeProbeBle() {
        if (sVariant >= 0) return;
        if (System.currentTimeMillis() < sProbeFailUntil) return;
        if (sBusy.get()) { log("[FMT] 有指令在执行，稍后再试写法"); return; }
        if (!sProbing.compareAndSet(false, true)) return;
        if (!isBleConnected()) {
            sProbing.set(false);
            log("[FMT] 蓝牙未连，暂不试写法");
            return;
        }
        log("[FMT] 蓝牙已连，开始试写法（只读车况）");
        try {
            final Cmd probe = buildCmd("obd");
            probe.tag = "探针";
            sendBle(probe, System.currentTimeMillis(), false, PROBE_VARIANTS, 0);
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(new Runnable() {
                @Override public void run() {
                    sProbing.set(false);
                    if (sVariant < 0) {
                        sProbeFailUntil = System.currentTimeMillis() + 10 * 60 * 1000L;
                        log("[FMT] ✗ 探针没找到可用写法，10 分钟内不再试");
                        notifyStatus("蓝牙写法待定");
                    } else {
                        notifyStatus("蓝牙可用·写法" + VARIANT_NAME[sVariant]);
                    }
                }
            }, 9000);
        } catch (Throwable t) {
            sProbing.set(false);
            log("[FMT] 试写法异常: " + causeOf(t));
        }
    }

    private void bleTest() {
        try {
            log("[TEST] 系统蓝牙开关=" + bluetoothOn());
            isBleConnected();
            String[] cred = readCreds();
            log("[TEST] machineId=" + cred[1] + " secret长度=" + (cred[2] == null ? 0 : cred[2].length()));
            if (cred[1] == null || cred[2] == null) { notifyStatus("缺凭据"); return; }
            boolean ok = connectBle(cred[0], cred[1], cred[2], 8000);
            notifyStatus(ok ? "蓝牙已连上" : "蓝牙未连上");
        } catch (Throwable t) {
            log("[TEST] 异常: " + causeOf(t));
        }
    }

    /**
     * 串行化后的连接入口：同一时刻只允许一个连接动作。
     * 后台预热正在跑时，按需连接会等它出结果（拿到锁后再判一次状态），
     * 避免两条 connect 撞在一起被官方 SDK 回 CONNECTING_ERR。
     */
    private boolean connectBleGuarded(String token, String mid, String secret, long timeoutMs) {
        synchronized (sBleLock) {
            if (isBleConnected()) return true;
            return connectBle(token, mid, secret, timeoutMs);
        }
    }

    /**
     * ★ 2026-12-10 冷启动 BLE 全灭的决定性根因（日志坐实，非推测）：
     * 官方 KDBTFuncManager.connect() 内部 new Handler() 用的是 Looper.myLooper()。
     * 我们过去在 new Thread 起的后台线程里反射调 connect，myLooper()=null →
     *   NullPointerException: Attempt to read from field 'android.os.MessageQueue
     *   android.os.Looper.mQueue' on a null object reference in void Handler.<init>(...)
     * connect 连第一行都没进去，扫描从未启动。官方 App 是在 Activity 主线程调的，所以永远正常。
     * 修法：反射调用整体切到主线程执行，等待仍在调用方后台线程，既不 NPE 也不 ANR。
     */
    private boolean runOnMainAndWait(Runnable r, long waitMs) {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            r.run();
            return true;
        }
        final CountDownLatch done = new CountDownLatch(1);
        new android.os.Handler(android.os.Looper.getMainLooper()).post(new Runnable() {
            @Override public void run() {
                try { r.run(); } catch (Throwable ignored) { } finally { done.countDown(); }
            }
        });
        try { return done.await(waitMs, TimeUnit.MILLISECONDS); }
        catch (InterruptedException e) { return false; }
    }

    /**
     * 后台预热蓝牙连接（2026-12-10 泳杰酱"快慢分层"方案的第二步）：
     * 网络指令成功后顺手把 BLE 连起来，不断开；下次点小部件 isBleConnected()=true
     * 就能直接走 2.3s 的蓝牙快路径，不用再等网络 4.2s。
     * 只建连接、不发任何指令，失败也不影响任何 UI。
     */
    private void prewarmBle() {
        if (sBleWarming || isBleConnected()) return;
        sBleWarming = true;
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    String[] cred = readCreds();
                    if (cred[1] == null || cred[2] == null) {
                        log("[WARM] 缺 machineId/secret，跳过预热");
                        return;
                    }
                    log("[WARM] ▶ 后台预热蓝牙连接（不为本次指令，只让下次更快）");
                    boolean ok = connectBleGuarded(cred[0], cred[1], cred[2], 6000);
                    log("[WARM] 预热结果=" + ok);
                } catch (Throwable t) {
                    log("[WARM] 预热异常(不影响指令): " + causeOf(t));
                } finally {
                    sBleWarming = false;
                }
            }
        }, "audikey-warm").start();
    }

    private boolean connectBle(String token, String mid, String secret, long timeoutMs) {
        if (!bluetoothOn()) { log("[BLE] 手机蓝牙未开，放弃连接"); return false; }
        final CountDownLatch latch = new CountDownLatch(1);
        final boolean[] ok = {false};
        final Throwable[] startErr = {null};
        // ★ 2026-12-10：整段反射调用切主线程执行（官方 SDK 内部 new Handler() 依赖 Looper.myLooper()，
        //   后台线程为 null 直接 NPE，connect 一行都进不去）。等待逻辑仍在调用方线程。
        Runnable body = new Runnable() {
            @Override public void run() {
        try {
            Class<?> mgr = findClass("com.kdwl.ble_plugin.KDManager", sCl);
            try { callMaybeStatic(mgr, "configToken", new Class<?>[]{String.class}, new Object[]{token}); }
            catch (Throwable ignored) { }
            try { callMaybeStatic(mgr, "configEnvironment", new Class<?>[]{int.class}, new Object[]{2}); }
            catch (Throwable ignored) { }

            // ===== A 方案·借壳建连（2026-12-10 重写）=====
            // 反编译坐实：KDManager.contentWithMachineId 内部 CheckPermissionUtils.lacksPermissions(activitys,...)
            // 依赖静态字段 activitys（声明为 android.app.Activity）。昨天反射塞 Application 进去 →
            // field 类型不匹配抛 IllegalArgumentException，连接从未建成（今天新日志逐行印证）。
            // 正解：绕开 KDManager，直接调官方底层 KDBTFuncManager.connect()：
            //   initialize(ctx) 设 context/bluetoothAdapter/deviceMirrorPool/state=-1（末行 activity=(Activity)ctx
            //   会抛 ClassCastException，但前置副作用已生效，catch 掉即可）；
            //   connect(true, mid, secret, IConnectCallback) → connectBle() 全程只用 this.context（Application 足够），
            //   正是官方首页 2 秒连上的同一条链路，且不碰 activitys，彻底避开 NPE。
            Class<?> cbCls = findClass("com.kdwl.ble_plugin.callback.IConnectCallback", sCl);
            Class<?> kf = findClass("com.kdwl.ble_plugin.ble.KDBTFuncManager", sCl);

            if (!sSdkInited && sAppCtx != null) {
                try {
                    // prefix="AD"：拼扫描设备名 AD+machineId后4位=AD6848
                    java.lang.reflect.Field pf = findClass("com.kdwl.ble_plugin.utils.KDUniManagersUtil", sCl)
                            .getDeclaredField("prefix");
                    pf.setAccessible(true);
                    pf.set(null, "AD");
                    Method gi = kf.getDeclaredMethod("getInstance");
                    gi.setAccessible(true);
                    Object inst = gi.invoke(null);
                    Method ini = kf.getDeclaredMethod("initialize", Context.class);
                    ini.setAccessible(true);
                    try { ini.invoke(inst, sAppCtx); }
                    catch (Throwable tail) { log("[BLE] initialize 尾部activity赋值异常(已忽略): " + causeOf(tail)); }
                    sSdkInited = true;
                    log("[BLE] 借壳初始化完成(prefix=AD + initialize ctx)");
                } catch (Throwable e) {
                    log("[BLE] 借壳初始化失败(不阻断): " + causeOf(e));
                }
            }
            // ★ 2026-12-10 冷启动连不上真正根因：官方 contentWithMachineId 里会调
            //   setDeivceID()→BleConfig.setDevName(prefix+mid后4位)，扫描回调用
            //   name.equals(devName) 匹配车。我们绕过 contentWithMachineId 直调底层，
            //   漏了这步→devName=""→永远匹配不到→等满20s扫描超时。这里补上。
            //   同时把 KDBTFuncManager.state 复位(-1)，清掉上次超时残留的 state=1
            //   （connectBle 见 state==1 会直接回 CONNECTING_ERR 拒绝连接）。
            try {
                Class<?> bcCls = findClass("com.kdwl.ble_plugin.common.BleConfig", sCl);
                Method bcGet = bcCls.getDeclaredMethod("getInstance");
                bcGet.setAccessible(true);
                Object bc = bcGet.invoke(null);
                String devName = "AD" + (mid != null && mid.length() >= 4
                        ? mid.substring(mid.length() - 4) : "");
                Method bcSet = bcCls.getDeclaredMethod("setDevName", String.class);
                bcSet.setAccessible(true);
                bcSet.invoke(bc, devName);
                log("[BLE] 补设 BleConfig.devName=" + devName + " (mid=" + mid + ")");
                // state 复位：KDBTFuncManager.setState() 把 state=-1，避免卡在 1
                Method st = kf.getDeclaredMethod("setState");
                st.setAccessible(true);
                Method gi2 = kf.getDeclaredMethod("getInstance");
                gi2.setAccessible(true);
                st.invoke(gi2.invoke(null));
                log("[BLE] state 已复位=-1");
            } catch (Throwable e) {
                log("[BLE] 补devName/state失败(不阻断): " + causeOf(e));
            }

            final CountDownLatch l = latch;
            Object cb = java.lang.reflect.Proxy.newProxyInstance(
                    sCl, new Class<?>[]{cbCls},
                    new java.lang.reflect.InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method m, Object[] args) {
                            String n = m.getName();
                            if ("onConnectSuccess".equals(n)) { sBleConnected = true; ok[0] = true; l.countDown(); }
                            else if ("onConnectFailure".equals(n)) { sBleConnected = false; l.countDown(); }
                            else if ("onDisconnect".equals(n)) { sBleConnected = false; l.countDown(); }
                            log("[BLE 连接] " + n + (args != null && args.length > 0 ? " " + args[0] : ""));
                            return null;
                        }
                    });

            Method conn = kf.getDeclaredMethod("connect", boolean.class, String.class, String.class, cbCls);
            conn.setAccessible(true);
            log("[BLE] ▶ 借壳 connect(true," + mid + ") 上限=" + timeoutMs + "ms");
            conn.invoke(null, true, mid, secret, cb);

                } catch (Throwable t) {
                    startErr[0] = t;
                }
            }
        };
        runOnMainAndWait(body, 4000);
        if (startErr[0] != null) {
            log("[BLE] 连接异常: " + causeOf(startErr[0]) + " (thread=" + Thread.currentThread().getName() + ")");
            return false;
        }
        try {
            boolean got = latch.await(timeoutMs, TimeUnit.MILLISECONDS);
            log("[BLE] 连接结果=" + (ok[0] ? "成功" : (got ? "失败" : "超时(后台继续)")));
        } catch (InterruptedException e) {
            log("[BLE] 等待被中断");
        }
        return ok[0];
    }

    private boolean networkAvailable() {
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager)
                    sAppCtx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return true;
            android.net.Network n = cm.getActiveNetwork();
            if (n == null) return false;
            android.net.NetworkCapabilities cap = cm.getNetworkCapabilities(n);
            return cap != null && cap.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (Throwable t) {
            return true;
        }
    }

    private boolean bluetoothOn() {
        try {
            android.bluetooth.BluetoothManager bm =
                    (android.bluetooth.BluetoothManager) sAppCtx.getSystemService(Context.BLUETOOTH_SERVICE);
            return bm != null && bm.getAdapter() != null && bm.getAdapter().isEnabled();
        } catch (Throwable t) {
            log("[BLE] 读蓝牙开关失败: " + causeOf(t));
            return false;
        }
    }

    // ==================== 通道 2：网络（VIP 远程） ====================

    private void sendNet(final Cmd c) { sendNet(c, false); }

    /** fallbackBle=true：网络明确失败后回退 BLE（仅网络优先主路径用；BLE 补发路径传 false 防循环） */
    private void sendNet(final Cmd c, final boolean fallbackBle) {
        new Thread(new Runnable() {
            @Override public void run() {
                long t0 = System.currentTimeMillis();
                HttpURLConnection conn = null;
                try {
                    String[] cred = readCreds();
                    String token = cred[0], mid = cred[1];
                    if (token == null || mid == null) {
                        log("[NET] 缺 token/machineId");
                        sBusy.set(false);
                        notifyStatus(c.label + "·网络 失败(未登录)");
                        return;
                    }
                    JSONObject body = new JSONObject();
                    body.put("command", c.netCmd);
                    body.put("data", c.netDictJson == null ? "{}" : c.netDictJson);
                    body.put("machineId", mid);

                    log("[NET " + c.tag + "] ▶ POST " + c.netCmd + " data=" + c.netDictJson);
                    conn = (HttpURLConnection) new URL(API_BASE + "api/command/sendCommand").openConnection();
                    conn.setRequestMethod("POST");
                    conn.setDoOutput(true);
                    conn.setConnectTimeout(8000);
                    conn.setReadTimeout(15000);
                    conn.setRequestProperty("Content-Type", "application/json;charset=utf-8");
                    conn.setRequestProperty("Authorization", token);
                    byte[] b = body.toString().getBytes("UTF-8");
                    conn.setFixedLengthStreamingMode(b.length);
                    OutputStream os = conn.getOutputStream();
                    os.write(b); os.flush(); os.close();

                    int code = conn.getResponseCode();
                    String resp = readAll(code >= 400 ? conn.getErrorStream() : conn.getInputStream());
                    log("[NET " + c.tag + "] ◀ HTTP " + code + " 耗时="
                            + (System.currentTimeMillis() - t0) + "ms " + resp);

                    String status = null, message = null;
                    try {
                        JSONObject r = new JSONObject(resp);
                        status = r.optString("status");
                        message = r.optString("message");
                    } catch (Throwable ignored) { }

                    if ("200".equals(status)) {
                        sBusy.set(false);
                        notifyStatus(c.label + "·网络 成功");
                        // 不再后台预热蓝牙（模块不碰官方 GATT，避免抢占官方通道）
                        if ("obd".equals(c.tag)) {
                            new android.os.Handler(android.os.Looper.getMainLooper())
                                    .postDelayed(new Runnable() {
                                        @Override public void run() { pushCarDataToWidget(); }
                                    }, 800);
                        }
                    } else {
                        // 网络明确失败：车不在线/服务器拒绝等 → 按策略回退 BLE 近距离直连
                        log("[NET " + c.tag + "] 业务失败 status=" + status + " fallbackBle=" + fallbackBle);
                        sBusy.set(false);
                        if (fallbackBle && "CMD_LOCK".equals(c.netCmd)) {
                            log("[CH] 网络锁车失败 → 回退 BLE");
                            sendViaBle(c, System.currentTimeMillis());
                        } else {
                            notifyStatus(shorten(c.label + "·网络 失败 " + humanNetErr(status, message), 24));
                        }
                    }
                } catch (Throwable t) {
                    log("[NET " + c.tag + "] 异常: " + causeOf(t));
                    sBusy.set(false);
                    if (fallbackBle && "CMD_LOCK".equals(c.netCmd)) {
                        log("[CH] 网络锁车异常 → 回退 BLE");
                        sendViaBle(c, System.currentTimeMillis());
                    } else {
                        notifyStatus(c.label + "·网络 失败(超时)");
                    }
                } finally {
                    try { if (conn != null) conn.disconnect(); } catch (Throwable ignored) { }
                }
            }
        }, "audikey-net").start();
    }

    private void refreshObdFromNet() {
        new Thread(new Runnable() {
            @Override public void run() {
                HttpURLConnection conn = null;
                try {
                    String[] cred = readCreds();
                    final String token = cred[0];
                    if (token == null) return;
                    conn = (HttpURLConnection) new URL(API_BASE + "api/car/getCarOBD").openConnection();
                    conn.setRequestMethod("GET");
                    conn.setConnectTimeout(8000);
                    conn.setReadTimeout(15000);
                    conn.setRequestProperty("Content-Type", "application/json;charset=utf-8");
                    conn.setRequestProperty("Authorization", token);
                    int code = conn.getResponseCode();
                    String resp = readAll(code >= 400 ? conn.getErrorStream() : conn.getInputStream());
                    if (code != 200) { log("[NET obd] HTTP " + code); return; }
                    JSONObject r = new JSONObject(resp);
                    if (!"200".equals(r.optString("status"))) {
                        log("[NET obd] status=" + r.optString("status"));
                        return;
                    }
                    JSONObject d = r.optJSONObject("data");
                    if (d == null) return;
                    pushCarData(d);
                    // 缓存网络拉到的最新车况到我们自己的 SP：断网/配置变化重推时用它，
                    // 不再回落到奥智联落盘的 nowCarObd 旧快照（里程/油量/外温可能是几天前的）。
                    try {
                        sAppCtx.getSharedPreferences(SP_CFG, Context.MODE_PRIVATE).edit()
                                .putString("last_obd_json", d.toString())
                                .putLong("last_obd_ts", System.currentTimeMillis()).apply();
                    } catch (Throwable ignored) { }
                    log("[NET obd] 车况已从网络刷新");
                } catch (Throwable t) {
                    log("[NET obd] 异常: " + causeOf(t));
                } finally {
                    try { if (conn != null) conn.disconnect(); } catch (Throwable ignored) { }
                }
            }
        }, "audikey-obd").start();
    }

    private static String humanNetErr(String status, String message) {
        if (status == null) return "网络异常";
        switch (status) {
            case "-2002":
            case "-2004": return "车不在线";
            case "-2003": return "服务器拒绝";
            case "2030": return "操作冲突";
            case "2031": return "指令排队中";
            default:
                if (message != null && message.length() > 0 && message.length() <= 8) return message;
                return status;
        }
    }

    private static String readAll(InputStream is) throws Exception {
        if (is == null) return "";
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
        is.close();
        return new String(bos.toByteArray(), "UTF-8");
    }

    // ==================== 读奥智联本地库 ====================

    private String readStorage(String key) {
        Context ctx = sAppCtx;
        if (ctx == null) return null;
        android.database.sqlite.SQLiteDatabase sq = null;
        android.database.Cursor c = null;
        try {
            java.io.File db = ctx.getDatabasePath("DCStorage");
            if (db == null || !db.exists()) return null;
            sq = android.database.sqlite.SQLiteDatabase.openDatabase(
                    db.getAbsolutePath(), null,
                    android.database.sqlite.SQLiteDatabase.OPEN_READONLY);

            String table = null;
            c = sq.rawQuery("SELECT name FROM sqlite_master WHERE type='table' AND name LIKE 'DC_%_storage'", null);
            if (c.moveToFirst()) table = c.getString(0);
            c.close(); c = null;
            if (table == null) return null;

            c = sq.rawQuery("SELECT value FROM " + table + " WHERE key=?", new String[]{key});
            if (c.moveToFirst()) return c.getString(0);
            return null;
        } catch (Throwable t) {
            log("[STORE] 读取 " + key + " 失败: " + causeOf(t));
            return null;
        } finally {
            try { if (c != null) c.close(); } catch (Throwable ignored) { }
            try { if (sq != null) sq.close(); } catch (Throwable ignored) { }
        }
    }

    private String[] readCreds() {
        String token = readStorage("token");
        String infoRaw = readStorage("nowCarInfo");
        String mid = null, secret = null;
        if (infoRaw != null) {
            try {
                JSONObject o = new JSONObject(infoRaw);
                JSONObject d = o.optJSONObject("data");
                if (d == null) d = o;
                mid = d.isNull("machineId") ? null : d.optString("machineId", null);
                secret = d.isNull("blueToothSecret") ? null : d.optString("blueToothSecret", null);
            } catch (Throwable t) {
                log("[STORE] nowCarInfo 解析失败: " + causeOf(t));
            }
        }
        return new String[]{token, mid, secret};
    }

    // ==================== 车况推送 ====================

    private void pushCarDataToWidget() {
        try {
            if (sAppCtx == null) return;
            // 优先读模块自己缓存的最近一次网络车况（真实、较新）；
            // 没有才回落到奥智联 DCStorage 里的 nowCarObd（可能是几天前的旧快照，
            // 里程/油量/外温都与当前不符，断网时推它就会显示成 79%/705km 那种错值）。
            String raw = sAppCtx.getSharedPreferences(SP_CFG, Context.MODE_PRIVATE)
                    .getString("last_obd_json", null);
            long ts = sAppCtx.getSharedPreferences(SP_CFG, Context.MODE_PRIVATE)
                    .getLong("last_obd_ts", 0L);
            if (raw != null && System.currentTimeMillis() - ts < 7L * 24 * 3600 * 1000) {
                log("[DATA] 用缓存车况(" + (System.currentTimeMillis() - ts) / 60000 + "分钟前)");
                pushCarData(new JSONObject(raw));
                return;
            }
            // 兜底：本地库 nowCarObd（官方 App 落盘的旧快照）
            String old = readStorage("nowCarObd");
            if (old == null) { log("[DATA] 车况缓存为空"); return; }
            JSONObject root = new JSONObject(old);
            JSONObject d = root.optJSONObject("data");
            if (d == null) d = root;
            pushCarData(d);
        } catch (Throwable t) {
            log("[DATA] 读车况失败: " + causeOf(t));
        }
    }

    /**
     * 记录一次 (总里程, 剩余油量, 时间) 采样，并从历史样本反推真实百公里油耗。
     *
     * 核心算法（总量法，非"每段油耗再平均"）：
     *   油耗 = 累计耗油 ÷ 累计里程 × 100。
     *   这样长距离行驶因为耗油多而自然占大头，短途冷启动的高油耗被摊薄——
     *   避免"最近全是3公里短途→算成15L、周末长途又被近期加权忽略"的畸形。
     *
     * 防脏数据：
     *  - 时间窗口 FUEL_WINDOW_DAYS（默认14天）：只作用于油耗计算（覆盖工作日短途+周末长途）；
     *    历史记录按完整原始列表持久化，不再按窗口过滤后写回（1.8.4 修：以前过期行被物理删除）；
     *  - 里程不增长的旧快照（另一路数据源）直接跳过，采样水位单调递增；
     *  - 采样降频：距上一条样本里程增长不足 SAMPLE_MIN_DELTA_KM(5km) 不新增采样；
     *  - 采样上限 300 条，超出只保留最近的；
     *  - 加油（油量上升）段自动排除；
     *  - 单段里程<1km（原地/加油）跳过；
     *  - 证据不足（累计里程<20km 或累计烧油<3L）或均值超合理区间时不出真实值；
     *    证据够时按烧油量向"最近有效估计"加权融合，无硬切换悬崖。
     * @return 估算的真实百公里油耗 L/100km
     */
    private static synchronized float sampleAndEstimateFuel(Context ctx, int fuelI, int mileI) {
        // 手填模式：始终用用户值。自动模式：新一轮开头样本不足时用上一轮真实油耗过渡，
        // 连上一轮都没有（首次安装）才回退用户设置值。
        float userFallback = sFuelPer100km;
        float fallback = (!sFuelModeManual && sLastRoundFuel > 0f) ? sLastRoundFuel : userFallback;
        if (ctx == null || fuelI <= 0 || mileI <= 0) {
            sFuelTier = 0;
            return fallback;
        }

        android.content.SharedPreferences sp =
                ctx.getSharedPreferences(SP_FUEL, Context.MODE_PRIVATE);
        String raw = sp.getString(KEY_FUEL_SAMPLES, "");
        java.util.ArrayList<int[]> hist = new java.util.ArrayList<>();
        long nowMs = System.currentTimeMillis();
        long nowSec = nowMs / 1000L;
        long windowSec = FUEL_WINDOW_DAYS * 86400L;
        if (raw != null && !raw.isEmpty()) {
            for (String seg : raw.split(",")) {
                String[] p = seg.split(":");
                if (p.length < 2) continue;
                try {
                    int m = Integer.parseInt(p[0]);
                    int f = Integer.parseInt(p[1]);
                    long t = p.length >= 3 ? Long.parseLong(p[2]) : 0L;
                    if (m <= 0 || f <= 0) continue;
                    // 1.8.4：历史记录全量保留（不再在这里丢掉超窗口行，否则写回时被物理删除）
                    hist.add(new int[]{m, f, (int) (t / 1000L)});
                } catch (Throwable ignored) { }
            }
        }
        // 计算视图 samples：只取 14 天窗口内的样本（无时间戳的旧格式/加油锚点样本保留兼容）。
        // 时间窗口只作用于油耗计算，历史展示/条数统计用完整的 hist。
        java.util.ArrayList<int[]> samples = new java.util.ArrayList<>();
        for (int[] a : hist) {
            if (a[2] > 0 && nowSec - a[2] > windowSec) continue;
            samples.add(a);
        }

        int[] last = samples.isEmpty() ? null : samples.get(samples.size() - 1);

        // 物理闸门（评审共识）：油量超出油箱+1L 属坏数据，丢弃本采样
        if (fuelI > FUEL_TANK_L + 1) {
            log("[FUEL] 油量读数异常(" + fuelI + "L>油箱" + FUEL_TANK_L + "L)，丢弃");
            return finishDisplay(fuelTotals(samples), fallback);
        }

        // ⓪ 里程不增长：车况有两路数据源（蓝牙实时 / 网络缓存快照），缓存比实时旧，
        //    里程来回跳。旧快照直接跳过、绝不清历史——1.5.0 在此用"里程倒退清空"，
        //    被两路交替数据把采样清得只剩1-2条，油耗永远回退兜底值（用户实测抓到）。
        //    只有里程大幅倒退（>200km，真·换车/数据重置）才清空重来。
        if (last != null && mileI <= last[0]) {
            if (last[0] - mileI > 200) {
                samples.clear();
                hist.clear();
                persistSamples(sp, hist);
                clearPending(sp);
                log("[FUEL] 里程大幅倒退(" + last[0] + "→" + mileI + ")，清空历史");
                sFuelTier = 0;
                return fallback;
            }
            return finishDisplay(fuelTotals(samples), fallback);
        }

        // ⓪.5 采样降频（1.8.4）：距上一条采样里程增长不足 SAMPLE_MIN_DELTA_KM 就不新增记录，
        //     避免短途/频繁刷新把条数配额很快烧完；本条车况仍按已有样本照常出估算。
        if (last != null && mileI - last[0] < SAMPLE_MIN_DELTA_KM) {
            return finishDisplay(fuelTotals(samples), fallback);
        }

        // ① 加油检测（残差法）：预期油量 = 上次油量 − 基线油耗×里程增量，实测比预期
        //    高过阈值 → 疑似加油。比旧判据 f1>f0+2L 强在长间隔下能抓住"加了油但没超过
        //    旧水位"的情况（漏检会让油耗被严重低估→续航虚高，危险方向）。
        //    疑似不立即重置（状态机）：挂起，等下一样本确认——回弹噪声下一样本会掉回
        //    预期（撤销，不重置/不结算/不写基线）；持续偏高才确认结算上一轮。
        float pendOldFuel = sp.getFloat("pend_old_fuel", 0f);
        int pendCount = sp.getInt("pend_count", 0);
        if (pendOldFuel > 0f && pendCount > 0 && pendCount <= samples.size()) {
            // 挂起中：用疑似起点（挂起时最后一个正常采样）重算残差做确认/撤销
            int pendOldOdo = sp.getInt("pend_old_odo", 0);
            if (refuelSuspected(pendOldFuel, pendOldOdo, fuelI, mileI)) {
                // 确认加油：结算疑似起点之前的上一轮（这是基线唯一更新时刻）
                java.util.List<int[]> prevSeg =
                        new java.util.ArrayList<>(samples.subList(0, pendCount));
                float[] pt = fuelTotals(prevSeg);
                float prevDisp = finishDisplay(pt, fallback);
                if (pt != null && pt[0] >= FUEL_MIN_OIL && pt[1] >= 20f) {
                    float prevAvg = pt[0] * 100f / pt[1];
                    if (prevAvg >= FUEL_MIN && prevAvg <= FUEL_MAX) updateBaseline(prevAvg, pt[0]);
                }
                // 过渡值用"吸收完段证据后的基线"，不用融合显示值——平滑只发生一次，
                // 融合输出回流 = 双重平滑/自漂移（评审共识）。显示连续性由 w 与慢EMA吸收。
                sLastRoundFuel = sLastValidRate > 0f ? sLastValidRate : prevDisp;
                try {
                    ctx.getSharedPreferences(SP_CFG, Context.MODE_PRIVATE).edit()
                            .putFloat("last_round_fuel", sLastRoundFuel).apply();
                } catch (Throwable ignored) { }
                log("[FUEL] 确认加油(疑似起点" + pendOldFuel + "L→现" + fuelI + "L)，上一轮显示="
                        + String.format(java.util.Locale.US, "%.1f", prevDisp) + "，过渡值=基线"
                        + String.format(java.util.Locale.US, "%.1f", sLastRoundFuel));
                // 新一轮从疑似加油后的第一个采样（候选点）起步；
                // 满油锚点：读数接近满箱时按满箱计（满箱读数只会偏低不会偏高，段起点误差单侧化）
                int pendMile = sp.getInt("pend_mile", 0);
                int pendFuel = sp.getInt("pend_fuel", 0);
                if (pendFuel >= FUEL_TANK_L - 2) pendFuel = FUEL_TANK_L;
                samples.clear();
                hist.clear();
                if (pendMile > 0 && pendFuel > 0) {
                    int[] anchor = new int[]{pendMile, pendFuel, 0};
                    samples.add(anchor);
                    hist.add(anchor);
                }
                int[] fresh = new int[]{mileI, fuelI, (int) nowSec};
                samples.add(fresh);
                hist.add(fresh);
                persistSamples(sp, hist);
                clearPending(sp);
                return prevDisp;   // 新一轮证据不足，显示过渡值，档位由 finishDisplay 标好
            } else {
                // 撤销：油表回弹/坡道噪声掉了回来。不重置、不结算、不写基线；
                // 候选采样保留在序列里（其后的下降段按真实下降计入，总台阶不丢）
                log("[FUEL] 疑似加油被撤销(疑似起点" + pendOldFuel + "L→现" + fuelI + "L，回落)，继续原周期");
                clearPending(sp);
                pendOldFuel = 0f;
            }
        }
        if (last != null && pendOldFuel <= 0f && refuelSuspected(last[1], last[0], fuelI, mileI)) {
            // 新疑似：挂起待确认，本轮不重置、不结算
            sp.edit()
              .putFloat("pend_old_fuel", last[1])
              .putInt("pend_old_odo", last[0])
              .putInt("pend_count", samples.size())
              .putInt("pend_mile", mileI)
              .putInt("pend_fuel", fuelI)
              .apply();
            log("[FUEL] 疑似加油(上次" + last[1] + "L 现实际" + fuelI + "L)，挂起待下一样本确认");
        }

        int[] added = new int[]{mileI, fuelI, (int) nowSec};
        hist.add(added);
        while (hist.size() > MAX_FUEL_SAMPLES) hist.remove(0);
        samples.add(added);
        while (samples.size() > MAX_FUEL_SAMPLES) samples.remove(0);
        persistSamples(sp, hist);
        return finishDisplay(fuelTotals(samples), fallback);
    }

    /** 清掉加油挂起状态 */
    private static void clearPending(android.content.SharedPreferences sp) {
        sp.edit().remove("pend_old_fuel").remove("pend_old_odo")
                .remove("pend_count").remove("pend_mile").remove("pend_fuel").apply();
    }

    /**
     * 加油疑似判定（两档）：
     *  - 有基线：残差法。预期油量 = 锚点油量 − 基线油耗×Δ里程，实测 > 预期 + max(2L, 1.5σ)
     *    判疑似。长间隔下能抓"加了油但没超过旧水位"的漏检（漏检→油耗低估→续航虚高，危险方向）。
     *  - 冷启动（基线未建立）：残差依赖不可靠的手填 prior，退回原始跃升规则（≥3L），
     *    宁可漏检不错杀——错杀会切出烧油不足3L的短段并污染唯一的历史（评审共识）。
     */
    private static boolean refuelSuspected(float anchorFuel, float anchorOdo, float fuelI, float mileI) {
        if (sLastValidRate > 0f) {
            float ratePrior = sLastValidRate / 100f;   // L/km
            float dKm = mileI - anchorOdo;
            float expected = anchorFuel - ratePrior * dKm;
            float sigma = 1.0f + 0.25f * ratePrior * dKm;
            return fuelI > expected + Math.max(REFUEL_MIN_L, 1.5f * sigma);
        }
        return fuelI >= anchorFuel + 3;
    }

    /**
     * 展示值：总量法原始段均值 + 按烧油量向基线加权融合（取消"够20km硬切换"的悬崖）。
     * w = 本轮烧油L ÷ (烧油L + 3L)：证据少 → 基线为主；烧油多了 → 本轮均值为主。
     * ★只算显示，绝不写回基线——融合输出回流基线是 IIR 自反馈，会慢漂移（评审共识）。
     * 证据档位：烧油≥5L 真实反推(2)；3~5L 初步估计(1)；不足/异常 → 兜底(0)。
     */
    private static float finishDisplay(float[] totals, float fallback) {
        if (totals == null) {
            sFuelTier = 0;
            return fallback;
        }
        float totalOil = totals[0], totalKm = totals[1];
        if (totalKm < 20f || totalOil < FUEL_MIN_OIL) {
            sFuelTier = 0;
            return fallback;
        }
        float avg = totalOil * 100f / totalKm;
        if (avg < FUEL_MIN || avg > FUEL_MAX) {
            sFuelTier = 0;
            if (avg < FUEL_MIN) {
                // 漏检加油的典型特征：油耗低得离谱。该段不进基线，只记日志（可见降级）
                log("[FUEL] 段均油耗异常偏低(" + String.format(java.util.Locale.US, "%.1f", avg)
                        + "L/100km)，疑似漏检加油，该段不作为基线证据");
            }
            return fallback;
        }
        float rate = avg;
        if (sLastValidRate > 0f) {
            float w = totalOil / (totalOil + 3f);
            rate = w * avg + (1f - w) * sLastValidRate;
        }
        sFuelTier = totalOil >= FUEL_REAL_OIL ? 2 : 1;
        return rate;
    }

    /**
     * 基线更新：只吃"原始段均值"，不吃融合输出；只在加油结算时调用（每段最多一次）。
     * 慢 EMA：alpha = 烧油L/(烧油L+8)，小段影响小、大段影响大；无基线时冷启动直接取段均值。
     */
    private static void updateBaseline(float avg, float burned) {
        float nv;
        if (sLastValidRate <= 0f) {
            nv = avg;
        } else {
            float alpha = burned / (burned + BASELINE_K);
            nv = sLastValidRate + alpha * (avg - sLastValidRate);
        }
        if (nv >= FUEL_MIN && nv <= FUEL_MAX) {
            sLastValidRate = nv;
            try {
                android.content.Context c = sAppCtx;
                if (c != null) c.getSharedPreferences(SP_CFG, Context.MODE_PRIVATE)
                        .edit().putFloat("last_valid_rate", nv).apply();
            } catch (Throwable ignored) { }
        }
    }

    /** 总量法统计：Σ有效耗油(L) 与 Σ有效里程(km)。样本<2条返回 null。
     *  里程：所有增量≥1km 的段全部计入——油表是整数升量化，"油量没动"的段同样
     *  在烧油（不足 1 升的量体现在下一次下降里），剔除会把里程砍掉两成多、油耗被
     *  严重抬高（2026-12-07 用户实测：14L/103km 被算成 14L/79km=17.7）。
     *  耗油：只累计油量下降段的 df（无加油/无回弹时等价于窗口净耗油）。 */
    private static float[] fuelTotals(java.util.List<int[]> s) {
        if (s == null || s.size() < 2) return null;
        float totalOil = 0f, totalKm = 0f;
        for (int i = 1; i < s.size(); i++) {
            int[] prev = s.get(i - 1);
            int[] cur = s.get(i);
            int dm = cur[0] - prev[0];   // 里程增量
            int df = prev[1] - cur[1];   // 油量减少量（负=加油/回弹）
            if (dm < MIN_DELTA_KM) continue;
            totalKm += dm;
            if (df > 0) totalOil += df;
        }
        return new float[]{totalOil, totalKm};
    }

    /** 把采样序列持久化到奥智联私有 SP：mile:oil:ts（毫秒） */
    private static void persistSamples(android.content.SharedPreferences sp,
                                       java.util.List<int[]> samples) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < samples.size(); i++) {
            if (i > 0) sb.append(',');
            int[] a = samples.get(i);
            sb.append(a[0]).append(':').append(a[1]).append(':').append(a[2] * 1000L);
        }
        sp.edit().putString(KEY_FUEL_SAMPLES, sb.toString()).apply();
    }

    /**
     * 字段实测：carLocation=总里程；realTimeOilLevel=升；enduranceMileage 恒 0；温度单位 0.1℃
     */
    private void pushCarData(JSONObject d) {
        try {
            Context ctx = sAppCtx;
            if (ctx == null) return;

            int fuelI = d.optInt("realTimeOilLevel", 0);
            int mileI = d.optInt("carLocation", 0);
            String fuel = fuelI > 0 ? String.valueOf(fuelI) : "--";
            String mileage = mileI > 0 ? String.valueOf(mileI) : "--";
            int fuelPct = fuelI > 0 ? Math.min(100, Math.round(fuelI * 100f / FUEL_TANK_L)) : 0;

            int rangeI = d.optInt("enduranceMileage", 0);
            float autoFuel = sampleAndEstimateFuel(ctx, fuelI, mileI); // 自动反推值（供查看）
            // 手填模式固定用用户值算续航；自动模式用反推值
            float effectiveFuel = sFuelModeManual ? sFuelPer100km : autoFuel;
            int rangeEst = rangeI > 0 ? rangeI
                    : (fuelI > 0 ? Math.round(fuelI * 100f / effectiveFuel) : 0);
            // 本地反推的续航取整到 5km：整数升量化会让个位数字跳动，取整掩盖（评审建议）
            if (rangeI <= 0 && rangeEst > 0) rangeEst = Math.max(5, (rangeEst / 5) * 5);
            String range = rangeEst > 0 ? String.valueOf(rangeEst) : "--";
            String fuelAuto = String.format(java.util.Locale.US, "%.1f", autoFuel);
            // 采样历史原始串，推给桌面进程供设置页核对
            String fuelSamples = "";
            try {
                fuelSamples = ctx.getSharedPreferences(SP_FUEL, Context.MODE_PRIVATE)
                        .getString(KEY_FUEL_SAMPLES, "");
            } catch (Throwable ignored) { }
            if (fuelSamples == null) fuelSamples = "";

            String tempOut = fmtTemp(d.optInt("outsideTemperature", 0));
            // 车内温度熄火时原生层恒为 0（App 自己也置空）；第二行改用电瓶电压。
            // 官方 App 算法：batteryVolta/10 + "V"，熄火后仍有真实读数，电瓶亏电能早期发现。
            int voltaRaw = d.optInt("batteryVolta", 0);
            String tempIn = voltaRaw > 0 ? fmtVolta(voltaRaw) : "--";
            int online = d.optInt("isOnline", 0);
            String time = new java.text.SimpleDateFormat("HH:mm", java.util.Locale.CHINA)
                    .format(new java.util.Date());

            Intent data = new Intent("io.github.conanxz.audikeywidget.DATA");
            data.setPackage("io.github.conanxz.audikeywidget");
            data.putExtra("range", range);
            data.putExtra("fuel", fuel);
            data.putExtra("fuelPct", String.valueOf(fuelPct));
            data.putExtra("tempOut", tempOut);
            data.putExtra("tempIn", tempIn);
            data.putExtra("mileage", mileage);
            data.putExtra("time", time);
            data.putExtra("online", online);
            data.putExtra("fuelAuto", fuelAuto);
            data.putExtra("fuelAutoReal", String.valueOf(sFuelTier));
            data.putExtra("fuelSamples", fuelSamples);
            data.putExtra("fuelMode", sFuelModeManual ? "manual" : "auto");
            data.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
            ctx.sendBroadcast(data);
            log("[DATA] 推送 续航=" + range + " 油量=" + fuel + "L(" + fuelPct + "%) 自动油耗="
                    + fuelAuto + (sFuelTier == 2 ? "(真实反推)" : sFuelTier == 1 ? "(初步估计)" : "(兜底)")
                    + " 生效=" + String.format(java.util.Locale.US, "%.1f", effectiveFuel)
                    + "(" + (sFuelModeManual ? "手填" : "自动") + ") 采样数="
                    + (fuelSamples.isEmpty() ? 0 : fuelSamples.split(",").length)
                    + " 外温=" + tempOut + " 电瓶=" + tempIn + " 里程=" + mileage + " 在线=" + online);
        } catch (Throwable t) {
            log("[DATA] 推送失败: " + causeOf(t));
        }
    }

    /** 温度字段单位是 0.1℃，保留 1 位小数（125 → 12.5），与原 App 显示一致 */
    private static String fmtTemp(int raw) {
        if (raw == 0) return "--";
        float v = raw / 10.0f;
        // 已是整十（如 130 → 13.0）时去掉末尾的 .0，保留一位有效小数
        if (Math.abs(v - Math.round(v)) < 0.001f) return String.valueOf(Math.round(v));
        return String.format(java.util.Locale.US, "%.1f", v);
    }

    /** 电压单位 0.1V（126 → 12.6V），与官方 App 的 batteryVolta/10+"V" 一致 */
    private static String fmtVolta(int raw) {
        if (raw <= 0) return "--";
        return String.format(java.util.Locale.US, "%.1f", raw / 10.0f);
    }

    // ==================== 反射小工具 ====================

    private static Object callMaybeStatic(Class<?> cls, String name, Class<?>[] types, Object[] args) throws Throwable {
        Method m = cls.getDeclaredMethod(name, types);
        m.setAccessible(true);
        if (Modifier.isStatic(m.getModifiers())) return m.invoke(null, args);
        Object inst = cls.getDeclaredConstructor().newInstance();
        return m.invoke(inst, args);
    }

    private static Object invokeMaybeStatic(Class<?> cls, Method m, Object[] args) throws Throwable {
        if (Modifier.isStatic(m.getModifiers())) return m.invoke(null, args);
        Object inst = cls.getDeclaredConstructor().newInstance();
        return m.invoke(inst, args);
    }

    private static int parseIntSafe(Object o) {
        try { return Integer.parseInt(String.valueOf(o)); } catch (Throwable t) { return -1; }
    }

    private static void mainPost(Runnable r) {
        new android.os.Handler(android.os.Looper.getMainLooper()).post(r);
    }

    private static String shorten(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }

    /** 异常根因链，反射调用时真正的错误藏在 cause 里 */
    private static String causeOf(Throwable t) {
        Throwable cur = t;
        StringBuilder sb = new StringBuilder();
        java.util.Set<Throwable> seen = new java.util.HashSet<>();
        while (cur != null && seen.add(cur)) {
            if (sb.length() > 0) sb.append(" <- ");
            sb.append(cur.getClass().getSimpleName()).append(": ").append(cur.getMessage());
            cur = cur.getCause();
        }
        return sb.toString();
    }

    /** 格式探针：在 App 进程里直接调原生方法，确认各字段该怎么传（不需要车） */
    private void probeFormats() {
        try {
            Class<?> cfgCls = findClass("com.kdwl.ble_plugin.utils.cmdencrypt.SdkCmdConfig", sCl);
            Object cfg = cfgCls.getDeclaredConstructor().newInstance();

            Method dec = cfgCls.getDeclaredMethod("getDecryptData", String.class);
            dec.setAccessible(true);
            for (String s : new String[]{"610100", "NjEwMTAw", "4100", "NDEwMA=="}) {
                try {
                    log("[PROBE] getDecryptData(\"" + s + "\") = \"" + dec.invoke(cfg, s) + "\"");
                } catch (Throwable t) {
                    log("[PROBE] getDecryptData(\"" + s + "\") 异常: " + causeOf(t));
                }
            }
            probeBean(cfgCls, cfg, "getLock", true);
            probeBean(cfgCls, cfg, "getLock", false);
            probeBean(cfgCls, cfg, "getCarOBD", null);
            notifyStatus("探针完成");
        } catch (Throwable t) {
            log("[PROBE] 整体异常: " + causeOf(t));
        }
    }

    private void probeBean(Class<?> cfgCls, Object cfg, String method, Boolean boolArg) {
        try {
            Object bean = boolArg == null
                    ? cfgCls.getDeclaredMethod(method).invoke(cfg)
                    : cfgCls.getDeclaredMethod(method, boolean.class).invoke(cfg, boolArg);
            if (bean == null) { log("[PROBE] " + method + " 返回 null"); return; }
            String bt = "-", nd = "-";
            try { bt = String.valueOf(bean.getClass().getMethod("getBtCmd").invoke(bean)); } catch (Throwable ignored) { }
            try { nd = String.valueOf(bean.getClass().getMethod("getNetDict").invoke(bean)); } catch (Throwable ignored) { }
            log("[PROBE] " + method + (boolArg == null ? "()" : "(" + boolArg + ")")
                    + " btCmd=" + bt + " netDict=" + nd);
        } catch (Throwable t) {
            log("[PROBE] " + method + " 异常: " + causeOf(t));
        }
    }

    // ==================== hook（埋点，观察真实调用） ====================

    private void hookNativeSendCmd(final XC_LoadPackage.LoadPackageParam lp) {
        try {
            Class<?> cls = findClass("com.kdwl.ble_plugin.KDManager", lp.classLoader);
            XposedBridge.hookAllMethods(cls, "sendCMD", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    log("[APP sendCMD] ▶ 命中（含 App 自己点的）");
                    dumpArgs(p.args);
                }
            });
            log("hook 成功: KDManager.sendCMD");
        } catch (Throwable t) {
            log("hookNativeSendCmd 失败: " + causeOf(t));
        }
    }

    private void hookBleLinkMethods(final XC_LoadPackage.LoadPackageParam lp) {
        try {
            Class<?> cls = findClass("com.kdwl.ble_plugin.KDManager", lp.classLoader);
            int n = 0;
            for (final Method m : cls.getDeclaredMethods()) {
                String name = m.getName();
                String lower = name.toLowerCase();
                if (!(lower.contains("connect") || lower.contains("disconnect")
                        || lower.contains("status") || lower.contains("state"))) continue;
                try {
                    final String fname = name;
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam p) {
                            String ret = p.getResult() == null ? "null" : String.valueOf(p.getResult());
                            log("[APP " + m.getName() + "] 返回=" + ret);
                            if (fname.toLowerCase().contains("state")) {
                                new android.os.Handler(android.os.Looper.getMainLooper())
                                        .postDelayed(new Runnable() {
                                            @Override public void run() { maybeProbeBle(); }
                                        }, 1500);
                            }
                        }
                    });
                    n++;
                } catch (Throwable ignored) { }
            }
            log("hook 成功: KDManager 连接类方法 " + n + " 个");
        } catch (Throwable t) {
            log("hookBleLinkMethods 失败: " + causeOf(t));
        }
    }

    /** 原生发送管线的进/出，用来定位到底哪一步抛异常 */
    private void hookSendPipeline(final XC_LoadPackage.LoadPackageParam lp) {
        try {
            Class<?> uni = findClass("com.kdwl.ble_plugin.utils.KDUniManagersUtil", lp.classLoader);
            XposedBridge.hookAllMethods(uni, "sendCommand", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    log("[管线] 进入 sendCommand 参数数=" + (p.args == null ? 0 : p.args.length));
                }
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    log("[管线] 离开 sendCommand");
                }
            });
            log("hook 成功: KDUniManagersUtil.sendCommand");
        } catch (Throwable t) {
            log("hookSendPipeline 失败: " + causeOf(t));
        }
    }

    private static void dumpArgs(Object[] args) {
        if (args == null) { log("  参数=null"); return; }
        for (int i = 0; i < args.length; i++) {
            Object a = args[i];
            if (a == null) log("  args[" + i + "] = null");
            else if (a instanceof Map) log("  args[" + i + "] Map = " + dumpMap(a));
            else log("  args[" + i + "] 类型=" + a.getClass().getName());
        }
    }

    private static String dumpMap(Object obj) {
        if (!(obj instanceof Map)) return String.valueOf(obj);
        Map<?, ?> m = (Map<?, ?>) obj;
        StringBuilder sb = new StringBuilder("{");
        for (Map.Entry<?, ?> e : m.entrySet()) {
            sb.append(e.getKey()).append("=").append(escape(String.valueOf(e.getValue()))).append(", ");
        }
        sb.append("}");
        return sb.toString();
    }

    private static String escape(String s) {
        return s == null ? "null" : s.replace("\n", "\\n").replace("\r", "\\r");
    }

    // ==================== 日志 ====================

    private static String extLogPath() {
        try {
            if (sAppCtx == null) return "(无 context)";
            java.io.File dir = sAppCtx.getExternalFilesDir(null);
            return dir == null ? "(不可用)" : new java.io.File(dir, LOG_NAME).getAbsolutePath();
        } catch (Throwable t) {
            return "(取路径失败)";
        }
    }

    private static void clearLog() {
        try {
            new java.io.File(LOG_FILE).delete();
            java.io.File old = new java.io.File(LOG_FILE + ".old");
            if (old.exists()) old.delete();
        } catch (Throwable ignored) { }
        try {
            if (sAppCtx != null) {
                java.io.File dir = sAppCtx.getExternalFilesDir(null);
                if (dir != null) new java.io.File(dir, LOG_NAME).delete();
            }
        } catch (Throwable ignored) { }
        log("========== 日志已清空，从此刻开始记录 ==========");
    }

    private static void log(String msg) {
        XposedBridge.log(TAG + ": " + msg);
        String line = new java.text.SimpleDateFormat("MM-dd HH:mm:ss.SSS",
                java.util.Locale.CHINA).format(new java.util.Date()) + "  " + msg + "\n";
        writeFile(LOG_FILE, line);
        try {
            if (sAppCtx != null) {
                java.io.File dir = sAppCtx.getExternalFilesDir(null);
                if (dir != null) writeFile(new java.io.File(dir, LOG_NAME).getAbsolutePath(), line);
            }
        } catch (Throwable ignored) { }
    }

    private static void writeFile(String path, String line) {
        try {
            java.io.File f = new java.io.File(path);
            if (f.exists() && f.length() > 1024 * 1024) {
                java.io.File old = new java.io.File(path + ".old");
                if (old.exists()) old.delete();
                f.renameTo(old);
            }
            java.io.FileOutputStream fos = new java.io.FileOutputStream(path, true);
            fos.write(line.getBytes("UTF-8"));
            fos.flush();
            fos.close();
        } catch (Throwable ignored) { }
    }

    private static void notifyStatus(String text) {
        log("[STATUS] " + text);
        try {
            if (sAppCtx == null) return;
            Intent i = new Intent(ACTION_STATUS);
            i.setPackage("io.github.conanxz.audikeywidget");
            i.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
            i.putExtra("status", text);
            sAppCtx.sendBroadcast(i);
        } catch (Throwable ignored) { }
    }
}
