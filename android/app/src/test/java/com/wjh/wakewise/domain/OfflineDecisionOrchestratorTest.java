package com.wjh.wakewise.domain;

import com.wjh.wakewise.core.ai.LlmEndpoint;
import com.wjh.wakewise.core.ai.TemplateExplanationGenerator;
import com.wjh.wakewise.core.decision.DecisionEngine;
import com.wjh.wakewise.core.decision.WakePlan;
import com.wjh.wakewise.core.history.WakeHistory;
import com.wjh.wakewise.core.model.Alarm;
import com.wjh.wakewise.core.model.AlarmRule;
import com.wjh.wakewise.core.model.UserProfile;
import com.wjh.wakewise.core.travel.TravelTime;
import com.wjh.wakewise.core.weather.WeatherRisk;
import com.wjh.wakewise.data.local.BehaviorLearningEntity;
import org.junit.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 离线决策编排器测试：手写内存 Store 替身（接口即测试缝，不引 Mockito），
 * 锚定后端 DecisionService/BehaviorLearningService 的核心行为语义——
 * 状态机流转、幂等、去重、自动执行门槛、校准链路。
 */
public class OfflineDecisionOrchestratorTest {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    /** 固定时钟：2026-11-16 周一 20:00 CST（夜间任务前评估场景）。 */
    private static final Instant NOW = Instant.parse("2026-11-16T12:00:00Z");
    /** 目标 2026-11-17 周二 08:45 CST。 */
    private static final Instant TARGET = Instant.parse("2026-11-17T00:45:00Z");

    /** 可变时钟：先回拨创建计划（模拟夜间已评估），再推进到事件时刻（真实时序：计划在先、事件在后）。 */
    private static class SettableClock implements OfflineDecisionOrchestrator.Clock {
        Instant now = NOW;

        @Override
        public Instant now() {
            return now;
        }
    }

    private final MemoryStore store = new MemoryStore();
    private final RecordingNotifier notifier = new RecordingNotifier();
    private final SettableClock clock = new SettableClock();
    private final OfflineDecisionOrchestrator orchestrator = new OfflineDecisionOrchestrator(
            store,
            (user, date, zone) -> new WeatherRisk(true, WeatherRisk.LEVEL_NONE, 0.02, 0, 26, 0, null, 0.95),
            (user, alarm, key) -> TravelTime.unavailable(),
            new OfflineDecisionOrchestrator.ByokSource() {
                @Override
                public LlmEndpoint llmEndpoint() {
                    return LlmEndpoint.of(null, null, null);
                }

                @Override
                public String amapKey() {
                    return null;
                }
            },
            new DecisionEngine(5, 8, 3),
            new TemplateExplanationGenerator(),
            notifier,
            clock);

    // ------------------------------------------------------------------ 夹具

    private Alarm arriveByAlarm() {
        Alarm alarm = new Alarm();
        alarm.setId("alarm-1");
        alarm.setTargetType(Alarm.AlarmType.ARRIVE_BY);
        alarm.setTravelMode(Alarm.TravelMode.TRANSIT);
        alarm.setDestinationLabel("公司");
        alarm.setTargetLocalTime(java.time.LocalTime.of(8, 45));
        alarm.setRecurrence("MO,TU,WE,TH,FR");
        alarm.setEnabled(true);
        return alarm;
    }

    private UserProfile user() {
        UserProfile user = new UserProfile();
        user.setRiskPreference(UserProfile.RiskPreference.BALANCED);
        user.setTimezone("Asia/Shanghai");
        return user;
    }

    private void saveRule(Alarm alarm, int automationLevel) {
        AlarmRule rule = new AlarmRule();
        rule.setId("rule-1");
        rule.setAlarmId(alarm.getId());
        rule.setPrepDurationMin(30);
        rule.setCommuteMinutes(40);
        rule.setAutomationLevel(automationLevel);
        store.rules.put(alarm.getId(), rule);
    }

    // ------------------------------------------------------------------ 评估与状态机

    /**
     * 模拟 Wiring 的事务提交后校准形态：事件记录成功且需要校准时才在"事务外"重算。
     * 断言校准结果的测试统一走此入口，与生产调用边界一致。
     */
    private boolean report(String eventId, String planId, String type, String occurredAt) {
        if (orchestrator.recordDeviceEvent(eventId, planId, type, occurredAt)) {
            orchestrator.recalibrateAfterCommit(type);
            return true;
        }
        return false;
    }

    @Test
    public void proposeThenConfirmThenAckWalksStateMachine() {
        Alarm alarm = arriveByAlarm();
        saveRule(alarm, 1);

        WakePlan plan = orchestrator.evaluateAndPropose(alarm, user(), "NIGHTLY_PLAN");

        // 低自动化级别 + 提前量在门槛内 → PROPOSED 待确认
        assertThat(plan.status()).isEqualTo("PROPOSED");
        assertThat(plan.targetArrivalAt()).isEqualTo(TARGET);
        assertThat(plan.deltaMinutes()).isNegative();
        assertThat(plan.explanation()).isNotBlank();
        assertThat(notifier.awaitingConfirmations).hasSize(1);

        String planId = plan.planId();
        assertThat(orchestrator.confirm(planId).status()).isEqualTo("DISPATCHING");
        // 幂等：重复确认不抛不翻
        assertThat(orchestrator.confirm(planId).status()).isEqualTo("DISPATCHING");
        assertThat(orchestrator.ack(planId).status()).isEqualTo("ARMED");
        // 幂等 ACK
        assertThat(orchestrator.ack(planId).status()).isEqualTo("ARMED");
        // ACK 后同闹钟 nextTriggerAt 刷新为推荐时刻
        assertThat(store.nextTriggerByAlarm.get("alarm-1")).isEqualTo(plan.recommendedWakeAt());
    }

    @Test
    public void highAutomationConfidentNegativeDeltaAutoArms() {
        Alarm alarm = arriveByAlarm();
        saveRule(alarm, 2); // 自动化级别 ≥ 2

        WakePlan plan = orchestrator.evaluateAndPropose(alarm, user(), "NIGHTLY_PLAN");

        // 置信度 0.65+0.30×0.95≈0.94 ≥ 0.70、delta<0、提前量 30 内 → 自动 DISPATCHING
        assertThat(plan.status()).isEqualTo("DISPATCHING");
        assertThat(plan.requiresConfirmation()).isFalse();
        assertThat(notifier.autoAdjustments).hasSize(1);
        assertThat(notifier.awaitingConfirmations).isEmpty();
    }

    @Test
    public void disabledAlarmReturnsNull() {
        Alarm alarm = arriveByAlarm();
        alarm.setEnabled(false);
        assertThat(orchestrator.evaluateAndPropose(alarm, user(), "NIGHTLY_PLAN")).isNull();
        assertThat(store.plans).isEmpty();
    }

