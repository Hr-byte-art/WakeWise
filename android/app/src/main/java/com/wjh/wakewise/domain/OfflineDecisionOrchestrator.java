package com.wjh.wakewise.domain;

import com.wjh.wakewise.core.alarm.ChinaHolidayCalendar;
import com.wjh.wakewise.core.alarm.Recurrence;
import com.wjh.wakewise.core.ai.ExplanationGenerator;
import com.wjh.wakewise.core.ai.LlmEndpoint;
import com.wjh.wakewise.core.behavior.CommuteDurationEstimator;
import com.wjh.wakewise.core.behavior.PrepDurationEstimator;
import com.wjh.wakewise.core.behavior.WakeLatencyEstimator;
import com.wjh.wakewise.core.decision.DecisionEngine;
import com.wjh.wakewise.core.decision.WakePlan;
import com.wjh.wakewise.core.model.Alarm;
import com.wjh.wakewise.core.model.AlarmRule;
import com.wjh.wakewise.core.model.UserProfile;
import com.wjh.wakewise.core.travel.TravelTime;
import com.wjh.wakewise.core.weather.WeatherRisk;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

/**
 * 离线决策编排器（自 backend DecisionService 移植的编排骨架，算法语义逐字节保留）：
 * 上下文组装 -> 引擎计算 -> 策略判定（自动执行 / 待确认）-> 持久化。
 * LLM 不参与时间计算，解释文本只引用计划中的事实。
 *
 * 与后端的差异（均为结构性简化，算法不动）：
 * - @Transactional → TxRunner 端口（Room 事务在 app 装配层实现，测试手写）
 * - NotificationService / 日志 → Notifier 端口（单机版是本地通知，调用方装配）
 * - CredentialService BYOK 解析 → ByokSource 端口（Keystore 实现，后续步骤）
 * - userId 归属校验全删（单用户）
 * - 事件入口不落 device_event 流水表之外的事务副作用——校准在事务外重算
 *   （后端教训：事务内调 @Transactional 代理会标 rollback-only，见 TODO 一期备注 2）
 */
public class OfflineDecisionOrchestrator {

    /** 自动执行门槛（与后端一致）。 */
    static final double AUTO_ARM_MIN_CONFIDENCE = 0.70;

    private final Store store;
    private final WeatherSource weatherSource;
    private final EtaSource etaSource;
    private final ByokSource byokSource;
    private final DecisionEngine engine;
    private final ExplanationGenerator explanationGenerator;
    private final Notifier notifier;
    private final Clock clock;

    /** 节假日缓存数据源（增强链路：每次现读 Room，null = 只用内置表）。 */
    private final HolidaySource holidaySource;

    private final int autoArmMaxAdvance;
    private final Duration eventMaxFutureSkew;
    private final Duration eventPastMargin;
    private final BehaviorConfig behaviorConfig;

    /** 行为学习参数（后端 wakewise.behavior.* 默认值）。 */
    public record BehaviorConfig(int minSamples, int shrinkageK, int maxSamples, double capMinutes,
                                 int prepMinSamples, int prepShrinkageK, int prepMaxSamples, double prepCapMinutes,
                                 int commuteMinSamples, int commuteShrinkageK, int commuteMaxSamples,
                                 double commuteCapMinutes) {
        public static BehaviorConfig defaults() {
            return new BehaviorConfig(5, 5, 30, 60, 5, 5, 30, 180, 5, 5, 30, 180);
        }
    }

    public OfflineDecisionOrchestrator(Store store, WeatherSource weatherSource, EtaSource etaSource,
                                       ByokSource byokSource, DecisionEngine engine,
                                       ExplanationGenerator explanationGenerator, Notifier notifier, Clock clock) {
        this(store, weatherSource, etaSource, byokSource, engine, explanationGenerator, notifier, clock,
                30, Duration.ofMinutes(2), Duration.ofMinutes(1), BehaviorConfig.defaults());
    }

    public OfflineDecisionOrchestrator(Store store, WeatherSource weatherSource, EtaSource etaSource,
                                       ByokSource byokSource, DecisionEngine engine,
                                       ExplanationGenerator explanationGenerator, Notifier notifier, Clock clock,
                                       int autoArmMaxAdvance, Duration eventMaxFutureSkew, Duration eventPastMargin,
                                       BehaviorConfig behaviorConfig) {
        this(store, weatherSource, etaSource, byokSource, engine, explanationGenerator, notifier, clock,
                autoArmMaxAdvance, eventMaxFutureSkew, eventPastMargin, behaviorConfig,
                () -> null);
    }

    public OfflineDecisionOrchestrator(Store store, WeatherSource weatherSource, EtaSource etaSource,
                                       ByokSource byokSource, DecisionEngine engine,
                                       ExplanationGenerator explanationGenerator, Notifier notifier, Clock clock,
                                       int autoArmMaxAdvance, Duration eventMaxFutureSkew, Duration eventPastMargin,
                                       BehaviorConfig behaviorConfig, HolidaySource holidaySource) {
        this.store = store;
        this.weatherSource = weatherSource;
        this.etaSource = etaSource;
        this.byokSource = byokSource;
        this.engine = engine;
        this.explanationGenerator = explanationGenerator;
        this.notifier = notifier;
        this.clock = clock;
        this.autoArmMaxAdvance = autoArmMaxAdvance;
        this.eventMaxFutureSkew = eventMaxFutureSkew;
        this.eventPastMargin = eventPastMargin;
        this.behaviorConfig = behaviorConfig;
        this.holidaySource = holidaySource;
    }

