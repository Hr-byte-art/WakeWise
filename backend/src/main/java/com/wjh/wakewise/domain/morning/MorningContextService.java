package com.wjh.wakewise.domain.morning;

import com.wjh.wakewise.domain.alarm.Alarm;
import com.wjh.wakewise.domain.alarm.AlarmRepository;
import com.wjh.wakewise.domain.alarm.AlarmRule;
import com.wjh.wakewise.domain.alarm.AlarmRuleRepository;
import com.wjh.wakewise.domain.alarm.Recurrence;
import com.wjh.wakewise.domain.behavior.BehaviorLearningService;
import com.wjh.wakewise.domain.behavior.WakeLatencyEstimator;
import com.wjh.wakewise.domain.decision.DecisionEngine;
import com.wjh.wakewise.domain.decision.DecisionHistory;
import com.wjh.wakewise.domain.decision.DecisionService;
import com.wjh.wakewise.domain.user.CredentialService;
import com.wjh.wakewise.domain.user.UserAccount;
import com.wjh.wakewise.domain.travel.AmapResponseParser;
import com.wjh.wakewise.domain.travel.TravelEtaService;
import com.wjh.wakewise.domain.travel.TravelTime;
import com.wjh.wakewise.domain.user.UserService;
import com.wjh.wakewise.domain.weather.LiveWeatherService;
import com.wjh.wakewise.domain.weather.WeatherRisk;
import com.wjh.wakewise.domain.weather.WeatherService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;

/** 晨间简报：下一次唤醒、建议出门时间、天气与首个事件。 */
@Service
public class MorningContextService {

    private final AlarmRepository alarmRepository;
    private final AlarmRuleRepository ruleRepository;
    private final UserService userService;
    private final WeatherService weatherService;
    private final LiveWeatherService liveWeatherService;
    private final DecisionEngine engine;
    private final DecisionService decisionService;
    private final BehaviorLearningService behaviorLearningService;
    private final TravelEtaService travelEtaService;
    private final CredentialService credentialService;

    public MorningContextService(AlarmRepository alarmRepository,
                                 AlarmRuleRepository ruleRepository,
                                 UserService userService,
                                 WeatherService weatherService,
                                 LiveWeatherService liveWeatherService,
                                 DecisionEngine engine,
                                 DecisionService decisionService,
                                 BehaviorLearningService behaviorLearningService,
                                 TravelEtaService travelEtaService,
                                 CredentialService credentialService) {
        this.alarmRepository = alarmRepository;
        this.ruleRepository = ruleRepository;
        this.userService = userService;
        this.weatherService = weatherService;
        this.liveWeatherService = liveWeatherService;
        this.engine = engine;
        this.decisionService = decisionService;
        this.behaviorLearningService = behaviorLearningService;
        this.travelEtaService = travelEtaService;
        this.credentialService = credentialService;
    }

    public record WakePlanView(String wakeAt, String leaveBy, String arriveBy,
                               String planId, Integer deltaMinutes, String explanation,
                               Boolean requiresConfirmation) {
    }

    public record WeatherView(String summary, String level, String alert, List<String> suggestions) {
    }

    public record TrafficView(String mode, int etaP50Minutes, int etaP90Minutes,
                              String etaSource, String status) {
    }

    public record EventView(String title, String startAt, String locationLabel) {
    }

    /** 校准信息：null 表示尚未校准（样本不足或无记录）；prep 字段为准备时长比率校准（可空）。 */
    public record CalibrationView(Integer sampleCount, Double estimateMinutes, String algorithmVersion,
                                  Integer prepSampleCount, Double prepRatioP50) {
    }

    /** 高德实况天气（纯展示增强）：null 表示不可用；summary 不含 reportTime（缓存命中路径该字段为 null）。 */
    public record LiveWeatherView(String summary, String reportTime) {
    }

    public record MorningContextView(String date, WakePlanView wakePlan, WeatherView weather,
                                     LiveWeatherView liveWeather, TrafficView traffic, EventView firstEvent,
                                     String updatedAt, CalibrationView calibration) {
    }

    /**
     * 实况摘要组装（静态纯函数，便于单测）：形如 "现在 5°C · 小雨 · 湿度 87%"。
     * 实况不可用（null）返回 null，由调用方兜底，绝不抛出。
     */
    public static String formatLive(AmapResponseParser.LiveWeather live) {
        if (live == null) {
            return null;
        }
        return "现在 " + live.temperatureC() + "°C · " + live.weather() + " · 湿度 " + live.humidity() + "%";
    }