    @Test
    public void reProposeSupersedesStaleProposedPlan() {
        Alarm alarm = arriveByAlarm();
        saveRule(alarm, 1);
        WakePlan first = orchestrator.evaluateAndPropose(alarm, user(), "NIGHTLY_PLAN");

        WakePlan second = orchestrator.evaluateAndPropose(alarm, user(), "NIGHTLY_PLAN");

        assertThat(store.plans.get(first.planId()).status()).isEqualTo("SUPERSEDED");
        assertThat(store.plans.get(second.planId()).status()).isEqualTo("PROPOSED");
        // 后端语义：同一目标日的旧 PROPOSED 才作废；其余状态不动
        assertThat(store.plans.values().stream()
                .filter(p -> "SUPERSEDED".equals(p.status())).count()).isEqualTo(1);
    }

    @Test
    public void ackSupersedesSiblingPlansOfSameAlarm() {
        Alarm alarm = arriveByAlarm();
        saveRule(alarm, 1);
        String first = orchestrator.evaluateAndPropose(alarm, user(), "NIGHTLY_PLAN").planId();
        orchestrator.confirm(first);
        String second = orchestrator.evaluateAndPropose(alarm, user(), "MANUAL").planId();
        orchestrator.confirm(second);

        orchestrator.ack(second);

        // first 处于 DISPATCHING，被后落地的 second 顶替
        assertThat(store.plans.get(first).status()).isEqualTo("SUPERSEDED");
        assertThat(store.plans.get(second).status()).isEqualTo("ARMED");
    }

    // ------------------------------------------------------------------ WAKE_AT 与预览

    @Test
    public void wakeAtAlarmDispatchesDirectlyAtBaseline() {
        Alarm alarm = new Alarm();
        alarm.setId("alarm-2");
        alarm.setTargetType(Alarm.AlarmType.WAKE_AT);
        alarm.setBaselineTime(java.time.LocalTime.of(7, 0));
        alarm.setRecurrence("MO,TU,WE,TH,FR");
        alarm.setEnabled(true);

        WakePlan plan = orchestrator.evaluateAndPropose(alarm, user(), "NIGHTLY_PLAN");

        // 周二 07:00 CST = 2026-11-16T23:00Z（NOW 是周一 20:00 CST，次日即周二）
        assertThat(plan.recommendedWakeAt()).isEqualTo(Instant.parse("2026-11-16T23:00:00Z"));
        assertThat(plan.deltaMinutes()).isZero();
        assertThat(plan.reasonCode()).isEqualTo("KEEP_BASELINE");
        assertThat(plan.status()).isEqualTo("DISPATCHING"); // 固定时间无需确认
        assertThat(store.nextTriggerByAlarm.get("alarm-2")).isEqualTo(plan.recommendedWakeAt());
    }

    @Test
    public void previewDoesNotPersist() {
        Alarm alarm = arriveByAlarm();
        saveRule(alarm, 1);

        WakePlan plan = orchestrator.preview(alarm, user(), null, null);

        assertThat(plan.status()).isEqualTo("PREVIEW");
        assertThat(plan.planId()).isNull();
        assertThat(store.plans).isEmpty();
        assertThat(notifier.all()).isEmpty();
    }

    @Test
    public void previewWithUnsavedAlarmUsesFormRuleInsteadOfDatabase() {
        // 编辑页"预估明早计划"：闹钟还没保存（id 为 null、库里无规则），
        // 预览必须用表单当下的规则算出结果，而不是抛"闹钟规则不存在"
        Alarm draft = arriveByAlarm();
        draft.setId(null);

        AlarmRule formRule = new AlarmRule();
        formRule.setPrepDurationMin(25);
        formRule.setCommuteMinutes(35);
        formRule.setMaxAdvanceMin(20);
        formRule.setAutomationLevel(1);

        WakePlan plan = orchestrator.preview(draft, user(), formRule);

        assertThat(plan.status()).isEqualTo("PREVIEW");
        assertThat(plan.recommendedWakeAt()).isNotNull();
        assertThat(store.plans).isEmpty();
    }

    @Test
    public void previewFallsBackToStoredRuleWhenNoFormRule() {
        // 兼容旧调用：未传表单规则时仍从库读（编辑已有闹钟场景）
        Alarm alarm = arriveByAlarm();
        saveRule(alarm, 1);

        WakePlan plan = orchestrator.preview(alarm, user(), null, null);

        assertThat(plan.status()).isEqualTo("PREVIEW");
        assertThat(plan.planId()).isNull();
    }

    // ------------------------------------------------------------------ 撤销

    @Test
    public void revertCreatesRestorePlanAtBaseline() {
        Alarm alarm = arriveByAlarm();
        saveRule(alarm, 1);
        WakePlan plan = orchestrator.evaluateAndPropose(alarm, user(), "NIGHTLY_PLAN");

        OfflineDecisionOrchestrator.PlanRow restore = orchestrator.revert(plan.planId());

        assertThat(store.plans.get(plan.planId()).status()).isEqualTo("REVERTED");
        assertThat(restore.status()).isEqualTo("DISPATCHING");
        assertThat(restore.recommendedAt()).isEqualTo(plan.baselineWakeAt()); // 回到基线
        assertThat(restore.reasonCode()).isEqualTo("USER_REVERT");
        assertThat(notifier.reverts).hasSize(1);
    }

    // ------------------------------------------------------------------ 设备事件：幂等 / 消毒 / 状态迁移

    @Test
    public void deviceEventDedupedByEventId() {
        Alarm alarm = arriveByAlarm();
        saveRule(alarm, 1);
        String planId = orchestrator.evaluateAndPropose(alarm, user(), "NIGHTLY_PLAN").planId();

        clock.now = NOW.plusSeconds(600); // 事件时刻：计划已存在 10 分钟
        String t = NOW.toString();
        orchestrator.recordDeviceEvent("evt-1", planId, "ALARM_FIRED", t);
        orchestrator.recordDeviceEvent("evt-1", planId, "ALARM_FIRED", t); // 重复

        assertThat(store.events.keySet()).containsExactly("evt-1");
        WakeHistory h = store.wakeHistoriesByPlan.get(planId);
        assertThat(h.getTriggeredAt()).isEqualTo(NOW);
    }

    @Test
    public void dismissedMarksExecutedAndCalibratesLatency() {
        Alarm alarm = arriveByAlarm();
        saveRule(alarm, 1);
        String planId = orchestrator.evaluateAndPropose(alarm, user(), "NIGHTLY_PLAN").planId();

        clock.now = NOW.plusSeconds(600); // 事件时刻：计划已存在 10 分钟
        orchestrator.recordDeviceEvent("evt-1", planId, "ALARM_FIRED", NOW.toString());
        // 关闭时刻比响铃晚 3 分钟
        report("evt-2", planId, "ALARM_DISMISSED",
                NOW.plusSeconds(180).toString());

        assertThat(store.plans.get(planId).status()).isEqualTo("EXECUTED");
        // 校准触发：behavior_learning 出 WAKE_LATENCY 行（样本 1 条不足，写先验值但 sampleCount 如实=1）
        OfflineDecisionOrchestrator.Store.BehaviorRow row = store.behavior.get("WAKE_LATENCY");
        assertThat(row).isNotNull();
        assertThat(row.sampleCount()).isEqualTo(1);
        assertThat(row.algorithmVersion()).isEqualTo("SHRINK_V1");
    }

