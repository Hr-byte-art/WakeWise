package com.wjh.wakewise.core.behavior;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 通勤时长估计器（COMMUTE_SHRINK_V1，逐字节镜像 PrepDurationEstimator）：
 * wake_history 通勤样本（arrivedAt - leftHomeAt）相对该样本闹钟用户设定
 * commuteMinutes 的比率，与先验比率 1.0 做收缩混合（shrinkage）——
 * 样本越多越相信真实通勤数据，k 个"虚拟先验样本"防小样本过拟合。
 *
 * 与 PREP 的两处刻意差异：
 * 1. PRIOR_RATIO_P90 = 1.0（PREP 是 1.25）：通勤的 P90 尾部由 DecisionEngine 既有的
 *    TRAVEL_P90_FACTOR（按出行方式 1.20~1.70）承担，比率先验只校 P50；
 *    尾部 1.0 表示"未校准"，未校准时引擎输出与固定系数时代逐字节一致（冷启动零感知）。
 * 2. RATIO_SIGMA_FLOOR = 0.05（PREP 是 0.03）：通勤门到门波动天然比在家准备更大
 *    （等车、路况），更高的 sigma 下限避免"几条高一致样本"把方差压得过小。
 *    PRIOR_RATIO_VARIANCE = 0：无先验尾部 → 方差全由样本经验分位推。
 *
 * 已知限制：无规则历史版本，历史样本按闹钟"当前"设定折算；max-samples 的近期窗口
 * 缓解用户搬家/换路线后的失真。
 *
 * 纯函数、确定性：同样样本必然同样输出，便于测试与审计。
 */
public final class CommuteDurationEstimator {

    public static final String ALGORITHM_VERSION = "COMMUTE_SHRINK_V1";

    /** 先验比率：只锚 P50（1.0 = "相信用户设置是对的"），尾部归引擎 TRAVEL_P90_FACTOR（故 P90 先验同为 1.0 = 未校准）。 */
    static final double PRIOR_RATIO_P50 = 1.0;
    static final double PRIOR_RATIO_P90 = 1.0;
    private static final double NORMAL_P90_Z = 1.2816;

    /** 先验方差 = 0：无先验尾部（P90 先验 = P50 先验），样本不足/为空时方差即先验值本身。 */
    static final double PRIOR_RATIO_VARIANCE = sq(PRIOR_RATIO_P90 - PRIOR_RATIO_P50); // = 0

    /** sigma 下限：通勤波动天然更大（等车/路况），0.05 高于 PREP 的 0.03。 */
    private static final double RATIO_SIGMA_FLOOR = 0.05;

    /** 比率合理区间：脏数据/时钟异常对校准结果的爆炸半径钳在设定的 [0.5, 2.0] 倍。 */
    static final double RATIO_MIN = 0.5;
    static final double RATIO_MAX = 2.0;

    /** scheduledAt 仅用于"只看最近 maxSamples 条"；actualMinutes = 到达 - 出门；configuredCommuteMin = 该闹钟当前设定。 */
    public record Sample(Instant scheduledAt, double actualMinutes, int configuredCommuteMin) {}

    /** estimate = 比率 P50（无量纲），variance = 比率方差，sampleCount = 可算比率的有效样本数。 */
    public record Estimate(double ratioP50, double variance, int sampleCount) {}

    private CommuteDurationEstimator() {
    }

    /** 默认参数版本（与后端 wakewise.behavior.commute-* 配置默认值一致）。 */
    public static Estimate estimate(List<Sample> samples) {
        return estimate(samples, 5, 30, 5, 180);
    }

    public static Estimate estimate(List<Sample> samples, int minSamples, int maxSamples,
                                    int shrinkageK, double capMinutes) {
        if (samples == null || samples.isEmpty()) {
            return new Estimate(PRIOR_RATIO_P50, PRIOR_RATIO_VARIANCE, 0);
        }
        // 1) 设定值 <= 0 的样本比率无意义，整条剔除（不计入 n）；
        //    其余只看最近的 maxSamples 条，异常实际分钟截断到 [0, cap]（不丢弃样本）
        List<Double> ratios = samples.stream()
                .filter(s -> s.configuredCommuteMin() > 0)
                .sorted(Comparator.comparing(Sample::scheduledAt).reversed())
                .limit(Math.max(1, maxSamples))
                .map(s -> Math.min(Math.max(s.actualMinutes(), 0.0), capMinutes) / s.configuredCommuteMin())
                .toList();
        int n = ratios.size();
        if (n < minSamples) {
            return new Estimate(PRIOR_RATIO_P50, PRIOR_RATIO_VARIANCE, n);
        }

        // 2) 经验分位数（R-7 线性插值）+ 收缩混合（向"信任用户设置"的先验 1.0 / 1.0）
        double empP50 = quantile(ratios, 0.50);
        double empP90 = quantile(ratios, 0.90);
        double ratioP50 = (n * empP50 + shrinkageK * PRIOR_RATIO_P50) / (n + shrinkageK);
        double ratioP90 = (n * empP90 + shrinkageK * PRIOR_RATIO_P90) / (n + shrinkageK);

        // 3) 方差（sigma 下限保护）+ 比率合理区间
        double sigma = Math.max((ratioP90 - ratioP50) / NORMAL_P90_Z, RATIO_SIGMA_FLOOR);
        ratioP50 = Math.min(Math.max(ratioP50, RATIO_MIN), RATIO_MAX);
        return new Estimate(ratioP50, sigma * sigma, n);
    }

    /** R-7 分位数（与 numpy/pandas 默认一致）：h = (n-1)q，floor/ceil 线性插值。 */
    private static double quantile(List<Double> values, double q) {
        List<Double> sorted = new ArrayList<>(values);
        sorted.sort(Comparator.naturalOrder());
        double h = (sorted.size() - 1) * q;
        int lo = (int) Math.floor(h);
        int hi = Math.min((int) Math.ceil(h), sorted.size() - 1);
        return sorted.get(lo) + (h - lo) * (sorted.get(hi) - sorted.get(lo));
    }

    private static double sq(double v) {
        return v * v;
    }
}
