package com.wjh.wakewise.alarm;

import org.junit.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 响铃页唤起策略测试：全屏意图（FSI）只在灭屏/锁屏时被系统拉起，
 * 亮屏且已解锁时系统只给 heads-up 横幅（必须手动点），因此该场景
 * 需 App 侧直接 startActivity 兜底（4 例，纯函数行为断言）。
 */
public class RingLaunchPolicyTest {

    @Test
    public void launchDirectlyWhenInteractiveAndUnlocked() {
        // 亮屏 + 已解锁：FSI 只显示横幅不拉页面，必须直接 startActivity
        assertThat(RingLaunchPolicy.shouldLaunchActivity(true, false)).isTrue();
    }

    @Test
    public void relyOnFullScreenIntentWhenKeyguardLocked() {
        // 锁屏（含亮屏锁）：FSI 会自动全屏拉起响铃页，无需也不应再直接启动
        assertThat(RingLaunchPolicy.shouldLaunchActivity(true, true)).isFalse();
        assertThat(RingLaunchPolicy.shouldLaunchActivity(false, true)).isFalse();
    }

    @Test
    public void relyOnFullScreenIntentWhenScreenOff() {
        // 灭屏：FSI（配合 setShowWhenLocked/turnScreenOn）负责亮屏并全屏，不直接启动
        assertThat(RingLaunchPolicy.shouldLaunchActivity(false, false)).isFalse();
    }

    @Test
    public void unknownStateFallsBackToFullScreenIntent() {
        // 系统服务读不到（null 视角）：宁可不直接启动，交给 FSI 链路兜底
        assertThat(RingLaunchPolicy.shouldLaunchActivity(null, null)).isFalse();
    }
}