    @Test
    public void leftHomeCalibratesPrepDuration() {
        Alarm alarm = arriveByAlarm();
        saveRule(alarm, 1);
        String planId = orchestrator.evaluateAndPropose(alarm, user(), "NIGHTLY_PLAN").planId();

        clock.now = NOW.plusSeconds(600); // 事件时刻：计划已存在 10 分钟
        report("evt-1", planId, "ALARM_DISMISSED", NOW.toString());
        report("evt-2", planId, "USER_LEFT_HOME", NOW.plusSeconds(480).toString());

        // 关闭后 8 分钟出门 → 样本比率 8/30
        OfflineDecisionOrchestrator.Store.BehaviorRow row = store.behavior.get("PREP_DURATION");
        assertThat(row).isNotNull();
        assertThat(row.sampleCount()).isEqualTo(1);
        assertThat(row.algorithmVersion()).isEqualTo("PREP_SHRINK_V1");
    }

    @Test
    public void prepAndCommuteCalibrationUseSettingsCapturedByEachPlan() {
        Alarm alarm = arriveByAlarm();
        double expectedPrepRatio = (5 * (10.0 / 30.0) + 5) / 10.0;
        double expectedCommuteRatio = (5 * (20.0 / 40.0) + 5) / 10.0;

        for (int i = 0; i < 5; i++) {
            clock.now = NOW.plus(Duration.ofDays(i));
            saveRule(alarm, 1);
            String planId = orchestrator.evaluateAndPropose(alarm, user(), "NIGHTLY_PLAN").planId();

            // 计划建立后修改规则；历史样本仍须使用本计划创建时的 30/40 分钟设定。
            AlarmRule changedRule = store.rules.get(alarm.getId());
            changedRule.setPrepDurationMin(60);
            changedRule.setCommuteMinutes(80);

            Instant firedAt = clock.now;
            clock.now = firedAt.plus(Duration.ofMinutes(40));
            report("snapshot-dismiss-" + i, planId,
                    "ALARM_DISMISSED", firedAt.plus(Duration.ofMinutes(3)).toString());
            report("snapshot-left-" + i, planId,
                    "USER_LEFT_HOME", firedAt.plus(Duration.ofMinutes(13)).toString());
            report("snapshot-arrived-" + i, planId,
                    "USER_ARRIVED", firedAt.plus(Duration.ofMinutes(33)).toString());
        }

        assertThat(store.behavior.get("PREP_DURATION").estimate()).isEqualTo(expectedPrepRatio);
        assertThat(store.behavior.get("ALARM:alarm-1|COMMUTE_DURATION").estimate())
                .isEqualTo(expectedCommuteRatio);
    }

    @Test
    public void legacyHistoriesWithoutSettingSnapshotsAreExcludedFromRatioLearning() {
        Alarm alarm = arriveByAlarm();
        saveRule(alarm, 1);
        WakeHistory legacy = new WakeHistory();
        legacy.setPlanId("legacy-plan");
        legacy.setAlarmId(alarm.getId());
        legacy.setScheduledAt(NOW);
        legacy.setDismissedAt(NOW);
        legacy.setLeftHomeAt(NOW.plus(Duration.ofMinutes(8)));
        legacy.setArrivedAt(NOW.plus(Duration.ofMinutes(28)));
        store.wakeHistoriesByPlan.put(legacy.getPlanId(), legacy);

        orchestrator.recalibratePrepDuration();
        orchestrator.recalibrateCommuteDuration();

        assertThat(store.behavior.get("PREP_DURATION").sampleCount()).isZero();
        assertThat(store.behavior.get("ALARM:alarm-1|COMMUTE_DURATION")).isNull();
    }

    @Test
    public void eventSourceIsPersistedAndPairedWithFirstTimestamp() {
        Alarm alarm = arriveByAlarm();
        saveRule(alarm, 1);
        String planId = orchestrator.evaluateAndPropose(alarm, user(), "NIGHTLY_PLAN").planId();

        clock.now = NOW.plus(Duration.ofMinutes(40));
        orchestrator.recordDeviceEvent("src-evt-1", planId, "ALARM_DISMISSED",
                NOW.plus(Duration.ofMinutes(3)).toString());
        orchestrator.recordDeviceEvent("src-evt-2", planId, "USER_LEFT_HOME",
                NOW.plus(Duration.ofMinutes(13)).toString(), "MANUAL");
        // 不同来源的重复出门事件：首次时间戳与来源成对保留
        orchestrator.recordDeviceEvent("src-evt-3", planId, "USER_LEFT_HOME",
                NOW.plus(Duration.ofMinutes(20)).toString(), "WIFI_AUTO");

        WakeHistory h = store.wakeHistoriesByPlan.get(planId);
        assertThat(h.getLeftHomeSource()).isEqualTo("MANUAL");
        assertThat(h.getLeftHomeAt()).isEqualTo(NOW.plus(Duration.ofMinutes(13)));
        assertThat(store.eventSources.get("src-evt-2")).isEqualTo("MANUAL");
        assertThat(store.eventSources.get("src-evt-3")).isEqualTo("WIFI_AUTO");
    }

    @Test
    public void missingSourceDefaultsToUnknownOnEventAndHistory() {
        Alarm alarm = arriveByAlarm();
        saveRule(alarm, 1);
        String planId = orchestrator.evaluateAndPropose(alarm, user(), "NIGHTLY_PLAN").planId();

        clock.now = NOW.plus(Duration.ofMinutes(40));
        orchestrator.recordDeviceEvent("unk-evt-1", planId, "ALARM_DISMISSED",
                NOW.plus(Duration.ofMinutes(3)).toString());
        // 旧签名（无来源）出门
        orchestrator.recordDeviceEvent("unk-evt-2", planId, "USER_LEFT_HOME",
                NOW.plus(Duration.ofMinutes(13)).toString());

        WakeHistory h = store.wakeHistoriesByPlan.get(planId);
        assertThat(h.getLeftHomeSource()).isEqualTo("UNKNOWN");
        assertThat(store.eventSources.get("unk-evt-2")).isEqualTo("UNKNOWN");
    }

