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

    /** 行为学习样本（起床延迟）：最近 N 条 triggered/dismissed 齐备的记录，跨闹钟（后端语义）。 */
    @Query("SELECT * FROM wake_history WHERE triggeredAt IS NOT NULL AND dismissedAt IS NOT NULL " +
            "ORDER BY scheduledAt DESC LIMIT :limit")
    List<WakeHistoryEntity> recentLatencySamples(int limit);

    /** 行为学习样本（准备时长）：最近 N 条 dismissed/leftHome 齐备的记录。 */
    @Query("SELECT * FROM wake_history WHERE dismissedAt IS NOT NULL AND leftHomeAt IS NOT NULL " +
            "AND prepConfiguredMin > 0 ORDER BY scheduledAt DESC LIMIT :limit")
    List<WakeHistoryEntity> recentPrepSamples(int limit);

    /** 行为学习样本（通勤时长）：最近 N 条 leftHome/arrived 齐备的记录。 */
    @Query("SELECT * FROM wake_history WHERE leftHomeAt IS NOT NULL AND arrivedAt IS NOT NULL " +
            "AND commuteConfiguredMin > 0 ORDER BY scheduledAt DESC LIMIT :limit")
    List<WakeHistoryEntity> recentCommuteSamples(int limit);

    /** 某闹钟的通勤样本（按闹钟分段学习用）。 */
    @Query("SELECT * FROM wake_history WHERE alarmId = :alarmId " +
            "AND leftHomeAt IS NOT NULL AND arrivedAt IS NOT NULL AND commuteConfiguredMin > 0 " +
            "ORDER BY scheduledAt DESC LIMIT :limit")
    List<WakeHistoryEntity> recentCommuteSamplesForAlarm(String alarmId, int limit);

    @Insert
    long insert(WakeHistoryEntity history);

    @Update
    int update(WakeHistoryEntity history);

    /** 统计：某时刻起的全部记录（调用方按 outcome 聚合）。 */
    @Query("SELECT * FROM wake_history WHERE scheduledAt >= :sinceMillis ORDER BY scheduledAt DESC")
    List<WakeHistoryEntity> since(long sinceMillis);
}
