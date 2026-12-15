package com.wjh.wakewise.core.history;

import java.time.Instant;

/**
 * 睡眠记录（自 backend/domain/history 移植的纯 POJO，剥离 JPA；
 * 单机版无 userId 归属，B 类阶段再映射 Room entity）。
 */
public class WakeHistory {

    private String id;

    private String alarmId;

    private String planId;

    private Instant scheduledAt;

    /** 计划创建时的准备/通勤分钟设置快照；旧历史记录可为空。 */
    private Integer prepConfiguredMin;

    private Integer commuteConfiguredMin;

    private Instant triggeredAt;

    private Instant dismissedAt;

    /** 唤醒确认时刻（ALARM_ACKED：通过起床挑战=真醒了，重报保首次）。 */
    private Instant ackedAt;

    /** 出门时刻（USER_LEFT_HOME 事件写入，行为学习一期只积累不消费）。 */
    private Instant leftHomeAt;

    /** 出门事件来源（MANUAL/WIFI_AUTO/UNKNOWN，与 leftHomeAt 成对 first-write-wins）。 */
    private String leftHomeSource;

    /** 到达目的地时刻（USER_ARRIVED 事件写入；null=未到达/未启用）。 */
    private Instant arrivedAt;

    /** 到达事件来源（MANUAL/WIFI_AUTO/UNKNOWN，与 arrivedAt 成对 first-write-wins）。 */
    private String arrivedSource;

    private int snoozeCount = 0;

    private String outcome = "UNKNOWN";

    private Instant createdAt;

    /**
     * 应用一条设备事件（纯状态迁移，字段级幂等，供事件入口调用）。
     *
     * ALARM_FIRED 只记第一次响铃：贪睡后同 planId 会再次触发并重报 FIRED，
     * 若按 last-write 覆盖，校准样本 latency = dismissedAt − 末次响铃，会把贪睡时间
     * 整段挤掉，与估计算法"贪睡计入起床延迟"的建模语义相反（见 WakeLatencyEstimator 注释）。
     */
    public void applyDeviceEvent(String type, Instant occurredAt, Instant targetAt) {
        applyDeviceEvent(type, occurredAt, targetAt, null);
    }

    /**
     * 带来源的事件迁移：source 仅对出门/到达事件有意义（MANUAL/WIFI_AUTO/UNKNOWN），
     * 与对应时间戳成对首次写入；空/未提供规范化为 UNKNOWN。
     */
    public void applyDeviceEvent(String type, Instant occurredAt, Instant targetAt, String source) {
        String normalized = normalizeSource(source);
        switch (type) {
            case "ALARM_FIRED" -> {
                if (triggeredAt == null) {
                    triggeredAt = occurredAt;
                }
            }
            case "ALARM_SNOOZED" -> snoozeCount++;
            case "ALARM_ACKED" -> {
                // 唤醒确认（通过挑战=真醒了）保首次：语义是"第一次清醒"
                if (ackedAt == null) {
                    ackedAt = occurredAt;
                }
                if (triggeredAt == null) {
                    triggeredAt = occurredAt; // 漏报 FIRED 时兜底
                }
            }
            case "ALARM_DISMISSED" -> {
                if (triggeredAt == null) {
                    triggeredAt = occurredAt;
                }
                dismissedAt = occurredAt;
                outcome = occurredAt.isAfter(targetAt) ? "LATE" : "SUCCESS";
            }
            case "USER_LEFT_HOME" -> {
                // 字段级幂等：重放/重复上报只记第一次出门时刻（来源与之成对）
                if (leftHomeAt == null) {
                    leftHomeAt = occurredAt;
                    leftHomeSource = normalized;
                }
            }
            case "USER_ARRIVED" -> {
                // 字段级幂等：重放/重复上报只记第一次到达时刻（同 USER_LEFT_HOME 语义）
                if (arrivedAt == null) {
                    arrivedAt = occurredAt;
                    arrivedSource = normalized;
                }
            }
            default -> { /* 未知事件由调用方记日志，这里不动状态 */ }
        }
    }

    private static String normalizeSource(String source) {
        if (source == null || source.isBlank()) {
            return "UNKNOWN";
        }
        return source.trim();
    }

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getAlarmId() { return alarmId; }
    public void setAlarmId(String alarmId) { this.alarmId = alarmId; }
    public String getPlanId() { return planId; }
    public void setPlanId(String planId) { this.planId = planId; }
    public Instant getScheduledAt() { return scheduledAt; }
    public void setScheduledAt(Instant scheduledAt) { this.scheduledAt = scheduledAt; }
    public Integer getPrepConfiguredMin() { return prepConfiguredMin; }
    public void setPrepConfiguredMin(Integer prepConfiguredMin) { this.prepConfiguredMin = prepConfiguredMin; }
    public Integer getCommuteConfiguredMin() { return commuteConfiguredMin; }
    public void setCommuteConfiguredMin(Integer commuteConfiguredMin) { this.commuteConfiguredMin = commuteConfiguredMin; }
    public Instant getTriggeredAt() { return triggeredAt; }
    public void setTriggeredAt(Instant triggeredAt) { this.triggeredAt = triggeredAt; }
    public Instant getDismissedAt() { return dismissedAt; }
    public void setDismissedAt(Instant dismissedAt) { this.dismissedAt = dismissedAt; }
    public Instant getAckedAt() { return ackedAt; }
    public void setAckedAt(Instant ackedAt) { this.ackedAt = ackedAt; }
    public Instant getLeftHomeAt() { return leftHomeAt; }
    public void setLeftHomeAt(Instant leftHomeAt) { this.leftHomeAt = leftHomeAt; }
    public String getLeftHomeSource() { return leftHomeSource; }
    public void setLeftHomeSource(String leftHomeSource) { this.leftHomeSource = leftHomeSource; }
    public Instant getArrivedAt() { return arrivedAt; }
    public void setArrivedAt(Instant arrivedAt) { this.arrivedAt = arrivedAt; }
    public String getArrivedSource() { return arrivedSource; }
    public void setArrivedSource(String arrivedSource) { this.arrivedSource = arrivedSource; }
    public int getSnoozeCount() { return snoozeCount; }
    public void setSnoozeCount(int snoozeCount) { this.snoozeCount = snoozeCount; }
    public String getOutcome() { return outcome; }
    public void setOutcome(String outcome) { this.outcome = outcome; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
