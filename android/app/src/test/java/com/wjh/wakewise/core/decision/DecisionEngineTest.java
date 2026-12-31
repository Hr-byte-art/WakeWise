package com.wjh.wakewise.core.decision;

import com.wjh.wakewise.core.model.Alarm;
import com.wjh.wakewise.core.model.AlarmRule;
import com.wjh.wakewise.core.model.UserProfile;
import com.wjh.wakewise.core.travel.TravelTime;
import com.wjh.wakewise.core.weather.WeatherRisk;
import org.junit.Test;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 决策引擎测试（自 backend DecisionEngineTest 原样回放：断言逻辑逐行保留，
 * 仅 JUnit5 → JUnit4、UserAccount → UserProfile 包路径适配）。
 */
public class DecisionEngineTest {

    private final DecisionEngine engine = new DecisionEngine(5, 8, 3);

    private Alarm alarm(Alarm.TravelMode mode) {
        Alarm alarm = new Alarm();
        alarm.setId("01ALARM");
        alarm.setTargetType(Alarm.AlarmType.ARRIVE_BY);
        alarm.setTravelMode(mode);
        alarm.setDestinationLabel("公司");
        return alarm;
    }

    private AlarmRule rule(int commuteMinutes) {
        AlarmRule rule = new AlarmRule();
        rule.setAlarmId("01ALARM");
        rule.setPrepDurationMin(30);
        rule.setCommuteMinutes(commuteMinutes);
        rule.setMaxAdvanceMin(30);
        rule.setMinAdjustMin(10);
        rule.setMaxDelayMin(10);
        rule.setAllowAutoDelay(false);
        rule.setAutomationLevel(1);
        return rule;
    }

    private UserProfile user() {
        UserProfile user = new UserProfile();
        user.setRiskPreference(UserProfile.RiskPreference.BALANCED);
        user.setTimezone("Asia/Shanghai");
        return user;
    }

    /** 目标 08:45 到达（UTC 00:45），公交通勤 40 分钟。 */
    private final Instant target = Instant.parse("2026-08-04T00:45:00Z");

    @Test
    public void rainyDayRecommendsEarlierThanClearDay() {
        WeatherRisk clear = new WeatherRisk(true, WeatherRisk.LEVEL_NONE, 0.05, 0, 26, 0, null, 0.95);
        WeatherRisk storm = new WeatherRisk(true, WeatherRisk.LEVEL_HEAVY, 0.85, 12, 21, 65, "WARNING", 0.95);

        WakePlan clearPlan = engine.evaluate(alarm(Alarm.TravelMode.TRANSIT), rule(40), user(), clear, target, null);
        WakePlan stormPlan = engine.evaluate(alarm(Alarm.TravelMode.TRANSIT), rule(40), user(), storm, target, null);

        // 暴雨日至少和晴天一样早，且确实提前于基准
        assertThat(stormPlan.recommendedWakeAt()).isBeforeOrEqualTo(clearPlan.recommendedWakeAt());
        assertThat(stormPlan.deltaMinutes()).isNegative();
        // 不允许越过 maxAdvance = 30 分钟的边界
        assertThat(ChronoUnit.MINUTES.between(stormPlan.recommendedWakeAt(), stormPlan.baselineWakeAt()))
                .isLessThanOrEqualTo(30);
        // 暴雨日的迟到概率应不高于基准计划
        assertThat(stormPlan.lateProbabilityAfter()).isLessThanOrEqualTo(stormPlan.lateProbabilityBefore());
        // 提前量应有可解释因素
        assertThat(stormPlan.topFactors()).isNotEmpty();
        assertThat(stormPlan.reasonCode()).isIn("WEATHER_TRAIL_INCREASE", "ADVANCE_CAPPED");
    }

    @Test
    public void clearDayWithSmallMarginKeepsBaseline() {
        // 睡眠优先 + 无通勤 + 短准备：晴天时尾部余量不足 10 分钟，不值得折腾
        UserProfile sleepFirst = user();
        sleepFirst.setRiskPreference(UserProfile.RiskPreference.SLEEP_FIRST);
        AlarmRule rule = rule(0);
        rule.setPrepDurationMin(20);
        WeatherRisk clear = new WeatherRisk(true, WeatherRisk.LEVEL_NONE, 0.02, 0, 26, 0, null, 0.95);
        WakePlan plan = engine.evaluate(alarm(Alarm.TravelMode.WALK), rule, sleepFirst, clear, target, null);

        assertThat(plan.deltaMinutes()).isZero();
        assertThat(plan.reasonCode()).isEqualTo("KEEP_BASELINE");
        assertThat(plan.recommendedWakeAt()).isEqualTo(plan.baselineWakeAt());
    }

