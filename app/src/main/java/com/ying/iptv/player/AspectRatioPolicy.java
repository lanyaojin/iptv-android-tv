package com.ying.iptv.player;

/** 画面比例策略：纯计算，便于单测。 */
public final class AspectRatioPolicy {

    public static final int MODE_AUTO = 0;
    public static final int MODE_FIT = 1;
    public static final int MODE_FILL = 2;
    public static final int MODE_ZOOM = 3;

    public static final int RESIZE_FIT = 0;
    public static final int RESIZE_FILL = 1;
    public static final int RESIZE_ZOOM = 2;

    private AspectRatioPolicy() {
    }

    public static int normalizeMode(int mode) {
        return mode >= MODE_AUTO && mode <= MODE_ZOOM ? mode : MODE_AUTO;
    }

    /** 自动模式（1.1.4）：一律原始比例完整显示，不再 SD 裁剪填满切掉上下。 */
    public static int resizeMode(int mode, int width, int height) {
        switch (normalizeMode(mode)) {
            case MODE_FILL:
                return RESIZE_FILL;
            case MODE_ZOOM:
                return RESIZE_ZOOM;
            case MODE_FIT:
                return RESIZE_FIT;
            case MODE_AUTO:
            default:
                return RESIZE_FIT;
        }
    }

    public static boolean isFourThree(int width, int height) {
        return width > 0 && height > 0 && (long) width * 3 <= (long) height * 4;
    }
}
