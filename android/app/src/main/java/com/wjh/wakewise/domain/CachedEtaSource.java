package com.wjh.wakewise.domain;

import com.wjh.wakewise.core.model.Alarm;
import com.wjh.wakewise.core.model.UserProfile;
import com.wjh.wakewise.core.travel.AmapClient;
import com.wjh.wakewise.core.travel.RouteKey;
import com.wjh.wakewise.core.travel.TravelTime;
import com.wjh.wakewise.data.LocalAlarmStore;
import com.wjh.wakewise.data.local.TrafficSnapshotEntity;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Optional;

/**
 * EtaSource 端口的高德装配（自 backend TravelEtaService 移植）：
 * 坐标解析（缓存列优先，缺列现查地理编码但不回写——写入职责在闹钟/地址编辑链路）
 * → 路径规划 → 2 小时快照缓存。key 空白（BYOK 未启用）整体不查询。
 * 任何失败返回 unavailable，引擎回落用户手填通勤分钟。
 *
 * 须在工作线程调用。
 */
public class CachedEtaSource implements OfflineDecisionOrchestrator.EtaSource {

    private static final Duration CACHE_TTL = Duration.ofHours(2);
    /** 外部真实数据的质量分（略低于天气 0.95：路径规划不含实时路况）。 */
    private static final double QUALITY_SCORE = 0.90;

    private final LocalAlarmStore db;
    private final AmapClient client;

    public CachedEtaSource(LocalAlarmStore db) {
        this.db = db;
        this.client = new AmapClient();
    }

    /** 测试注入用。 */
    CachedEtaSource(LocalAlarmStore db, AmapClient client) {
        this.db = db;
        this.client = client;
    }

    @Override
    public TravelTime estimate(UserProfile user, Alarm alarm, String key) {
        try {
            if (key == null || key.isBlank()) {
                return TravelTime.unavailable();
            }
            Alarm.TravelMode mode = alarm == null ? null : alarm.getTravelMode();
            if (mode == null || mode == Alarm.TravelMode.NONE) {
                return TravelTime.unavailable();
            }
            String origin = resolveOrigin(user, key);
            String destination = resolveDestination(alarm, key);
            if (origin == null || destination == null) {
                return TravelTime.unavailable();
            }

            String routeKey = RouteKey.of(origin, destination, mode.name());
            long now = System.currentTimeMillis();
            TrafficSnapshotEntity cached = db.trafficSnapshotDao().findFresh(routeKey, now);
            if (cached != null) {
                int minutes = (cached.etaP50Sec + 59) / 60;
                return new TravelTime(true, minutes, cached.qualityScore);
            }

            Optional<Integer> seconds = client.routeDurationSeconds(
                    origin, destination, mode, user.getCity(), key);
            if (seconds.isEmpty()) {
                return TravelTime.unavailable();
            }
            int p50Sec = seconds.get();
            saveSnapshot(routeKey, mode, p50Sec, now); // best-effort：缓存写失败不影响本次结果
            return new TravelTime(true, (p50Sec + 59) / 60, QUALITY_SCORE);
        } catch (Exception e) {
            return TravelTime.unavailable();
        }
    }

    private String resolveOrigin(UserProfile user, String key) {
        if (user.getHomeLng() != null && user.getHomeLat() != null) {
            return user.getHomeLng().toPlainString() + "," + user.getHomeLat().toPlainString();
        }
        return client.geocode(user.getHomeAddress(), key).orElse(null);
    }

    private String resolveDestination(Alarm alarm, String key) {
        if (alarm.getDestLng() != null && alarm.getDestLat() != null) {
            return alarm.getDestLng().toPlainString() + "," + alarm.getDestLat().toPlainString();
        }
        return client.geocode(alarm.getDestinationLabel(), key).orElse(null);
    }

    private void saveSnapshot(String routeKey, Alarm.TravelMode mode, int p50Sec, long now) {
        try {
            TrafficSnapshotEntity e = new TrafficSnapshotEntity();
            e.id = com.wjh.wakewise.core.common.Ids.newId();
            e.routeKey = routeKey;
            e.travelMode = mode.name();
            e.etaP50Sec = p50Sec;
            e.etaP90Sec = (int) Math.round(p50Sec * p90Factor(mode));
            e.qualityScore = QUALITY_SCORE;
            e.observedAt = now;
            e.expiresAt = now + CACHE_TTL.toMillis();
            e.createdAt = now;
            db.trafficSnapshotDao().insert(e);
        } catch (Exception ignored) {
            // 缓存 only：失败仅损失下次命中率
        }
    }

    private static double p90Factor(Alarm.TravelMode mode) {
        Double factor = com.wjh.wakewise.core.decision.DecisionEngine.TRAVEL_P90_FACTOR.get(mode);
        return factor == null ? 1.0 : factor;
    }
}
