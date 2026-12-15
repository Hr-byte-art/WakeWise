package com.wjh.wakewise.data.local;

import com.wjh.wakewise.core.common.Ids;
import com.wjh.wakewise.core.decision.WakePlan;
import com.wjh.wakewise.core.history.WakeHistory;
import com.wjh.wakewise.core.model.Alarm;
import com.wjh.wakewise.core.model.AlarmRule;
import com.wjh.wakewise.core.weather.WeatherRisk;

import java.time.Instant;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * core 纯逻辑模型 ↔ Room 实体的互转（映射层，无业务逻辑）。
 * 约定：LocalTime 存 "HH:mm" 文本；坐标存字符串小数；枚举存 name()。
 */
public final class CoreMappers {

    private static final DateTimeFormatter HHMM = DateTimeFormatter.ofPattern("HH:mm");

    private CoreMappers() {
    }

    // ------------------------------------------------------------------ Alarm

    public static AlarmEntity toEntity(Alarm alarm) {
        AlarmEntity e = new AlarmEntity();
        e.id = alarm.getId() != null ? alarm.getId() : Ids.newId();
        e.name = alarm.getName();
        e.targetType = alarm.getTargetType() == null ? null : alarm.getTargetType().name();
        e.baselineTime = alarm.getBaselineTime() == null ? null : alarm.getBaselineTime().format(HHMM);
        e.targetLocalTime = alarm.getTargetLocalTime() == null ? null : alarm.getTargetLocalTime().format(HHMM);
        e.recurrence = alarm.getRecurrence();
        e.holidayAware = alarm.getHolidayAware();
        e.destinationLabel = alarm.getDestinationLabel();
        e.destLng = alarm.getDestLng() == null ? null : alarm.getDestLng().toPlainString();
        e.destLat = alarm.getDestLat() == null ? null : alarm.getDestLat().toPlainString();
        e.travelMode = alarm.getTravelMode() == null ? null : alarm.getTravelMode().name();
        e.destWifiSsid = alarm.getDestWifiSsid();
        e.enabled = alarm.isEnabled();
        e.nextTriggerAt = alarm.getNextTriggerAt() == null ? null : alarm.getNextTriggerAt().toEpochMilli();
        return e;
    }

    /** 实体列表批量转 core 模型。 */
    public static java.util.List<Alarm> toCoreList(java.util.List<AlarmEntity> entities) {
        return entities.stream().map(CoreMappers::toCore).toList();
    }

    public static Alarm toCore(AlarmEntity e) {
        Alarm alarm = new Alarm();
        alarm.setId(e.id);
        alarm.setName(e.name);
        alarm.setTargetType(e.targetType == null ? null : Alarm.AlarmType.valueOf(e.targetType));
        alarm.setBaselineTime(e.baselineTime == null ? null : LocalTime.parse(e.baselineTime));
        alarm.setTargetLocalTime(e.targetLocalTime == null ? null : LocalTime.parse(e.targetLocalTime));
        alarm.setRecurrence(e.recurrence);
        alarm.setHolidayAware(e.holidayAware);
        alarm.setDestinationLabel(e.destinationLabel);
        alarm.setDestLng(parseDecimal(e.destLng));
        alarm.setDestLat(parseDecimal(e.destLat));
        alarm.setTravelMode(e.travelMode == null ? null : Alarm.TravelMode.valueOf(e.travelMode));
        alarm.setDestWifiSsid(e.destWifiSsid);
        alarm.setEnabled(e.enabled);
        alarm.setNextTriggerAt(e.nextTriggerAt == null ? null : Instant.ofEpochMilli(e.nextTriggerAt));
        return alarm;
    }

    // ------------------------------------------------------------------ AlarmRule

    public static AlarmRuleEntity toEntity(AlarmRule rule, String alarmId) {
        AlarmRuleEntity e = new AlarmRuleEntity();
        e.id = rule.getId() != null ? rule.getId() : Ids.newId();
        e.alarmId = alarmId;
        e.prepDurationMin = rule.getPrepDurationMin();
        e.commuteMinutes = rule.getCommuteMinutes();
        e.maxAdvanceMin = rule.getMaxAdvanceMin();
        e.maxDelayMin = rule.getMaxDelayMin();
        e.allowAutoDelay = rule.isAllowAutoDelay();
        e.automationLevel = rule.getAutomationLevel();
        e.snoozeIntervalMin = rule.getSnoozeIntervalMin();
        e.maxSnoozeCount = rule.getMaxSnoozeCount();
        return e;
    }

