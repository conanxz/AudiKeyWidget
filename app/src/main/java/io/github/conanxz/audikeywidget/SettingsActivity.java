package io.github.conanxz.audikeywidget;

import android.app.Activity;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 设置页：油耗（自动/手填双模式）、车型名、四个/两个按钮功能，全部存在本进程 SP。
 * 保存后：① 刷新所有已放置的小部件；② 把油耗与模式通过广播同步给奥智联进程。
 * 说明：本 App 是配合奥智联的 LSPosed 模块，设置页只改配置，不联网、不上传。
 */
public class SettingsActivity extends Activity {

    private EditText etFuel, etTitle4, etTitle2;
    private Spinner[] spin4 = new Spinner[4];
    private Spinner[] spin2 = new Spinner[2];
    private RadioGroup rgFuelMode;
    private TextView tvAutoInfo, tvSamples, tvBgStatus, tvPanelLVal, tvPanelDVal;
    private ScrollView mScroll;

    private static final int REQ_PICK_BG = 7001;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("小部件设置");

        int pad = dp(12);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        // NoActionBar 主题下内容从 y=0 起，MIUI 状态栏会盖住顶部文字，
        // 这里按状态栏高度加顶部占位，把内容推到状态栏下方。
        int statusBarH = statusBarHeight();
        root.setPadding(pad, statusBarH + dp(8), pad, pad);

        root.addView(section("① 续航油耗"));

        // —— 模式选择 ——
        rgFuelMode = new RadioGroup(this);
        rgFuelMode.setOrientation(RadioGroup.VERTICAL);
        RadioButton rbAuto = new RadioButton(this);
        rbAuto.setId(1);
        rbAuto.setText("自动计算（按历史油量/里程反推真实油耗）");
        RadioButton rbManual = new RadioButton(this);
        rbManual.setId(2);
        rbManual.setText("手填固定值（用我自己车的油耗）");
        rgFuelMode.addView(rbAuto);
        rgFuelMode.addView(rbManual);
        root.addView(rgFuelMode);
        String mode = Config.getFuelMode(this);
        rgFuelMode.check(Config.FUEL_MODE_MANUAL.equals(mode) ? 2 : 1);

        // —— 手填值 ——
        root.addView(label("手填油耗（手填模式下生效；自动模式下作算不出时的兜底）"));
        etFuel = input(Config.getFuel(this), "百公里油耗，如 8.8");
        root.addView(etFuel);

        // —— 自动模式：展示算出的油耗 + 历史采样 ——
        tvAutoInfo = new TextView(this);
        tvAutoInfo.setTextSize(13);
        tvAutoInfo.setTextColor(0xFF2E7D32);
        tvAutoInfo.setPadding(0, dp(8), 0, dp(2));
        root.addView(tvAutoInfo);

        tvSamples = new TextView(this);
        tvSamples.setTextSize(12);
        tvSamples.setTextColor(0xFF5F5E5A);
        tvSamples.setPadding(dp(8), dp(4), dp(8), dp(4));
        tvSamples.setBackgroundColor(0xFFF7F9FC);
        root.addView(tvSamples);

        Button refreshData = new Button(this);
        refreshData.setText("刷新车况数据");
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rp.topMargin = dp(4);
        refreshData.setLayoutParams(rp);
        refreshData.setOnClickListener(v -> {
            // 先把手填油耗/模式落盘——1.6.0 曾只发广播不保存，重开页面输入值"变回旧值"
            getSharedPreferences(Config.SP, MODE_PRIVATE).edit()
                    .putString(Config.K_FUEL, fuelText())
                    .putString(Config.K_FUEL_MODE, modeKey())
                    .apply();
            // 无界面唤醒奥智联进程后再请求，进程没启动也能刷新
            WakeUtil.ensureAudiAlive(this);
            Intent i = new Intent("io.github.conanxz.audikeywidget.CMD");
            i.setPackage("com.kdwl.audi");
            i.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
            i.putExtra("cmd", "data");
            i.putExtra("fuel", fuelText());
            i.putExtra("mode", modeKey());
            sendBroadcast(i);
            Toast.makeText(this, "已请求刷新，稍候查看小部件", Toast.LENGTH_SHORT).show();
            // 数据回来后自动刷新本页展示（6s/12s 各试一次，覆盖唤醒+注入+取数耗时）
            android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
            h.postDelayed(this::updateFuelInfo, 6000);
            h.postDelayed(this::updateFuelInfo, 12000);
        });
        root.addView(refreshData);
        updateFuelInfo();