    // ------------------------------------------------------------------ 持久化模型（端口内的最小载体）

    /** 决策历史行（编排器视角的字段子集，Room 实体由装配层映射）。 */
    public record PlanRow(String id, String planId, String alarmId,
                          Instant baselineAt, Instant recommendedAt, Instant targetAt, Instant effectiveAt,
                          String status, int deltaMinutes,
                          double lateProbabilityBefore, double lateProbabilityAfter,
                          double riskScore, double confidence,
                          String factorContributionJson, String reasonCode, String explanation,
                          String modelVersion, String triggerType, Instant createdAt,
                          Integer prepConfiguredMin, Integer commuteConfiguredMin) {
        public PlanRow(String id, String planId, String alarmId,
                       Instant baselineAt, Instant recommendedAt, Instant targetAt, Instant effectiveAt,
                       String status, int deltaMinutes,
                       double lateProbabilityBefore, double lateProbabilityAfter,
                       double riskScore, double confidence,
                       String factorContributionJson, String reasonCode, String explanation,
                       String modelVersion, String triggerType, Instant createdAt) {
            this(id, planId, alarmId, baselineAt, recommendedAt, targetAt, effectiveAt, status, deltaMinutes,
                    lateProbabilityBefore, lateProbabilityAfter, riskScore, confidence,
                    factorContributionJson, reasonCode, explanation, modelVersion, triggerType, createdAt,
                    null, null);
        }
    }

    /** 下一次发生时刻（三处 nextOccurrence 共用形态）：工作日语义 + 缓存 overrides 注入。 */
    private Instant nextWakeOccurrence(Alarm alarm, ZoneId zone, java.time.LocalTime time) {
        return Recurrence.nextOccurrence(
                Recurrence.parse(alarm.getRecurrence()), alarm.getHolidayAware(),
                time, zone, clock.now(), holidaySource.overrides());
    }

    // ------------------------------------------------------------------ 评估（对应 evaluateAndPropose）
    /**
     * 评估并落库：夜间任务与手动评估共用入口。
     * 停用闹钟返回 null；ARRIVE_BY 走全链路，WAKE_AT 固定时间直发 DISPATCHING。
     */
    public WakePlan evaluateAndPropose(Alarm alarm, UserProfile user, String trigger) {
        if (!alarm.isEnabled()) {
            return null;
        }
        if (alarm.getTargetType() != Alarm.AlarmType.ARRIVE_BY) {
            return evaluateWakeAt(alarm, user, trigger);
        }
        WakePlan computed = compute(alarm, user, null);
        Instant now = clock.now();

        // 同一目标日的旧 PROPOSED 计划作废
        for (PlanRow stale : store.findPlansByAlarmTargetStatus(
                alarm.getId(), computed.targetArrivalAt(), "PROPOSED")) {
            store.updatePlanStatus(stale.planId(), "SUPERSEDED", now);
        }

        AlarmRule rule = requireRule(alarm.getId());
        boolean autoArm = rule.getAutomationLevel() >= 2
                && computed.confidence() >= AUTO_ARM_MIN_CONFIDENCE
                && computed.deltaMinutes() <= 0
                && -computed.deltaMinutes() <= autoArmMaxAdvance;

        PlanRow history = new PlanRow(com.wjh.wakewise.core.common.Ids.newId(),
                com.wjh.wakewise.core.common.Ids.newId(), alarm.getId(),
                computed.baselineWakeAt(), computed.recommendedWakeAt(), computed.targetArrivalAt(),
                autoArm ? now : null,
                autoArm ? "DISPATCHING" : "PROPOSED",
                computed.deltaMinutes(),
                computed.lateProbabilityBefore(), computed.lateProbabilityAfter(),
                computed.riskScore(), computed.confidence(),
                store.factorsJson(computed), computed.reasonCode(), computed.explanation(),
                computed.modelVersion(), trigger, now, rule.getPrepDurationMin(), rule.getCommuteMinutes());
        store.insertPlan(history);

        if (computed.deltaMinutes() != 0) {
            if (autoArm) {
                notifier.planAutoAdjusted(history.planId(), "明早闹钟已自动调整", computed.explanation());
            } else {
                notifier.planAwaitingConfirmation(history.planId(), "晨间计划待确认", computed.explanation());
            }
        }
        return withPersistence(computed, history);
    }

    /** 预览（不落库）：编辑页"预估明早计划"，用表单当下的规则（闹钟可能尚未保存）。 */
    public WakePlan preview(Alarm alarm, UserProfile user, AlarmRule formRule) {
        return preview(alarm, user, null, formRule);
    }

