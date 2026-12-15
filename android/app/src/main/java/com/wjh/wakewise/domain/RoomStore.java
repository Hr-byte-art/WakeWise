package com.wjh.wakewise.domain;

import androidx.room.RoomDatabase;

import com.wjh.wakewise.core.common.Ids;
import com.wjh.wakewise.core.decision.WakePlan;
import com.wjh.wakewise.core.history.WakeHistory;
import com.wjh.wakewise.core.model.AlarmRule;
import com.wjh.wakewise.data.local.AlarmRuleEntity;
import com.wjh.wakewise.data.local.BehaviorLearningEntity;
import com.wjh.wakewise.data.local.CoreMappers;
import com.wjh.wakewise.data.local.DecisionHistoryEntity;
import com.wjh.wakewise.data.local.DeviceEventEntity;
import com.wjh.wakewise.data.LocalAlarmStore;
import com.wjh.wakewise.data.local.WakeHistoryEntity;

import java.time.Instant;
import java.util.List;

/**
 * Store 端口的 Room 装配：一次调用一个事务语义（编排器每次入口的方法粒度
 * 已对齐后端单事务边界；跨表原子性由调用方 runInTx 包裹，见 Wiring）。
 */
public class RoomStore implements OfflineDecisionOrchestrator.Store {

    private final LocalAlarmStore db;

    public RoomStore(LocalAlarmStore db) {
        this.db = db;
    }

    /** 供 Wiring 把整个编排入口包进单事务（对齐后端 @Transactional 边界）。 */
    public <T> T inTx(java.util.concurrent.Callable<T> body) {
        return db.runInTransaction(body);
    }

    public void inTx(Runnable body) {
        db.runInTransaction(body);
    }

    // ------------------------------------------------------------------ 计划

    @Override
    public OfflineDecisionOrchestrator.PlanRow findPlanByPlanId(String planId) {
        DecisionHistoryEntity e = db.decisionHistoryDao().findByPlanId(planId);
        return e == null ? null : toRow(e);
    }

    @Override
    public List<OfflineDecisionOrchestrator.PlanRow> findPlansByAlarmTargetStatus(
            String alarmId, Instant targetAt, String status) {
        return db.decisionHistoryDao()
                .findByAlarmTargetStatus(alarmId, targetAt.toEpochMilli(), status)
                .stream().map(this::toRow).toList();
    }

    @Override
    public List<OfflineDecisionOrchestrator.PlanRow> findPlansByStatus(String status) {
        return db.decisionHistoryDao().findByStatus(status)
                .stream().map(this::toRow).toList();
    }

    @Override
    public List<OfflineDecisionOrchestrator.PlanRow> findRecentlyEndedPlans(long sinceMillis) {
        return db.decisionHistoryDao().findRecentlyEnded(sinceMillis)
                .stream().map(this::toRow).toList();
    }

    @Override
    public List<OfflineDecisionOrchestrator.PlanRow> findActivePlansByAlarmId(String alarmId) {
        return db.decisionHistoryDao().findActiveByAlarmId(alarmId)
                .stream().map(this::toRow).toList();
    }

    @Override
    public void insertPlan(OfflineDecisionOrchestrator.PlanRow plan) {
        db.decisionHistoryDao().insert(toEntity(plan));
    }

    @Override
    public void updatePlanStatus(String planId, String status, Instant now) {
        db.decisionHistoryDao().updateStatus(planId, status, now.toEpochMilli());
    }

    @Override
    public void updatePlanStatusAndEffectiveAt(String planId, String status,
                                                Instant effectiveAt, Instant now) {
        DecisionHistoryEntity e = db.decisionHistoryDao().findByPlanId(planId);
        if (e != null) {
            e.status = status;
            e.effectiveAt = effectiveAt.toEpochMilli();
            e.updatedAt = now.toEpochMilli();
            db.decisionHistoryDao().update(e);
        }
    }

    // ------------------------------------------------------------------ 闹钟 / 规则

    @Override
    public AlarmRule findRuleByAlarmId(String alarmId) {
        AlarmRuleEntity e = db.alarmRuleDao().findByAlarmId(alarmId);
        return e == null ? null : CoreMappers.toCore(e);
    }

    @Override
    public void updateAlarmNextTrigger(String alarmId, Instant nextTriggerAt) {
        com.wjh.wakewise.data.local.AlarmEntity e = db.alarmDao().findById(alarmId);
        if (e != null) {
            e.nextTriggerAt = nextTriggerAt.toEpochMilli();
            db.alarmDao().update(e);
        }
    }

    // ------------------------------------------------------------------ 睡眠记录

    @Override
    public WakeHistory findWakeHistoryByPlanId(String planId) {
        WakeHistoryEntity e = db.wakeHistoryDao().findByPlanId(planId);
        return e == null ? null : CoreMappers.toCore(e);
    }

    @Override
    public void insertWakeHistory(WakeHistory history) {
        WakeHistoryEntity e = CoreMappers.toEntity(history);
        e.createdAt = System.currentTimeMillis();
        db.wakeHistoryDao().insert(e);
    }

    @Override
    public void updateWakeHistory(WakeHistory history) {
        WakeHistoryEntity existing = db.wakeHistoryDao().findByPlanId(history.getPlanId());
        if (existing == null) {
            insertWakeHistory(history);
            return;
        }
        WakeHistoryEntity e = CoreMappers.toEntity(history);
        e.id = existing.id;
        e.createdAt = existing.createdAt;
        db.wakeHistoryDao().update(e);
    }

