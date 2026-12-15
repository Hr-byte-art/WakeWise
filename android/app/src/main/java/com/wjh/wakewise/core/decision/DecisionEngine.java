package com.wjh.wakewise.core.decision;

import com.wjh.wakewise.core.model.Alarm;
import com.wjh.wakewise.core.model.AlarmRule;
import com.wjh.wakewise.core.model.UserProfile;
import com.wjh.wakewise.core.travel.TravelTime;
import com.wjh.wakewise.core.weather.WeatherRisk;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * 分位数风险约束决策引擎（自 backend/domain/decision 移植，PRD 第 13 章）：
 *
 *   RequiredTime      = WakeLatency + PreparationTime + TravelTime + SafetyBuffer
 *   CandidateWakeTime = D - Quantile(RequiredTime, q)
 *
 * q 由用户风险偏好决定（SLEEP_FIRST≈P60 / BALANCED≈P75 / CONSERVATIVE≈P90）。
 * 结果硬约束在 [baseline - maxAdvance, baseline + maxDelay] 内，且不晚于目标前 15 分钟。
 * 引擎是确定性的：同样输入必然产生同样输出，便于测试、审计与回滚。
 *
 * 单机版差异：无 Spring @Value 注入，安全余量为构造参数（默认值与后端一致 5/8/3）。
 */
public class DecisionEngine {

    public static final String MODEL_VERSION = "QUANTILE_V1";

    /** reasonCode → 中文展示标签（单一事实源，与 compute 尾部的编码逻辑对应）；未登记的 code 显示原文兜底。 */
    public static final Map<String, String> REASON_LABELS = Map.of(
            "KEEP_BASELINE", "保持原计划",
            "ADVANCE_CAPPED", "提前量已达上限",
            "WEATHER_TRAIL_INCREASE", "天气风险增加",
            "RISK_QUANTILE_MARGIN", "迟到风险余量",
            "SLEEP_PRESERVED", "保留睡眠");

    public static final double WAKE_LATENCY_P50_MIN = 4.0;
    public static final double WAKE_LATENCY_P90_MIN = 8.0;

    /**
     * 个人行为先验：起床延迟 P50/P90（分钟）与校准样本数（0 即未校准，用固定先验）；
     * 准备时长用"实际/设定"的比率 P50/P90 与样本数（比率 1.0 / 1.25 即未校准，与固定系数等价）；
     * 通勤时长只校"实际/设定"的比率 P50（尾部由 TRAVEL_P90_FACTOR 承担，故 commuteRatioP90
     * 先验恒 1.0 = 未校准）。由行为学习从 wake_history 真实样本校准后注入。
     */
    public record BehavioralPriors(double wakeLatencyP50Min, double wakeLatencyP90Min, int sampleCount,
                                   double prepRatioP50, double prepRatioP90, int prepSampleCount,
                                   double commuteRatioP50, double commuteRatioP90, int commuteSampleCount) {
        public static final BehavioralPriors DEFAULTS =
                new BehavioralPriors(WAKE_LATENCY_P50_MIN, WAKE_LATENCY_P90_MIN, 0,
                        1.0, PREP_P90_FACTOR, 0, 1.0, 1.0, 0);

        /** 旧三参签名兼容：prep 未校准（比率 1.0 + 固定尾部系数 1.25），既有调用点零改动。 */
        public BehavioralPriors(double wakeLatencyP50Min, double wakeLatencyP90Min, int sampleCount) {
            this(wakeLatencyP50Min, wakeLatencyP90Min, sampleCount, 1.0, PREP_P90_FACTOR, 0, 1.0, 1.0, 0);
        }

        /** 旧六参签名兼容：commute 未校准（比率 1.0 / 1.0，样本 0），引擎输出与通勤校准时代之前逐字节一致。 */
        public BehavioralPriors(double wakeLatencyP50Min, double wakeLatencyP90Min, int sampleCount,
                                double prepRatioP50, double prepRatioP90, int prepSampleCount) {
            this(wakeLatencyP50Min, wakeLatencyP90Min, sampleCount,
                    prepRatioP50, prepRatioP90, prepSampleCount, 1.0, 1.0, 0);
        }
    }

    private static final double PREP_P90_FACTOR = 1.25;
    private static final double Z_60 = 0.2533;
    private static final double Z_75 = 0.6745;
    private static final double Z_90 = 1.2816;
    private static final double NORMAL_P90_Z = 1.2816;

