package io.github.conanxz.audikeywidget;

/**
 * 深色 4×2 小部件：车机风格配色。
 * 逻辑全部复用 CarWidgetProvider，只替换布局和状态点颜色。
 */
public class CarWidgetDarkProvider extends CarWidgetProvider {

    @Override
    protected int getLayoutRes() {
        return R.layout.widget_4x2_dark;
    }

    @Override
    protected int getDefaultBgRes() {
        return R.drawable.a4l_bg_dark;
    }

    @Override
    protected boolean isDarkTheme() {
        return true;
    }

    @Override
    protected int getOnlineDotRes(boolean online) {
        return online ? R.drawable.dot_green_dark : R.drawable.dot_gray;
    }

    @Override
    protected int getVoltaColor(boolean low, boolean blank) {
        if (blank) return 0xFFB4B2A9;
        return low ? 0xFFFF8A80 : 0xFFF1EFE8;
    }
}
