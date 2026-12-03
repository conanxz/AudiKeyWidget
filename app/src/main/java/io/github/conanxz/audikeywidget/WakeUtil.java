package io.github.conanxz.audikeywidget;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;

/**
 * 无界面唤醒奥智联主进程。
 *
 * 模块的 CMD 接收器是动态注册的，奥智联进程被杀后广播没人接，
 * 以前只能提示"打开 App 再刷新"。这里借奥智联 manifest 里一个
 * exported、无权限、跑在主进程的 Service（个推 GTIntentService）
 * 把主进程拉起来——启动 Service 不显示任何界面，前台 App 不变。
 * 进程一起来，LSPosed 自动注入模块，模块注入后 1.5s 会主动推一次
 * 车况 DATA 广播，widget 随即刷新，全程无需用户打开奥智联。
 */
public final class WakeUtil {
    private WakeUtil() { }

    private static final String AUDI_PKG = "com.kdwl.audi";
    private static final String WAKE_SERVICE = "com.igexin.sdk.GTIntentService";

    /** 尽力无界面拉起奥智联主进程；失败不影响原有流程 */
    public static void ensureAudiAlive(Context context) {
        try {
            Intent i = new Intent();
            i.setComponent(new ComponentName(AUDI_PKG, WAKE_SERVICE));
            i.putExtra("audikey_wake", true);
            // Android 8+ 对后台 startService 有限制，但 widget 广播回调期间
            // 系统通常放行；万一被拦，try-catch 兜底，不崩溃。
            context.startService(i);
        } catch (Throwable t) {
            // 有些版本后台 startService 抛 IllegalStateException，
            // 退而求其次用 startForegroundService 也失败就算了——
            // 模块注入后仍可能靠其他广播唤醒。
            try {
                Intent i = new Intent();
                i.setComponent(new ComponentName(AUDI_PKG, WAKE_SERVICE));
                context.startForegroundService(i);
            } catch (Throwable ignored) { }
        }
    }
}
