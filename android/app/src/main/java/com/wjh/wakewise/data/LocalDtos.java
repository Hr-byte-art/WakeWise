package com.wjh.wakewise.data;

import java.util.List;

/**
 * 本地数据形状（原 network/Dtos 精简：只保留单机版 UI 与简报实际消费的部分）。
 * 这些类同时作为 Room 缓存（MorningBriefCache）的 Gson 序列化载体，
 * 字段名变更会破坏已缓存数据——改字段需同步提高 DB version。
 */
public final class LocalDtos {

    private LocalDtos() {
    }

    /** 晨间简报（本地聚合结果；首页/响铃页/缓存共用）。 */
    public static class MorningContextDto {
        public String date;
        public WakePlanDto wakePlan;
        public WeatherDto weather;
        /** 天气/穿搭针对的目标日（ISO 日期，yyyy-MM-dd）：下一个计划的唤醒日；旧缓存可空 → UI 回落明早。 */
        public String weatherDate;
        /** 高德实况天气（纯展示增强）：null 表示不可用，UI 回落预报摘要。 */
        public LiveWeatherDto liveWeather;
        public TrafficDto traffic;
        public EventDto firstEvent;
        public String updatedAt;
        public CalibrationDto calibration;

        // ---- 单机版本地字段（不参与任何序列化协议）----
        /** 穿搭与出行建议（天气可用时才有）。 */
        public com.wjh.wakewise.core.weather.OutfitAdvisor.Result outfit;
        /** 原始天气风险（首页渲染体感/风力明细用）。 */
        public com.wjh.wakewise.core.weather.WeatherRisk weatherRisk;
        /** 昨日晨间体感均值（℃）：随简报缓存，供缓存重建时复用"与昨天对比"避免闪烁；可空。 */
        public Double previousApparentC;
        /** 穿搭「为什么这样穿」理由文本（模板或 LLM 润色，随简报缓存复用）；可空。 */
        public String outfitReasons;
        /** outfitReasons 的复用键（体感|风力|降水等级|主色）；与当前天气不一致时不复用缓存理由。 */
        public String outfitReasonsKey;
        /** 命中的个人穿搭公式展示文案（已穿≥3 次时）；可空。 */
        public String outfitFormula;
        /** 用户视角的调整原因（中文真实原因，替代引擎内部数学项）。 */
        public java.util.List<com.wjh.wakewise.core.decision.ReasonExplainer.Reason> reasons;
    }

    /** 行为学习校准信息（无记录时为空；prep 两项为准备时长比率校准，可空）。 */
    public static class CalibrationDto {
        public int sampleCount;
        public double estimateMinutes;
        public String algorithmVersion;
        public Integer prepSampleCount;
        public Double prepRatioP50;
    }

    /** 计划视图（首页/响铃页展示）。 */
    public static class WakePlanDto {
        public String wakeAt;
        public String leaveBy;
        public String arriveBy;
        public String planId;
        public Integer deltaMinutes;
        public String explanation;
        public Boolean requiresConfirmation;
    }

    public static class WeatherDto {
        public String summary;
        public String level;
        public String alert;
        public List<String> suggestions;
    }

    /** 高德实况摘要（纯展示增强；自 backend LiveWeatherView 移植）。 */
    public static class LiveWeatherDto {
        /** 形如 "现在 5°C · 小雨 · 湿度 87%"；不含 reportTime（缓存命中路径该字段为 null）。 */
        public String summary;

        /**
         * 实况摘要组装（静态纯函数，便于单测；镜像 backend MorningContextService.formatLive）。
         * 实况不可用（null）返回 null，由调用方兜底，绝不抛出。
         */
        public static LiveWeatherDto of(com.wjh.wakewise.core.travel.AmapResponseParser.LiveWeather live) {
            if (live == null) {
                return null;
            }
            LiveWeatherDto dto = new LiveWeatherDto();
            dto.summary = "现在：" + live.temperatureC + "°C · " + live.weather
                    + " · 湿度 " + live.humidity + "%";
            return dto;
        }
    }

    public static class TrafficDto {
        public String mode;
        public int etaP50Minutes;
        public int etaP90Minutes;
        public String etaSource;
        public String status;
    }

    public static class EventDto {
        public String title;
        public String startAt;
        public String locationLabel;
    }

    /** 周统计（LocalStats 聚合结果）。 */
    public static class WeeklyStatsDto {
        public double onTimeRate;
        public int trackedMornings;
        public double averageAdjustmentMinutes;
        public int adjustmentSamples;
        public double recommendationAcceptanceRate;
        public int decisionSamples;
        public List<String> topRiskFactors;
        public int totalSnoozes;
        public double averageWakeMinutes;
        public int wakeSamples;
        public double averagePrepMinutes;
        public int prepSamples;
        public double averageCommuteMinutes;
        public int commuteSamples;
    }
}
