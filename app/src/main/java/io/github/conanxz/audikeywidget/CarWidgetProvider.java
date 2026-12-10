package io.github.conanxz.audikeywidget;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.widget.RemoteViews;

/**
 * 奥智联车控桌面小部件。
 *
 * 数据来源：模块在奥智联进程内 hook 到车况后，通过广播 io.github.conanxz.audikeywidget.DATA 把
 *           续航/油量/温度/里程丢过来，本部件收到后缓存并刷新显示。
 * 按钮：解锁/上锁/寻车/更多 → 发广播 io.github.conanxz.audikeywidget.CMD（由模块在奥智联进程内执行）。
 *       更多 → 直接打开奥智联 App。
 *
 * 注意：小部件在桌面进程，和奥智联进程是两个进程；
 *       真正发蓝牙指令靠模块在奥智联进程里跑，所以前提是奥智联进程存活 + 已连车的蓝牙。
 */
public class CarWidgetProvider extends AppWidgetProvider {

    public static final String ACTION_DATA = "io.github.conanxz.audikeywidget.DATA";
    public static final String ACTION_CMD = "io.github.conanxz.audikeywidget.CMD";
    public static final String ACTION_STATUS = "io.github.conanxz.audikeywidget.STATUS";
    private static final String SP = "audikey_widget";

    /** 用于状态提示自动恢复成时间 */
    private static final android.os.Handler H =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private static Runnable sClearStatus;

    @Override
    public void onUpdate(Context context, AppWidgetManager mgr, int[] ids) {
        for (int id : ids) {
            mgr.updateAppWidget(id, buildViews(context, id));
        }
        requestDataPull(context);
    }