    /** 各出行方式 P90/P50 尾部系数（ETA 缓存与晨间简报复用）。 */
    public static final Map<Alarm.TravelMode, Double> TRAVEL_P90_FACTOR = Map.of(
            Alarm.TravelMode.WALK, 1.20,
            Alarm.TravelMode.BIKE, 1.30,
            Alarm.TravelMode.TRANSIT, 1.50,
            Alarm.TravelMode.DRIVE, 1.60,
            Alarm.TravelMode.MIXED, 1.70,
            Alarm.TravelMode.NONE, 1.00);

    private static final double RAIN_TRAVEL_TRAIL_HEAVY = 1.35;
    private static final double RAIN_TRAVEL_TRAIL_MODERATE = 1.20;
    private static final int GRID_MINUTES = 5;
    private static final int HARD_FLOOR_BEFORE_TARGET_MIN = 15;

    /**
     * modelVersion 标注门槛 = 个性化校准实际生效的最少样本数（与编排器
     * BehaviorConfig 的 minSamples 一致）。低于门槛时 priors 的样本数
     * 只代表"已有原始样本"，不代表个性化参数生效，不冒充 +CAL/+PREP/+COMMUTE 标记。
     */
    public static final int CALIBRATION_MIN_SAMPLES = 5;

    private final double bufferBalanced;
    private final double bufferConservative;
    private final double bufferSleepFirst;

    /** 默认安全余量与后端配置默认值一致（balanced=5 / conservative=8 / sleepFirst=3）。 */
    public DecisionEngine() {
        this(5, 8, 3);
    }

    public DecisionEngine(double bufferBalanced, double bufferConservative, double bufferSleepFirst) {
        this.bufferBalanced = bufferBalanced;
        this.bufferConservative = bufferConservative;
        this.bufferSleepFirst = bufferSleepFirst;
    }

    public WakePlan evaluate(Alarm alarm, AlarmRule rule, UserProfile user, WeatherRisk weather,
                             Instant targetArrivalAt, Integer overrideMaxAdvance) {
        return evaluate(alarm, rule, user, weather, targetArrivalAt, overrideMaxAdvance,
                BehavioralPriors.DEFAULTS);
    }

    public WakePlan evaluate(Alarm alarm, AlarmRule rule, UserProfile user, WeatherRisk weather,
                             Instant targetArrivalAt, Integer overrideMaxAdvance, BehavioralPriors priors) {
        return evaluate(alarm, rule, user, weather, targetArrivalAt, overrideMaxAdvance, priors, null);
    }

