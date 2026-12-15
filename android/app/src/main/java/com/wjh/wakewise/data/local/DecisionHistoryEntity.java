package com.wjh.wakewise.data.local;

import androidx.annotation.NonNull;
import androidx.room.Entity;
import androidx.room.Index;
import androidx.room.PrimaryKey;

/**
 * 决策历史表（自 backend JPA DecisionHistory 剥离，单机版去 userId、去 version 乐观锁
 * ——单机单写入者，Room 事务已够）。状态机 PROPOSED→DISPATCHING→ARMED→EXECUTED/
 * SUPERSEDED/REVERTED/FAILED 由编排器驱动。
 */
@Entity(tableName = "decision_history",
        indices = {@Index(value = "planId", unique = true), @Index(value = "alarmId")})
public class DecisionHistoryEntity {

    public enum PlanStatus { PROPOSED, DISPATCHING, ARMED, REVERTED, EXECUTED, SUPERSEDED, FAILED }

    @PrimaryKey
    @NonNull
    public String id;

    @NonNull
    public String planId;

    @NonNull
    public String alarmId;

    public long baselineAt;

    public long recommendedAt;

    public long targetAt;

    /** 本计划创建时的准备/通勤分钟设定快照；null 表示旧计划或该设定不可用。 */
    public Integer prepConfiguredMin;

    public Integer commuteConfiguredMin;

    /** 实际生效时刻（epochMillis，null 表示未生效）。 */
    public Long effectiveAt;

    /** PROPOSED / DISPATCHING / ARMED / ... */
    public String status;

    public int deltaMinutes;

    public double lateProbabilityBefore;

    public double lateProbabilityAfter;

    public double riskScore;

    public double confidence;

    /** topFactors 的 JSON 数组文本（core WakePlan.Factor 序列化）。 */
    public String factorContributionJson;

    public String reasonCode;

    public String explanation;

    public String modelVersion;

    /** NIGHTLY_PLAN / PREVIEW / MANUAL 等。 */
    public String triggerType;

    public long createdAt;

    public long updatedAt;
}
