package com.wjh.wakewise.data.local;

import androidx.annotation.NonNull;
import androidx.room.Entity;
import androidx.room.Index;
import androidx.room.PrimaryKey;

/**
 * 高德实况天气快照缓存（自 backend JPA LiveWeatherSnapshot 剥离，V6，30 分钟 TTL，
 * 镜像 TrafficSnapshotEntity 模式：public 字段、epochMilli long）。
 *
 * 字段全为高德原样字符串（展示层直接用，不做数值转换）；
 * 缓存键为 city，行内冗余存 adcode 供过期重拉时复用（免一次 geocode）。
 * reporttime 不落库（展示时效性由 expiresAt 保证）。
 */
@Entity(tableName = "live_weather_snapshot",
        indices = @Index(value = {"city", "expiresAt"}))
public class LiveWeatherSnapshotEntity {

    @PrimaryKey
    @NonNull
    public String id;

    /** 缓存键：用户城市名（与画像 city 同源）。 */
    public String city;

    /** 行政区划代码（过期重拉时复用，免重新地理编码）。 */
    public String adcode;

    /** 天气现象（汉字，如 小雨）。 */
    public String weather;

    /** 气温字符串（高德原样，如 "5"）。 */
    public String temperatureC;

    public String humidity;

    public String windDirection;

    public String windPower;

    public long observedAt;

    public long expiresAt;

    public long createdAt;
}