    /**
     * 完整签名：travel 为真实通勤估计（null/不可用一律回落 rule 手填分钟）。
     * 真实 ETA 生效时 modelVersion 追加 +ETA，决策留痕可审计。
     */
    public WakePlan evaluate(Alarm alarm, AlarmRule rule, UserProfile user, WeatherRisk weather,
                             Instant targetArrivalAt, Integer overrideMaxAdvance,
                             BehavioralPriors priors, TravelTime travel) {
        boolean conservative = user.getRiskPreference() == UserProfile.RiskPreference.CONSERVATIVE;
        boolean sleepFirst = user.getRiskPreference() == UserProfile.RiskPreference.SLEEP_FIRST;
        double z = conservative ? Z_90 : sleepFirst ? Z_60 : Z_75;
        double safetyBuffer = conservative ? bufferConservative : sleepFirst ? bufferSleepFirst : bufferBalanced;
        boolean realTravel = travel != null && travel.available();

        // 1. 各阶段耗时的分位数（正态近似，sigma 由 p50/p90 推出）
        double wakeSigma = (priors.wakeLatencyP90Min() - priors.wakeLatencyP50Min()) / NORMAL_P90_Z;
        double wakeQuantile = priors.wakeLatencyP50Min() + z * wakeSigma;

        // 准备时长 = 用户设定 × 校准比率（未校准比率 1.0、尾部系数 1.25，与固定系数时代逐字节一致）
        double prepP50 = Math.max(0, rule.getPrepDurationMin()) * priors.prepRatioP50();
        double prepSigma = prepP50 * (priors.prepRatioP90() - priors.prepRatioP50()) / NORMAL_P90_Z;
        double prepQuantile = prepP50 + z * prepSigma;

        // 通勤时长 = 手填/ETA × 校准比率（未校准比率 1.0 恒等，与固定系数时代逐字节一致）；
        // 只在样本数 > 0 时显式乘法，让"通勤已校准"的语义可见（与 PREP 的写法对齐）
        double travelP50 = (realTravel
                ? Math.max(0, travel.durationMinutes())
                : Math.max(0, rule.getCommuteMinutes()))
                * (priors.commuteSampleCount() > 0 ? priors.commuteRatioP50() : 1.0);
        Alarm.TravelMode mode = alarm.getTravelMode() == null ? Alarm.TravelMode.NONE : alarm.getTravelMode();
        double travelBaseP90 = travelP50 * TRAVEL_P90_FACTOR.getOrDefault(mode, 1.0);
        double weatherTrail = weather.heavy() ? RAIN_TRAVEL_TRAIL_HEAVY
                : weather.moderate() ? RAIN_TRAVEL_TRAIL_MODERATE
                : 1.0;
        double travelP90 = travelBaseP90 * weatherTrail;
        double travelSigma = travelP50 > 0 ? (travelP90 - travelP50) / NORMAL_P90_Z : 0;
        double travelQuantile = travelP50 + z * travelSigma;

        // 2. 基准唤醒（用户凭 p50 经验会设的时间）与理想唤醒（分位数 + 安全余量）
        double requiredMean = priors.wakeLatencyP50Min() + prepP50 + travelP50;
        double requiredSigma = Math.sqrt(wakeSigma * wakeSigma + prepSigma * prepSigma + travelSigma * travelSigma);
        double requiredQuantile = wakeQuantile + prepQuantile + travelQuantile;

        Instant baselineWakeAt = targetArrivalAt.minus((long) Math.ceil(requiredMean), ChronoUnit.MINUTES);
        Instant ideal = targetArrivalAt.minus((long) Math.ceil(requiredQuantile + safetyBuffer), ChronoUnit.MINUTES);

        // 3. 硬约束：调整边界 + 不晚于目标前 15 分钟
        int maxAdvance = overrideMaxAdvance != null ? overrideMaxAdvance : rule.getMaxAdvanceMin();
        Instant earliest = baselineWakeAt.minus(maxAdvance, ChronoUnit.MINUTES);
        Instant latest = rule.isAllowAutoDelay()
                ? baselineWakeAt.plus(rule.getMaxDelayMin(), ChronoUnit.MINUTES)
                : baselineWakeAt;
        Instant hardFloor = targetArrivalAt.minus(HARD_FLOOR_BEFORE_TARGET_MIN, ChronoUnit.MINUTES);
        if (latest.isAfter(hardFloor)) {
            latest = hardFloor;
        }

        Instant recommended = quantize(ideal);
        boolean capped = false;
        if (recommended.isBefore(earliest)) {
            recommended = earliest;
            capped = true;
        }
        if (recommended.isAfter(latest)) {
            recommended = latest;
        }

        // 3.5 计划变化成本：无外部风险信号（无雨）且提前量不足 10 分钟时不折腾，保持原计划
        if (weatherTrail == 1.0 && !capped && recommended.isBefore(baselineWakeAt)
                && ChronoUnit.MINUTES.between(recommended, baselineWakeAt) < 10) {
            recommended = baselineWakeAt;
        }

        // 4. 风险与置信度
        double lateProbabilityBefore = lateProbability(baselineWakeAt, targetArrivalAt, requiredMean, requiredSigma);
        double lateProbabilityAfter = lateProbability(recommended, targetArrivalAt, requiredMean, requiredSigma);
        double confidence = weather.available() ? 0.65 + 0.30 * weather.qualityScore() : 0.55;
        double eventCost = conservative ? 1.2 : sleepFirst ? 0.8 : 1.0;
        double riskScore = 100.0 * (lateProbabilityAfter * eventCost + (1 - confidence) * 0.15);

        // 5. 可解释因素（对 baseline 的增量归因）
        List<WakePlan.Factor> factors = new ArrayList<>();
        if (travelP50 > 0) {
            if (weatherTrail > 1.0) {
                factors.add(new WakePlan.Factor("TRAFFIC_P90_INCREASE",
                        (int) Math.round(travelP90 - travelBaseP90), "降水增加通勤波动"));
            }
            factors.add(new WakePlan.Factor("TRAVEL_TAIL_RISK",
                    (int) Math.round(travelBaseP90 - travelP50), "通勤时长波动余量"));
        }
        factors.add(new WakePlan.Factor("WAKE_LATENCY_MARGIN",
                (int) Math.round(wakeQuantile - priors.wakeLatencyP50Min()), "起床延迟余量"));
        factors.add(new WakePlan.Factor("SAFETY_BUFFER", (int) safetyBuffer, "安全余量"));
        factors.sort(Comparator.comparingInt(WakePlan.Factor::impactMinutes).reversed());
        factors = factors.stream().filter(f -> f.impactMinutes() > 0).limit(3).toList();

        long deltaMinutes = ChronoUnit.MINUTES.between(baselineWakeAt, recommended);
        String reasonCode;
        if (deltaMinutes == 0) {
            reasonCode = "KEEP_BASELINE";
        } else if (deltaMinutes < 0) {
            if (capped) {
                reasonCode = "ADVANCE_CAPPED";
            } else if (weatherTrail > 1.0) {
                reasonCode = "WEATHER_TRAIL_INCREASE";
            } else {
                reasonCode = "RISK_QUANTILE_MARGIN";
            }
        } else {
            reasonCode = "SLEEP_PRESERVED";
        }

        String modelVersion = MODEL_VERSION;
        if (priors.sampleCount() >= CALIBRATION_MIN_SAMPLES) {
            modelVersion += "+CAL(n=" + priors.sampleCount() + ")";
        }
        if (priors.prepSampleCount() >= CALIBRATION_MIN_SAMPLES) {
            modelVersion += "+PREP(n=" + priors.prepSampleCount() + ")";
        }
        if (priors.commuteSampleCount() >= CALIBRATION_MIN_SAMPLES) {
            modelVersion += "+COMMUTE(n=" + priors.commuteSampleCount() + ")";
        }
        if (realTravel) {
            modelVersion += "+ETA";
        }
        return new WakePlan(null, alarm.getId(), null,
                baselineWakeAt, recommended, (int) deltaMinutes, targetArrivalAt,
                lateProbabilityBefore, lateProbabilityAfter, riskScore, confidence,
                factors, reasonCode, null, false, modelVersion);
    }