    public static AlarmRule toCore(AlarmRuleEntity e) {
        AlarmRule rule = new AlarmRule();
        rule.setId(e.id);
        rule.setAlarmId(e.alarmId);
        rule.setPrepDurationMin(e.prepDurationMin);
        rule.setCommuteMinutes(e.commuteMinutes);
        rule.setMaxAdvanceMin(e.maxAdvanceMin);
        rule.setMaxDelayMin(e.maxDelayMin);
        rule.setAllowAutoDelay(e.allowAutoDelay);
        rule.setAutomationLevel(e.automationLevel);
        rule.setSnoozeIntervalMin(e.snoozeIntervalMin);
        rule.setMaxSnoozeCount(e.maxSnoozeCount);
        return rule;
    }

    // ------------------------------------------------------------------ WakeHistory

    public static WakeHistoryEntity toEntity(WakeHistory history) {
        WakeHistoryEntity e = new WakeHistoryEntity();
        e.id = history.getId() != null ? history.getId() : Ids.newId();
        e.alarmId = history.getAlarmId();
        e.planId = history.getPlanId();
        e.scheduledAt = history.getScheduledAt() == null ? 0L : history.getScheduledAt().toEpochMilli();
        e.prepConfiguredMin = history.getPrepConfiguredMin();
        e.commuteConfiguredMin = history.getCommuteConfiguredMin();
        e.triggeredAt = history.getTriggeredAt() == null ? null : history.getTriggeredAt().toEpochMilli();
        e.dismissedAt = history.getDismissedAt() == null ? null : history.getDismissedAt().toEpochMilli();
        e.ackedAt = history.getAckedAt() == null ? null : history.getAckedAt().toEpochMilli();
        e.leftHomeAt = history.getLeftHomeAt() == null ? null : history.getLeftHomeAt().toEpochMilli();
        e.arrivedAt = history.getArrivedAt() == null ? null : history.getArrivedAt().toEpochMilli();
        e.leftHomeSource = history.getLeftHomeSource();
        e.arrivedSource = history.getArrivedSource();
        e.snoozeCount = history.getSnoozeCount();
        e.outcome = history.getOutcome();
        return e;
    }

    public static WakeHistory toCore(WakeHistoryEntity e) {
        WakeHistory history = new WakeHistory();
        history.setId(e.id);
        history.setAlarmId(e.alarmId);
        history.setPlanId(e.planId);
        history.setScheduledAt(e.scheduledAt == 0L ? null : Instant.ofEpochMilli(e.scheduledAt));
        history.setPrepConfiguredMin(e.prepConfiguredMin);
        history.setCommuteConfiguredMin(e.commuteConfiguredMin);
        history.setTriggeredAt(e.triggeredAt == null ? null : Instant.ofEpochMilli(e.triggeredAt));
        history.setDismissedAt(e.dismissedAt == null ? null : Instant.ofEpochMilli(e.dismissedAt));
        history.setAckedAt(e.ackedAt == null ? null : Instant.ofEpochMilli(e.ackedAt));
        history.setLeftHomeAt(e.leftHomeAt == null ? null : Instant.ofEpochMilli(e.leftHomeAt));
        history.setArrivedAt(e.arrivedAt == null ? null : Instant.ofEpochMilli(e.arrivedAt));
        history.setLeftHomeSource(e.leftHomeSource);
        history.setArrivedSource(e.arrivedSource);
        history.setSnoozeCount(e.snoozeCount);
        history.setOutcome(e.outcome);
        return history;
    }

    // ------------------------------------------------------------------ WakePlan → DecisionHistory