    @Override
    public List<WakeHistory> recentLatencySamples(int limit) {
        return db.wakeHistoryDao().recentLatencySamples(limit)
                .stream().map(CoreMappers::toCore).toList();
    }

    @Override
    public List<WakeHistory> recentPrepSamples(int limit) {
        return db.wakeHistoryDao().recentPrepSamples(limit)
                .stream().map(CoreMappers::toCore).toList();
    }

    @Override
    public List<WakeHistory> recentCommuteSamples(int limit) {
        return db.wakeHistoryDao().recentCommuteSamples(limit)
                .stream().map(CoreMappers::toCore).toList();
    }

    @Override
    public List<WakeHistory> recentCommuteSamplesForAlarm(String alarmId, int limit) {
        return db.wakeHistoryDao().recentCommuteSamplesForAlarm(alarmId, limit)
                .stream().map(CoreMappers::toCore).toList();
    }

    // ------------------------------------------------------------------ 事件流水

    @Override
    public boolean eventExists(String eventId) {
        return db.deviceEventDao().countByEventId(eventId) > 0;
    }

    @Override
    public void insertEvent(String eventId, String planId, String type,
                            Instant occurredAt, Instant receivedAt) {
        insertEvent(eventId, planId, type, occurredAt, receivedAt, null);
    }

    @Override
    public void insertEvent(String eventId, String planId, String type,
                            Instant occurredAt, Instant receivedAt, String source) {
        DeviceEventEntity e = new DeviceEventEntity();
        e.id = Ids.newId();
        e.eventId = eventId;
        e.planId = planId;
        e.type = type;
        e.occurredAt = occurredAt.toEpochMilli();
        e.receivedAt = receivedAt.toEpochMilli();
        e.source = source == null || source.isBlank() ? "UNKNOWN" : source.trim();
        db.deviceEventDao().insert(e);
    }

    // ------------------------------------------------------------------ 行为学习

    @Override
    public BehaviorRow findBehaviorLearning(String featureKey) {
        return findBehaviorLearning(BehaviorLearningEntity.SEGMENT_ALL, featureKey);
    }

    @Override
    public BehaviorRow findBehaviorLearning(String segmentKey, String featureKey) {
        BehaviorLearningEntity e = db.behaviorLearningDao().find(segmentKey, featureKey);
        return e == null ? null : new BehaviorRow(e.featureKey, e.estimate, e.variance,
                e.sampleCount, e.algorithmVersion);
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
        BehaviorLearningEntity existing = db.behaviorLearningDao().find(segmentKey, featureKey);
        BehaviorLearningEntity e = existing != null ? existing : new BehaviorLearningEntity();
        if (existing == null) {
            e.id = id;
            e.segmentKey = segmentKey;
            e.featureKey = featureKey;
        }
        e.estimate = estimate;
        e.variance = variance;
        e.sampleCount = sampleCount;
        e.lastSampleAt = lastSampleAt == null ? null : lastSampleAt.toEpochMilli();
        e.algorithmVersion = algorithmVersion;
        db.behaviorLearningDao().upsert(e);
    }

    @Override
    public String factorsJson(WakePlan plan) {
        return CoreMappers.factorsJson(plan);
    }

    // ------------------------------------------------------------------ 映射

    private OfflineDecisionOrchestrator.PlanRow toRow(DecisionHistoryEntity e) {
        return new OfflineDecisionOrchestrator.PlanRow(
                e.id, e.planId, e.alarmId,
                Instant.ofEpochMilli(e.baselineAt), Instant.ofEpochMilli(e.recommendedAt),
                Instant.ofEpochMilli(e.targetAt),
                e.effectiveAt == null ? null : Instant.ofEpochMilli(e.effectiveAt),
                e.status, e.deltaMinutes,
                e.lateProbabilityBefore, e.lateProbabilityAfter, e.riskScore, e.confidence,
                e.factorContributionJson, e.reasonCode, e.explanation,
                e.modelVersion, e.triggerType,
                Instant.ofEpochMilli(e.createdAt), e.prepConfiguredMin, e.commuteConfiguredMin);
    }

    private DecisionHistoryEntity toEntity(OfflineDecisionOrchestrator.PlanRow plan) {
        DecisionHistoryEntity e = new DecisionHistoryEntity();
        e.id = plan.id();
        e.planId = plan.planId();
        e.alarmId = plan.alarmId();
        e.baselineAt = plan.baselineAt().toEpochMilli();
        e.recommendedAt = plan.recommendedAt().toEpochMilli();
        e.targetAt = plan.targetAt().toEpochMilli();
        e.prepConfiguredMin = plan.prepConfiguredMin();
        e.commuteConfiguredMin = plan.commuteConfiguredMin();
        e.effectiveAt = plan.effectiveAt() == null ? null : plan.effectiveAt().toEpochMilli();
        e.status = plan.status();
        e.deltaMinutes = plan.deltaMinutes();
        e.lateProbabilityBefore = plan.lateProbabilityBefore();
        e.lateProbabilityAfter = plan.lateProbabilityAfter();
        e.riskScore = plan.riskScore();
        e.confidence = plan.confidence();
        e.factorContributionJson = plan.factorContributionJson();
        e.reasonCode = plan.reasonCode();
        e.explanation = plan.explanation();
        e.modelVersion = plan.modelVersion();
        e.triggerType = plan.triggerType();
        e.createdAt = plan.createdAt().toEpochMilli();
        e.updatedAt = plan.createdAt().toEpochMilli();
        return e;
    }
}