    /** 用户凭 p50 经验会设置的基准唤醒时间（晨间简报与测试使用）。 */
    public Instant baselineWakeAt(AlarmRule rule, Instant targetArrivalAt) {
        return baselineWakeAt(rule, targetArrivalAt, BehavioralPriors.DEFAULTS);
    }

    public Instant baselineWakeAt(AlarmRule rule, Instant targetArrivalAt, BehavioralPriors priors) {
        return baselineWakeAt(rule, targetArrivalAt, priors, null);
    }

    /** travelP50Minutes 为真实通勤分钟（null 用 rule 手填），晨间简报无计划时的基准推算用。 */
    public Instant baselineWakeAt(AlarmRule rule, Instant targetArrivalAt, BehavioralPriors priors,
                                  Integer travelP50Minutes) {
        // 通勤比率与 evaluate 内部基准同口径：未校准（commuteSampleCount=0）比率 1.0 恒等
        double travelP50 = (travelP50Minutes != null
                ? Math.max(0, travelP50Minutes)
                : Math.max(0, rule.getCommuteMinutes()))
                * (priors.commuteSampleCount() > 0 ? priors.commuteRatioP50() : 1.0);
        double requiredMean = priors.wakeLatencyP50Min()
                + Math.max(0, rule.getPrepDurationMin()) * priors.prepRatioP50() + travelP50;
        return targetArrivalAt.minus((long) Math.ceil(requiredMean), ChronoUnit.MINUTES);
    }

    /** 建议出门时间：推荐唤醒 + 起床延迟 P90 + 准备时长 P50。 */
    public Instant leaveBy(AlarmRule rule, Instant recommendedWakeAt) {
        return leaveBy(rule, recommendedWakeAt, BehavioralPriors.DEFAULTS);
    }

    public Instant leaveBy(AlarmRule rule, Instant recommendedWakeAt, BehavioralPriors priors) {
        double prepP50 = Math.max(0, rule.getPrepDurationMin()) * priors.prepRatioP50();
        long minutes = (long) Math.ceil(priors.wakeLatencyP90Min() + prepP50);
        return recommendedWakeAt.plus(minutes, ChronoUnit.MINUTES);
    }

    private double lateProbability(Instant wakeAt, Instant targetArrivalAt, double mean, double sigma) {
        double travelToTarget = ChronoUnit.SECONDS.between(wakeAt, targetArrivalAt) / 60.0;
        if (sigma <= 0) {
            return travelToTarget < mean ? 1.0 : 0.0;
        }
        double x = (travelToTarget - mean) / sigma;
        return 1.0 - phi(x);
    }

    private static double phi(double x) {
        return 0.5 * (1.0 + erf(x / Math.sqrt(2)));
    }

    /** Abramowitz & Stegun 7.1.26 误差函数近似，|epsilon| <= 1.5e-7。 */
    private static double erf(double x) {
        double t = 1.0 / (1.0 + 0.3275911 * Math.abs(x));
        double y = 1.0 - (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t
                - 0.284496736) * t + 0.254829592) * t * Math.exp(-x * x);
        return x >= 0 ? y : -y;
    }

    private Instant quantize(Instant t) {
        long gridSeconds = GRID_MINUTES * 60L;
        return Instant.ofEpochSecond(Math.floorDiv(t.getEpochSecond(), gridSeconds) * gridSeconds);
    }
}