    /**
     * 完整预览入口（不落库）。formRule 非空时优先于库中规则（编辑页表单）；
     * 为空时回落 requireRule 读库（已有闹钟）。overrideMaxAdvance 覆盖规则值（null = 用规则值）。
     */
    public WakePlan preview(Alarm alarm, UserProfile user, Integer overrideMaxAdvance,
                            AlarmRule formRule) {
        if (alarm.getTargetType() == Alarm.AlarmType.ARRIVE_BY) {
            return compute(alarm, user, overrideMaxAdvance, formRule);
        }
        ZoneId zone = ZoneId.of(user.getTimezone());
        Instant wakeAt = nextWakeOccurrence(alarm, zone, alarm.getBaselineTime());
        WeatherRisk weather = weatherSource.morningRisk(user, LocalDate.ofInstant(wakeAt, zone), zone);
        double confidence = weather.available() ? 0.65 + 0.30 * weather.qualityScore() : 0.55;
        LlmEndpoint llmEndpoint = byokSource.llmEndpoint();
        String explanation = explanationGenerator.generate(
                new WakePlan(null, alarm.getId(), "PREVIEW", wakeAt, wakeAt, 0, wakeAt,
                        0.0, 0.0, 0.0, confidence, List.of(), "KEEP_BASELINE", null, false,
                        DecisionEngine.MODEL_VERSION),
                alarm, zone, weather, llmEndpoint);
        return new WakePlan(null, alarm.getId(), "PREVIEW", wakeAt, wakeAt, 0, wakeAt,
                0.0, 0.0, 0.0, confidence, List.of(), "KEEP_BASELINE", explanation, false,
                DecisionEngine.MODEL_VERSION);
    }

    /**
     * WAKE_AT 评估：基线即推荐，写一条 KEEP_BASELINE 历史 + 刷新 alarm.nextTriggerAt，
     * status=DISPATCHING（固定时间无需用户确认）。与 preview 的 WAKE_AT 分支同源，区别在落库 + 通知。
     */
    private WakePlan evaluateWakeAt(Alarm alarm, UserProfile user, String trigger) {
        ZoneId zone = ZoneId.of(user.getTimezone());
        Instant wakeAt = nextWakeOccurrence(alarm, zone, alarm.getBaselineTime());
        LocalDate targetDate = LocalDate.ofInstant(wakeAt, zone);
        WeatherRisk weather = weatherSource.morningRisk(user, targetDate, zone);
        double confidence = weather.available() ? 0.65 + 0.30 * weather.qualityScore() : 0.55;
        Instant now = clock.now();
        LlmEndpoint llmEndpoint = byokSource.llmEndpoint();
        String explanation = explanationGenerator.generate(
                new WakePlan(null, alarm.getId(), "PREVIEW", wakeAt, wakeAt, 0, wakeAt,
                        0.0, 0.0, 0.0, confidence, List.of(), "KEEP_BASELINE", null, false,
                        DecisionEngine.MODEL_VERSION),
                alarm, zone, weather, llmEndpoint);

        AlarmRule rule = store.findRuleByAlarmId(alarm.getId());
        PlanRow history = new PlanRow(com.wjh.wakewise.core.common.Ids.newId(),
                com.wjh.wakewise.core.common.Ids.newId(), alarm.getId(),
                wakeAt, wakeAt, wakeAt, now, "DISPATCHING",
                0, 0.0, 0.0, 0.0, confidence,
                "[]", "KEEP_BASELINE", explanation, DecisionEngine.MODEL_VERSION, trigger, now,
                rule == null ? null : rule.getPrepDurationMin(),
                rule == null ? null : rule.getCommuteMinutes());
        store.insertPlan(history);

        // 固定闹钟：直接刷新下一次触发时间，无需 ARM 流程
        alarm.setNextTriggerAt(wakeAt);
        store.updateAlarmNextTrigger(alarm.getId(), wakeAt);
        return new WakePlan(history.planId(), alarm.getId(), "DISPATCHING",
                wakeAt, wakeAt, 0, wakeAt,
                0.0, 0.0, 0.0, confidence, List.of(), "KEEP_BASELINE",
                explanation, false, DecisionEngine.MODEL_VERSION);
    }

    /** 组装上下文并调用引擎（不落库）。 */
    private WakePlan compute(Alarm alarm, UserProfile user, Integer overrideMaxAdvance) {
        return compute(alarm, user, overrideMaxAdvance, null);
    }

