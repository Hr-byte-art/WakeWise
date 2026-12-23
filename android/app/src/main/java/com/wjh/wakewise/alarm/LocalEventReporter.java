package com.wjh.wakewise.alarm;

import android.content.Context;

import com.wjh.wakewise.domain.Wiring;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 设备事件本地化上报（单机版替代 EventReporter 的网络路径）：
 * 直接写本地编排器（消毒 → 状态迁移 → 落库 → 校准），无网络无 outbox。
 * eventId 保留 UUID 幂等语义（重复上报在编排器入口去重）。事件写入按调用顺序串行，
 * 保证同一通勤链的 USER_LEFT_HOME 先于 USER_ARRIVED 落库与校准。
 */
public final class LocalEventReporter {

    private static final ExecutorService EVENTS = Executors.newSingleThreadExecutor();

    private LocalEventReporter() {
    }

    public static void report(Context context, String planId, String type) {
        report(context, planId, type, Instant.now());
    }

    public static void report(Context context, String planId, String type, Instant occurredAt) {
        String eventId = "evt-" + UUID.randomUUID();
        String timestamp = (occurredAt == null ? Instant.now() : occurredAt).toString();
        AlarmDiagnostics.record(context, "event_persist", planId, null,
                -1, System.currentTimeMillis(), "queued", "eventId=" + eventId + " type=" + type);
        EVENTS.execute(() -> {
            try {
                Wiring.get(context).recordDeviceEvent(eventId, planId, type, timestamp);
                AlarmDiagnostics.record(context, "event_persist", planId, null,
                        -1, System.currentTimeMillis(), "complete",
                        "eventId=" + eventId + " type=" + type + " occurredAt=" + timestamp);
            } catch (Exception e) {
                // 事件链路尽力而为：单机本地写库失败率可忽略，失败即丢（无 outbox 重试场景）
                // 但必须留痕——2026-12-18 真机 ACKED/DISMISSED 静默丢失，零日志无法定位真因
                android.util.Log.w("LocalEventReporter",
                        "事件落库失败即丢: type=" + type + " planId=" + planId, e);
                AlarmDiagnostics.record(context, "event_persist", planId, null,
                        -1, System.currentTimeMillis(), "failed",
                        "eventId=" + eventId + " type=" + type + " "
                                + AlarmDiagnostics.exceptionSummary(e));
            }
        });
    }
}
