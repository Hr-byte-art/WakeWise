package com.wjh.wakewise.sync;

import com.wjh.wakewise.domain.OfflineDecisionOrchestrator;
import org.junit.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ARRIVE_BY 计划停在 PROPOSED（用户未确认）时的基线兜底决策（纯函数）：
 * 「AI 可以失败，闹钟不能」——没人确认也要按基线时间响，
 * 有 DISPATCHING/ARMED 计划时让位给布防链路（避免双响）。
 */
public class BaselineFallbackTest {

    private static final Instant NOW = Instant.parse("2026-12-03T12:00:00Z");
    /** 明早 08:21 CST 的基线（真机事故时刻的真实形状）。 */
    private static final Instant BASELINE = Instant.parse("2026-12-04T00:21:00Z");
    private static final Instant TARGET = Instant.parse("2026-12-04T01:15:00Z");

    private OfflineDecisionOrchestrator.PlanRow plan(String status, Instant baselineAt, Instant createdAt) {
        return plan(status, baselineAt, createdAt, TARGET);
    }

    /** targetAt 可覆盖：陈旧清理的判定对象是目标时刻，与兜底测试的默认未来目标不同。 */
    private OfflineDecisionOrchestrator.PlanRow plan(String status, Instant baselineAt,
                                                     Instant createdAt, Instant targetAt) {
        return new OfflineDecisionOrchestrator.PlanRow(
                "id-" + status + "-" + createdAt, "plan-" + status + "-" + createdAt, "alarm-1",
                baselineAt, baselineAt.plusSeconds(900), targetAt,
                null, status, -15, 0.55, 0.3, 0.4, 0.55,
                "[]", "WEATHER_RISK", "说明", "v1", "MANUAL", createdAt);
    }

    @Test
    public void proposedOnlyYieldsBaselineFallback() {
        // 事故场景：唯一活跃计划是 PROPOSED，基线在未来——必须兜底布防基线时间
        OfflineDecisionOrchestrator.PlanRow p = plan("PROPOSED", BASELINE, NOW.minusSeconds(600));
        PlanSyncWorker.BaselineFallback fallback =
                PlanSyncWorker.baselineFallbackFor(List.of(p), NOW.toEpochMilli());
        assertThat(fallback).isNotNull();
        assertThat(fallback.planId()).isEqualTo(p.planId());
        assertThat(fallback.wakeAtMillis()).isEqualTo(BASELINE.toEpochMilli());
        assertThat(fallback.targetAtMillis()).isEqualTo(TARGET.toEpochMilli());
    }

    @Test
    public void dispatchingPlanSuppressesFallback() {
        // 已有 DISPATCHING（自动执行或已确认）：布防链路接管，不再兜底（避免双响）
        OfflineDecisionOrchestrator.PlanRow proposed = plan("PROPOSED", BASELINE, NOW.minusSeconds(600));
        OfflineDecisionOrchestrator.PlanRow dispatching = plan("DISPATCHING", BASELINE, NOW.minusSeconds(60));
        assertThat(PlanSyncWorker.baselineFallbackFor(
                List.of(proposed, dispatching), NOW.toEpochMilli())).isNull();
    }

    @Test
    public void staleDispatchingFromPastDayDoesNotBlockFallback() {
        // 真机事故形态：前一天的 DISPATCHING 计划从未执行也未被作废，
        // 推荐时刻已过（布防链路只会空转）——不能让它压制今天的基线兜底
        OfflineDecisionOrchestrator.PlanRow stale = plan("DISPATCHING",
                NOW.minusSeconds(86400), NOW.minusSeconds(86400));
        OfflineDecisionOrchestrator.PlanRow proposed = plan("PROPOSED", BASELINE, NOW.minusSeconds(600));
        PlanSyncWorker.BaselineFallback fallback = PlanSyncWorker.baselineFallbackFor(
                List.of(stale, proposed), NOW.toEpochMilli());
        assertThat(fallback).isNotNull();
        assertThat(fallback.wakeAtMillis()).isEqualTo(BASELINE.toEpochMilli());
    }

    @Test
    public void armedPlanSuppressesFallback() {
        OfflineDecisionOrchestrator.PlanRow armed = plan("ARMED", BASELINE, NOW.minusSeconds(60));
        assertThat(PlanSyncWorker.baselineFallbackFor(List.of(armed), NOW.toEpochMilli())).isNull();
    }

    @Test
    public void latestProposedWins() {
        // 夜间任务每 6h 重评估产生新 PROPOSED（旧的不在同目标日、未被作废）：
        // 兜底必须跟最新一条，否则布防的是过期基线
        OfflineDecisionOrchestrator.PlanRow older = plan("PROPOSED",
                BASELINE.minusSeconds(86400), NOW.minusSeconds(86400));
        OfflineDecisionOrchestrator.PlanRow newer = plan("PROPOSED", BASELINE, NOW.minusSeconds(60));
        PlanSyncWorker.BaselineFallback fallback =
                PlanSyncWorker.baselineFallbackFor(List.of(older, newer), NOW.toEpochMilli());
        assertThat(fallback).isNotNull();
        assertThat(fallback.planId()).isEqualTo(newer.planId());
    }