    /** 组装上下文并调用引擎（不落库）；formRule 非空则优先于库中规则（预览未保存表单）。 */
    private WakePlan compute(Alarm alarm, UserProfile user, Integer overrideMaxAdvance,
                             AlarmRule formRule) {
        ZoneId zone = ZoneId.of(user.getTimezone());
        Instant targetAt = nextWakeOccurrence(alarm, zone, alarm.getTargetLocalTime());
        LocalDate targetDate = LocalDate.ofInstant(targetAt, zone);

        AlarmRule rule = formRule != null ? formRule : requireRule(alarm.getId());
        WeatherRisk weather = weatherSource.morningRisk(user, targetDate, zone);
        // 真实通勤 ETA（增强链路：不可用回落 rule 手填分钟，modelVersion 不带 +ETA）
        TravelTime travel = etaSource.estimate(user, alarm, byokSource.amapKey());
        DecisionEngine.BehavioralPriors priors = priorsFor(alarm.getId());
        WakePlan plan = engine.evaluate(alarm, rule, user, weather, targetAt, overrideMaxAdvance, priors, travel);
        String explanation = explanationGenerator.generate(plan, alarm, zone, weather, byokSource.llmEndpoint());
        return new WakePlan(plan.planId(), plan.alarmId(), "PREVIEW",
                plan.baselineWakeAt(), plan.recommendedWakeAt(), plan.deltaMinutes(), plan.targetArrivalAt(),
                plan.lateProbabilityBefore(), plan.lateProbabilityAfter(), plan.riskScore(), plan.confidence(),
                plan.topFactors(), plan.reasonCode(), explanation, false, plan.modelVersion());
    }

    // ------------------------------------------------------------------ 确认 / 撤销

    /** 确认计划（PROPOSED → DISPATCHING；幂等：重复确认返回当前状态）。 */
    public PlanRow confirm(String planId) {
        PlanRow history = requirePlan(planId);
        switch (history.status()) {
            case "PROPOSED" -> {
                Instant now = clock.now();
                store.updatePlanStatusAndEffectiveAt(planId, "DISPATCHING", now, now);
                history = store.findPlanByPlanId(planId);
            }
            case "DISPATCHING", "ARMED" -> { /* 幂等 */ }
            default -> throw new IllegalStateException("当前状态无法确认: " + history.status());
        }
        return history;
    }

    /** 撤销并生成恢复计划（USER_REVERT）。 */
    public PlanRow revert(String planId) {
        PlanRow history = requirePlan(planId);
        if (!"ARMED".equals(history.status()) && !"DISPATCHING".equals(history.status())
                && !"PROPOSED".equals(history.status())) {
            throw new IllegalStateException("计划已执行或已失效，无法撤销");
        }
        Instant now = clock.now();
        store.updatePlanStatus(planId, "REVERTED", now);

        PlanRow restore = new PlanRow(com.wjh.wakewise.core.common.Ids.newId(),
                com.wjh.wakewise.core.common.Ids.newId(), history.alarmId(),
                history.baselineAt(), history.baselineAt(), history.targetAt(), now, "DISPATCHING",
                0, history.lateProbabilityBefore(), history.lateProbabilityBefore(),
                history.riskScore(), history.confidence(),
                "[]", "USER_REVERT", "已按你的要求恢复原计划。",
                DecisionEngine.MODEL_VERSION, "USER_REVERT", now,
                history.prepConfiguredMin(), history.commuteConfiguredMin());
        store.insertPlan(restore);
        notifier.planReverted(restore.planId(), "已恢复原计划", restore.explanation());
        return restore;
    }

    // ------------------------------------------------------------------ 设备事件（ACK 可靠性链路）

    /** 待下发计划拉取（每个闹钟取最新一条 DISPATCHING）。 */
    public List<PlanRow> pending() {
        java.util.LinkedHashMap<String, PlanRow> latestPerAlarm = new java.util.LinkedHashMap<>();
        for (PlanRow history : store.findPlansByStatus("DISPATCHING")) {
            latestPerAlarm.putIfAbsent(history.alarmId(), history);
        }
        return List.copyOf(latestPerAlarm.values());
    }

    /** ACK：DISPATCHING → ARMED；新计划落地后同闹钟其它活跃计划全部作废。 */
    public PlanRow ack(String planId) {
        PlanRow history = requirePlan(planId);
        if ("ARMED".equals(history.status())) {
            return history; // 幂等
        }
        if (!"DISPATCHING".equals(history.status())) {
            throw new IllegalStateException("计划不在待下发状态: " + history.status());
        }
        Instant now = clock.now();
        store.updatePlanStatusAndEffectiveAt(planId, "ARMED", now, now);

        // 新计划落地成功后，同一闹钟的其它待下发/已布防计划全部失效
        for (PlanRow other : store.findActivePlansByAlarmId(history.alarmId())) {
            if (!other.planId().equals(planId)) {
                store.updatePlanStatus(other.planId(), "SUPERSEDED", now);
            }
        }
        store.updateAlarmNextTrigger(history.alarmId(), history.recommendedAt());
        return requirePlan(planId);
    }

    /**
     * 设备事件入口（本地版）：occurredAt 消毒 → 状态迁移 → 落流水（eventId 去重）。
     * 校准在事务外重算——失败只影响下次评估的先验，绝不影响事件链路。
     */
    public boolean recordDeviceEvent(String eventId, String planId, String type, String occurredAtText) {
        return recordDeviceEvent(eventId, planId, type, occurredAtText, null);
    }