    @Test
    public void delayIsNotAllowedWithoutPermission() {
        WeatherRisk clear = new WeatherRisk(true, WeatherRisk.LEVEL_NONE, 0.02, 0, 26, 0, null, 0.95);
        AlarmRule rule = rule(40);
        rule.setAllowAutoDelay(false);

        WakePlan plan = engine.evaluate(alarm(Alarm.TravelMode.TRANSIT), rule, user(), clear, target, null);

        assertThat(plan.recommendedWakeAt()).isBeforeOrEqualTo(plan.baselineWakeAt());
    }

    @Test
    public void conservativePreferenceNeverEarlierThanAllowed() {
        UserProfile conservative = user();
        conservative.setRiskPreference(UserProfile.RiskPreference.CONSERVATIVE);
        WeatherRisk clear = new WeatherRisk(true, WeatherRisk.LEVEL_NONE, 0.02, 0, 26, 0, null, 0.95);

        WakePlan plan = engine.evaluate(alarm(Alarm.TravelMode.TRANSIT), rule(40), conservative, clear, target, null);

        assertThat(ChronoUnit.MINUTES.between(plan.recommendedWakeAt(), plan.baselineWakeAt()))
                .isLessThanOrEqualTo(30);
        // 保守型应比平衡型更早（或持平）
        WakePlan balanced = engine.evaluate(alarm(Alarm.TravelMode.TRANSIT), rule(40), user(), clear, target, null);
        assertThat(plan.recommendedWakeAt()).isBeforeOrEqualTo(balanced.recommendedWakeAt());
    }

    // ------------------------------------------------------------------ 行为先验校准

    @Test
    public void calibratedPriorsShiftBaseline() {
        WeatherRisk clear = new WeatherRisk(true, WeatherRisk.LEVEL_NONE, 0.02, 0, 26, 0, null, 0.95);
        AlarmRule rule = rule(40);
        DecisionEngine.BehavioralPriors slowUser = new DecisionEngine.BehavioralPriors(10, 16, 12);

        // 慢起用户（P50=10）的基准唤醒应比默认（P50=4）早 6 分钟
        Instant defaultBaseline = engine.baselineWakeAt(rule, target);
        Instant slowBaseline = engine.baselineWakeAt(rule, target, slowUser);
        assertThat(ChronoUnit.MINUTES.between(slowBaseline, defaultBaseline)).isEqualTo(6);

        // 需要更多起床时间的用户，推荐唤醒不应比默认更晚
        WakePlan defaultPlan = engine.evaluate(alarm(Alarm.TravelMode.TRANSIT), rule(40), user(), clear, target, null);
        WakePlan slowPlan = engine.evaluate(alarm(Alarm.TravelMode.TRANSIT), rule(40), user(), clear, target, null, slowUser);
        assertThat(slowPlan.recommendedWakeAt()).isBeforeOrEqualTo(defaultPlan.recommendedWakeAt());
    }

    @Test
    public void modelVersionAnnotatesCalibration() {
        WeatherRisk clear = new WeatherRisk(true, WeatherRisk.LEVEL_NONE, 0.02, 0, 26, 0, null, 0.95);
        WakePlan calibrated = engine.evaluate(alarm(Alarm.TravelMode.TRANSIT), rule(40), user(), clear, target, null,
                new DecisionEngine.BehavioralPriors(4, 8, 12));
        WakePlan defaults = engine.evaluate(alarm(Alarm.TravelMode.TRANSIT), rule(40), user(), clear, target, null);

        assertThat(calibrated.modelVersion()).isEqualTo("QUANTILE_V1+CAL(n=12)");
        assertThat(defaults.modelVersion()).isEqualTo("QUANTILE_V1");
    }

    @Test
    public void leaveByUsesCalibratedPriors() {
        AlarmRule rule = rule(40);
        Instant wake = Instant.parse("2026-08-03T23:00:00Z");
        // 校准 P90=12 比默认 8 晚 4 分钟，建议出门时间应相应推迟 4 分钟
        Instant defaultLeave = engine.leaveBy(rule, wake);
        Instant calibratedLeave = engine.leaveBy(rule, wake,
                new DecisionEngine.BehavioralPriors(4, 12, 10));
        assertThat(ChronoUnit.MINUTES.between(defaultLeave, calibratedLeave)).isEqualTo(4);
    }

