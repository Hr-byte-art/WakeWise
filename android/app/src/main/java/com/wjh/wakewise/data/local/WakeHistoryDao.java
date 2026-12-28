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
            "ORDER BY scheduledAt DESC LIMIT :limit")
    List<WakeHistoryEntity> recentPrepSamples(int limit);

    /** 行为学习样本（通勤时长）：最近 N 条 leftHome/arrived 齐备的记录。 */
    @Query("SELECT * FROM wake_history WHERE leftHomeAt IS NOT NULL AND arrivedAt IS NOT NULL " +
            "ORDER BY scheduledAt DESC LIMIT :limit")
    List<WakeHistoryEntity> recentCommuteSamples(int limit);

    /** 某闹钟的通勤样本（按闹钟分段学习用）。 */
    @Query("SELECT * FROM wake_history WHERE alarmId = :alarmId " +
            "AND leftHomeAt IS NOT NULL AND arrivedAt IS NOT NULL " +
            "ORDER BY scheduledAt DESC LIMIT :limit")
    List<WakeHistoryEntity> recentCommuteSamplesForAlarm(String alarmId, int limit);

    @Insert
    long insert(WakeHistoryEntity history);

    @Update
    int update(WakeHistoryEntity history);

    /** 晨间记录删除（用户清理脏数据入口）：按 planId 删行。 */
    @Query("DELETE FROM wake_history WHERE planId = :planId")
    int deleteByPlanId(String planId);

    /** 统计：某时刻起的全部记录（调用方按 outcome 聚合）。 */
    @Query("SELECT * FROM wake_history WHERE scheduledAt >= :sinceMillis ORDER BY scheduledAt DESC")
    List<WakeHistoryEntity> since(long sinceMillis);

    /** 按筛选条件分页读取晨间记录；游标保证相同计划时刻下也能稳定翻页。 */
    @Query("SELECT * FROM wake_history " +
            "WHERE (:startAt IS NULL OR scheduledAt >= :startAt) " +
            "AND (:endAtExclusive IS NULL OR scheduledAt < :endAtExclusive) " +
            "AND (:alarmId IS NULL OR alarmId = :alarmId) " +
            "AND (:outcomeFilter = 0 " +
            "OR (:outcomeFilter = 1 AND outcome = 'SUCCESS') " +
            "OR (:outcomeFilter = 2 AND outcome = 'LATE') " +
            "OR (:outcomeFilter = 3 AND (outcome IS NULL OR " +
            "(outcome != 'SUCCESS' AND outcome != 'LATE')))) " +
            "AND (:cursorAt IS NULL OR scheduledAt < :cursorAt " +
            "OR (scheduledAt = :cursorAt AND id < :cursorId)) " +
            "ORDER BY scheduledAt DESC, id DESC LIMIT :limit")
    List<WakeHistoryEntity> filteredPage(Long startAt, Long endAtExclusive, String alarmId,
                                         int outcomeFilter, Long cursorAt, String cursorId,
                                         int limit);

    /** 返回筛选条件下的总数，供历史列表计数展示。 */
    @Query("SELECT COUNT(*) FROM wake_history " +
            "WHERE (:startAt IS NULL OR scheduledAt >= :startAt) " +
            "AND (:endAtExclusive IS NULL OR scheduledAt < :endAtExclusive) " +
            "AND (:alarmId IS NULL OR alarmId = :alarmId) " +
            "AND (:outcomeFilter = 0 " +
            "OR (:outcomeFilter = 1 AND outcome = 'SUCCESS') " +
            "OR (:outcomeFilter = 2 AND outcome = 'LATE') " +
            "OR (:outcomeFilter = 3 AND (outcome IS NULL OR " +
            "(outcome != 'SUCCESS' AND outcome != 'LATE'))))")
    int countFiltered(Long startAt, Long endAtExclusive, String alarmId, int outcomeFilter);
}
