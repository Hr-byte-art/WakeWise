package com.wjh.wakewise.data.local;

import androidx.annotation.NonNull;
import androidx.room.Entity;
import androidx.room.Index;
import androidx.room.PrimaryKey;

/**
 * 设备事件流水（自 backend JPA DeviceEvent 剥离，单机版去 userId）：
 * event_id 全局唯一，用于事件幂等去重——重放/重试在入口按存在性跳过
 * （后端靠唯一约束回滚兜底，单机单写入者不存在并发窗口）。
 */
@Entity(tableName = "device_events",
        indices = @Index(value = "eventId", unique = true))
public class DeviceEventEntity {

    @PrimaryKey
    @NonNull
    public String id;

    @NonNull
    public String eventId;

    @NonNull
    public String planId;

    /** ALARM_FIRED / ALARM_SNOOZED / ALARM_DISMISSED / USER_LEFT_HOME */
    public String type;

    public Long occurredAt;

    public long receivedAt;

    /** MANUAL / WIFI_AUTO / UNKNOWN（v14 前旧行迁移回填 UNKNOWN）。 */
    public String source;
}