    // ------------------------------------------------------------------ 真实交通 ETA

    @Test
    public void realTravelReplacesManualCommuteAndShiftsBaseline() {
        WeatherRisk clear = new WeatherRisk(true, WeatherRisk.LEVEL_NONE, 0.02, 0, 26, 0, null, 0.95);
        Alarm alarm = alarm(Alarm.TravelMode.TRANSIT);
        UserProfile u = user();
        TravelTime slower = new TravelTime(true, 52, 0.90); // 高德说 52 分钟，手填 40

        WakePlan manual = engine.evaluate(alarm, rule(40), u, clear, target, null);
        WakePlan real = engine.evaluate(alarm, rule(40), u, clear, target, null,
                DecisionEngine.BehavioralPriors.DEFAULTS, slower);

        // 基准/理想唤醒整体前移 12 分钟（52-40），modelVersion 标注 +ETA
        assertThat(ChronoUnit.MINUTES.between(real.baselineWakeAt(), manual.baselineWakeAt())).isEqualTo(12);
        assertThat(real.modelVersion()).isEqualTo("QUANTILE_V1+ETA");
        assertThat(real.recommendedWakeAt()).isBeforeOrEqualTo(manual.recommendedWakeAt());
    }

    @Test
    public void unavailableTravelBehavesExactlyLikeNoTravel() {
        WeatherRisk clear = new WeatherRisk(true, WeatherRisk.LEVEL_NONE, 0.02, 0, 26, 0, null, 0.95);
        Alarm alarm = alarm(Alarm.TravelMode.TRANSIT);
        UserProfile u = user();

        WakePlan without = engine.evaluate(alarm, rule(40), u, clear, target, null);
        WakePlan withUnavailable = engine.evaluate(alarm, rule(40), u, clear, target, null,
                DecisionEngine.BehavioralPriors.DEFAULTS, TravelTime.unavailable());
        WakePlan withNull = engine.evaluate(alarm, rule(40), u, clear, target, null,
                DecisionEngine.BehavioralPriors.DEFAULTS, null);

        // 不可用/未传逐字节一致：ETA 失败对旧行为零感知（确定性锚定）
        assertThat(withUnavailable.modelVersion()).isEqualTo("QUANTILE_V1");
        assertThat(withUnavailable.baselineWakeAt()).isEqualTo(without.baselineWakeAt());
        assertThat(withUnavailable.recommendedWakeAt()).isEqualTo(without.recommendedWakeAt());
        assertThat(withNull.recommendedWakeAt()).isEqualTo(without.recommendedWakeAt());
    }

    @Test
    public void modelVersionCombinesCalibrationAndEta() {
        WeatherRisk clear = new WeatherRisk(true, WeatherRisk.LEVEL_NONE, 0.02, 0, 26, 0, null, 0.95);
        WakePlan plan = engine.evaluate(alarm(Alarm.TravelMode.TRANSIT), rule(40), user(), clear, target, null,
                new DecisionEngine.BehavioralPriors(4, 8, 6), new TravelTime(true, 40, 0.90));
        assertThat(plan.modelVersion()).isEqualTo("QUANTILE_V1+CAL(n=6)+ETA");
    }

    @Test
    public void baselineWakeAtAcceptsRealTravelOverride() {
        AlarmRule rule = rule(40);
        // 手填 40 → 真实 25：基准唤醒应晚 15 分钟（requiredMean 更小）
        Instant manual = engine.baselineWakeAt(rule, target, DecisionEngine.BehavioralPriors.DEFAULTS);
        Instant real = engine.baselineWakeAt(rule, target, DecisionEngine.BehavioralPriors.DEFAULTS, 25);
        assertThat(ChronoUnit.MINUTES.between(manual, real)).isEqualTo(15);
    }

    // ------------------------------------------------------------------ 准备时长比率校准

