package com.wjh.wakewise.alarm;

import android.content.Context;

import com.wjh.wakewise.common.Async;
import com.wjh.wakewise.domain.Wiring;

import java.util.UUID;

/**
 * 设备事件本地化上报（单机版替代 EventReporter 的网络路径）：
 * 直接写本地编排器（消毒 → 状态迁移 → 落库 → 校准），无网络无 outbox。
 * eventId 保留 UUID 幂等语义（重复上报在编排器入口去重）。
 */
public final class LocalEventReporter {

    private LocalEventReporter() {
    }

    public static void report(Context context, String planId, String type) {
        report(context, planId, type, "UNKNOWN");
    }

    /** 来源常量：手动打卡 / WiFi 自动判定（默认 UNKNOWN 供既有调用）。 */
    public static final String SOURCE_MANUAL = "MANUAL";
    public static final String SOURCE_WIFI_AUTO = "WIFI_AUTO";

    /** 带来源的上报：出门/到达事件的来源随事件持久化。 */
    public static void report(Context context, String planId, String type, String source) {
        String eventId = "evt-" + UUID.randomUUID();
        String occurredAt = java.time.Instant.now().toString();
        Async.run(() -> {
            try {
                Wiring.get(context).recordDeviceEvent(eventId, planId, type, occurredAt, source);
            } catch (Exception ignored) {
                // 事件链路尽力而为：单机本地写库失败率可忽略，失败即丢（无 outbox 重试场景）
            }
        });
    }
}