    /** 带来源版本：source 仅出门/到达事件消费（成对 first-write-wins），其余事件忽略。
     * 返回该事件是否为需要校准的新事件（供事务提交后的校准调度使用；重复/未知事件返回 false）。 */
    public boolean recordDeviceEvent(String eventId, String planId, String type,
                                     String occurredAtText, String source) {
        if (store.eventExists(eventId)) {
            return false; // outbox 重放/重试的重复事件幂等跳过
        }
        PlanRow history = requirePlan(planId);
        com.wjh.wakewise.core.history.WakeHistory wakeHistory = store.findWakeHistoryByPlanId(history.planId());
        boolean created = false;
        if (wakeHistory == null) {
            wakeHistory = new com.wjh.wakewise.core.history.WakeHistory();
            wakeHistory.setAlarmId(history.alarmId());
            wakeHistory.setPlanId(history.planId());
            wakeHistory.setScheduledAt(history.recommendedAt());
            wakeHistory.setPrepConfiguredMin(history.prepConfiguredMin());
            wakeHistory.setCommuteConfiguredMin(history.commuteConfiguredMin());
            created = true;
        }
        Instant now = clock.now();
        // 消毒：夹进 [计划创建-1min, now+2min]；空/非法兜底 now 绝不拒收（保证事件不丢）
        com.wjh.wakewise.core.history.OccurredAtSanitizer.Result sanitized =
                com.wjh.wakewise.core.history.OccurredAtSanitizer.sanitize(
                        occurredAtText, history.createdAt(), now, eventMaxFutureSkew, eventPastMargin);
        Instant occurredAt = sanitized.sanitized();
        switch (type) {
            case "ALARM_FIRED", "ALARM_SNOOZED", "ALARM_ACKED", "USER_LEFT_HOME", "USER_ARRIVED" ->
                    wakeHistory.applyDeviceEvent(type, occurredAt, history.targetAt(), source);
            case "ALARM_DISMISSED" -> {
                wakeHistory.applyDeviceEvent(type, occurredAt, history.targetAt(), source);
                store.updatePlanStatus(planId, "EXECUTED", now);
            }
            default -> {
                store.insertEvent(eventId, planId, type, occurredAt, now, source);
                return false; // 未知事件：只落流水，不动状态，不校准
            }
        }
        if (created) {
            store.insertWakeHistory(wakeHistory);
        } else {
            store.updateWakeHistory(wakeHistory);
        }
        store.insertEvent(eventId, planId, type, occurredAt, now, source);
        // 校准由 Wiring 在事务提交后驱动（recalibrateAfterCommit）：
        // 事务内不重算，任何校准失败都不能回滚已提交的事件
        return true;
    }

    /**
     * 事务提交后的校准入口（由 Wiring 调用）：仅对会推进校准样本的事件重算；
     * 异常静默——"AI 可以失败，闹钟不能"，等下一个有效事件再重算。
     */
    public void recalibrateAfterCommit(String eventType) {
        try {
            recalibrate(eventType);
        } catch (Exception ignored) {
            // 校准失败不影响已提交事件（"AI 可以失败，闹钟不能"），等下一个有效事件再重算
        }
    }

    // ------------------------------------------------------------------ 行为学习（对应 BehaviorLearningService）

    /** 事件驱动的重算入口：DISMISSED 重算起床延迟，USER_LEFT_HOME 重算准备时长，USER_ARRIVED 重算通勤时长。 */
    void recalibrate(String eventType) {
        switch (eventType) {
            case "ALARM_DISMISSED" -> recalibrateWakeLatency();
            case "USER_LEFT_HOME" -> recalibratePrepDuration();
            case "USER_ARRIVED" -> recalibrateCommuteDuration();
            default -> { }
        }
    }

    /**
     * 重算通勤时长比率并 upsert。
     *
     * <p><b>校准口径（已知限制）</b>：比率按闹钟的<b>手填</b>通勤分钟设定校准（{@code rule.getCommuteMinutes()}），
     * 消费时引擎把该比率乘在"手填或 ETA 取更准者"的合并基数上——并非 spec 原文的"有 ETA 用 ETA、否则手填"。
     * 取历史样本期的 ETA 快照做分母需按计划逐条回放，复杂度与收益不成比例，故先接受该口径：
     * 比率是慢偏移系数，在手填基数上学得的慢偏移乘到 ETA 上方向正确（ETA 分支隐含同向偏差假设），
     * 留待真机数据积累后再迭代。
     */
    /**
     * 重算通勤比率（COMMUTE_SHRINK_V1）——**按闹钟分段**：每个闹钟的目的地不同
     * （家→公司 vs 家→机场），通勤时间必须各学各的，混池会把预估拉偏。
     * 全局样本只用来发现"哪些闹钟有样本"，随后逐个闹钟独立估计与 upsert
     * （segmentKey = {@code ALARM:<alarmId>}）。与 PREP/WAKE 的全局语义不同，是有意的。
     */
    public void recalibrateCommuteDuration() {
        List<com.wjh.wakewise.core.history.WakeHistory> all =
                store.recentCommuteSamples(behaviorConfig.commuteMaxSamples());
        java.util.Set<String> alarmIds = new java.util.LinkedHashSet<>();
        for (com.wjh.wakewise.core.history.WakeHistory h : all) {
            if (h.getAlarmId() != null && h.getCommuteConfiguredMin() != null
                    && h.getCommuteConfiguredMin() > 0 && h.getLeftHomeAt() != null
                    && h.getArrivedAt() != null && h.getLeftHomeAt().isBefore(h.getArrivedAt())) {
                alarmIds.add(h.getAlarmId());
            }
        }
        for (String alarmId : alarmIds) {
            recalibrateCommuteDurationForAlarm(alarmId);
        }
    }