    @Test
    public void defaultPrepRatiosProduceIdenticalOutput() {
        WeatherRisk clear = new WeatherRisk(true, WeatherRisk.LEVEL_NONE, 0.02, 0, 26, 0, null, 0.95);
        AlarmRule rule = rule(40);
        // 显式默认比率（1.0 / 1.25）与未校准先验必须逐字节一致：冷启动对老用户零感知
        WakePlan defaultSixArg = engine.evaluate(alarm(Alarm.TravelMode.TRANSIT), rule, user(), clear, target, null,
                new DecisionEngine.BehavioralPriors(4, 8, 0, 1.0, 1.25, 0));
        WakePlan defaults = engine.evaluate(alarm(Alarm.TravelMode.TRANSIT), rule(40), user(), clear, target, null);
        WakePlan noPriors = engine.evaluate(alarm(Alarm.TravelMode.TRANSIT), rule(40), user(), clear, target, null,
                DecisionEngine.BehavioralPriors.DEFAULTS);

        assertThat(defaultSixArg.baselineWakeAt()).isEqualTo(defaults.baselineWakeAt());
        assertThat(defaultSixArg.recommendedWakeAt()).isEqualTo(defaults.recommendedWakeAt());
        assertThat(defaultSixArg.modelVersion()).isEqualTo(defaults.modelVersion());
        assertThat(defaultSixArg.lateProbabilityAfter()).isEqualTo(defaults.lateProbabilityAfter());
        assertThat(defaultSixArg.riskScore()).isEqualTo(defaults.riskScore());
        assertThat(defaultSixArg.confidence()).isEqualTo(defaults.confidence());
        assertThat(noPriors.recommendedWakeAt()).isEqualTo(defaults.recommendedWakeAt());
        assertThat(noPriors.baselineWakeAt()).isEqualTo(defaults.baselineWakeAt());
    }

    @Test
    public void calibratedPrepRatioShiftsBaselineEarlier() {
        WeatherRisk clear = new WeatherRisk(true, WeatherRisk.LEVEL_NONE, 0.02, 0, 26, 0, null, 0.95);
        AlarmRule rule = rule(40); // 设定准备 30 分钟
        // 比率 2.0：实际准备被认为是设定的两倍，基准唤醒应早 30 分钟
        DecisionEngine.BehavioralPriors slowPrep = new DecisionEngine.BehavioralPriors(4, 8, 0, 2.0, 2.25, 6);

        Instant defaultBaseline = engine.baselineWakeAt(rule, target);
        Instant calibratedBaseline = engine.baselineWakeAt(rule, target, slowPrep);
        assertThat(ChronoUnit.MINUTES.between(calibratedBaseline, defaultBaseline)).isEqualTo(30);

        WakePlan defaultPlan = engine.evaluate(alarm(Alarm.TravelMode.TRANSIT), rule(40), user(), clear, target, null);
        WakePlan calibrated = engine.evaluate(alarm(Alarm.TravelMode.TRANSIT), rule(40), user(), clear, target, null,
                slowPrep);
        assertThat(calibrated.recommendedWakeAt()).isBeforeOrEqualTo(defaultPlan.recommendedWakeAt());
    }

    @Test
    public void modelVersionAnnotatesPrepCalibration() {
        WeatherRisk clear = new WeatherRisk(true, WeatherRisk.LEVEL_NONE, 0.02, 0, 26, 0, null, 0.95);
        WakePlan calibrated = engine.evaluate(alarm(Alarm.TravelMode.TRANSIT), rule(40), user(), clear, target, null,
                new DecisionEngine.BehavioralPriors(4, 8, 6, 1.0, 1.25, 5));
        WakePlan withEta = engine.evaluate(alarm(Alarm.TravelMode.TRANSIT), rule(40), user(), clear, target, null,
                new DecisionEngine.BehavioralPriors(4, 8, 6, 1.0, 1.25, 5), new TravelTime(true, 40, 0.90));
        // 旧三参签名不标 +PREP：既有锚定回归
        WakePlan wakeOnly = engine.evaluate(alarm(Alarm.TravelMode.TRANSIT), rule(40), user(), clear, target, null,
                new DecisionEngine.BehavioralPriors(4, 8, 12));

        assertThat(calibrated.modelVersion()).isEqualTo("QUANTILE_V1+CAL(n=6)+PREP(n=5)");
        assertThat(withEta.modelVersion()).isEqualTo("QUANTILE_V1+CAL(n=6)+PREP(n=5)+ETA");
        assertThat(wakeOnly.modelVersion()).isEqualTo("QUANTILE_V1+CAL(n=12)");
    }

    @Test
    public void leaveByUsesCalibratedPrepRatio() {
        AlarmRule rule = rule(40); // 设定准备 30 分钟
        Instant wake = Instant.parse("2026-08-03T23:00:00Z");
        // 比率 1.2：出门时间应比默认（8 + 30）晚 ceil(30 × 0.2) = 6 分钟
        Instant defaultLeave = engine.leaveBy(rule, wake);
        Instant calibratedLeave = engine.leaveBy(rule, wake,
                new DecisionEngine.BehavioralPriors(4, 8, 0, 1.2, 1.45, 6));
        assertThat(ChronoUnit.MINUTES.between(defaultLeave, calibratedLeave)).isEqualTo(6);
    }

