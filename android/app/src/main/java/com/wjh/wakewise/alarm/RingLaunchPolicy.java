package com.wjh.wakewise.alarm;

import android.app.KeyguardManager;
import android.content.Context;
import android.os.PowerManager;

/**
 * 响铃页唤起策略（纯函数，可单测）：
 * 全屏意图（FSI）只在灭屏/锁屏时被系统自动拉起 Activity；亮屏且已解锁时
 * 系统只显示 heads-up 横幅通知（须手动点）。因此"亮屏 + 未锁"这一场景
 * 由 App 侧在闹钟触发时直接 startActivity 兜底——闹钟 PendingIntent 由
 * 系统 AlarmManager 投递，广播接收窗口内享有临时后台启动豁免。
 */
public final class RingLaunchPolicy {

    private RingLaunchPolicy() {
    }

    /**
     * 是否应直接 startActivity 拉起响铃页。
     *
     * @param interactive 屏幕 是否亮屏（null=读不到）
     * @param keyguardLocked 键盘锁 是否处于锁屏态（null=读不到）
     * @return 仅"亮屏且未锁"返回 true；锁屏/灭屏/状态未知均交由 FSI 链路
     */
    public static boolean shouldLaunchActivity(Boolean interactive, Boolean keyguardLocked) {
        if (interactive == null || keyguardLocked == null) {
            return false;
        }
        return interactive && !keyguardLocked;
    }

    /** 从系统服务读取屏幕/锁屏状态并应用策略（服务异常按未知处理，回落 FSI）。 */
    public static boolean shouldLaunchNow(Context context) {
        try {
            PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            KeyguardManager km = (KeyguardManager) context.getSystemService(Context.KEYGUARD_SERVICE);
            if (pm == null || km == null) {
                return false;
            }
            return shouldLaunchActivity(pm.isInteractive(), km.isKeyguardLocked());
        } catch (Exception e) {
            return false;
        }
    }
}