    /** 向奥智联进程请求一次车况数据（模块收到后读库并回推 DATA 广播） */
    private void requestDataPull(Context context) {
        // 先无界面唤醒奥智联进程，进程没启动也能拉到车况
        WakeUtil.ensureAudiAlive(context);
        try {
            Intent i = new Intent(ACTION_CMD);
            i.setPackage("com.kdwl.audi");
            i.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
            i.putExtra("cmd", "data");
            i.putExtra("fuel", Config.getFuel(context));
            context.sendBroadcast(i);
        } catch (Throwable ignored) { }
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        String action = intent.getAction();

        if (ACTION_CMD.equals(action)) {
            // 按钮点击先回到自己：本地立刻亮"发送中"，再转发给奥智联进程执行。
            // 这样即便模块侧没跑起来，用户也能在 7 秒后看到"无响应"，而不是一片死寂。
            final String cmd = intent.getStringExtra("cmd");
            if (cmd == null) return;
            final long clickAt = System.currentTimeMillis();
            final Context app = context.getApplicationContext();

            // 危险指令（启动/熄火/后备箱/空调）二次确认，防口袋误触：
            // 第一次点 → 显示"再点一次确认"，5 秒内再点同一个才真正下发。
            if (Config.isDangerous(cmd)) {
                SharedPreferences cf = context.getSharedPreferences(SP, Context.MODE_PRIVATE);
                String pend = cf.getString("pend_cmd", "");
                long pendAt = cf.getLong("pend_at", 0L);
                if (!cmd.equals(pend) || clickAt - pendAt > 5000L) {
                    cf.edit().putString("pend_cmd", cmd).putLong("pend_at", clickAt).apply();
                    cf.edit().putString("status", Config.labelOf(cmd) + "? 再点一次")
                            .putLong("status_at", 0L).putString("status_kind", "cmd").apply();
                    refreshAll(context);
                    return;
                }
                cf.edit().putString("pend_cmd", "").putLong("pend_at", 0L).apply();
            }

            // 点时间徽章 = 主动刷新车况（data），与解锁/上锁区分开：文案不同、收到数据即清状态。
            final boolean isRefresh = "data".equals(cmd);
            context.getSharedPreferences(SP, Context.MODE_PRIVATE).edit()
                    .putString("status", isRefresh ? "刷新中…" : labelOf(cmd) + " 发送中")
                    .putLong("status_at", 0L)
                    .putString("status_kind", isRefresh ? "refresh" : "cmd")
                    .apply();
            refreshAll(context);
            // 奥智联进程可能被杀，先无界面把它拉起来（LSP 注入后会自动推数据）。
            // 这样点刷新/按钮不再要求用户手动打开 App。
            WakeUtil.ensureAudiAlive(context);
            try {
                Intent f = new Intent(ACTION_CMD);
                f.setPackage("com.kdwl.audi");
                f.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
                f.putExtra("cmd", cmd);
                f.putExtra("fuel", Config.getFuel(context));
                context.sendBroadcast(f);
            } catch (Throwable ignored) { }
            // 送达确认补发：模块收到指令后几乎立刻回 STATUS 回执（"连接蓝牙中"等），
            // 刷新的回执则是 DATA 广播（同样会更新 status_at）。若 4 秒仍无回执，
            // 说明第一次广播落在了进程冷启动、CMD 接收器注册完成之前被永久丢弃——
            // 此时进程多半已注入完毕，补发一次必达。只在确认丢失时补发，不会双重执行。
            H.postDelayed(new Runnable() {
                @Override public void run() {
                    SharedPreferences s = app.getSharedPreferences(SP, Context.MODE_PRIVATE);
                    if (s.getLong("status_at", 0L) >= clickAt) return; // 模块已收到，不补发
                    // 防第一次 startService 被系统拦下进程没起来：补发前再拉一次
                    WakeUtil.ensureAudiAlive(app);
                    try {
                        Intent r = new Intent(ACTION_CMD);
                        r.setPackage("com.kdwl.audi");
                        r.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
                        r.putExtra("cmd", cmd);
                        r.putExtra("fuel", Config.getFuel(app));
                        app.sendBroadcast(r);
                    } catch (Throwable ignored) { }
                }
            }, 4000);
            // 12 秒仍无回执 → 说明模块没接上（App 进程没起来）。不再自动去拉界面，
            // 直接引导用户按"更多"自己打开奥智联——人在车边，App 一起来功能就都正常了。
            H.postDelayed(new Runnable() {
                @Override public void run() {
                    SharedPreferences s = app.getSharedPreferences(SP, Context.MODE_PRIVATE);
                    if (s.getLong("status_at", 0L) < clickAt) {
                        SharedPreferences.Editor se = s.edit()
                                .putString("status", isRefresh ? "刷新较慢·稍候" : "请按更多打开App");
                        // 保留 refresh 标记，待后续任意 DATA 到达自动清除提示
                        if (!isRefresh) se.putString("status_kind", "");
                        se.apply();
                        refreshAll(app);
                    }
                }
            }, 12000);
            return;
        }

        if (ACTION_DATA.equals(action)) {
            // 模块推来的车况数据，落缓存再刷新
            SharedPreferences sp = context.getSharedPreferences(SP, Context.MODE_PRIVATE);
            SharedPreferences.Editor e = sp.edit();
            e.putString("range", intent.getStringExtra("range"));
            e.putString("fuel", intent.getStringExtra("fuel"));
            e.putString("fuelPct", intent.getStringExtra("fuelPct"));
            e.putString("tempOut", intent.getStringExtra("tempOut"));
            e.putString("tempIn", intent.getStringExtra("tempIn"));
            e.putString("mileage", intent.getStringExtra("mileage"));
            e.putString("time", intent.getStringExtra("time"));
            int online = intent.getIntExtra("online", -1);
            if (online >= 0) e.putInt("online", online);
            // 油耗模式/自动值/采样历史写进 Config.SP，供设置页读取核对
            String fuelAuto = intent.getStringExtra("fuelAuto");
            String fuelSamples = intent.getStringExtra("fuelSamples");
            String fuelMode = intent.getStringExtra("fuelMode");
            SharedPreferences.Editor ce = context.getSharedPreferences(
                    Config.SP, Context.MODE_PRIVATE).edit();
            if (fuelAuto != null) ce.putString(Config.K_FUEL_AUTO, fuelAuto);
            String fuelAutoReal = intent.getStringExtra("fuelAutoReal");
            if (fuelAutoReal != null) ce.putString(Config.K_FUEL_AUTO_REAL, fuelAutoReal);
            if (fuelSamples != null) ce.putString(Config.K_FUEL_SAMPLES, fuelSamples);
            if (fuelMode != null) ce.putString(Config.K_FUEL_MODE, fuelMode);
            ce.apply();
            // 若这次 DATA 是由"点时间徽章"触发的，清掉"刷新中…"并标记已响应，
            // 让徽章恢复新时间戳，同时阻止 7 秒超时回调误报"刷新失败"。
            if ("refresh".equals(sp.getString("status_kind", ""))) {
                e.putString("status", "");
                e.putString("status_kind", "");
                e.putLong("status_at", System.currentTimeMillis());
            }
            e.apply();
            refreshAll(context);
        } else if (ACTION_STATUS.equals(action)) {
            // 模块推来的执行结果：先显示出来，4 秒后自动恢复成更新时间
            final String st = intent.getStringExtra("status");
            context.getSharedPreferences(SP, Context.MODE_PRIVATE).edit()
                    .putString("status", st == null ? "" : st)
                    .putLong("status_at", System.currentTimeMillis())
                    .putString("status_kind", "")
                    .apply();
            refreshAll(context);
            if (sClearStatus != null) H.removeCallbacks(sClearStatus);
            final Context app = context.getApplicationContext();
            sClearStatus = new Runnable() {
                @Override public void run() {
                    app.getSharedPreferences(SP, Context.MODE_PRIVATE).edit()
                            .putString("status", "").apply();
                    refreshAll(app);
                }
            };
            H.postDelayed(sClearStatus, 4000);
        }
    }