    @Test
    public void recalibrationFailureDoesNotRollBackOrThrowEventCommit() {
        Alarm alarm = arriveByAlarm();
        saveRule(alarm, 1);
        String planId = orchestrator.evaluateAndPropose(alarm, user(), "NIGHTLY_PLAN").planId();

        clock.now = NOW.plus(Duration.ofMinutes(40));
        // 先正常提交 DISMISSED 事件（计划 EXECUTED、历史就位）
        report("fail-evt-1", planId, "ALARM_DISMISSED",
                NOW.plus(Duration.ofMinutes(3)).toString());

        // 注入校准侧故障：LEFT_HOME 触发的 prep 重算查询抛异常
        store.failRecentPrepSamples = true;
        // 事件照常提交（校准异常不外抛、不回滚），事件流水与出门时刻均已落库
        report("fail-evt-2", planId, "USER_LEFT_HOME",
                NOW.plus(Duration.ofMinutes(13)).toString());

        assertThat(store.events).containsKey("fail-evt-2");
        assertThat(store.wakeHistoriesByPlan.get(planId).getLeftHomeAt()).isNotNull();

        store.failRecentPrepSamples = false;
        // 校准失败不落脏数据：故障期间未写入；下一个有效事件触发重算恢复正常
        assertThat(store.behavior.get("PREP_DURATION")).isNull();
        WakeHistory fix = store.wakeHistoriesByPlan.get(planId);
        fix.setLeftHomeAt(fix.getLeftHomeAt().plusSeconds(60)); // 制造新出门样本驱动重算
        orchestrator.recalibrateAfterCommit("USER_LEFT_HOME");
        assertThat(store.behavior.get("PREP_DURATION")).isNotNull();
    }

    @Test
    public void duplicateEventDoesNotTriggerRecalibration() {
        Alarm alarm = arriveByAlarm();
        saveRule(alarm, 1);
        String planId = orchestrator.evaluateAndPropose(alarm, user(), "NIGHTLY_PLAN").planId();

        clock.now = NOW.plus(Duration.ofMinutes(40));
        store.behaviorInserts = 0;
        orchestrator.recordDeviceEvent("dup-evt-1", planId, "ALARM_DISMISSED",
                NOW.plus(Duration.ofMinutes(3)).toString());
        int insertsAfterFirst = store.behaviorInserts;

        // 重复 eventId：幂等跳过，不再次触发校准
        orchestrator.recordDeviceEvent("dup-evt-1", planId, "ALARM_DISMISSED",
                NOW.plus(Duration.ofMinutes(4)).toString());

        assertThat(store.behaviorInserts).isEqualTo(insertsAfterFirst);
    }

    @Test
    public void unknownEventSkipsRecalibration() {
        Alarm alarm = arriveByAlarm();
        saveRule(alarm, 1);
        String planId = orchestrator.evaluateAndPropose(alarm, user(), "NIGHTLY_PLAN").planId();

        clock.now = NOW.plus(Duration.ofMinutes(40));
        store.behaviorInserts = 0;
        // 未知类型只落流水，不触发任何校准
        orchestrator.recordDeviceEvent("unk-type-1", planId, "SOMETHING_ELSE",
                NOW.plus(Duration.ofMinutes(3)).toString());
        assertThat(store.behaviorInserts).isZero();
    }

    @Test
    public void commuteCalibrationIsSegmentedPerAlarm() {
        // 两个闹钟不同目的地：alarm-1 实际通勤 80 分（设定 40 → 比率 2.0），alarm-2 实际 20 分（比率 0.5）
        Alarm a1 = arriveByAlarm();
        saveRule(a1, 1);
        Alarm a2 = arriveByAlarm();
        a2.setId("alarm-2");
        saveRule(a2, 1);

        String p1 = orchestrator.evaluateAndPropose(a1, user(), "NIGHTLY_PLAN").planId();
        String p2 = orchestrator.evaluateAndPropose(a2, user(), "NIGHTLY_PLAN").planId();

        clock.now = NOW.plusSeconds(600);
        report("e1-d", p1, "ALARM_DISMISSED", NOW.toString());
        report("e1-l", p1, "USER_LEFT_HOME", NOW.plusSeconds(60).toString());
        // alarm-1 出门后 80 分钟到达
        report("e1-a", p1, "USER_ARRIVED", NOW.plusSeconds(60 + 4800).toString());
        report("e2-d", p2, "ALARM_DISMISSED", NOW.toString());
        report("e2-l", p2, "USER_LEFT_HOME", NOW.plusSeconds(60).toString());
        report("e2-a", p2, "USER_ARRIVED", NOW.plusSeconds(60 + 1200).toString());

        // 两段各自独立写入（单样本时收缩回先验 1.0 属预期，故不断言估计差异）
        OfflineDecisionOrchestrator.Store.BehaviorRow seg1 =
                store.behavior.get("ALARM:alarm-1|COMMUTE_DURATION");
        OfflineDecisionOrchestrator.Store.BehaviorRow seg2 =
                store.behavior.get("ALARM:alarm-2|COMMUTE_DURATION");
        assertThat(seg1).isNotNull();
        assertThat(seg2).isNotNull();
        assertThat(seg1.sampleCount()).isEqualTo(1);
        assertThat(seg2.sampleCount()).isEqualTo(1);
        assertThat(seg1.algorithmVersion()).isEqualTo("COMMUTE_SHRINK_V1");
        // 全局 COMMUTE_DURATION 段不再写入（分段后全局无意义）
        assertThat(store.behavior.get("COMMUTE_DURATION")).isNull();
    }

    @Test
    public void priorsForAlarmInjectsOnlyThatAlarmsCommuteRatio() {
        store.behavior.put("ALARM:alarm-1|COMMUTE_DURATION",
                new OfflineDecisionOrchestrator.Store.BehaviorRow(
                        "COMMUTE_DURATION", 1.5, 0.0025, 5, "COMMUTE_SHRINK_V1"));

        DecisionEngine.BehavioralPriors forA1 = orchestrator.priorsFor("alarm-1");
        DecisionEngine.BehavioralPriors forA2 = orchestrator.priorsFor("alarm-2");

        assertThat(forA1.commuteRatioP50()).isEqualTo(1.5);
        assertThat(forA1.commuteSampleCount()).isEqualTo(5);
        // 没有段的闹钟保持未校准
        assertThat(forA2.commuteRatioP50()).isEqualTo(1.0);
        assertThat(forA2.commuteSampleCount()).isZero();
        // 旧的全局入口不注入通勤（null alarmId）
        assertThat(orchestrator.priorsFor().commuteSampleCount()).isZero();
    }