    @Test
    public void pastBaselineYieldsNothing() {
        // 基线时刻已过（当天没确认、当晚新评估还没跑）：绝不布防过去时刻
        //（setExactAndAllowWhileIdle 传过去时间会立即触发）
        OfflineDecisionOrchestrator.PlanRow p = plan("PROPOSED", NOW.minusSeconds(3600), NOW.minusSeconds(7200));
        assertThat(PlanSyncWorker.baselineFallbackFor(List.of(p), NOW.toEpochMilli())).isNull();
    }

    @Test
    public void noActivePlansYieldsNothing() {
        assertThat(PlanSyncWorker.baselineFallbackFor(List.of(), NOW.toEpochMilli())).isNull();
    }

    // ------------------------------------------------------------------ 陈旧计划清理

    @Test
    public void staleActivePlansAreCollectedForSupersede() {
        // 真机事故形态：前一日的 DISPATCHING 从未执行（设备关机/未布防/没响），
        // 目标已过——留着会压制兜底、污染 pending()（甚至被补布防成"立即触发"）
        OfflineDecisionOrchestrator.PlanRow staleDispatching = plan("DISPATCHING",
                NOW.minusSeconds(86400), NOW.minusSeconds(86400), NOW.minusSeconds(86400));
        OfflineDecisionOrchestrator.PlanRow staleProposed = plan("PROPOSED",
                NOW.minusSeconds(3600), NOW.minusSeconds(7200), NOW.minusSeconds(3600));
        assertThat(PlanSyncWorker.stalePlanIds(
                List.of(staleDispatching, staleProposed), NOW.toEpochMilli()))
                .containsExactlyInAnyOrder(staleDispatching.planId(), staleProposed.planId());
    }

    @Test
    public void futurePlansAreKept() {
        OfflineDecisionOrchestrator.PlanRow future = plan("PROPOSED", BASELINE, NOW.minusSeconds(600));
        OfflineDecisionOrchestrator.PlanRow dispatching = plan("DISPATCHING", BASELINE, NOW.minusSeconds(60));
        assertThat(PlanSyncWorker.stalePlanIds(
                List.of(future, dispatching), NOW.toEpochMilli())).isEmpty();
    }

    @Test
    public void justNowTargetIsKept() {
        // 边界：目标时刻恰好等于 now 保留（毫秒级误差不该把刚到期的计划判死）
        OfflineDecisionOrchestrator.PlanRow edge = plan("PROPOSED", TARGET, NOW.minusSeconds(600));
        assertThat(PlanSyncWorker.stalePlanIds(List.of(edge), NOW.toEpochMilli())).isEmpty();
    }

    // ------------------------------------------------------------------ 真机事故回归（2026-12-09 一加 NE2210）

    @Test
    public void expiredWakeTimeNeverArms() {
        // 事故形态：08:14 评估产出唤醒时刻 08:13（已过）的计划，rearm 直接布防 → 秒响。
        // 判定：唤醒时刻（recommendedAt，测试 helper=baseline+15min）<= now 的计划
        // 不得进入补布防。基线取 NOW-30min → recommendedAt=NOW-15min，确在过去。
        OfflineDecisionOrchestrator.PlanRow past = plan("DISPATCHING",
                NOW.minusSeconds(1800), NOW.minusSeconds(3600));
        assertThat(PlanSyncWorker.armablePlan(
                List.of(past), NOW.toEpochMilli())).isEmpty();
        // 未来时刻照常布防（baseline=NOW → recommendedAt=NOW+15min）
        OfflineDecisionOrchestrator.PlanRow future = plan("DISPATCHING",
                NOW, NOW.minusSeconds(3600));
        assertThat(PlanSyncWorker.armablePlan(
                List.of(future), NOW.toEpochMilli())).containsExactly(future.planId());
    }

    @Test
    public void executedOrSupersededPlansMustDisarm() {
        // 事故形态：计划已终结（EXECUTED/SUPERSEDED/REVERTED），布防行残留在
        // AlarmManager 里 20 分钟后准时再响。判定：非活跃状态计划的 planId 列表
        // 交由调用方撤防（删 scheduled_alarms 行 + AlarmScheduler.cancel）
        OfflineDecisionOrchestrator.PlanRow executed = plan("EXECUTED",
                NOW.minusSeconds(600), NOW.minusSeconds(3600));
        OfflineDecisionOrchestrator.PlanRow superseded = plan("SUPERSEDED",
                NOW.minusSeconds(600), NOW.minusSeconds(3600));
        OfflineDecisionOrchestrator.PlanRow armed = plan("ARMED",
                NOW.plusSeconds(3600), NOW.minusSeconds(3600));
        assertThat(PlanSyncWorker.disposablePlanIds(
                List.of(executed, superseded, armed))).containsExactlyInAnyOrder(
                executed.planId(), superseded.planId());
    }
}
