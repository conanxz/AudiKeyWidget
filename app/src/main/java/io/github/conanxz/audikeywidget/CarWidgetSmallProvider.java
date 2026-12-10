package io.github.conanxz.audikeywidget;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.widget.RemoteViews;

/**
 * 2×2 紧凑版小部件：车图 + 续航/油量 + 解锁/上锁两个按钮。
 *
 * 与 4×2 共用同一份数据缓存（SharedPreferences: audikey_widget），
 * 模块推来的 DATA / STATUS 广播两个部件都会收到，各自刷新自己。
 */
public class CarWidgetSmallProvider extends AppWidgetProvider {

    private static final String SP = "audikey_widget";

    private static final android.os.Handler H =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private static Runnable sClearStatus;

    @Override
    public void onUpdate(Context context, AppWidgetManager mgr, int[] ids) {
        for (int id : ids) {
            mgr.updateAppWidget(id, buildViews(context, id));
        }
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        String action = intent.getAction();

        if (CarWidgetProvider.ACTION_CMD.equals(action)) {
            final String cmd = intent.getStringExtra("cmd");
            if (cmd == null) return;
            final long clickAt = System.currentTimeMillis();
            final Context app = context.getApplicationContext();

            // 危险指令二次确认（防误触），与 4×2 同一份 SP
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

            final boolean isRefresh = "data".equals(cmd);
            context.getSharedPreferences(SP, Context.MODE_PRIVATE).edit()
                    .putString("status", isRefresh ? "刷新中" : labelOf(cmd) + " 发送中")
                    .putLong("status_at", 0L)
                    .putString("status_kind", isRefresh ? "refresh" : "cmd")
                    .apply();
            refreshAll(context);
            // 奥智联进程可能被杀，先无界面把它拉起来（LSP 注入后会自动推数据）。
            WakeUtil.ensureAudiAlive(context);
            try {
                Intent f = new Intent(CarWidgetProvider.ACTION_CMD);
                f.setPackage("com.kdwl.audi");
                f.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
                f.putExtra("cmd", cmd);
                f.putExtra("fuel", Config.getFuel(context));
                context.sendBroadcast(f);
            } catch (Throwable ignored) { }
            // 送达确认补发（与 4×2 同一套机制）：4 秒无 STATUS/DATA 回执说明
            // 第一次广播落在进程冷启动、接收器注册前被丢，补发一次（补发前再拉一次进程）。
            H.postDelayed(new Runnable() {
                @Override public void run() {
                    SharedPreferences s = app.getSharedPreferences(SP, Context.MODE_PRIVATE);
                    if (s.getLong("status_at", 0L) >= clickAt) return; // 模块已收到，不补发
                    WakeUtil.ensureAudiAlive(app);
                    try {
                        Intent r = new Intent(CarWidgetProvider.ACTION_CMD);
                        r.setPackage("com.kdwl.audi");
                        r.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
                        r.putExtra("cmd", cmd);
                        r.putExtra("fuel", Config.getFuel(app));
                        app.sendBroadcast(r);
                    } catch (Throwable ignored) { }
                }
            }, 4000);
            // 12 秒仍无回执 → 引导用户按"更多"自己打开奥智联（不自动拉界面）
            H.postDelayed(new Runnable() {
                @Override public void run() {
                    SharedPreferences s = app.getSharedPreferences(SP, Context.MODE_PRIVATE);
                    if (s.getLong("status_at", 0L) < clickAt) {
                        SharedPreferences.Editor se = s.edit()
                                .putString("status", isRefresh ? "刷新较慢·稍候" : "请按更多打开App");
                        if (!isRefresh) se.putString("status_kind", "");
                        se.apply();
                        refreshAll(app);
                    }
                }
            }, 12000);
            return;
        }

        if (CarWidgetProvider.ACTION_DATA.equals(action)) {
            // 两个部件都写一遍，保证只装了 2×2 时数据也能落地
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
            if ("refresh".equals(sp.getString("status_kind", ""))) {
                e.putString("status", "");
                e.putString("status_kind", "");
                e.putLong("status_at", System.currentTimeMillis());
            }
            e.apply();
            refreshAll(context);
        } else if (CarWidgetProvider.ACTION_STATUS.equals(action)) {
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
        return R.layout.widget_2x2;
    }

    /** 恢复默认时的背景图，深色子类覆盖成深色车图 */
    protected int getDefaultBgRes() {
        return R.drawable.a4l_bg;
    }

    /** 是否深色主题，深色子类覆盖为 true */
    protected boolean isDarkTheme() {
        return false;
    }

    /** 按面板不透明度档位取对应 drawable 资源 id */
    protected static int panelRes(android.content.Context c, boolean dark, int alpha) {
        int pct = Math.max(0, Math.min(100, Math.round(alpha / 5f) * 5));
        String name = (dark ? "panel_d_" : "panel_l_") + pct;
        int id = c.getResources().getIdentifier(name, "drawable", c.getPackageName());
        return id != 0 ? id : (dark ? R.drawable.panel_dark : R.drawable.panel_light);
    }

    /** 深色子类覆盖：状态点用深绿 */
    protected int getOnlineDotRes(boolean online) {
        return online ? R.drawable.dot_green : R.drawable.dot_gray;
    }

    protected RemoteViews buildViews(Context context, int widgetId) {
        RemoteViews v = new RemoteViews(context.getPackageName(), getLayoutRes());
        SharedPreferences sp = context.getSharedPreferences(SP, Context.MODE_PRIVATE);

        String range = sp.getString("range", "--");
        String fuelPct = sp.getString("fuelPct", "0");
        String time = sp.getString("time", "--:--");
        String status = sp.getString("status", "");

        // 自定义背景图（四款通用）；恢复默认须显式 setImageViewResource 覆盖，
        // 因为 RemoteViews 对已存在的小部件是 reapply 增量更新，不设置=保留上一次的 bitmap。
        android.graphics.Bitmap bg = BgImageUtil.get(context);
        if (bg != null) {
            v.setImageViewBitmap(R.id.widget_bg_s, bg);
        } else {
            v.setImageViewResource(R.id.widget_bg_s, getDefaultBgRes());
        }
        // 面板不透明度：按浅/深各存的档位换带圆角的分档 drawable
        v.setInt(R.id.widget_panel_s, "setBackgroundResource",
                panelRes(context, isDarkTheme(), Config.getPanelAlpha(context, isDarkTheme())));
        v.setTextViewText(R.id.widget_title_s, Config.getTitle2(context));
        v.setTextViewText(R.id.widget_range_s, isBlank(range) ? "N/A" : range);
        v.setTextViewText(R.id.widget_fuel_s, isBlank(fuelPct) ? "N/A" : fuelPct);
        v.setTextViewText(R.id.widget_time_s, isBlank(status) ? time : shortStatus(status));
        int online = sp.getInt("online", 1);
        v.setImageViewResource(R.id.widget_online_s, getOnlineDotRes(online == 1));

        // 点时间徽章 = 主动刷新一次车况（进程存活时有效）
        v.setOnClickPendingIntent(R.id.widget_time_s, cmdIntent(context, "data"));
        // 点续航数字 = 直接进入设置页（最直观的入口）
        v.setOnClickPendingIntent(R.id.widget_range_s, openSettingsIntent(context));
        // 两个按钮功能按设置页配置动态绑定
        int[] btnIds = {R.id.btn_unlock_s, R.id.btn_lock_s};
        for (int i = 0; i < 2; i++) {
            String cmd = Config.getBtn2(context, i);
            v.setTextViewText(btnIds[i], Config.labelOf(cmd));
            if ("none".equals(cmd)) {
                v.setOnClickPendingIntent(btnIds[i], null);
            } else if ("more".equals(cmd)) {
                v.setOnClickPendingIntent(btnIds[i], openAppIntent(context));
            } else {
                Intent bi = new Intent(CarWidgetProvider.ACTION_CMD);
                bi.setClass(context, getClass());
                bi.putExtra("cmd", cmd);
                bi.putExtra("slot", i);
                int flags = PendingIntent.FLAG_UPDATE_CURRENT;
                if (android.os.Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
                v.setOnClickPendingIntent(btnIds[i],
                        PendingIntent.getBroadcast(context, 200 + i, bi, flags));
            }
        }
        return v;
    }

    private boolean isBlank(String s) {
        return s == null || s.length() == 0 || "--".equals(s) || "0".equals(s);
    }

    /** 2×2 顶部徽章窄，状态文案太长会撑爆；超过 9 个字只留前半段 */
    private static String shortStatus(String s) {
        if (s == null) return "";
        if (s.length() <= 9) return s;
        int sp = s.indexOf(' ');
        if (sp > 0 && sp <= 8) return s.substring(0, sp) + "…";
        return s.substring(0, 8) + "…";
    }

    /** 点续航数字 → 打开本模块设置页（油耗/车型/按钮配置） */
    private PendingIntent openSettingsIntent(Context context) {
        Intent i = new Intent(context, SettingsActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(context, 1006, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private PendingIntent cmdIntent(Context context, String cmd) {
        Intent i = new Intent(CarWidgetProvider.ACTION_CMD);
        i.setClass(context, getClass());
        i.putExtra("cmd", cmd);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (android.os.Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getBroadcast(context, cmd.hashCode() + 1, i, flags);
    }

    private static String labelOf(String cmd) {
        if ("unlock".equals(cmd)) return "解锁";
        if ("lock".equals(cmd)) return "上锁";
        if ("search".equals(cmd)) return "寻车";
        return "操作";
    }

    /** more 功能：显式打开奥智联 App 主界面 */
    private PendingIntent openAppIntent(Context context) {
        Intent i = new Intent();
        i.setComponent(new android.content.ComponentName(
                "com.kdwl.audi", "io.dcloud.PandoraEntry"));
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (android.os.Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getActivity(context, 1003, i, flags);
    }
}