    @Transactional(readOnly = true)
    public MorningContextView forUser(String userId, LocalDate requestedDate) {
        UserAccount user = userService.requireUser(userId);
        ZoneId zone = ZoneId.of(user.getTimezone());
        DecisionEngine.BehavioralPriors priors = behaviorLearningService.priorsFor(userId);
        // 高德生效凭据（BYOK 解析链）在整个闹钟循环内不变，循环前解析一次
        CredentialService.AmapAccess amapAccess = credentialService.amapFor(userId);
        LocalDate target = requestedDate != null
                ? requestedDate
                : LocalDate.ofInstant(Instant.now().plus(1, java.time.temporal.ChronoUnit.DAYS), zone);

        Instant bestWake = null;
        Instant bestLeave = null;
        Instant bestArrive = null;
        String bestPlanId = null;
        Integer bestDelta = null;
        String bestExplanation = null;
        Boolean bestRequiresConfirmation = null;
        String eventTitle = null;
        String eventLocation = null;
        Instant eventStart = null;
        String travelMode = null;
        int etaP50 = 0;
        int etaP90 = 0;
        String etaSource = null;

        for (Alarm alarm : alarmRepository.findByUserIdAndEnabledTrue(userId)) {
            Set<DayOfWeek> days = Recurrence.parse(alarm.getRecurrence());
            if (!days.contains(target.getDayOfWeek())) {
                continue;
            }
            AlarmRule rule = ruleRepository.findByAlarmId(alarm.getId()).orElse(null);
            if (rule == null) {
                continue;
            }
            if (alarm.getTargetType() == Alarm.AlarmType.ARRIVE_BY) {
                Instant targetAt = target.atTime(alarm.getTargetLocalTime()).atZone(zone).toInstant();
                DecisionHistory plan = decisionService.latestPlanFor(alarm.getId(), targetAt);
                TravelTime travel = travelEtaService.estimate(user, alarm, amapAccess);
                Instant wake = plan != null ? plan.getRecommendedAt()
                        : engine.baselineWakeAt(rule, targetAt, priors,
                                travel.available() ? travel.durationMinutes() : null);
                if (bestWake == null || wake.isBefore(bestWake)) {
                    bestWake = wake;
                    bestLeave = engine.leaveBy(rule, wake, priors);
                    bestArrive = targetAt;
                    bestPlanId = plan == null ? null : plan.getPlanId();
                    bestDelta = plan == null ? null : plan.getDeltaMinutes();
                    bestExplanation = plan == null ? null : plan.getExplanation();
                    bestRequiresConfirmation = plan != null && plan.getStatus() == DecisionHistory.PlanStatus.PROPOSED;
                    eventTitle = alarm.getName();
                    eventLocation = alarm.getDestinationLabel();
                    eventStart = targetAt;
                    travelMode = alarm.getTravelMode() == null ? null : alarm.getTravelMode().name();
                    // 真实 ETA 生效时用路径规划分钟，否则手填；P90 按方式尾部系数
                    Alarm.TravelMode mode = alarm.getTravelMode() == null ? Alarm.TravelMode.NONE : alarm.getTravelMode();
                    etaP50 = travel.available() ? travel.durationMinutes() : rule.getCommuteMinutes();
                    etaP90 = etaP50 == 0 ? 0
                            : Math.max(etaP50 + 5, (int) Math.round(etaP50 * DecisionEngine.TRAVEL_P90_FACTOR.get(mode)));
                    etaSource = travel.available() ? "AMAP" : null;
                }
            } else {
                Instant wake = target.atTime(alarm.getBaselineTime()).atZone(zone).toInstant();
                if (bestWake == null || wake.isBefore(bestWake)) {
                    bestWake = wake;
                    bestLeave = null;
                    bestArrive = null;
                    bestPlanId = null;
                    bestDelta = null;
                    bestExplanation = null;
                    bestRequiresConfirmation = null;
                    eventTitle = alarm.getName();
                    eventLocation = null;
                    eventStart = wake;
                    travelMode = null;
                    etaP50 = 0;
                    etaP90 = 0;
                }
            }
        }

        WeatherRisk weather = weatherService.getMorningRisk(user, target, zone);
        // 实况天气（纯展示增强）：复用循环前解析的 amapAccess；getLive 内部任何失败都返回 empty，
        // 此处 empty → liveWeather 为 null，绝不抛出、不影响简报其余字段与决策链路
        LiveWeatherView liveWeatherView = liveWeatherService.getLive(user, amapAccess)
                .map(live -> new LiveWeatherView(formatLive(live), live.reportTime()))
                .orElse(null);
        String levelSummary = switch (weather.level()) {
            case WeatherRisk.LEVEL_HEAVY -> "大雨";
            case WeatherRisk.LEVEL_MODERATE -> "中雨";
            case WeatherRisk.LEVEL_LIGHT -> "小雨";
            default -> "无降水";
        };
        String summary = weather.available()
                ? levelSummary + "，" + String.format("%.0f°C", weather.temperatureC())
                : "暂无天气数据";
        List<String> suggestions = weather.heavy() || weather.moderate() || weather.light()
                ? List.of("携带雨具")
                : List.of();

        return new MorningContextView(
                target.toString(),
                bestWake == null ? null : new WakePlanView(
                        bestWake.toString(),
                        bestLeave == null ? null : bestLeave.toString(),
                        bestArrive == null ? null : bestArrive.toString(),
                        bestPlanId, bestDelta, bestExplanation, bestRequiresConfirmation),
                new WeatherView(summary, weather.level(), weather.alertLevel(), suggestions),
                liveWeatherView,
                new TrafficView(travelMode, etaP50, etaP90, etaSource,
                        etaP50 == 0 ? null : (weather.heavy() || weather.moderate() ? "SLOWER_THAN_USUAL" : "NORMAL")),
                eventTitle == null ? null : new EventView(eventTitle,
                        eventStart == null ? null : eventStart.toString(), eventLocation),
                Instant.now().toString(),
                priors.sampleCount() > 0 || priors.prepSampleCount() > 0
                        ? new CalibrationView(
                                priors.sampleCount() > 0 ? priors.sampleCount() : null,
                                priors.sampleCount() > 0 ? priors.wakeLatencyP50Min() : null,
                                priors.sampleCount() > 0 ? WakeLatencyEstimator.ALGORITHM_VERSION : null,
                                priors.prepSampleCount() > 0 ? priors.prepSampleCount() : null,
                                priors.prepSampleCount() > 0 ? priors.prepRatioP50() : null)
                        : null);
    }
}
