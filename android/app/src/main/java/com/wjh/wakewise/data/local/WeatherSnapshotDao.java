package com.wjh.wakewise.data.local;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.Query;

@Dao
public interface WeatherSnapshotDao {

    /** 后端语义：按 city + 窗口起点找未过期、observedAt 最新一条。 */
    @Query("SELECT * FROM weather_cache WHERE city = :city AND forecastTime = :forecastTimeMillis " +
            "AND expiresAt > :nowMillis ORDER BY observedAt DESC LIMIT 1")
    WeatherSnapshotEntity findFresh(String city, long forecastTimeMillis, long nowMillis);

    @Insert
    long insert(WeatherSnapshotEntity snapshot);

    @Query("DELETE FROM weather_cache WHERE expiresAt <= :nowMillis")
    int purgeExpired(long nowMillis);

    /** 主动刷新前清掉本窗口旧快照（TTL 内也作废，保证看到最新预报）。 */
    @Query("DELETE FROM weather_cache WHERE city = :city AND forecastTime = :forecastTimeMillis")
    int deleteFor(String city, long forecastTimeMillis);

    /** 换城市：旧城市的快照整体作废，避免展示错城天气。 */
    @Query("DELETE FROM weather_cache")
    int deleteAll();
}