    @Test
    public void futureTimestampIsClampedAndInvalidFallsBackToNow() {
        Alarm alarm = arriveByAlarm();
        saveRule(alarm, 1);
        String planId = orchestrator.evaluateAndPropose(alarm, user(), "NIGHTLY_PLAN").planId();

        clock.now = NOW; // 计划刚创建即上报（紧贴下界：occurredAt=NOW 在窗口内原样通过）
        orchestrator.recordDeviceEvent("evt-f", planId, "ALARM_FIRED", NOW.toString());
        assertThat(store.wakeHistoriesByPlan.get(planId).getTriggeredAt()).isEqualTo(NOW);

        // 未来 1 小时 → 夹到 now+2min
        orchestrator.recordDeviceEvent("evt-f2", planId, "ALARM_SNOOZED",
                NOW.plus(Duration.ofHours(1)).toString());
        assertThat(store.wakeHistoriesByPlan.get(planId).getSnoozeCount()).isEqualTo(1);

        // 非法串 → 兜底接收时刻（绝不拒收）
        orchestrator.recordDeviceEvent("evt-b", planId, "ALARM_DISMISSED", "not-a-timestamp");
        assertThat(store.wakeHistoriesByPlan.get(planId).getDismissedAt()).isEqualTo(NOW);
    }

    @Test
    public void alarmAckedRecordsFirstAckAndKeepsPlanStatus() {
        Alarm alarm = arriveByAlarm();
        saveRule(alarm, 1);
        String planId = orchestrator.evaluateAndPropose(alarm, user(), "NIGHTLY_PLAN").planId();

        clock.now = NOW.plusSeconds(600);
        orchestrator.recordDeviceEvent("evt-1", planId, "ALARM_FIRED", NOW.toString());
        // 通过挑战：真醒了
        orchestrator.recordDeviceEvent("evt-2", planId, "ALARM_ACKED",
                NOW.plusSeconds(45).toString());
        // 重复上报（重试）：保首次
        orchestrator.recordDeviceEvent("evt-3", planId, "ALARM_ACKED",
                NOW.plusSeconds(90).toString());

        WakeHistory h = store.wakeHistoriesByPlan.get(planId);
        assertThat(h.getAckedAt()).isEqualTo(NOW.plusSeconds(45));
        // ACK 只记清醒时刻，不推进计划状态（EXECUTED 由 DISMISSED 负责）
        assertThat(store.plans.get(planId).status()).isEqualTo("PROPOSED");
    }

    @Test
    public void snoozeRefireKeepsFirstTrigger() {
        Alarm alarm = arriveByAlarm();
        saveRule(alarm, 1);
        String planId = orchestrator.evaluateAndPropose(alarm, user(), "NIGHTLY_PLAN").planId();

        clock.now = NOW.plusSeconds(600); // 事件时刻：计划已存在 10 分钟
        orchestrator.recordDeviceEvent("evt-1", planId, "ALARM_FIRED", NOW.toString());
        orchestrator.recordDeviceEvent("evt-2", planId, "ALARM_SNOOZED", NOW.plusSeconds(300).toString());
        orchestrator.recordDeviceEvent("evt-3", planId, "ALARM_FIRED", NOW.plusSeconds(300).toString());

        WakeHistory h = store.wakeHistoriesByPlan.get(planId);
        assertThat(h.getTriggeredAt()).isEqualTo(NOW); // 首次响铃
        assertThat(h.getSnoozeCount()).isEqualTo(1);
    }

    @Test
    public void unknownEventOnlyLogsToStream() {
        Alarm alarm = arriveByAlarm();
        saveRule(alarm, 1);
        String planId = orchestrator.evaluateAndPropose(alarm, user(), "NIGHTLY_PLAN").planId();

        clock.now = NOW.plusSeconds(600);
        orchestrator.recordDeviceEvent("evt-x", planId, "SOMETHING_ELSE", NOW.toString());

        assertThat(store.events).containsKey("evt-x"); // 流水有痕
        assertThat(store.wakeHistoriesByPlan.get(planId)).isNull(); // 状态不动（无 wake_history 行）
        assertThat(store.plans.get(planId).status()).isEqualTo("PROPOSED");
    }

    // ------------------------------------------------------------------ 设备事件：WiFi 判达（USER_ARRIVED）

    @Test
    public void userArrived_updatesWakeHistoryArrivedAt() {
        Alarm alarm = arriveByAlarm();
        saveRule(alarm, 1);
        String planId = orchestrator.evaluateAndPropose(alarm, user(), "NIGHTLY_PLAN").planId();

        clock.now = NOW.plusSeconds(600); // 事件时刻：计划已存在 10 分钟
        // occurredAt 取 now+100s（消毒窗口 [createdAt-1min, now+2min] 之内，避开未来夹取，见 futureTimestampIsClampedAndInvalidFallsBackToNow）
        Instant arrivedAt = NOW.plusSeconds(700);
        orchestrator.recordDeviceEvent("evt-arr", planId, "USER_ARRIVED", arrivedAt.toString());

        // 事件已知化：迁移状态（写 arrivedAt）+ 落流水
        WakeHistory h = store.wakeHistoriesByPlan.get(planId);
        assertThat(h).isNotNull();
        assertThat(h.getArrivedAt()).isEqualTo(arrivedAt);
        assertThat(store.events).containsKey("evt-arr");
    }

    @Test
    public void userArrived_idempotent_on_replay() {
        Alarm alarm = arriveByAlarm();
        saveRule(alarm, 1);
        String planId = orchestrator.evaluateAndPropose(alarm, user(), "NIGHTLY_PLAN").planId();

        clock.now = NOW.plusSeconds(600); // 事件时刻：计划已存在 10 分钟
        Instant arrivedAt = NOW.plusSeconds(700);
        orchestrator.recordDeviceEvent("evt-arr", planId, "USER_ARRIVED", arrivedAt.toString());
        orchestrator.recordDeviceEvent("evt-arr", planId, "USER_ARRIVED",
                NOW.plusSeconds(719).toString()); // 同 eventId 重放

        // eventId 去重：重放整条跳过（eventExists 路径），arrivedAt 保首次
        assertThat(store.events.keySet()).containsExactly("evt-arr");
        assertThat(store.wakeHistoriesByPlan.get(planId).getArrivedAt()).isEqualTo(arrivedAt);
    }

    @Test
    public void userArrived_after_leftHome_records_both() {
        Alarm alarm = arriveByAlarm();
        saveRule(alarm, 1);
        String planId = orchestrator.evaluateAndPropose(alarm, user(), "NIGHTLY_PLAN").planId();

        clock.now = NOW.plusSeconds(600); // 事件时刻：计划已存在 10 分钟
        Instant leftHomeAt = NOW.plusSeconds(480);
        Instant arrivedAt = NOW.plusSeconds(700); // 消毒窗口内，且晚于出门
        orchestrator.recordDeviceEvent("evt-1", planId, "USER_LEFT_HOME", leftHomeAt.toString());
        orchestrator.recordDeviceEvent("evt-2", planId, "USER_ARRIVED", arrivedAt.toString());

        // 出门 + 到达两字段各自落位（后续 Task 4 据此算通勤样本）
        WakeHistory h = store.wakeHistoriesByPlan.get(planId);
        assertThat(h.getLeftHomeAt()).isEqualTo(leftHomeAt);
        assertThat(h.getArrivedAt()).isEqualTo(arrivedAt);
    }

