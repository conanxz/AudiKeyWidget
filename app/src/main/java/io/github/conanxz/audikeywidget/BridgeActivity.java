package io.github.conanxz.audikeywidget;

import android.app.Activity;
import android.os.Bundle;

/**
 * 已废弃的占位空壳（2026-12-10 五版起不再使用）。
 *
 * 保留原因：老版本小部件的 PendingIntent 可能仍指向这个类，直接删类会让点击变成
 * "ActivityNotFoundException" 而彻底失灵。这里立即 finish，什么都不做、不启动任何界面。
 * 小部件刷新一次之后，所有按钮都改走广播路径，永远不会再进到这里。
 *
 * 真正的控车链路：小部件 → 广播 → 奥智联进程内的模块（网络 / 后台蓝牙）。
 */
public class BridgeActivity extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        finish();
        overridePendingTransition(0, 0);
    }
}