    /** 单闹钟的通勤比率重算与分段 upsert；每条历史使用自己的计划设置快照。 */
    void recalibrateCommuteDurationForAlarm(String alarmId) {
        List<com.wjh.wakewise.core.history.WakeHistory> histories =
                store.recentCommuteSamplesForAlarm(alarmId, behaviorConfig.commuteMaxSamples());
        List<CommuteDurationEstimator.Sample> samples = new java.util.ArrayList<>();
        for (com.wjh.wakewise.core.history.WakeHistory h : histories) {
            if (h.getLeftHomeAt() == null || h.getArrivedAt() == null
                    || !h.getLeftHomeAt().isBefore(h.getArrivedAt())
                    || h.getCommuteConfiguredMin() == null || h.getCommuteConfiguredMin() <= 0) {
                continue;
            }
            samples.add(new CommuteDurationEstimator.Sample(h.getScheduledAt(),
                    Duration.between(h.getLeftHomeAt(), h.getArrivedAt()).toSeconds() / 60.0,
                    h.getCommuteConfiguredMin()));
        }
        CommuteDurationEstimator.Estimate estimate = CommuteDurationEstimator.estimate(samples,
                behaviorConfig.commuteMinSamples(), behaviorConfig.commuteMaxSamples(),
                behaviorConfig.commuteShrinkageK(), behaviorConfig.commuteCapMinutes());

        Instant lastSampleAt = histories.stream()
                .map(com.wjh.wakewise.core.history.WakeHistory::getScheduledAt)
                .filter(java.util.Objects::nonNull)
                .max(java.util.Comparator.naturalOrder())
                .orElse(null);
        store.upsertBehaviorLearning(
                com.wjh.wakewise.core.common.Ids.newId(),
                segmentKeyForAlarm(alarmId), "COMMUTE_DURATION",
                estimate.ratioP50(), estimate.variance(), estimate.sampleCount(),
                lastSampleAt, CommuteDurationEstimator.ALGORITHM_VERSION);
    }

    /** 按闹钟分段键（与全局 SEGMENT_ALL 区分）。 */
    static String segmentKeyForAlarm(String alarmId) {
        return "ALARM:" + alarmId;
    }

    /** 重算起床延迟并 upsert（样本不足时同样写入先验值，sampleCount 如实）。 */
    public void recalibrateWakeLatency() {
        List<com.wjh.wakewise.core.history.WakeHistory> histories =
                store.recentLatencySamples(behaviorConfig.maxSamples());
        List<WakeLatencyEstimator.Sample> samples = histories.stream()
                .filter(h -> h.getDismissedAt().isAfter(h.getTriggeredAt()))
                .map(h -> new WakeLatencyEstimator.Sample(h.getScheduledAt(),
                        Duration.between(h.getTriggeredAt(), h.getDismissedAt()).toSeconds() / 60.0))
                .toList();
        WakeLatencyEstimator.Estimate estimate = WakeLatencyEstimator.estimate(samples,
                behaviorConfig.minSamples(), behaviorConfig.maxSamples(),
                behaviorConfig.shrinkageK(), behaviorConfig.capMinutes());

        Instant lastSampleAt = histories.stream()
                .map(com.wjh.wakewise.core.history.WakeHistory::getScheduledAt)
                .filter(java.util.Objects::nonNull)
                .max(java.util.Comparator.naturalOrder())
                .orElse(null);
        store.upsertBehaviorLearning(
                com.wjh.wakewise.core.common.Ids.newId(), "WAKE_LATENCY",
                estimate.p50Minutes(), estimate.variance(), estimate.sampleCount(),
                lastSampleAt, WakeLatencyEstimator.ALGORITHM_VERSION);
    }

