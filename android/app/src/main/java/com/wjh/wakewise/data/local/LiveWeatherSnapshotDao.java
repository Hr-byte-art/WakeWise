package com.wjh.wakewise.data.local;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.Query;

@Dao
public interface LiveWeatherSnapshotDao {

    /** 后端语义：按 city 找未过期、observedAt 最新一条（30 分钟 TTL 判定）。 */
    @Query("SELECT * FROM live_weather_snapshot WHERE city = :city AND expiresAt > :nowMillis " +
            "ORDER BY observedAt DESC LIMIT 1")
    LiveWeatherSnapshotEntity findFresh(String city, long nowMillis);

    /** 后端语义（findFirstByCityOrderByObservedAtDesc）：该城最新行，不限过期——
     * adcode 从任何历史行复用，取码与缓存失效解耦。 */
    @Query("SELECT * FROM live_weather_snapshot WHERE city = :city " +
            "ORDER BY observedAt DESC LIMIT 1")
    LiveWeatherSnapshotEntity findLatest(String city);

    @Insert
    long insert(LiveWeatherSnapshotEntity snapshot);
}