    private static String labelOf(String cmd) {
        if ("unlock".equals(cmd)) return "解锁";
        if ("lock".equals(cmd)) return "上锁";
        if ("search".equals(cmd)) return "寻车";
        return "操作";
    }

    private void refreshAll(Context context) {
        AppWidgetManager mgr = AppWidgetManager.getInstance(context);
        int[] ids = mgr.getAppWidgetIds(
                new android.content.ComponentName(context, getClass()));
        for (int id : ids) {
            mgr.updateAppWidget(id, buildViews(context, id));
        }
    }

    /** 布局资源，深色子类覆盖此方法即可复用全部逻辑 */
    protected int getLayoutRes() {
        return R.layout.widget_4x2;
    }

    /** 恢复默认时的背景图，深色子类覆盖成深色车图 */
    protected int getDefaultBgRes() {
        return R.drawable.a4l_bg;
    }

    /** 是否深色主题，深色子类覆盖为 true（决定面板透明度用哪一档、哪一色） */
    protected boolean isDarkTheme() {
        return false;
    }

    /** 按面板不透明度档位取对应 drawable 资源 id */
    protected static int panelRes(android.content.Context c, boolean dark, int alpha) {
        int pct = Math.max(0, Math.min(100, Math.round(alpha / 5f) * 5));
        String name = (dark ? "panel_d_" : "panel_l_") + pct;
        int id = c.getResources().getIdentifier(name, "drawable", c.getPackageName());
        // 找不到就回退到原始 drawable（理论上 42 档齐全，正常不会发生）
        return id != 0 ? id : (dark ? R.drawable.panel_dark : R.drawable.panel_light);
    }

    /** 深色子类覆盖：状态点用深绿而不是浅绿 */
    protected int getOnlineDotRes(boolean online) {
        return online ? R.drawable.dot_green : R.drawable.dot_gray;
    }

