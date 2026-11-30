package com.wjh.wakewise.data.local;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.Query;

@Dao
public interface TrafficSnapshotDao {

    /** 后端语义：按 routeKey 找未过期、observedAt 最新一条。 */
    @Query("SELECT * FROM traffic_cache WHERE routeKey = :routeKey AND expiresAt > :nowMillis " +
            "ORDER BY observedAt DESC LIMIT 1")
    TrafficSnapshotEntity findFresh(String routeKey, long nowMillis);

    @Insert
    long insert(TrafficSnapshotEntity snapshot);

    @Query("DELETE FROM traffic_cache WHERE expiresAt <= :nowMillis")
    int purgeExpired(long nowMillis);
}
