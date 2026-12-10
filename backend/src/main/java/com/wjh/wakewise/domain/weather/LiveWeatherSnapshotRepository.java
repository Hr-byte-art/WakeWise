package com.wjh.wakewise.domain.weather;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.Optional;

public interface LiveWeatherSnapshotRepository extends JpaRepository<LiveWeatherSnapshot, String> {

    /** 新鲜缓存判定：expires_at > now（镜像 TrafficSnapshot 的 findFresh 语义）。 */
    Optional<LiveWeatherSnapshot> findFirstByCityAndExpiresAtAfterOrderByObservedAtDesc(
            String city, Instant now);

    /** 任意历史行（含已过期）：取 adcode 缓存列复用，过期重拉时免一次 geocode。 */
    Optional<LiveWeatherSnapshot> findFirstByCityOrderByObservedAtDesc(String city);
}
