package com.wjh.wakewise.alarm;

import java.util.List;
import java.util.Optional;

/**
 * 系统强停（force-stop / ColorOS o-stop）识别纯函数。
 *
 * <p>背景（2026-12-15 真机取证）：ColorOS 会在后台清理时对第三方应用执行
 * o-stop（ApplicationExitInfo: reason=13 REASON_OTHER, description 含
 * "due to o-stop(40)"），把包置为 stopped 状态并清空其 AlarmManager 布防。
 * 此后应用收不到隐式广播、WorkManager/JobScheduler 不被调度，直到用户手动
 * 再次打开 App——闹钟静默消失且无任何自愈机会。应用侧无法阻止系统强停，
 * 能做的是：下次打开 App 时识别"期间发生过强停"，主动重新布防并提示用户
 * 去系统电池/自启动设置放行（误导性的"后台运行权限已开启"文案也要改警示）。
 *
 * <p>本类只含判定逻辑，纯函数可单测；读取系统 ApplicationExitInfo 的胶水
 * 在 {@link ForceStopDetector}。
 */
public final class ForceStopPolicy {

    private ForceStopPolicy() {
    }

    /** 进程退出记录的可测值对象（由系统 ApplicationExitInfo 映射而来）。 */
    public record ExitEvent(long timestampMillis, int reason, String description) {
    }

    /**
     * 判定一条退出记录是否为"会清掉 AlarmManager 布防的强停"。
     *
     * <ul>
     *   <li>ColorOS o-stop：reason=OTHER 且 description 含 "o-stop"(不匹配 "o-kill")</li>
     *   <li>用户强停：REASON_USER_REQUESTED(10) 或 description 含 force stop/force-stop</li>
     * </ul>
     * 崩溃（4）/ ANR（6）/ 低内存（3）/ 普通 o-kill(4008) 都不算强停——
     * 这些系统只杀进程，不解绑 AlarmManager、不置 stopped。
     */
    public static boolean isForceStop(ExitEvent event) {
        if (event == null) {
            return false;
        }
        String desc = event.description() == null ? "" : event.description().toLowerCase();
        // 系统 force-stop 的通用描述（AOSP 与各家 ROM 均有，中文语境也不含别的词）
        if (desc.contains("force stop") || desc.contains("force-stop")) {
            return true;
        }
        // ColorOS o-stop：只认 o-stop(：o-kill( 是内存回收，不置 stopped
        if (reasonIsOther(event) && desc.contains("o-stop(")) {
            return true;
        }
        // 用户主动"强行停止"（Android 标准 reason）
        return event.reason() == 10;
    }

    private static boolean reasonIsOther(ExitEvent event) {
        // ApplicationExitInfo.REASON_OTHER = 13
        return event.reason() == 13;
    }

    /**
     * 找出 {@code afterMillis}（上次成功布防/确认时刻）之后最新的一条强停记录。
     * 返回空表示期间没有系统强停——不提示。
     */
    public static Optional<ExitEvent> latestForceStopAfter(List<ExitEvent> events,
                                                           long afterMillis) {
        if (events == null || events.isEmpty()) {
            return Optional.empty();
        }
        ExitEvent latest = null;
        for (ExitEvent e : events) {
            if (isForceStop(e) && e.timestampMillis() > afterMillis) {
                if (latest == null || e.timestampMillis() > latest.timestampMillis()) {
                    latest = e;
                }
            }
        }
        return Optional.ofNullable(latest);
    }

    /** 需要向用户展示的强停警示。 */
    public record Warning(long forceStopAtMillis) {
    }

    /**
     * 综合判定是否要展示"系统曾停止应用"警示：
     * {@code lastArmedAtMillis} 为上次成功布防/确认的时间（0 表示从未布防，不提示——
     * 新装用户没有闹钟可丢）；之后（严格晚于）发生强停才提示。
     */
    public static Optional<Warning> evaluate(long lastArmedAtMillis, List<ExitEvent> events) {
        if (lastArmedAtMillis <= 0L) {
            return Optional.empty();
        }
        return latestForceStopAfter(events, lastArmedAtMillis)
                .map(e -> new Warning(e.timestampMillis()));
    }

    /**
     * 一次扫描后的 pending 值（纯函数）：以"上次布防"与"已确认"中较晚者为基线，
     * 基线之后有强停则取该强停时刻，且不把既有 pending 降级（保留更高的）；
     * 没有新强停返回 0。
     */
    public static long nextPendingAfterScan(long existingPendingAt,
                                            long lastArmedAtMillis,
                                            long dismissedAtMillis,
                                            List<ExitEvent> events) {
        long baseline = Math.max(lastArmedAtMillis, dismissedAtMillis);
        long found = evaluate(baseline, events).map(Warning::forceStopAtMillis).orElse(0L);
        return Math.max(existingPendingAt, found);
    }
}