        root.addView(section("② 左上角车型名"));
        root.addView(hint("车型名可自由改，不限奥迪——填你自己的车即可。"));
        etTitle4 = input(Config.getTitle4(this), "4×2 小部件显示");
        etTitle2 = input(Config.getTitle2(this), "2×2 小部件显示");
        root.addView(label("4×2 小部件"));
        root.addView(etTitle4);
        root.addView(label("2×2 小部件"));
        root.addView(etTitle2);

        root.addView(section("③ 小部件背景图"));
        root.addView(hint("默认车图人人相同；可从相册选任意图片当背景，四款小部件通用。"));
        tvBgStatus = new TextView(this);
        tvBgStatus.setTextSize(13);
        tvBgStatus.setTextColor(0xFF2E7D32);
        tvBgStatus.setPadding(0, dp(4), 0, dp(2));
        root.addView(tvBgStatus);
        LinearLayout bgRow = new LinearLayout(this);
        bgRow.setOrientation(LinearLayout.HORIZONTAL);
        Button pickBg = new Button(this);
        pickBg.setText("从相册选背景图");
        LinearLayout.LayoutParams pb = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        pickBg.setLayoutParams(pb);
        pickBg.setOnClickListener(v -> {
            try {
                startActivityForResult(BgImageUtil.pickIntent(), REQ_PICK_BG);
            } catch (Exception e) {
                Toast.makeText(this, "打不开相册，请用系统文件管理器选图片", Toast.LENGTH_SHORT).show();
            }
        });
        Button resetBg = new Button(this);
        resetBg.setText("恢复默认");
        LinearLayout.LayoutParams rb = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        rb.leftMargin = dp(6);
        resetBg.setLayoutParams(rb);
        resetBg.setOnClickListener(v -> {
            BgImageUtil.clear(this);
            refreshWidgets();
            updateBgStatus();
            Toast.makeText(this, "已恢复默认车图", Toast.LENGTH_SHORT).show();
        });
        bgRow.addView(pickBg);
        bgRow.addView(resetBg);
        root.addView(bgRow);
        updateBgStatus();

        root.addView(section("④ 面板透明度"));
        root.addView(hint("中间数据面板遮挡背景的程度：数值越小越透、越看得清车图。浅色/深色分开调。"));
        tvPanelLVal = new TextView(this);
        tvPanelDVal = new TextView(this);
        root.addView(panelSlider("浅色面板", Config.getPanelAlpha(this, false), true, tvPanelLVal));
        root.addView(tvPanelLVal);
        root.addView(panelSlider("深色面板", Config.getPanelAlpha(this, true), false, tvPanelDVal));
        root.addView(tvPanelDVal);
        Button resetPanel = new Button(this);
        resetPanel.setText("恢复默认透明度");
        LinearLayout.LayoutParams rpp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rpp.topMargin = dp(4);
        resetPanel.setLayoutParams(rpp);
        resetPanel.setOnClickListener(v -> {
            getSharedPreferences(Config.SP, MODE_PRIVATE).edit()
                    .putString(Config.K_PANEL_L, String.valueOf(Config.DEF_PANEL_L))
                    .putString(Config.K_PANEL_D, String.valueOf(Config.DEF_PANEL_D)).apply();
            refreshWidgets();
            updatePanelLabels();
            Toast.makeText(this, "透明度已恢复默认", Toast.LENGTH_SHORT).show();
        });
        root.addView(resetPanel);
        updatePanelLabels();

        root.addView(section("⑤ 4×2 四个按钮功能"));
        root.addView(hint("“已验证”=实测通过；“未实测”=报文未验证，谨慎。危险指令需再点一次确认。"));
        for (int i = 0; i < 4; i++) {
            root.addView(label("第 " + (i + 1) + " 个按钮"));
            spin4[i] = spinner(Config.getBtn4(this, i));
            root.addView(spin4[i]);
        }

        root.addView(section("⑥ 2×2 两个按钮功能"));
        for (int i = 0; i < 2; i++) {
            root.addView(label("第 " + (i + 1) + " 个按钮"));
            spin2[i] = spinner(Config.getBtn2(this, i));
            root.addView(spin2[i]);
        }

        Button save = new Button(this);
        save.setText("保存并刷新小部件");
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.topMargin = dp(12);
        save.setLayoutParams(bp);
        save.setOnClickListener(v -> save());
        root.addView(save);

