package com.wjh.wakewise.domain.weather;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * 高德实况天气快照（V6，镜像 TrafficSnapshot 模式：30 分钟 TTL）。
 *
 * 字段全为高德原样字符串（展示层直接用，不做数值转换）；
 * 缓存键为 city，行内冗余存 adcode 供过期重拉时复用（免一次 geocode）。
 * reporttime 不落库（展示时效性由 expires_at 保证）。
 */
@Entity
@Table(name = "live_weather_cache")
public class LiveWeatherSnapshot {

    @Id
    @Column(length = 26)
    private String id;

    @Column(nullable = false, length = 80)
    private String city;

    /** 行政区划代码（过期重拉时复用，免重新地理编码）。 */
    @Column(nullable = false, length = 8)
    private String adcode;

    @Column(nullable = false, length = 16)
    private String weather;

    @Column(name = "temperature_c", nullable = false, length = 16)
    private String temperatureC;

    @Column(nullable = false, length = 16)
    private String humidity;

    @Column(name = "wind_direction", nullable = false, length = 16)
    private String windDirection;

    @Column(name = "wind_power", nullable = false, length = 16)
    private String windPower;

    @Column(name = "observed_at", nullable = false)
    private Instant observedAt;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @PrePersist
    void onCreate() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
    }

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getCity() { return city; }
    public void setCity(String city) { this.city = city; }
    public String getAdcode() { return adcode; }
    public void setAdcode(String adcode) { this.adcode = adcode; }
    public String getWeather() { return weather; }
    public void setWeather(String weather) { this.weather = weather; }
    public String getTemperatureC() { return temperatureC; }
    public void setTemperatureC(String temperatureC) { this.temperatureC = temperatureC; }
    public String getHumidity() { return humidity; }
    public void setHumidity(String humidity) { this.humidity = humidity; }
    public String getWindDirection() { return windDirection; }
    public void setWindDirection(String windDirection) { this.windDirection = windDirection; }
    public String getWindPower() { return windPower; }
    public void setWindPower(String windPower) { this.windPower = windPower; }
    public Instant getObservedAt() { return observedAt; }
    public void setObservedAt(Instant observedAt) { this.observedAt = observedAt; }
    public Instant getExpiresAt() { return expiresAt; }
    public void setExpiresAt(Instant expiresAt) { this.expiresAt = expiresAt; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
