package com.wjh.wakewise.alarm;

/**
 * 出门时刻换算（纯函数，可测）：上报的 USER_LEFT_HOME 时刻 = WiFi 断连锚点 − 45 秒。
 *
 * <p>背景：WiFi 断连测的是"离开家网覆盖"而非"跨出家门"——从推门到等电梯、
 * 走到信号边缘有固定延后，记录时刻系统性偏晚。统一在断连锚点上回拨
 * {@link #BACKDATE_MILLIS}（45 秒）把误差拉回来（用户口径：断开 09:01:10 → 记 09:00:25）。</p>
 */
public final class LeftHomeTimePolicy {

    /** 出门回拨量：补偿出门等电梯等固定延后（45 秒）。 */
    public static final long BACKDATE_MILLIS = 45_000L;

    private LeftHomeTimePolicy() {
    }

    /**
     * @param lastLostWallAt 进入 LOST 时的墙上时钟锚点（0 表示没有断连锚点，回落当前时刻）
     * @param nowWall        当前墙上时钟
     * @return 上报的出门时刻（毫秒）
     */
    public static long reportedLeftHomeAt(long lastLostWallAt, long nowWall) {
        if (lastLostWallAt == 0L) {
            return nowWall;
        }
        return lastLostWallAt - BACKDATE_MILLIS;
    }
}
