package com.wjh.wakewise.alarm;

/**
 * 出门后监听保留策略（纯函数，可测）。
 *
 * <p>背景（2026-12-28 真机实证）：出门侧与到达侧共用同一个泛 WiFi 回调
 * （2026-12-25 到达修复引入）后，判出门时的"撤监听省电"沿用了旧语义——
 * 无差别 unregister，把到达判定一起带走：出门事件 09:06 落库后回调已死，
 * 到公司连上网再无 onAvailable，{@code USER_ARRIVED} 永远等不到。</p>
 *
 * <p>正确语义：出门后回调是到达判定的唯一信号源，到达侧启用就必须保留；
 * 未启用（未配目的地 SSID）才撤，维持省电。</p>
 */
public final class DepartureCallbackLifecycle {

    private DepartureCallbackLifecycle() {
        // 纯静态工具类，不实例化
    }

    /** 出门后是否保留泛 WiFi 回调：到达启用 → 保留（到达判定的信号源）。 */
    public static boolean keepCallbackAfterLeftHome(boolean arrivalEnabled) {
        return arrivalEnabled;
    }
}