        TextView foot = new TextView(this);
        foot.setText("说明：启动/后备箱/车窗/导航到车 —— 官方 App 有这些功能，但报文未在车上验证过，本版未开放，避免按了没反应。如需开放，请到车边配合抓包验证。");
        foot.setTextSize(12);
        foot.setTextColor(0xFF888888);
        foot.setPadding(0, dp(8), 0, 0);
        root.addView(foot);

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setSaveEnabled(false);
        sv.addView(root);
        setContentView(sv);
        mScroll = sv;
        sv.post(() -> sv.scrollTo(0, 0));
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (mScroll != null) mScroll.post(() -> mScroll.scrollTo(0, 0));
        updateFuelInfo(); // 重进页面时按最新缓存展示
        if (tvBgStatus != null) updateBgStatus();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_BG && resultCode == RESULT_OK && data != null) {
            boolean ok = BgImageUtil.save(this, data.getData());
            refreshWidgets();
            updateBgStatus();
            Toast.makeText(this, ok ? "背景图已应用，四款小部件已刷新" : "图片读取失败，换一张试试",
                    Toast.LENGTH_SHORT).show();
        }
    }

    private void updateBgStatus() {
        if (BgImageUtil.hasCustom(this)) {
            tvBgStatus.setText("当前：自定义背景图（四款通用）");
        } else {
            tvBgStatus.setText("当前：默认车图");
        }
    }

    /** 透明度滑块：progress 0~20 对应 0~100%，步进 5%（标题由下方 label 文本显示） */
    private SeekBar panelSlider(String title, int initPct, boolean light, TextView label) {
        SeekBar sb = new SeekBar(this);
        sb.setMax(20);
        sb.setProgress(initPct / 5);
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (fromUser) {
                    getSharedPreferences(Config.SP, MODE_PRIVATE).edit()
                            .putString(light ? Config.K_PANEL_L : Config.K_PANEL_D,
                                    String.valueOf(p * 5)).apply();
                    refreshWidgets();
                    updatePanelLabels();
                }
            }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { }
        });
        sb.setTag(title);
        return sb;
    }

    private void updatePanelLabels() {
        tvPanelLVal.setText("浅色面板：" + Config.getPanelAlpha(this, false) + "%（默认 " + Config.DEF_PANEL_L + "%）");
        tvPanelDVal.setText("深色面板：" + Config.getPanelAlpha(this, true) + "%（默认 " + Config.DEF_PANEL_D + "%）");
    }

    /** 展示自动算出的油耗与历史采样记录，供用户核对 */
    private void updateFuelInfo() {
        String auto = Config.getFuelAuto(this);
        String samples = Config.getFuelSamples(this);
        if (auto == null || auto.isEmpty()) {
            tvAutoInfo.setText("自动计算：暂无记录（打开奥智联 App 或点“刷新车况数据”后才有）");
        } else {
            int tier = Config.getFuelAutoTier(this);
            String modeTxt = Config.FUEL_MODE_MANUAL.equals(Config.getFuelMode(this))
                    ? "手填模式，续航用手填值" : "自动模式，续航用此值";
            if (tier == 2) {
                tvAutoInfo.setText("自动算出的油耗：" + auto + " L/100km（真实反推；当前" + modeTxt + "）");
            } else if (tier == 1) {
                tvAutoInfo.setText("初步估计：" + auto + " L/100km（本轮烧油 3~5 升，低置信；当前" + modeTxt + "）");
            } else {
                tvAutoInfo.setText("自动算出：样本不足，暂用兜底 " + auto + " L/100km"
                        + "（开车累计满 20 公里且烧油 3 升后才会出估计值）");
            }
        }
        if (samples == null || samples.isEmpty()) {
            tvSamples.setText("历史采样：暂无。每次刷新车况会记一条 (里程, 油量)，攒够后自动反推油耗。");
            return;
        }
        String[] arr = samples.split(",");
        StringBuilder sb = new StringBuilder("历史采样（最近 ").append(arr.length).append(" 条，里程km→油量L）：\n");
        sb.append("（按总耗油÷总里程算，覆盖约两周，长短途一起摊）\n");
        int start = Math.max(0, arr.length - 8); // 最多显示最近 8 条
        for (int i = start; i < arr.length; i++) {
            String[] p = arr[i].split(":");
            if (p.length < 2) continue;
            String line = "第" + (i + 1) + "次  " + p[0] + "km → " + p[1] + "L";
            if (i > start) {
                String[] q = arr[i - 1].split(":");
                if (q.length >= 2) {
                    try {
                        int dm = Integer.parseInt(p[0]) - Integer.parseInt(q[0]);
                        int df = Integer.parseInt(q[1]) - Integer.parseInt(p[1]);
                        if (dm >= 2 && df > 0) {
                            float per = df * 100f / dm;
                            line += "   段耗 " + String.format(java.util.Locale.US, "%.1f", per) + "L/100km";
                        } else if (df < 0) {
                            line += "   （加油）";
                        }
                    } catch (Throwable ignored) { }
                }
            }
            sb.append(line).append('\n');
        }
        tvSamples.setText(sb.toString());
    }

    private String fuelText() {
        String fuel = etFuel.getText().toString().trim();
        try {
            float f = Float.parseFloat(fuel);
            if (f <= 0 || f > 40) throw new NumberFormatException();
            return String.valueOf(f);
        } catch (Exception e) {
            return Config.DEF_FUEL;
        }
    }

    private String modeKey() {
        return rgFuelMode.getCheckedRadioButtonId() == 2
                ? Config.FUEL_MODE_MANUAL : Config.FUEL_MODE_AUTO;
    }

    private void save() {
        String fuel = fuelText();
        String mode = modeKey();
        SharedPreferences.Editor e = getSharedPreferences(Config.SP, MODE_PRIVATE).edit();
        e.putString(Config.K_FUEL, fuel);
        e.putString(Config.K_FUEL_MODE, mode);
        e.putString(Config.K_TITLE_4, nvl(etTitle4.getText().toString(), Config.DEF_TITLE_4));
        e.putString(Config.K_TITLE_2, nvl(etTitle2.getText().toString(), Config.DEF_TITLE_2));
        String[] k4 = {Config.K_BTN_4_0, Config.K_BTN_4_1, Config.K_BTN_4_2, Config.K_BTN_4_3};
        for (int i = 0; i < 4; i++) e.putString(k4[i], cmdOf(spin4[i]));
        String[] k2 = {Config.K_BTN_2_0, Config.K_BTN_2_1};
        for (int i = 0; i < 2; i++) e.putString(k2[i], cmdOf(spin2[i]));
        e.apply();

        refreshWidgets();
        syncFuelToAudi(fuel, mode);
        Toast.makeText(this, "已保存，小部件已刷新", Toast.LENGTH_SHORT).show();
    }

    private String cmdOf(Spinner s) {
        int p = s.getSelectedItemPosition();
        if (p < 0 || p >= Config.CMD_KEYS.length) return "none";
        return Config.CMD_KEYS[p];
    }

    private void refreshWidgets() {
        AppWidgetManager mgr = AppWidgetManager.getInstance(this);
        Class<?>[] providers = {
                CarWidgetProvider.class, CarWidgetSmallProvider.class,
                CarWidgetDarkProvider.class, CarWidgetSmallDarkProvider.class
        };
        for (Class<?> p : providers) {
            try {
                int[] ids = mgr.getAppWidgetIds(new ComponentName(this, p));
                Intent i = new Intent(this, p);
                i.setAction(AppWidgetManager.ACTION_APPWIDGET_UPDATE);
                i.putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids);
                sendBroadcast(i);
            } catch (Throwable ignored) { }
        }
    }

    /** 把油耗与模式同步给奥智联进程；进程没起来也不要紧，下次交互发 CMD 时还会再带一次 */
    private void syncFuelToAudi(String fuel, String mode) {
        try {
            Intent i = new Intent("io.github.conanxz.audikeywidget.CONFIG");
            i.setPackage("com.kdwl.audi");
            i.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
            i.putExtra("fuel", fuel);
            i.putExtra("mode", mode);
            sendBroadcast(i);
        } catch (Throwable ignored) { }
    }

    private Spinner spinner(String current) {
        ArrayAdapter<String> ad = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, Config.CMD_LABELS);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        Spinner s = new Spinner(this);
        s.setAdapter(ad);
        for (int i = 0; i < Config.CMD_KEYS.length; i++) {
            if (Config.CMD_KEYS[i].equals(current)) { s.setSelection(i); break; }
        }
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.bottomMargin = dp(2);
        s.setLayoutParams(p);
        return s;
    }

    private TextView section(String t) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setTextSize(16);
        v.setTextColor(0xFF1A1D22);
        v.setPadding(0, dp(8), 0, dp(2));
        return v;
    }

    private TextView label(String t) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setTextSize(13);
        v.setTextColor(0xFF5F5E5A);
        v.setPadding(0, dp(3), 0, dp(1));
        return v;
    }

    private TextView hint(String t) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setTextSize(12);
        v.setTextColor(0xFF888888);
        v.setPadding(0, dp(2), 0, dp(2));
        return v;
    }

    private EditText input(String text, String hint) {
        EditText v = new EditText(this);
        v.setText(text);
        v.setHint(hint);
        v.setSingleLine(true);
        v.setTextSize(15);
        v.setBackgroundColor(0xFFF2F6FB);
        v.setPadding(dp(10), dp(8), dp(10), dp(8));
        return v;
    }

    private static String nvl(String s, String d) {
        return (s == null || s.trim().isEmpty()) ? d : s.trim();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private int statusBarHeight() {
        int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
        return id > 0 ? getResources().getDimensionPixelSize(id) : dp(24);
    }
}