    /** 电瓶电压文字颜色（浅色主题）：正常深色、亏电红、无数据灰。深色子类覆盖。 */
    protected int getVoltaColor(boolean low, boolean blank) {
        if (blank) return 0xFF5F5E5A;
        return low ? 0xFFC0392B : 0xFF2C2C2A;
    }

    protected RemoteViews buildViews(Context context, int widgetId) {
        RemoteViews v = new RemoteViews(context.getPackageName(), getLayoutRes());
        SharedPreferences sp = context.getSharedPreferences(SP, Context.MODE_PRIVATE);

        String range = sp.getString("range", "--");
        String fuelPct = sp.getString("fuelPct", "0");
        String tempOut = sp.getString("tempOut", "--");
        String tempIn = sp.getString("tempIn", "--");
        String mileage = sp.getString("mileage", "--");
        String time = sp.getString("time", "--:--");

        // 自定义背景图（四款通用）；恢复默认须显式 setImageViewResource 覆盖，
        // 因为 RemoteViews 对已存在的小部件是 reapply 增量更新，不设置=保留上一次的 bitmap。
        android.graphics.Bitmap bg = BgImageUtil.get(context);
        if (bg != null) {
            v.setImageViewBitmap(R.id.widget_bg, bg);
        } else {
            v.setImageViewResource(R.id.widget_bg, getDefaultBgRes());
        }
        // 面板不透明度：按浅/深各存的档位换带圆角的分档 drawable
        v.setInt(R.id.widget_panel, "setBackgroundResource",
                panelRes(context, isDarkTheme(), Config.getPanelAlpha(context, isDarkTheme())));
        v.setTextViewText(R.id.widget_title, Config.getTitle4(context));
        v.setTextViewText(R.id.widget_range, range);
        v.setTextViewText(R.id.widget_fuel_lbl, "剩余续航 · 油量 " + fuelPct + "%");
        v.setTextViewText(R.id.widget_temp_out, isBlank(tempOut) ? "N/A" : tempOut + "°");
        // 第二行是电瓶电压：低于 12.0V 标红提醒亏电
        if (isBlank(tempIn)) {
            v.setTextViewText(R.id.widget_temp_in, "N/A");
            v.setTextViewTextSize(R.id.widget_temp_in,
                    android.util.TypedValue.COMPLEX_UNIT_SP, 14);
            v.setTextColor(R.id.widget_temp_in, getVoltaColor(false, true));
        } else {
            v.setTextViewText(R.id.widget_temp_in, tempIn + "V");
            v.setTextViewTextSize(R.id.widget_temp_in,
                    android.util.TypedValue.COMPLEX_UNIT_SP, 19);
            boolean low = false;
            try { low = Float.parseFloat(tempIn) < 12.0f; } catch (Throwable ignored) { }
            v.setTextColor(R.id.widget_temp_in, getVoltaColor(low, false));
        }
        v.setTextViewText(R.id.widget_mileage, mileage);
        // 车在线=绿点，离线=灰点
        int online = sp.getInt("online", 1);
        v.setImageViewResource(R.id.widget_online, getOnlineDotRes(online == 1));
        // 时间徽章兼作状态提示：执行结果出来时优先显示结果，4 秒后恢复成更新时间
        String status = sp.getString("status", "");
        v.setTextViewText(R.id.widget_time, isBlank(status) ? time + " 更新" : status);
        try {
            int p = Integer.parseInt(fuelPct);
            v.setProgressBar(R.id.widget_fuel_bar, 100, p, false);
        } catch (Throwable ignored) { }

        // 点时间徽章 = 主动刷新一次车况（进程存活时有效）
        v.setOnClickPendingIntent(R.id.widget_time, cmdIntent(context, "data"));
        // 点剩余续航数字 / 油量标签 = 直接进入设置页（最直观的入口）
        PendingIntent setPi = openSettingsIntent(context);
        v.setOnClickPendingIntent(R.id.widget_range, setPi);
        v.setOnClickPendingIntent(R.id.widget_fuel_lbl, setPi);
        // 四个按钮功能按设置页配置动态绑定；文字用短名（去掉验证标注）
        int[] btnIds = {R.id.btn_unlock, R.id.btn_lock, R.id.btn_search, R.id.btn_more};
        for (int i = 0; i < 4; i++) {
            String cmd = Config.getBtn4(context, i);
            v.setTextViewText(btnIds[i], Config.labelOf(cmd));
            bindButton(context, v, btnIds[i], cmd, i);
        }

        return v;
    }