    public static DecisionHistoryEntity toDecisionHistory(WakePlan plan, String triggerType, long nowMillis) {
        DecisionHistoryEntity e = new DecisionHistoryEntity();
        e.id = Ids.newId();
        e.planId = plan.planId() != null ? plan.planId() : Ids.newId();
        e.alarmId = plan.alarmId();
        e.baselineAt = plan.baselineWakeAt().toEpochMilli();
        e.recommendedAt = plan.recommendedWakeAt().toEpochMilli();
        e.targetAt = plan.targetArrivalAt().toEpochMilli();
        e.status = DecisionHistoryEntity.PlanStatus.PROPOSED.name();
        e.deltaMinutes = plan.deltaMinutes();
        e.lateProbabilityBefore = plan.lateProbabilityBefore();
        e.lateProbabilityAfter = plan.lateProbabilityAfter();
        e.riskScore = plan.riskScore();
        e.confidence = plan.confidence();
        e.factorContributionJson = factorsJson(plan);
        e.reasonCode = plan.reasonCode();
        e.explanation = plan.explanation();
        e.modelVersion = plan.modelVersion();
        e.triggerType = triggerType;
        e.createdAt = nowMillis;
        e.updatedAt = nowMillis;
        return e;
    }

    // ------------------------------------------------------------------ WeatherSnapshot ↔ WeatherRisk

    public static WeatherSnapshotEntity toWeatherSnapshot(String city, long forecastTimeMillis,
                                                          WeatherRisk risk, long nowMillis, long ttlMillis) {
        WeatherSnapshotEntity e = new WeatherSnapshotEntity();
        e.id = Ids.newId();
        e.city = city;
        e.forecastTime = forecastTimeMillis;
        e.observedAt = nowMillis;
        e.temperatureC = risk.temperatureC();
        e.precipProbability = risk.precipProbability();
        e.precipMm = risk.precipMm();
        e.weatherCode = risk.weatherCode();
        e.apparentTemperatureC = risk.apparentTemperatureC();
        e.windSpeedKmh = risk.windSpeedKmh();
        e.windGustKmh = risk.windGustKmh();
        e.uvIndex = risk.uvIndex();
        e.humidity = risk.humidity();
        e.dayMaxApparentC = risk.dayMaxApparentC();
        e.dayMinApparentC = risk.dayMinApparentC();
        e.eveningApparentC = risk.eveningApparentC();
        e.alertLevel = risk.alertLevel();
        e.qualityScore = risk.qualityScore();
        e.expiresAt = nowMillis + ttlMillis;
        e.createdAt = nowMillis;
        return e;
    }

    public static WeatherRisk toWeatherRisk(WeatherSnapshotEntity e) {
        if (e == null) {
            return WeatherRisk.unavailable();
        }
        return new WeatherRisk(true, e.precipProbability >= 0.60 || e.precipMm >= 5.0 ? WeatherRisk.LEVEL_HEAVY
                : e.precipProbability >= 0.30 || e.precipMm >= 1.5 ? WeatherRisk.LEVEL_MODERATE
                : e.precipProbability >= 0.05 || e.precipMm >= 0.2 ? WeatherRisk.LEVEL_LIGHT
                : WeatherRisk.LEVEL_NONE,
                e.precipProbability, e.precipMm, e.temperatureC, e.weatherCode, e.alertLevel, e.qualityScore,
                // 老缓存无体感字段时回落气温；风力缺省 0（不产生风力建议）
                e.apparentTemperatureC > -100 ? e.apparentTemperatureC : e.temperatureC,
                e.windSpeedKmh, e.windGustKmh, e.uvIndex, e.humidity,
                e.dayMaxApparentC, e.dayMinApparentC, e.eveningApparentC);
    }

    // ------------------------------------------------------------------ 内部

    /** WakePlan.topFactors 的最小 JSON 数组（与后端 factorContributionJson 用途一致）。 */
    public static String factorsJson(WakePlan plan) {
        if (plan.topFactors() == null || plan.topFactors().isEmpty()) {
            return "[]";
        }
        StringBuilder sb = new StringBuilder("[");
        for (WakePlan.Factor f : plan.topFactors()) {
            if (sb.length() > 1) {
                sb.append(',');
            }
            sb.append(String.format(Locale.ROOT,
                    "{\"code\":\"%s\",\"impactMinutes\":%d,\"label\":\"%s\"}",
                    jsonEscape(f.code()), f.impactMinutes(), jsonEscape(f.label())));
        }
        return sb.append(']').toString();
    }

    private static String jsonEscape(String value) {
        return value == null ? "" : value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static java.math.BigDecimal parseDecimal(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return new java.math.BigDecimal(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
