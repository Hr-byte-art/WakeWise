package com.wjh.wakewise.data.local;

import androidx.annotation.NonNull;
import androidx.room.Entity;
import androidx.room.Index;
import androidx.room.PrimaryKey;

/**
 * 天气快照缓存（自 backend JPA WeatherSnapshot 剥离，2 小时 TTL）。
 * 缓存查询：按 city + forecastTime 找未过期、observedAt 最新一条。
 */
@Entity(tableName = "weather_cache",
        indices = @Index(value = {"city", "forecastTime", "expiresAt"}))
public class WeatherSnapshotEntity {

    @PrimaryKey
    @NonNull
    public String id;

    public String provider = "open-meteo";

    public String city;

    /** 晨间窗口起点（05:00 本地，epochMillis）。 */
    public long forecastTime;

    public long observedAt;

    public double temperatureC;

    public double precipProbability;

    public double precipMm;

    public Integer weatherCode;

    /** 体感温度（℃）。 */
    public double apparentTemperatureC;

    /** 晨间窗口内最大风速（km/h）。 */
    public double windSpeedKmh;

    /** 晨间窗口内最大阵风（km/h）。 */
    public double windGustKmh;

    /** 晨间最大紫外线指数。 */
    public double uvIndex;

    /** 晨间平均相对湿度（%）。 */
    public double humidity;

    public String alertLevel;

    public double qualityScore = 0.95;

    public long expiresAt;

    public long createdAt;
}
