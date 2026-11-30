package com.wjh.wakewise.data.local;

import androidx.annotation.NonNull;
import androidx.room.Entity;
import androidx.room.Index;
import androidx.room.PrimaryKey;

/**
 * 路径规划耗时快照缓存（自 backend JPA TrafficSnapshot 剥离，2 小时 TTL，
 * 镜像 weather_cache 模式）。routeKey 见 core.travel.RouteKey（≤64 字符）。
 */
@Entity(tableName = "traffic_cache",
        indices = @Index(value = {"routeKey", "expiresAt"}))
public class TrafficSnapshotEntity {

    @PrimaryKey
    @NonNull
    public String id;

    public String provider = "AMAP";

    public String routeKey;

    /** WALK/BIKE/TRANSIT/DRIVE/MIXED */
    public String travelMode;

    public int etaP50Sec;

    public Integer etaP90Sec;

    public double qualityScore = 0.90;

    public long observedAt;

    public long expiresAt;

    public long createdAt;
}
