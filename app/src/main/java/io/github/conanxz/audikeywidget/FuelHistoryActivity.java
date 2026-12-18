package io.github.conanxz.audikeywidget;

import android.app.Activity;
import android.os.Bundle;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * 油耗采样历史二级页（2026-12-07 用户定的方案）：
 * 设置页只留最近 8 条不动高度，点"查看全部采样记录"进来这里——
 * 自带 ScrollView，全部条目随便滚，最多 300 条也放得下，不再受限。
 */
public class FuelHistoryActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("历史采样记录");

        int pad = dp(12);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int statusBarH = statusBarHeight();
        root.setPadding(pad, statusBarH + dp(8), pad, pad);

        root.addView(hint("全部历史采样，按总耗油÷总里程反推油耗。段耗=相邻两次采样间的百公里油耗。"));

        TextView tv = new TextView(this);
        tv.setTextSize(12);
        tv.setTextColor(0xFF3A3A38);
        tv.setPadding(dp(8), dp(8), dp(8), dp(8));
        tv.setBackgroundColor(0xFFF7F9FC);
        tv.setText(buildReport(Config.getFuelSamples(this), true));
        root.addView(tv);

        Button close = new Button(this);
        close.setText("返回设置");
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cp.topMargin = dp(8);
        close.setLayoutParams(cp);
        close.setOnClickListener(v -> finish());
        root.addView(close);

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.addView(root);
        setContentView(sv);
    }

    /** 生成采样报告文本；full=true 全部条目（二级页用），false 只显示最近 8 条（设置页用）。 */
    public static String buildReport(String samples, boolean full) {
        if (samples == null || samples.isEmpty()) {
            return "历史采样：暂无。每次刷新车况会记一条 (里程, 油量)，攒够后自动反推油耗。";
        }
        String[] arr = samples.split(",");
        StringBuilder sb = new StringBuilder("历史采样（共 ").append(arr.length)
                .append(" 条；里程km→油量L）：\n");
        sb.append("（油耗计算只取近两周样本，长短途一起摊；历史记录全量保留，最多 300 条）\n");
        int start = full ? 0 : Math.max(0, arr.length - 8);
        for (int i = 0; i < arr.length; i++) {
            String[] p = arr[i].split(":");
            if (p.length < 2) continue;
            String line = "第" + (i + 1) + "次  " + p[0] + "km → " + p[1] + "L";
            if (i > 0) {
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
                        } else if (dm <= 0 && df > 0) {
                            line += "   （里程倒退，算法跳过）";
                        } else if (dm >= 1 && df == 0) {
                            line += "   （油表整数升没动，里程照计）";
                        }
                    } catch (Throwable ignored) { }
                }
            }
            if (full || i >= start) sb.append(line).append('\n');
        }
        // 简算核对行（2026-12-07 修口径）：油表整数升量化，"油量没动"的段也在烧油，
        // 核对口径 = 全程净耗油 ÷ 全程里程，与桌面端 fuelTotals 同口径。
        if (arr.length >= 2) {
            try {
                String[] f0 = arr[0].split(":");
                String[] fN = arr[arr.length - 1].split(":");
                int spanKm = Integer.parseInt(fN[0]) - Integer.parseInt(f0[0]);
                int netOil = Integer.parseInt(f0[1]) - Integer.parseInt(fN[1]);
                boolean oilRise = false;
                for (int i = 1; i < arr.length && !oilRise; i++) {
                    String[] a = arr[i - 1].split(":");
                    String[] b = arr[i].split(":");
                    oilRise = Integer.parseInt(a[1]) - Integer.parseInt(b[1]) < 0;
                }
                sb.append("——\n简算核对：全程 ").append(spanKm).append("km，油量 ")
                  .append(f0[1]).append("→").append(fN[1]).append("L，净耗 ").append(netOil).append("L");
                if (!oilRise && spanKm > 0 && netOil > 0) {
                    sb.append(" = ")
                      .append(String.format(java.util.Locale.US, "%.1f", netOil * 100f / spanKm))
                      .append(" L/100km（无加油时即为真实值）");
                } else {
                    sb.append("（序列里有油量回升/加油，净算法不适用，以桌面端值为准）");
                }
            } catch (Throwable ignored) { }
        }
        return sb.toString();
    }

    private TextView hint(String t) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setTextSize(12);
        v.setTextColor(0xFF888888);
        v.setPadding(0, dp(2), 0, dp(6));
        return v;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private int statusBarHeight() {
        int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
        return id > 0 ? getResources().getDimensionPixelSize(id) : dp(24);
    }
}
