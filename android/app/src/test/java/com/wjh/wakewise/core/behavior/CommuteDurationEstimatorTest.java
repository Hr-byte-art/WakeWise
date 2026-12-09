package com.wjh.wakewise.core.behavior;

import org.junit.Test;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * COMMUTE_SHRINK_V1 比率收缩估计测试（镜像 PrepDurationEstimatorTest，差异点针对断言）：
 * 纯函数，直接对算法做行为断言。与 PREP 的两处刻意差异（先验尾部 1.0、sigma 下限 0.05）
 * 由 fiveSamplesShrunkEstimate 的方差断言锚定。
 */
public class CommuteDurationEstimatorTest {

    /** scheduledAt 按编号递增（用于"只看最近 N 条"语义），实际分钟给 actual，设定值统一 commute。 */
    private CommuteDurationEstimator.Sample s(int i, double actualMinutes, int configuredCommuteMin) {
        return new CommuteDurationEstimator.Sample(
                Instant.parse("2026-10-01T00:00:00Z").plus(i, ChronoUnit.MINUTES),
                actualMinutes, configuredCommuteMin);
    }

    @Test
    public void emptySamplesReturnPrior() {
        CommuteDurationEstimator.Estimate e = CommuteDurationEstimator.estimate(List.of());
        assertThat(e.ratioP50()).isEqualTo(CommuteDurationEstimator.PRIOR_RATIO_P50);
        assertThat(e.variance()).isEqualTo(CommuteDurationEstimator.PRIOR_RATIO_VARIANCE);
        assertThat(e.sampleCount()).isZero();
    }

    @Test
    public void insufficientSamplesReturnPriorWithCount() {
        // 4 条 < minSamples=5：比率回先验 1.0（引擎输出与固定系数时代一致），样本数如实
        CommuteDurationEstimator.Estimate e = CommuteDurationEstimator.estimate(
                List.of(s(1, 60, 40), s(2, 60, 40), s(3, 60, 40), s(4, 60, 40)));
        assertThat(e.ratioP50()).isEqualTo(CommuteDurationEstimator.PRIOR_RATIO_P50);
        assertThat(e.variance()).isEqualTo(CommuteDurationEstimator.PRIOR_RATIO_VARIANCE);
        assertThat(e.sampleCount()).isEqualTo(4);
    }

    @Test
    public void configuredZeroOrNegativeDropped() {
        // 设定值 <= 0 的样本比率无意义：剔除且不计入样本数（0 与负值各一条）
        CommuteDurationEstimator.Estimate withZeros = CommuteDurationEstimator.estimate(List.of(
                s(1, 60, 40), s(2, 60, 40), s(3, 60, 40), s(4, 60, 40), s(5, 60, 40),
                s(6, 30, 0), s(7, 30, -5)));
        CommuteDurationEstimator.Estimate clean = CommuteDurationEstimator.estimate(
                List.of(s(1, 60, 40), s(2, 60, 40), s(3, 60, 40), s(4, 60, 40), s(5, 60, 40)));
        assertThat(withZeros.sampleCount()).isEqualTo(5);
        assertThat(withZeros.ratioP50()).isEqualTo(clean.ratioP50());
        assertThat(withZeros.variance()).isEqualTo(clean.variance());
    }

    @Test
    public void fiveSamplesShrunkEstimate() {
        // 5 条"实际 60 ÷ 设定 40 = 1.5"：收缩混合 (5×1.5 + 5×1.0)/10 = 1.25（公式逐位断言）
        CommuteDurationEstimator.Estimate e = CommuteDurationEstimator.estimate(
                List.of(s(1, 60, 40), s(2, 60, 40), s(3, 60, 40), s(4, 60, 40), s(5, 60, 40)));
        assertThat(e.sampleCount()).isEqualTo(5);
        assertThat(e.ratioP50()).isCloseTo(1.25, within(1e-9));
        // 经验 P90 = 1.5 与先验尾部 1.0 混合同得 1.25 → sigma 触及通勤专属下限 0.05（PREP 为 0.03）
        assertThat(e.variance()).isCloseTo(0.05 * 0.05, within(1e-12));
    }

    @Test
    public void actualMinutesClampedToCap() {
        // 实际 999 分钟的病态样本截断到上限 180（不丢弃样本），与直接给 180 的结果逐位一致
        CommuteDurationEstimator.Estimate withOutlier = CommuteDurationEstimator.estimate(
                List.of(s(1, 60, 40), s(2, 60, 40), s(3, 60, 40), s(4, 60, 40), s(5, 999, 40)));
        CommuteDurationEstimator.Estimate capped = CommuteDurationEstimator.estimate(
                List.of(s(1, 60, 40), s(2, 60, 40), s(3, 60, 40), s(4, 60, 40), s(5, 180, 40)));
        assertThat(withOutlier.ratioP50()).isEqualTo(capped.ratioP50());
        assertThat(withOutlier.variance()).isEqualTo(capped.variance());
        assertThat(withOutlier.sampleCount()).isEqualTo(5);
    }

    @Test
    public void maxSamplesWindow() {
        // 31 条样本（最旧一条比率 25 严重离群）：只看最近 30 条 → 与"直接给这 30 条"逐位一致
        List<CommuteDurationEstimator.Sample> withOldest = new ArrayList<>();
        withOldest.add(s(0, 1000, 40));
        for (int i = 1; i <= 30; i++) {
            withOldest.add(s(i, 60, 40));
        }
        List<CommuteDurationEstimator.Sample> latest30 = new ArrayList<>();
        for (int i = 1; i <= 30; i++) {
            latest30.add(s(i, 60, 40));
        }
        CommuteDurationEstimator.Estimate windowed = CommuteDurationEstimator.estimate(withOldest);
        CommuteDurationEstimator.Estimate expected = CommuteDurationEstimator.estimate(latest30);
        assertThat(windowed.sampleCount()).isEqualTo(30);
        assertThat(windowed.ratioP50()).isEqualTo(expected.ratioP50());
        assertThat(windowed.variance()).isEqualTo(expected.variance());
    }

    @Test
    public void ratioClampedToBounds() {
        // 实际 1000 ÷ 设定 40 = 25 的脏样本：收缩后 (5×25 + 5×1.0)/10 = 13，仍被夹进 [0.5, 2.0]
        CommuteDurationEstimator.Estimate e = CommuteDurationEstimator.estimate(
                List.of(s(1, 1000, 40), s(2, 1000, 40), s(3, 1000, 40), s(4, 1000, 40), s(5, 1000, 40)));
        assertThat(e.ratioP50()).isLessThanOrEqualTo(CommuteDurationEstimator.RATIO_MAX);
        assertThat(e.ratioP50()).isGreaterThanOrEqualTo(CommuteDurationEstimator.RATIO_MIN);
    }
}
