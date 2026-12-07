package com.wjh.wakewise.domain;

import android.content.Context;

import com.wjh.wakewise.core.model.UserProfile;
import com.wjh.wakewise.core.weather.MorningWeatherAggregator;
import com.wjh.wakewise.core.weather.OpenMeteoClient;
import com.wjh.wakewise.core.weather.WeatherRisk;
import com.wjh.wakewise.data.local.CoreMappers;
import com.wjh.wakewise.data.LocalAlarmStore;
import com.wjh.wakewise.data.local.WeatherSnapshotEntity;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Optional;

/**
 * WeatherSource 端口的天气装配（自 backend WeatherService 移植）：
 * 新鲜缓存（2h TTL）→ Open-Meteo 拉取 + 落缓存；外部失败降级 unavailable——
 * 由决策引擎回落，"AI 可以失败，闹钟不能"。
 *
 * 须在工作线程调用（编排器整体在 WorkManager/executor 里跑）。
 */
public class CachedWeatherSource implements OfflineDecisionOrchestrator.WeatherSource {

    private static final int WINDOW_START_HOUR = 5;
    private static final Duration CACHE_TTL = Duration.ofHours(2);

    private final LocalAlarmStore db;
    private final OpenMeteoClient client;

    public CachedWeatherSource(LocalAlarmStore db) {
        this.db = db;
        this.client = new OpenMeteoClient();
    }

    /** 测试注入用。 */
    CachedWeatherSource(LocalAlarmStore db, OpenMeteoClient client) {
        this.db = db;
        this.client = client;
    }

    /** 今日风险 + 昨日晨间体感均值（供穿搭"与昨天对比"；无历史为 null）。 */
    public record DayRisk(WeatherRisk risk, Double previousApparentC) {
    }

    @Override
    public WeatherRisk morningRisk(UserProfile user, LocalDate targetDate, ZoneId zone) {
        return morningRiskWithHistory(user, targetDate, zone).risk();
    }

    /**
     * 带历史的装配：缓存命中无法回溯昨日（快照只存今日），previousApparentC 为 null；
     * 未命中时一次请求（48 小时）同时装配今日快照与昨日均值。任何失败 → unavailable + null。
     */
    public DayRisk morningRiskWithHistory(UserProfile user, LocalDate targetDate, ZoneId zone) {
        String city = user.getCity();
        if (city == null || city.isBlank()) {
            return new DayRisk(WeatherRisk.unavailable(), null);
        }
        Instant windowStart = targetDate.atTime(WINDOW_START_HOUR, 0).atZone(zone).toInstant();
        long now = System.currentTimeMillis();
        try {
            WeatherSnapshotEntity cached = db.weatherSnapshotDao()
                    .findFresh(city, windowStart.toEpochMilli(), now);
            if (cached != null) {
                return new DayRisk(CoreMappers.toWeatherRisk(cached), null);
            }
            Optional<OpenMeteoClient.GeoLocation> geo = client.geocode(city);
            if (geo.isEmpty()) {
                return new DayRisk(WeatherRisk.unavailable(), null);
            }
            Optional<OpenMeteoClient.HourlyForecast> forecast =
                    client.forecast(geo.get().latitude(), geo.get().longitude(), targetDate);
            if (forecast.isEmpty()) {
                return new DayRisk(WeatherRisk.unavailable(), null);
            }
            Optional<MorningWeatherAggregator.Snapshot> snapshot =
                    MorningWeatherAggregator.aggregate(forecast.get(), targetDate);
            if (snapshot.isEmpty()) {
                return new DayRisk(WeatherRisk.unavailable(), null);
            }
            WeatherSnapshotEntity entity = new WeatherSnapshotEntity();
            entity.id = com.wjh.wakewise.core.common.Ids.newId();
            entity.city = city;
            entity.forecastTime = windowStart.toEpochMilli();
            entity.observedAt = now;
            entity.temperatureC = snapshot.get().temperatureC();
            entity.precipProbability = snapshot.get().precipProbability();
            entity.precipMm = snapshot.get().precipMm();
            entity.weatherCode = snapshot.get().weatherCode();
            entity.apparentTemperatureC = snapshot.get().apparentTemperatureC();
            entity.windSpeedKmh = snapshot.get().windSpeedKmh();
            entity.windGustKmh = snapshot.get().windGustKmh();
            entity.uvIndex = snapshot.get().uvIndex();
            entity.humidity = snapshot.get().humidity();
            entity.alertLevel = snapshot.get().alertLevel();
            entity.expiresAt = now + CACHE_TTL.toMillis();
            entity.createdAt = now;
            db.weatherSnapshotDao().insert(entity);
            Double previous = MorningWeatherAggregator
                    .previousDayApparentMean(forecast.get(), targetDate).orElse(null);
            return new DayRisk(MorningWeatherAggregator.toRisk(snapshot.get()), previous);
        } catch (Exception e) {
            return new DayRisk(WeatherRisk.unavailable(), null);
        }
    }
}