    @Test
    public void unknownEventType_still_logged() {
        Alarm alarm = arriveByAlarm();
        saveRule(alarm, 1);
        String planId = orchestrator.evaluateAndPropose(alarm, user(), "NIGHTLY_PLAN").planId();

        clock.now = NOW.plusSeconds(600);
        orchestrator.recordDeviceEvent("evt-ghost", planId, "WIFI_GHOST", NOW.toString());

        // 未知事件（default 分支回归）：只落流水，不建 wake_history、不动计划状态
        assertThat(store.events).containsKey("evt-ghost");
        assertThat(store.wakeHistoriesByPlan.get(planId)).isNull();
        assertThat(store.plans.get(planId).status()).isEqualTo("PROPOSED");
    }

    // ------------------------------------------------------------------ priorsFor 回退语义

    @Test
    public void priorsFallBackToDefaultsOnVersionMismatchOrMissingRow() {
        // 无记录 → DEFAULTS
        DecisionEngine.BehavioralPriors priors = orchestrator.priorsFor();
        assertThat(priors).isEqualTo(DecisionEngine.BehavioralPriors.DEFAULTS);

        // 版本不匹配 → 回退
        store.behavior.put("WAKE_LATENCY", new OfflineDecisionOrchestrator.Store.BehaviorRow(
                "WAKE_LATENCY", 6.0, 4.0, 10, "OLD_ALGO"));
        assertThat(orchestrator.priorsFor()).isEqualTo(DecisionEngine.BehavioralPriors.DEFAULTS);
    }

    @Test
    public void priorsRequirePrepSampleThreshold() {
        // wake 行有效（版本对 + 样本 10），prep 行样本不足 5 → prep 回默认比率
        store.behavior.put("WAKE_LATENCY", new OfflineDecisionOrchestrator.Store.BehaviorRow(
                "WAKE_LATENCY", 6.0, 4.0, 10, "SHRINK_V1"));
        store.behavior.put("PREP_DURATION", new OfflineDecisionOrchestrator.Store.BehaviorRow(
                "PREP_DURATION", 1.5, 0.04, 3, "PREP_SHRINK_V1"));

        DecisionEngine.BehavioralPriors priors = orchestrator.priorsFor();

        assertThat(priors.wakeLatencyP50Min()).isEqualTo(6.0);
        assertThat(priors.wakeLatencyP90Min()).isEqualTo(6.0 + 1.2816 * 2.0);
        assertThat(priors.sampleCount()).isEqualTo(10);
        // prep 未达门槛：比率回默认（1.0/1.25），样本数 0
        assertThat(priors.prepRatioP50()).isEqualTo(1.0);
        assertThat(priors.prepRatioP90()).isEqualTo(1.25);
        assertThat(priors.prepSampleCount()).isZero();

        // prep 达门槛后生效
        store.behavior.put("PREP_DURATION", new OfflineDecisionOrchestrator.Store.BehaviorRow(
                "PREP_DURATION", 1.5, 0.04, 6, "PREP_SHRINK_V1"));
        DecisionEngine.BehavioralPriors effective = orchestrator.priorsFor();
        assertThat(effective.prepRatioP50()).isEqualTo(1.5);
        assertThat(effective.prepSampleCount()).isEqualTo(6);
    }

    @Test
    public void wakePriorsAndPlanMarkerAgreeAtZeroFourAndFiveSamples() {
        Alarm alarm = arriveByAlarm();
        saveRule(alarm, 1);
        WakePlan cold = orchestrator.preview(alarm, user(), null);
        for (int n : new int[]{0, 4, 5}) {
            store.behavior.put("WAKE_LATENCY", new OfflineDecisionOrchestrator.Store.BehaviorRow(
                    "WAKE_LATENCY", 12.0, 4.0, n, "SHRINK_V1"));
            var priors = orchestrator.priorsFor(alarm.getId());
            WakePlan plan = orchestrator.preview(alarm, user(), null);
            if (n < 5) {
                assertThat(priors).isEqualTo(DecisionEngine.BehavioralPriors.DEFAULTS);
                assertThat(plan.modelVersion()).isEqualTo(DecisionEngine.MODEL_VERSION);
                assertThat(plan.recommendedWakeAt()).isEqualTo(cold.recommendedWakeAt());
            } else {
                assertThat(priors.wakeLatencyP50Min()).isEqualTo(12.0);
                assertThat(priors.wakeLatencyP90Min()).isEqualTo(14.5632);
                assertThat(priors.sampleCount()).isEqualTo(5);
                assertThat(plan.modelVersion()).isEqualTo(DecisionEngine.MODEL_VERSION + "+CAL(n=5)");
            }
        }
    }

    @Test
    public void prepPriorsAndPlanMarkerAgreeAtZeroFourAndFiveSamples() {
        Alarm alarm = arriveByAlarm();
        saveRule(alarm, 1);
        WakePlan cold = orchestrator.preview(alarm, user(), null);
        for (int n : new int[]{0, 4, 5}) {
            store.behavior.put("PREP_DURATION", new OfflineDecisionOrchestrator.Store.BehaviorRow(
                    "PREP_DURATION", 1.5, 0.0625, n, "PREP_SHRINK_V1"));
            var priors = orchestrator.priorsFor(alarm.getId());
            WakePlan plan = orchestrator.preview(alarm, user(), null);
            if (n < 5) {
                assertThat(priors).isEqualTo(DecisionEngine.BehavioralPriors.DEFAULTS);
                assertThat(plan.modelVersion()).isEqualTo(DecisionEngine.MODEL_VERSION);
                assertThat(plan.recommendedWakeAt()).isEqualTo(cold.recommendedWakeAt());
            } else {
                assertThat(priors.prepRatioP50()).isEqualTo(1.5);
                assertThat(priors.prepRatioP90()).isEqualTo(1.8204);
                assertThat(priors.prepSampleCount()).isEqualTo(5);
                assertThat(plan.modelVersion()).isEqualTo(DecisionEngine.MODEL_VERSION + "+PREP(n=5)");
            }
        }
    }

