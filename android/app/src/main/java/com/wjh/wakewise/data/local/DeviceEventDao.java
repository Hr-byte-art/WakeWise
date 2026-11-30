package com.wjh.wakewise.data.local;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

@Dao
public interface DeviceEventDao {

    /** 幂等去重入口：event_id 已存在即跳过（后端入口存在性检查的等价实现）。 */
    @Query("SELECT COUNT(*) FROM device_events WHERE eventId = :eventId")
    int countByEventId(String eventId);

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    long insert(DeviceEventEntity event);
}