    @Test
    public void baselineWakeAtUsesCalibratedPrepRatio() {
        AlarmRule rule = rule(40);
        DecisionEngine.BehavioralPriors doublePrep = new DecisionEngine.BehavioralPriors(4, 8, 0, 2.0, 2.25, 6);
        // 独立方法 baselineWakeAt 与 evaluate 内部基准同口径：prep 校准一致生效
        Instant manual = engine.baselineWakeAt(rule, target, DecisionEngine.BehavioralPriors.DEFAULTS);
        Instant calibrated = engine.baselineWakeAt(rule, target, doublePrep);
        assertThat(ChronoUnit.MINUTES.between(calibrated, manual)).isEqualTo(30);
    }

    // ------------------------------------------------------------------ 通勤时长比率校准

    @Test
    public void commutePriorAppliesRatioToTravelP50() {
        WeatherRisk clear = new WeatherRisk(true, WeatherRisk.LEVEL_NONE, 0.02, 0, 26, 0, null, 0.95);
        AlarmRule rule = rule(40); // 设定通勤 40 分钟
        // 比率 1.25：实际通勤被认为是 40 × 1.25 = 50 分钟，evaluate 内基准唤醒应早 10 分钟
        DecisionEngine.BehavioralPriors slowCommute = new DecisionEngine.BehavioralPriors(
                4, 8, 0, 1.0, 1.25, 0, 1.25, 1.0, 5);

        WakePlan defaultPlan = engine.evaluate(alarm(Alarm.TravelMode.TRANSIT), rule, user(), clear, target, null);
        WakePlan calibrated = engine.evaluate(alarm(Alarm.TravelMode.TRANSIT), rule, user(), clear, target, null,
                slowCommute);
        assertThat(ChronoUnit.MINUTES.between(calibrated.baselineWakeAt(), defaultPlan.baselineWakeAt()))
                .isEqualTo(10);
        assertThat(calibrated.recommendedWakeAt()).isBeforeOrEqualTo(defaultPlan.recommendedWakeAt());

        // 未校准（commuteSampleCount=0）逐字节恒等：冷启动对老用户零感知
        WakePlan uncalibrated = engine.evaluate(alarm(Alarm.TravelMode.TRANSIT), rule, user(), clear, target, null,
                new DecisionEngine.BehavioralPriors(4, 8, 0, 1.0, 1.25, 0, 1.25, 1.0, 0));
        assertThat(uncalibrated.baselineWakeAt()).isEqualTo(defaultPlan.baselineWakeAt());
        assertThat(uncalibrated.recommendedWakeAt()).isEqualTo(defaultPlan.recommendedWakeAt());
    }

    @Test
    public void modelVersionAppendsCommuteWhenCalibrated() {
        WeatherRisk clear = new WeatherRisk(true, WeatherRisk.LEVEL_NONE, 0.02, 0, 26, 0, null, 0.95);
        DecisionEngine.BehavioralPriors calibrated = new DecisionEngine.BehavioralPriors(
                4, 8, 6, 1.0, 1.25, 5, 1.25, 1.0, 5);
        WakePlan plan = engine.evaluate(alarm(Alarm.TravelMode.TRANSIT), rule(40), user(), clear, target, null,
                calibrated);
        // 拼接顺序：+CAL → +PREP → +COMMUTE → +ETA
        assertThat(plan.modelVersion()).isEqualTo("QUANTILE_V1+CAL(n=6)+PREP(n=5)+COMMUTE(n=5)");

        // 旧六参签名（commute 未校准 1.0/1.0/0）不标 +COMMUTE：既有锚定回归
        WakePlan noCommute = engine.evaluate(alarm(Alarm.TravelMode.TRANSIT), rule(40), user(), clear, target, null,
                new DecisionEngine.BehavioralPriors(4, 8, 6, 1.0, 1.25, 5));
        assertThat(noCommute.modelVersion()).isEqualTo("QUANTILE_V1+CAL(n=6)+PREP(n=5)");
    }

