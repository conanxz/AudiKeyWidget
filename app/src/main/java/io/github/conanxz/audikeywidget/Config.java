package io.github.conanxz.audikeywidget;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 共享配置。设置页与两个桌面部件都在 io.github.conanxz.audikeywidget 进程，读写同一份 SP。
 * 注意：HookEntry 运行在奥智联进程，读不到这里的 SP；
 *       油耗通过设置页发出的 CONFIG 广播（extra）同步过去，见 SettingsActivity。
 */
public final class Config {
    private Config() {}

    public static final String SP = "audikey_settings";

    public static final String K_FUEL = "fuel_per_100km";
    public static final String K_FUEL_MODE = "fuel_mode";       // auto=历史采样反推 / manual=固定手填
    public static final String K_FUEL_AUTO = "fuel_auto";       // 桌面进程缓存：最近一次算出的油耗
    public static final String K_FUEL_AUTO_REAL = "fuel_auto_real"; // 证据档位 "0"=兜底 "1"=初步(烧油3~5L) "2"=真实反推(≥5L)
    public static final String K_FUEL_SAMPLES = "fuel_samples"; // 桌面进程缓存：采样历史串 mile:oil,...
    public static final String K_TITLE_4 = "car_title_4x2";
    public static final String K_TITLE_2 = "car_title_2x2";
    public static final String K_BTN_4_0 = "btn4_0";
    public static final String K_BTN_4_1 = "btn4_1";
    public static final String K_BTN_4_2 = "btn4_2";
    public static final String K_BTN_4_3 = "btn4_3";
    public static final String K_BTN_2_0 = "btn2_0";
    public static final String K_BTN_2_1 = "btn2_1";
    public static final String K_PANEL_L = "panel_alpha_light";   // 浅色面板不透明度 0~100
    public static final String K_PANEL_D = "panel_alpha_dark";    // 深色面板不透明度 0~100

    public static final String DEF_FUEL = "8.8";
    public static final String FUEL_MODE_AUTO = "auto";
    public static final String FUEL_MODE_MANUAL = "manual";
    public static final String DEF_TITLE_4 = "A4L 45 TFSI";
    public static final String DEF_TITLE_2 = "A4L";
    // 面板不透明度默认：浅色 88（≈原 #E0）、深色 70（原 #E6 太不透，看不清背景图，调低一档）
    public static final int DEF_PANEL_L = 88;
    public static final int DEF_PANEL_D = 70;

    /** 全部可选功能：key 与 HookEntry.buildCmd 里的 cmd 一一对应 */
    public static final String[] CMD_KEYS = {
            "unlock", "lock", "search", "data", "start", "stop", "ac_on", "ac_off", "more", "none"
    };
    /** 与 CMD_KEYS 对齐的显示名，标注实测状态 */
    public static final String[] CMD_LABELS = {
            "解锁（已验证）", "上锁（已验证）", "寻车（已验证）", "刷新车况（可靠）",
            "启动（2026-12-04实测成功）", "熄火（官方报文·未实测）", "开空调（未实测）", "关空调（未实测）",
            "打开奥智联App", "无（禁用）"
    };

    /** 4×2 默认：解锁/上锁/寻车/更多 */
    public static final String[] DEF_BTN_4 = {"unlock", "lock", "search", "more"};
    /** 2×2 默认：解锁/上锁 */
    public static final String[] DEF_BTN_2 = {"unlock", "lock"};

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(SP, Context.MODE_PRIVATE);
    }

    public static String getFuel(Context c) {
        String v = sp(c).getString(K_FUEL, DEF_FUEL);
        return (v == null || v.trim().isEmpty()) ? DEF_FUEL : v.trim();
    }

    public static String getFuelMode(Context c) {
        String v = sp(c).getString(K_FUEL_MODE, FUEL_MODE_AUTO);
        return FUEL_MODE_MANUAL.equals(v) ? FUEL_MODE_MANUAL : FUEL_MODE_AUTO;
    }

    /** 桌面进程缓存的最近一次算出油耗（自动模式结果），可能为空 */
    public static String getFuelAuto(Context c) {
        String v = sp(c).getString(K_FUEL_AUTO, "");
        return v == null ? "" : v;
    }

    /** 最近一次自动油耗的证据档位：0=兜底 / 1=初步估计(烧油3~5L) / 2=真实反推(烧油≥5L) */
    public static int getFuelAutoTier(Context c) {
        try {
            return Integer.parseInt(sp(c).getString(K_FUEL_AUTO_REAL, "0"));
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 桌面进程缓存的采样历史串，格式 "mile:oil,mile:oil,..."，可能为空 */
    public static String getFuelSamples(Context c) {
        String v = sp(c).getString(K_FUEL_SAMPLES, "");
        return v == null ? "" : v;
    }

    public static String getTitle4(Context c) {
        return def(sp(c).getString(K_TITLE_4, DEF_TITLE_4), DEF_TITLE_4);
    }

    public static String getTitle2(Context c) {
        return def(sp(c).getString(K_TITLE_2, DEF_TITLE_2), DEF_TITLE_2);
    }

    /** 面板不透明度 0~100，按 5 对齐到预生成档位；非法值回默认 */
    public static int getPanelAlpha(Context c, boolean dark) {
        String key = dark ? K_PANEL_D : K_PANEL_L;
        int def = dark ? DEF_PANEL_D : DEF_PANEL_L;
        try {
            int v = Integer.parseInt(sp(c).getString(key, String.valueOf(def)));
            if (v < 0) v = 0;
            if (v > 100) v = 100;
            return Math.round(v / 5f) * 5;
        } catch (Throwable t) {
            return def;
        }
    }

    public static String getBtn4(Context c, int slot) {
        String[] def = DEF_BTN_4;
        // key 必须与 SettingsActivity 保存的 K_BTN_4_xxx 一致（1.5.0 曾拼成 btn4_0+slot 导致 DIY 永远不生效）
        return def(sp(c).getString("btn4_" + slot,
                slot >= 0 && slot < def.length ? def[slot] : "none"),
                slot >= 0 && slot < def.length ? def[slot] : "none");
    }

    public static String getBtn2(Context c, int slot) {
        String[] def = DEF_BTN_2;
        return def(sp(c).getString("btn2_" + slot,
                slot >= 0 && slot < def.length ? def[slot] : "none"),
                slot >= 0 && slot < def.length ? def[slot] : "none");
    }

    private static String def(String v, String d) {
        return (v == null || v.trim().isEmpty()) ? d : v;
    }

    /** 按钮上显示的短名字（去掉括号里的验证标注） */
    public static String labelOf(String cmd) {
        if (cmd == null) return "操作";
        if ("unlock".equals(cmd)) return "解锁";
        if ("lock".equals(cmd)) return "上锁";
        if ("search".equals(cmd)) return "寻车";
        if ("data".equals(cmd)) return "刷新";
        if ("stop".equals(cmd)) return "熄火";
        if ("start".equals(cmd)) return "启动";
        if ("start".equals(cmd)) return "启动";
        if ("ac_on".equals(cmd)) return "开空调";
        if ("ac_off".equals(cmd)) return "关空调";
        if ("trunk".equals(cmd)) return "后备箱";
        if ("more".equals(cmd)) return "更多";
        if ("none".equals(cmd)) return "";
        return "操作";
    }

    /** 危险指令：点击需二次确认，防口袋误触（启动/熄火/后备箱/空调） */
    public static boolean isDangerous(String cmd) {
        return "stop".equals(cmd) || "start".equals(cmd) || "trunk".equals(cmd)
                || "ac_on".equals(cmd) || "ac_off".equals(cmd);
    }
}