    /** 重算准备时长比率并 upsert（每条样本使用计划创建时保存的设置快照）。 */
    public void recalibratePrepDuration() {
        List<com.wjh.wakewise.core.history.WakeHistory> histories =
                store.recentPrepSamples(behaviorConfig.maxSamples());
        List<PrepDurationEstimator.Sample> samples = new java.util.ArrayList<>();
        for (com.wjh.wakewise.core.history.WakeHistory h : histories) {
            if (h.getDismissedAt() == null || h.getLeftHomeAt() == null
                    || !h.getLeftHomeAt().isAfter(h.getDismissedAt())
                    || h.getPrepConfiguredMin() == null || h.getPrepConfiguredMin() <= 0) {
                continue;
            }
            samples.add(new PrepDurationEstimator.Sample(h.getScheduledAt(),
                    Duration.between(h.getDismissedAt(), h.getLeftHomeAt()).toSeconds() / 60.0,
                    h.getPrepConfiguredMin()));
        }
        PrepDurationEstimator.Estimate estimate = PrepDurationEstimator.estimate(samples,
                behaviorConfig.prepMinSamples(), behaviorConfig.prepMaxSamples(),
                behaviorConfig.prepShrinkageK(), behaviorConfig.prepCapMinutes());

        Instant lastSampleAt = histories.stream()
                .map(com.wjh.wakewise.core.history.WakeHistory::getScheduledAt)
                .filter(java.util.Objects::nonNull)
                .max(java.util.Comparator.naturalOrder())
                .orElse(null);
        store.upsertBehaviorLearning(
                com.wjh.wakewise.core.common.Ids.newId(), "PREP_DURATION",
                estimate.ratioP50(), estimate.variance(), estimate.sampleCount(),
                lastSampleAt, PrepDurationEstimator.ALGORITHM_VERSION);
    }

    /** 读取校准先验（全局：WAKE/PREP）；通勤比率按闹钟，见 {@link #priorsFor(String)}。 */
    public DecisionEngine.BehavioralPriors priorsFor() {
        return priorsFor(null);
    }

    /**
     * 读取校准先验：WAKE_LATENCY / PREP_DURATION 为全局（人的属性），
     * COMMUTE_DURATION 按 alarmId 分段（路线的属性）。
     *
     * @param alarmId 当前要评估的闹钟；null 表示不注入通勤比率（未校准 1.0）
     */
    public DecisionEngine.BehavioralPriors priorsFor(String alarmId) {
        Store.BehaviorRow wakeRow = store.findBehaviorLearning("WAKE_LATENCY");
        // wake 同样有样本门槛：不足时 estimate 虽已是先验值，但 sampleCount 会流入
        // modelVersion 标记（+CAL(n<N) 冒充已生效），故未达门槛一律回 DEFAULTS
        DecisionEngine.BehavioralPriors wake = wakeRow == null
                ? DecisionEngine.BehavioralPriors.DEFAULTS
                : toWakePriors(wakeRow)
                        .filter(p -> p.sampleCount() >= behaviorConfig.minSamples())
                        .orElse(DecisionEngine.BehavioralPriors.DEFAULTS);

        Store.BehaviorRow prepRow = store.findBehaviorLearning("PREP_DURATION");
        // prep 另加样本数门槛：不足即用默认比率 1.0/1.25（冷启动零感知的结构性保证）
        if (prepRow == null || !PrepDurationEstimator.ALGORITHM_VERSION.equals(prepRow.algorithmVersion())
                || prepRow.sampleCount() < behaviorConfig.prepMinSamples()) {
            return withCommutePriors(wake, alarmId);
        }
        return withCommutePriors(new DecisionEngine.BehavioralPriors(
                wake.wakeLatencyP50Min(), wake.wakeLatencyP90Min(), wake.sampleCount(),
                prepRow.estimate(), prepRow.estimate() + 1.2816 * Math.sqrt(prepRow.variance()),
                prepRow.sampleCount()), alarmId);
    }

    /** 通勤比率先验末段注入（镜像 PREP 门槛）：版本匹配且样本数达门槛才注入，否则保持未校准 1.0/1.0。 */
    private DecisionEngine.BehavioralPriors withCommutePriors(
            DecisionEngine.BehavioralPriors base, String alarmId) {
        // 通勤比率按闹钟分段：不同目的地各学各的，读该闹钟自己的段
        Store.BehaviorRow commuteRow = alarmId == null ? null
                : store.findBehaviorLearning(segmentKeyForAlarm(alarmId), "COMMUTE_DURATION");
        if (commuteRow == null || !CommuteDurationEstimator.ALGORITHM_VERSION.equals(commuteRow.algorithmVersion())
                || commuteRow.sampleCount() < behaviorConfig.commuteMinSamples()) {
            return base;
        }
        // 尾部先验保持 1.0（未校准）：通勤 P90 由引擎 TRAVEL_P90_FACTOR 承担，比率先验只校 P50
        return new DecisionEngine.BehavioralPriors(
                base.wakeLatencyP50Min(), base.wakeLatencyP90Min(), base.sampleCount(),
                base.prepRatioP50(), base.prepRatioP90(), base.prepSampleCount(),
                commuteRow.estimate(), 1.0, commuteRow.sampleCount());
    }

    private java.util.Optional<DecisionEngine.BehavioralPriors> toWakePriors(Store.BehaviorRow row) {
        if (!WakeLatencyEstimator.ALGORITHM_VERSION.equals(row.algorithmVersion())) {
            return java.util.Optional.empty();
        }
        double p50 = row.estimate();
        return java.util.Optional.of(new DecisionEngine.BehavioralPriors(
                p50, p50 + 1.2816 * Math.sqrt(row.variance()), row.sampleCount()));
    }

    // ------------------------------------------------------------------ 内部工具

