package com.wjh.wakewise.data.local;

import androidx.annotation.NonNull;
import androidx.room.Entity;
import androidx.room.Index;
import androidx.room.PrimaryKey;

/**
 * 个人行为参数估计表（自 backend JPA BehaviorLearning 剥离，单机版去 userId）：
 * (segmentKey, featureKey) 唯一，estimate 存 P50、variance 存方差，
 * P90 = estimate + 1.2816 × sqrt(variance)。
 */
@Entity(tableName = "behavior_learning",
        indices = @Index(value = {"segmentKey", "featureKey"}, unique = true))
public class BehaviorLearningEntity {

    public static final String SEGMENT_ALL = "ALL";
    public static final String FEATURE_WAKE_LATENCY = "WAKE_LATENCY";
    public static final String FEATURE_PREP_DURATION = "PREP_DURATION";

    @PrimaryKey
    @NonNull
    public String id;

    public String segmentKey = SEGMENT_ALL;

    /** WAKE_LATENCY / PREP_DURATION */
    public String featureKey;

    /** P50：WAKE_LATENCY 单位分钟；PREP_DURATION 为无量纲比率。 */
    public double estimate;

    public double variance;

    public int sampleCount;

    public Long lastSampleAt;

    public String algorithmVersion;
}
