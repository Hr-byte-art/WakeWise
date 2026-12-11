package com.wjh.wakewise.core.model;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalTime;

/**
 * 闹钟（自 backend/domain/alarm 移植的纯 POJO，剥离 JPA；B 类阶段再映射 Room entity）。
 */
public class Alarm {

    public enum AlarmType { WAKE_AT, ARRIVE_BY }

    public enum TravelMode { WALK, BIKE, TRANSIT, DRIVE, MIXED, NONE }

    private String id;

    private String name;

    private AlarmType targetType;

    private LocalTime baselineTime;

    private LocalTime targetLocalTime;

    private String recurrence;

    /** 工作日语义开关（null = 字面周几）：true 时排程感知法定节假日（假期跳过、调休补班照响）。 */
    private Boolean holidayAware;

    private String destinationLabel;

    /** 目的地地理编码坐标缓存（destination_label 仍是文本主输入）。 */
    private BigDecimal destLng;

    private BigDecimal destLat;

    private TravelMode travelMode;

    /** 目的地 WiFi SSID（到达检测用；每个闹钟自己的目的地，null=不检测到达）。 */
    private String destWifiSsid;

    private boolean enabled = true;

    private Instant nextTriggerAt;

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public AlarmType getTargetType() { return targetType; }
    public void setTargetType(AlarmType targetType) { this.targetType = targetType; }
    public LocalTime getBaselineTime() { return baselineTime; }
    public void setBaselineTime(LocalTime baselineTime) { this.baselineTime = baselineTime; }
    public LocalTime getTargetLocalTime() { return targetLocalTime; }
    public void setTargetLocalTime(LocalTime targetLocalTime) { this.targetLocalTime = targetLocalTime; }
    public String getRecurrence() { return recurrence; }
    public void setRecurrence(String recurrence) { this.recurrence = recurrence; }

    public Boolean getHolidayAware() { return holidayAware; }
    public void setHolidayAware(Boolean holidayAware) { this.holidayAware = holidayAware; }
    public String getDestinationLabel() { return destinationLabel; }
    public void setDestinationLabel(String destinationLabel) { this.destinationLabel = destinationLabel; }
    public BigDecimal getDestLng() { return destLng; }
    public void setDestLng(BigDecimal destLng) { this.destLng = destLng; }
    public BigDecimal getDestLat() { return destLat; }
    public void setDestLat(BigDecimal destLat) { this.destLat = destLat; }
    public TravelMode getTravelMode() { return travelMode; }
    public void setTravelMode(TravelMode travelMode) { this.travelMode = travelMode; }
    public String getDestWifiSsid() { return destWifiSsid; }
    public void setDestWifiSsid(String destWifiSsid) { this.destWifiSsid = destWifiSsid; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public Instant getNextTriggerAt() { return nextTriggerAt; }
    public void setNextTriggerAt(Instant nextTriggerAt) { this.nextTriggerAt = nextTriggerAt; }
}
