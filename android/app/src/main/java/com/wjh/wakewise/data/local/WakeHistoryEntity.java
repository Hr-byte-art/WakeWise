package com.wjh.wakewise.data.local;

import androidx.annotation.NonNull;
import androidx.room.Entity;
import androidx.room.Index;
import androidx.room.PrimaryKey;

/**
 * 睡眠记录表（自 backend JPA WakeHistory 剥离，单机版去 userId）。
 * 事件状态迁移逻辑在 core.history.WakeHistory（纯函数），本实体只管持久化字段。
 */
@Entity(tableName = "wake_history",
        indices = @Index(value = "planId"))
public class WakeHistoryEntity {

    @PrimaryKey
    @NonNull
    public String id;

    @NonNull
    public String alarmId;

    public String planId;

    /** 计划唤醒时刻（epochMillis）。 */
    public long scheduledAt;

    /** 计划创建时的准备/通勤分钟设定快照，旧历史为空时不参与比率校准。 */
    public Integer prepConfiguredMin;

    public Integer commuteConfiguredMin;

    public Long triggeredAt;

    public Long dismissedAt;

    /** 唤醒确认时刻（ALARM_ACKED，通过起床挑战；null=未启用/未通过）。 */
    public Long ackedAt;

    public Long leftHomeAt;

    /** 到达目的地时刻（USER_ARRIVED，WiFi 判到达；null=未到达/未启用）。 */
    public Long arrivedAt;

    /** 出门/到达事件来源（MANUAL/WIFI_AUTO/UNKNOWN），与对应时间戳成对首次写入。 */
    public String leftHomeSource;

    public String arrivedSource;

    public int snoozeCount;

    /** SUCCESS / LATE / UNKNOWN */
    public String outcome = "UNKNOWN";

    public long createdAt;
}