    private boolean isBlank(String s) {
        return s == null || s.length() == 0 || "--".equals(s);
    }

    /**
     * 按配置给按钮绑定点击：none=禁用；more=打开奥智联 App；
     * 其余（含 data/control）统一走 CMD 回环，由 onReceive 处理超时和二次确认。
     * requestCode 用 slot 而不是 cmd.hashCode，避免两个按钮配了同一个 cmd 时 PendingIntent 互相覆盖。
     */
    private void bindButton(Context context, RemoteViews v, int btnId, String cmd, int slot) {
        if ("none".equals(cmd)) {
            v.setOnClickPendingIntent(btnId, null);
            return;
        }
        if ("more".equals(cmd)) {
            v.setOnClickPendingIntent(btnId, openAppIntent(context));
            return;
        }
        // ★ 2026-12-10 五版（泳杰酱：按一下不能黑一下，哪怕半秒也不行）：
        //   彻底不用中转页。所有按钮直接走广播回环 → 由模块在奥智联进程里处理。
        //   App 在后台时零拉起零闪；进程死了由 WakeUtil 无界面唤醒，仍不启动界面。
        //   网络和蓝牙都不成，才提示用户按"更多"自己打开 App。
        Intent i = new Intent(ACTION_CMD);
        i.setClass(context, getClass());
        i.putExtra("cmd", cmd);
        i.putExtra("slot", slot);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (android.os.Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        v.setOnClickPendingIntent(btnId,
                PendingIntent.getBroadcast(context, 100 + slot, i, flags));
    }

    /**
     * 哪些指令必须先经中转页拉起奥智联。
     * 2026-12-10 五版起**恒为 false**：中转页会带来闪一下的窗口切换，泳杰酱不接受；
     * 现在全靠"模块在奥智联进程里后台处理 + WakeUtil 无界面唤醒"，不启动任何界面。
     */
    static boolean needsBleBridge(String cmd) {
        return false;
    }

    /** 点续航数字 → 打开本模块设置页（油耗/车型/按钮配置） */
    private PendingIntent openSettingsIntent(Context context) {
        Intent i = new Intent(context, SettingsActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(context, 1005, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** 按下按钮 → 先回到本部件（亮"发送中"并盯超时），再由 onReceive 转发给模块执行 */
    private PendingIntent cmdIntent(Context context, String cmd) {
        Intent i = new Intent(ACTION_CMD);
        // 显式指定组件：这样广播一定回到本部件的 onReceive，而不是所有同名广播接收器
        i.setClass(context, getClass());
        i.putExtra("cmd", cmd);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (android.os.Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getBroadcast(context, cmd.hashCode(), i, flags);
    }

    /**
     * 更多 → 打开奥智联 App 主界面。
     *
     * 必须用显式 ComponentName：Android 11+ 有包可见性限制，
     * getLaunchIntentForPackage() 在本应用没有声明 <queries> 时直接返回 null，
     * 之前就是因此退化成空 Intent，启动被系统拒绝（result code=-91），按钮像坏了一样。
     */
    private PendingIntent openAppIntent(Context context) {
        Intent i = new Intent();
        i.setComponent(new android.content.ComponentName(
                "com.kdwl.audi", "io.dcloud.PandoraEntry"));
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (android.os.Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getActivity(context, 1001, i, flags);
    }
}
