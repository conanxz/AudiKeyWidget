package io.github.conanxz.audikeywidget;

/**
 * 深色 2×2 紧凑版小部件：车机风格配色。
 * 逻辑全部复用 CarWidgetSmallProvider，只替换布局和状态点颜色。
 */
public class CarWidgetSmallDarkProvider extends CarWidgetSmallProvider {

    @Override
    protected int getLayoutRes() {
        return R.layout.widget_2x2_dark;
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
}
