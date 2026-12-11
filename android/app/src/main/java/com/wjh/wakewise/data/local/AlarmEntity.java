package com.wjh.wakewise.data.local;

import androidx.annotation.NonNull;
import androidx.room.Entity;
import androidx.room.PrimaryKey;

/**
 * 闹钟主表（自 backend JPA Alarm 剥离，单机版去 userId）。
 * core.model.Alarm 的 Room 载体：core 层管算法、本层管持久化，互转见 Converters 侧辅助。
 */
@Entity(tableName = "alarms")
public class AlarmEntity {

    @PrimaryKey
    @NonNull
    public String id;

    public String name;

    /** WAKE_AT / ARRIVE_BY */
    public String targetType;

    /** HH:mm 字符串（LocalTime.toString()，core 转换时解析）。 */
    public String baselineTime;

    public String targetLocalTime;

    /** "MO,TU,WE" CSV（Recurrence.parse 的输入）。 */
    public String recurrence;

    /** 工作日语义开关（null = 字面周几）：true 时排程感知法定节假日（假期跳过、调休补班照响）。 */
    public Boolean holidayAware;

    public String destinationLabel;

    /** 地理编码坐标缓存（字符串小数，null 表示未编码）。 */
    public String destLng;
    public String destLat;

    /** WALK/BIKE/TRANSIT/DRIVE/MIXED/NONE */
    public String travelMode;

    /** 目的地 WiFi SSID（到达检测用；每个闹钟自己的目的地，null=不检测到达）。 */
    public String destWifiSsid;

    public boolean enabled;

    /** 下次触发时刻（epochMillis，null 表示未排程）。 */
    public Long nextTriggerAt;

    public long createdAt;

    public long updatedAt;
}