    private WakePlan withPersistence(WakePlan plan, PlanRow history) {
        return new WakePlan(history.planId(), plan.alarmId(), history.status(),
                plan.baselineWakeAt(), plan.recommendedWakeAt(), plan.deltaMinutes(), plan.targetArrivalAt(),
                plan.lateProbabilityBefore(), plan.lateProbabilityAfter(), plan.riskScore(), plan.confidence(),
                plan.topFactors(), plan.reasonCode(), history.explanation(),
                "PROPOSED".equals(history.status()), plan.modelVersion());
    }

    private AlarmRule requireRule(String alarmId) {
        AlarmRule rule = store.findRuleByAlarmId(alarmId);
        if (rule == null) {
            throw new IllegalStateException("闹钟规则不存在: " + alarmId);
        }
        return rule;
    }

    private PlanRow requirePlan(String planId) {
        PlanRow history = store.findPlanByPlanId(planId);
        if (history == null) {
            throw new IllegalStateException("计划不存在: " + planId);
        }
        return history;
    }

    // ------------------------------------------------------------------ 端口

    /** 持久化端口（Room 装配层实现；TxRunner 由装配层在实现内部用事务包裹）。 */
    public interface Store {
        PlanRow findPlanByPlanId(String planId);

        List<PlanRow> findPlansByAlarmTargetStatus(String alarmId, Instant targetAt, String status);

        List<PlanRow> findPlansByStatus(String status);

        List<PlanRow> findRecentlyEndedPlans(long sinceMillis);

        List<PlanRow> findActivePlansByAlarmId(String alarmId);

        void insertPlan(PlanRow plan);

        void updatePlanStatus(String planId, String status, Instant now);

        void updatePlanStatusAndEffectiveAt(String planId, String status, Instant effectiveAt, Instant now);

        AlarmRule findRuleByAlarmId(String alarmId);

        void updateAlarmNextTrigger(String alarmId, Instant nextTriggerAt);

        com.wjh.wakewise.core.history.WakeHistory findWakeHistoryByPlanId(String planId);

        void insertWakeHistory(com.wjh.wakewise.core.history.WakeHistory history);

        void updateWakeHistory(com.wjh.wakewise.core.history.WakeHistory history);

        List<com.wjh.wakewise.core.history.WakeHistory> recentLatencySamples(int limit);

        List<com.wjh.wakewise.core.history.WakeHistory> recentPrepSamples(int limit);

        List<com.wjh.wakewise.core.history.WakeHistory> recentCommuteSamples(int limit);

        /** 某闹钟的通勤样本（COMMUTE 按闹钟分段学习；只取该 alarmId 的记录）。 */
        List<com.wjh.wakewise.core.history.WakeHistory> recentCommuteSamplesForAlarm(
                String alarmId, int limit);

        boolean eventExists(String eventId);

        void insertEvent(String eventId, String planId, String type, Instant occurredAt, Instant receivedAt);

        /** 带来源的事件落库（来源随事件持久化）。 */
        void insertEvent(String eventId, String planId, String type, Instant occurredAt, Instant receivedAt,
                         String source);

        record BehaviorRow(String featureKey, double estimate, double variance,
                           int sampleCount, String algorithmVersion) {
        }

        BehaviorRow findBehaviorLearning(String featureKey);

        /** 分段读取（segmentKey=ALL 的全局项与 ALARM:<id> 的分段项共用此入口）。 */
        BehaviorRow findBehaviorLearning(String segmentKey, String featureKey);

        void upsertBehaviorLearning(String id, String featureKey, double estimate, double variance,
                                    int sampleCount, Instant lastSampleAt, String algorithmVersion);

        /** 分段写入：segmentKey 区分全局（ALL）与按闹钟（ALARM:<id>）。 */
        void upsertBehaviorLearning(String id, String segmentKey, String featureKey,
                                    double estimate, double variance, int sampleCount,
                                    Instant lastSampleAt, String algorithmVersion);

        String factorsJson(WakePlan plan);
    }

    /** 天气端口（缓存 + Open-Meteo 拉取在装配层实现）。 */
    public interface WeatherSource {
        WeatherRisk morningRisk(UserProfile user, LocalDate targetDate, ZoneId zone);
    }

    /** ETA 端口（交通快照缓存 + 高德在装配层实现）。 */
    public interface EtaSource {
        TravelTime estimate(UserProfile user, Alarm alarm, String amapKey);
    }

    /** BYOK 端口（Keystore 实现在后续步骤）。 */
    public interface ByokSource {
        LlmEndpoint llmEndpoint();

        String amapKey();
    }

    /** 本地通知端口。 */
    public interface Notifier {
        void planAutoAdjusted(String planId, String title, String explanation);

        void planAwaitingConfirmation(String planId, String title, String explanation);

        void planReverted(String planId, String title, String explanation);
    }

    /** 时钟端口（测试可固定）。 */
    public interface Clock {
        Instant now();
    }

    /** 节假日缓存数据源（与 EtaSource/ByokSource 同款端口风格；实现侧现读 Room）。 */
    public interface HolidaySource {
        Map<LocalDate, ChinaHolidayCalendar.DayType> overrides();
    }
}