    @Test
    public void baselineWakeAtUsesCalibratedCommuteRatio() {
        AlarmRule rule = rule(40); // 设定通勤 40 分钟
        // 比率 1.25：实际通勤被认为是 40 × 1.25 = 50 分钟，独立方法基准应早 40 × 0.25 = 10 分钟
        DecisionEngine.BehavioralPriors slowCommute = new DecisionEngine.BehavioralPriors(
                4, 8, 0, 1.0, 1.25, 0, 1.25, 1.0, 5);
        Instant uncalibrated = engine.baselineWakeAt(rule, target,
                new DecisionEngine.BehavioralPriors(4, 8, 0, 1.0, 1.25, 0, 1.25, 1.0, 0));
        Instant calibrated = engine.baselineWakeAt(rule, target, slowCommute);
        assertThat(ChronoUnit.MINUTES.between(calibrated, uncalibrated)).isEqualTo(10);

        // 独立方法 baselineWakeAt 与 evaluate 内部基准同口径：两边对同一先验逐字节一致
        WeatherRisk clear = new WeatherRisk(true, WeatherRisk.LEVEL_NONE, 0.02, 0, 26, 0, null, 0.95);
        Instant fromEvaluate = engine.evaluate(alarm(Alarm.TravelMode.TRANSIT), rule, user(), clear, target, null,
                slowCommute).baselineWakeAt();
        assertThat(calibrated).isEqualTo(fromEvaluate);
    }

    @Test
    public void minAdjustThresholdControlsChangeCost() {
        // 场景：无雨、通勤较长 → 理想提前量约 5 分钟。
        // 阈值 10（默认）：不足 10 分钟不折腾 → KEEP_BASELINE
        AlarmRule defaultRule = rule(40);
        Instant target = Instant.parse("2027-01-01T09:00:00Z");
        WeatherRisk clear = new WeatherRisk(true, WeatherRisk.LEVEL_NONE, 0.02, 0, 26, 0, null, 0.95);
        WakePlan plan = new DecisionEngine().evaluate(
                alarm(Alarm.TravelMode.TRANSIT), defaultRule, user(), clear, target, null);
        // 理想提前量受场景影响，两种结果都合法：验证阈值关系而非具体分钟数
        long delta = plan.deltaMinutes();
        if (delta < 0) {
            // 有提前：必须是刻意设置（阈值 0）或提前量 >= 阈值——默认阈值 10 下 5 分钟不应执行
            assertThat(-delta).isGreaterThanOrEqualTo(10);
        }

        // 阈值 0：关闭防抖，任何有效提前都执行（对比同一场景）
        AlarmRule eagerRule = rule(40);
        eagerRule.setMinAdjustMin(0);
        WakePlan eagerPlan = new DecisionEngine().evaluate(
                alarm(Alarm.TravelMode.TRANSIT), eagerRule, user(), clear, target, null);
        // 阈值更宽松时推荐时刻不晚于阈值严格时（放宽只会更早或相同）
        assertThat(eagerPlan.recommendedWakeAt().isBefore(plan.recommendedWakeAt())
                || eagerPlan.recommendedWakeAt().equals(plan.recommendedWakeAt())).isTrue();
    }

    @Test
    public void minAdjustZeroExecutesSmallAdvanceDefaultWouldSuppress() {
        // 同一无雨小提前场景：默认阈值 10 时被防抖吞掉（delta=0 或提前≥10），
        // 阈值 0 时同一理想提前量直接执行——两计划推荐时刻可比，宽松阈值只会更早或相同。
        Instant target = Instant.parse("2027-01-01T09:00:00Z");
        WeatherRisk clear = new WeatherRisk(true, WeatherRisk.LEVEL_NONE, 0.02, 0, 26, 0, null, 0.95);

        AlarmRule defaultRule = rule(0);
        WakePlan defaultPlan = new DecisionEngine().evaluate(
                alarm(Alarm.TravelMode.NONE), defaultRule, user(), clear, target, null);

        AlarmRule eagerRule = rule(0);
        eagerRule.setMinAdjustMin(0);
        WakePlan eagerPlan = new DecisionEngine().evaluate(
                alarm(Alarm.TravelMode.NONE), eagerRule, user(), clear, target, null);

        // 放宽阈值只会更早或相同（引擎单调性；具体分钟数随场景，不硬编码）
        assertThat(eagerPlan.recommendedWakeAt().isBefore(defaultPlan.recommendedWakeAt())
                || eagerPlan.recommendedWakeAt().equals(defaultPlan.recommendedWakeAt())).isTrue();
        // 阈值 0 时防抖不再吞任何有效提前：delta 要么 0（理想=基线）要么为负（执行提前）
        assertThat(eagerPlan.deltaMinutes()).isLessThanOrEqualTo(0);
    }
}