    @Test
    public void commutePriorsAndPlanMarkerRequireFiveSamplesOfTheSameAlarm() {
        Alarm alarm = arriveByAlarm();
        saveRule(alarm, 1);
        WakePlan cold = orchestrator.preview(alarm, user(), null);
        for (int n : new int[]{0, 4, 5}) {
            store.behavior.put("ALARM:alarm-1|COMMUTE_DURATION", new OfflineDecisionOrchestrator.Store.BehaviorRow(
                    "COMMUTE_DURATION", 1.5, 0.0625, n, "COMMUTE_SHRINK_V1"));
            var priors = orchestrator.priorsFor(alarm.getId());
            WakePlan plan = orchestrator.preview(alarm, user(), null);
            if (n < 5) {
                assertThat(priors).isEqualTo(DecisionEngine.BehavioralPriors.DEFAULTS);
                assertThat(plan.modelVersion()).isEqualTo(DecisionEngine.MODEL_VERSION);
                assertThat(plan.recommendedWakeAt()).isEqualTo(cold.recommendedWakeAt());
            } else {
                assertThat(priors.commuteRatioP50()).isEqualTo(1.5);
                assertThat(priors.commuteRatioP90()).isEqualTo(1.0);
                assertThat(priors.commuteSampleCount()).isEqualTo(5);
                assertThat(plan.modelVersion()).isEqualTo(DecisionEngine.MODEL_VERSION + "+COMMUTE(n=5)");
                assertThat(orchestrator.priorsFor("alarm-2")).isEqualTo(DecisionEngine.BehavioralPriors.DEFAULTS);
                assertThat(orchestrator.priorsFor()).isEqualTo(DecisionEngine.BehavioralPriors.DEFAULTS);
            }
        }
    }

    @Test
    public void mismatchedAlgorithmsNeverInjectPriorsOrMarkCalibrationEvenWithEnoughSamples() {
        Alarm alarm = arriveByAlarm();
        saveRule(alarm, 1);
        WakePlan cold = orchestrator.preview(alarm, user(), null);
        store.behavior.put("WAKE_LATENCY", new OfflineDecisionOrchestrator.Store.BehaviorRow(
                "WAKE_LATENCY", 12.0, 4.0, 10, "OLD_WAKE"));
        store.behavior.put("PREP_DURATION", new OfflineDecisionOrchestrator.Store.BehaviorRow(
                "PREP_DURATION", 1.5, 0.0625, 10, "OLD_PREP"));
        store.behavior.put("ALARM:alarm-1|COMMUTE_DURATION", new OfflineDecisionOrchestrator.Store.BehaviorRow(
                "COMMUTE_DURATION", 1.5, 0.0625, 10, "OLD_COMMUTE"));

        assertThat(orchestrator.priorsFor(alarm.getId())).isEqualTo(DecisionEngine.BehavioralPriors.DEFAULTS);
        WakePlan plan = orchestrator.preview(alarm, user(), null);
        assertThat(plan.modelVersion()).isEqualTo(DecisionEngine.MODEL_VERSION);
        assertThat(plan.recommendedWakeAt()).isEqualTo(cold.recommendedWakeAt());
    }

    // ------------------------------------------------------------------ pending

    @Test
    public void pendingDedupesPerAlarmKeepingLatest() {
        Alarm alarm = arriveByAlarm();
        saveRule(alarm, 1);
        String first = orchestrator.evaluateAndPropose(alarm, user(), "NIGHTLY_PLAN").planId();
        orchestrator.confirm(first);
        String second = orchestrator.evaluateAndPropose(alarm, user(), "MANUAL").planId();
        orchestrator.confirm(second);

        List<OfflineDecisionOrchestrator.PlanRow> pending = orchestrator.pending();

        assertThat(pending).hasSize(1); // 同一闹钟只取最新
        assertThat(pending.get(0).planId()).isEqualTo(second);
    }

    // ------------------------------------------------------------------ 内存替身

    /** 手写内存 Store：够跑状态机与校准断言的最小实现。 */
    private static class MemoryStore implements OfflineDecisionOrchestrator.Store {

        final Map<String, OfflineDecisionOrchestrator.PlanRow> plans = new LinkedHashMap<>();
        final Map<String, AlarmRule> rules = new HashMap<>();
        final Map<String, WakeHistory> wakeHistories = new LinkedHashMap<>();
        final Map<String, WakeHistory> wakeHistoriesByPlan = new LinkedHashMap<>();
        final Map<String, String> events = new LinkedHashMap<>();
        final Map<String, String> eventSources = new LinkedHashMap<>();
        final Map<String, OfflineDecisionOrchestrator.Store.BehaviorRow> behavior = new HashMap<>();
        final Map<String, Instant> nextTriggerByAlarm = new HashMap<>();
        int behaviorInserts = 0;
        /** 校准故障注入开关：模拟 Room 读样本抛异常（校准失败不回滚事件的测试用）。 */
        boolean failRecentPrepSamples = false;

        @Override
        public OfflineDecisionOrchestrator.PlanRow findPlanByPlanId(String planId) {
            return plans.get(planId);
        }

        @Override
        public List<OfflineDecisionOrchestrator.PlanRow> findPlansByAlarmTargetStatus(
                String alarmId, Instant targetAt, String status) {
            return plans.values().stream()
                    .filter(p -> p.alarmId().equals(alarmId)
                            && p.targetAt().equals(targetAt) && status.equals(p.status()))
                    .toList();
        }

        @Override
        public List<OfflineDecisionOrchestrator.PlanRow> findRecentlyEndedPlans(long sinceMillis) {
            List<OfflineDecisionOrchestrator.PlanRow> result = new ArrayList<>();
            for (OfflineDecisionOrchestrator.PlanRow p : plans.values()) {
                String st = p.status();
                if (("EXECUTED".equals(st) || "SUPERSEDED".equals(st) || "REVERTED".equals(st))
                        && p.createdAt().toEpochMilli() >= sinceMillis) {
                    result.add(0, p);
                }
            }
            return result;
        }

        @Override
        public List<OfflineDecisionOrchestrator.PlanRow> findPlansByStatus(String status) {
            // createdAt 相同（固定时钟）时按插入序决胜：LinkedHashMap 遍历序即插入序，
            // 语义对齐后端 ORDER BY createdAt DESC + 后插入者胜
            List<OfflineDecisionOrchestrator.PlanRow> result = new ArrayList<>();
            for (OfflineDecisionOrchestrator.PlanRow p : plans.values()) {
                if (status.equals(p.status())) {
                    result.add(0, p);
                }
            }
            return result;
        }

        @Override
        public List<OfflineDecisionOrchestrator.PlanRow> findActivePlansByAlarmId(String alarmId) {
            return plans.values().stream()
                    .filter(p -> p.alarmId().equals(alarmId)
                            && List.of("PROPOSED", "DISPATCHING", "ARMED").contains(p.status()))
                    .toList();
        }

        @Override
        public void insertPlan(OfflineDecisionOrchestrator.PlanRow plan) {
            plans.put(plan.planId(), plan);
        }

