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
        return new OfflineDecisionOrchestrator.PlanRow(
                "id-" + status + "-" + createdAt, "plan-" + status + "-" + createdAt, "alarm-1",
                baselineAt, baselineAt.plusSeconds(900), TARGET,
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
}
