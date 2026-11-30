package com.wjh.wakewise.data.local;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.Query;
import androidx.room.Update;

import java.util.List;

@Dao
public interface WakeHistoryDao {

    @Query("SELECT * FROM wake_history WHERE planId = :planId")
    WakeHistoryEntity findByPlanId(String planId);

    /** 行为学习样本：按 alarmId 取最近 N 条已关闭的记录（scheduledAt 倒序）。 */
    @Query("SELECT * FROM wake_history WHERE alarmId = :alarmId AND dismissedAt IS NOT NULL " +
            "ORDER BY scheduledAt DESC LIMIT :limit")
    List<WakeHistoryEntity> recentDismissed(String alarmId, int limit);

    @Insert
    long insert(WakeHistoryEntity history);

    @Update
    int update(WakeHistoryEntity history);

    /** 统计：某时刻起的 SUCCESS/LATE 计数。 */
    @Query("SELECT COUNT(*) FROM wake_history WHERE scheduledAt >= :sinceMillis AND outcome = :outcome")
    int countOutcomeSince(long sinceMillis, String outcome);
}