        @Override
        public void updatePlanStatus(String planId, String status, Instant now) {
            OfflineDecisionOrchestrator.PlanRow old = plans.get(planId);
            if (old != null) {
                plans.put(planId, new OfflineDecisionOrchestrator.PlanRow(old.id(), old.planId(), old.alarmId(),
                        old.baselineAt(), old.recommendedAt(), old.targetAt(), old.effectiveAt(),
                        status, old.deltaMinutes(), old.lateProbabilityBefore(), old.lateProbabilityAfter(),
                        old.riskScore(), old.confidence(), old.factorContributionJson(), old.reasonCode(),
                        old.explanation(), old.modelVersion(), old.triggerType(), old.createdAt(),
                        old.prepConfiguredMin(), old.commuteConfiguredMin()));
            }
        }

        @Override
        public void updatePlanStatusAndEffectiveAt(String planId, String status,
                                                    Instant effectiveAt, Instant now) {
            OfflineDecisionOrchestrator.PlanRow old = plans.get(planId);
            if (old != null) {
                plans.put(planId, new OfflineDecisionOrchestrator.PlanRow(old.id(), old.planId(), old.alarmId(),
                        old.baselineAt(), old.recommendedAt(), old.targetAt(), effectiveAt,
                        status, old.deltaMinutes(), old.lateProbabilityBefore(), old.lateProbabilityAfter(),
                        old.riskScore(), old.confidence(), old.factorContributionJson(), old.reasonCode(),
                        old.explanation(), old.modelVersion(), old.triggerType(), now,
                        old.prepConfiguredMin(), old.commuteConfiguredMin()));
            }
        }

        @Override
        public AlarmRule findRuleByAlarmId(String alarmId) {
            return rules.get(alarmId);
        }

        @Override
        public void updateAlarmNextTrigger(String alarmId, Instant nextTriggerAt) {
            nextTriggerByAlarm.put(alarmId, nextTriggerAt);
        }

        @Override
        public WakeHistory findWakeHistoryByPlanId(String planId) {
            return wakeHistoriesByPlan.get(planId);
        }

        @Override
        public void insertWakeHistory(WakeHistory history) {
            wakeHistoriesByPlan.put(history.getPlanId(), history);
        }

        @Override
        public void updateWakeHistory(WakeHistory history) {
            wakeHistoriesByPlan.put(history.getPlanId(), history);
        }

        @Override
        public List<WakeHistory> recentLatencySamples(int limit) {
            return wakeHistoriesByPlan.values().stream()
                    .filter(h -> h.getTriggeredAt() != null && h.getDismissedAt() != null)
                    .sorted(Comparator.comparing(WakeHistory::getScheduledAt).reversed())
                    .limit(limit)
                    .toList();
        }

        @Override
        public List<WakeHistory> recentPrepSamples(int limit) {
            if (failRecentPrepSamples) {
                throw new IllegalStateException("injected calibration failure");
            }
            return wakeHistoriesByPlan.values().stream()
                    .filter(h -> h.getDismissedAt() != null && h.getLeftHomeAt() != null)
                    .filter(h -> h.getPrepConfiguredMin() != null && h.getPrepConfiguredMin() > 0)
                    .sorted(Comparator.comparing(WakeHistory::getScheduledAt).reversed())
                    .limit(limit)
                    .toList();
        }

        @Override
        public List<WakeHistory> recentCommuteSamples(int limit) {
            return wakeHistoriesByPlan.values().stream()
                    .filter(h -> h.getLeftHomeAt() != null && h.getArrivedAt() != null)
                    .filter(h -> h.getCommuteConfiguredMin() != null && h.getCommuteConfiguredMin() > 0)
                    .sorted(Comparator.comparing(WakeHistory::getScheduledAt).reversed())
                    .limit(limit)
                    .toList();
        }

        @Override
        public List<WakeHistory> recentCommuteSamplesForAlarm(String alarmId, int limit) {
            return wakeHistoriesByPlan.values().stream()
                    .filter(h -> java.util.Objects.equals(alarmId, h.getAlarmId()))
                    .filter(h -> h.getLeftHomeAt() != null && h.getArrivedAt() != null)
                    .filter(h -> h.getCommuteConfiguredMin() != null && h.getCommuteConfiguredMin() > 0)
                    .sorted(Comparator.comparing(WakeHistory::getScheduledAt).reversed())
                    .limit(limit)
                    .toList();
        }

        @Override
        public boolean eventExists(String eventId) {
            return events.containsKey(eventId);
        }

        @Override
        public void insertEvent(String eventId, String planId, String type,
                                 Instant occurredAt, Instant receivedAt) {
            events.put(eventId, type);
        }

        @Override
        public void insertEvent(String eventId, String planId, String type,
                                 Instant occurredAt, Instant receivedAt, String source) {
            events.put(eventId, type);
            eventSources.put(eventId, source == null || source.isBlank() ? "UNKNOWN" : source.trim());
        }

        @Override
        public OfflineDecisionOrchestrator.Store.BehaviorRow findBehaviorLearning(String featureKey) {
            return behavior.get(featureKey);
        }

        @Override
        public OfflineDecisionOrchestrator.Store.BehaviorRow findBehaviorLearning(
                String segmentKey, String featureKey) {
            return behavior.get(segmentKey + "|" + featureKey);
        }

        @Override
        public void upsertBehaviorLearning(String id, String featureKey, double estimate, double variance,
                                            int sampleCount, Instant lastSampleAt, String algorithmVersion) {
            upsertBehaviorLearning(id, BehaviorLearningEntity.SEGMENT_ALL, featureKey,
                    estimate, variance, sampleCount, lastSampleAt, algorithmVersion);
        }

        @Override
        public void upsertBehaviorLearning(String id, String segmentKey, String featureKey,
                                           double estimate, double variance, int sampleCount,
                                           Instant lastSampleAt, String algorithmVersion) {
            behaviorInserts++;
            String key = BehaviorLearningEntity.SEGMENT_ALL.equals(segmentKey)
                    ? featureKey : segmentKey + "|" + featureKey;
            behavior.put(key, new OfflineDecisionOrchestrator.Store.BehaviorRow(
                    featureKey, estimate, variance, sampleCount, algorithmVersion));
        }

        @Override
        public String factorsJson(WakePlan plan) {
            return "[]";
        }
    }

    /** 通知替身：记录三类通知次数。 */
    private static class RecordingNotifier implements OfflineDecisionOrchestrator.Notifier {
        final List<String> autoAdjustments = new ArrayList<>();
        final List<String> awaitingConfirmations = new ArrayList<>();
        final List<String> reverts = new ArrayList<>();

        @Override
        public void planAutoAdjusted(String planId, String title, String explanation) {
            autoAdjustments.add(planId);
        }

        @Override
        public void planAwaitingConfirmation(String planId, String title, String explanation) {
            awaitingConfirmations.add(planId);
        }

        @Override
        public void planReverted(String planId, String title, String explanation) {
            reverts.add(planId);
        }

        List<String> all() {
            List<String> all = new ArrayList<>(autoAdjustments);
            all.addAll(awaitingConfirmations);
            all.addAll(reverts);
            return all;
        }
    }
}
