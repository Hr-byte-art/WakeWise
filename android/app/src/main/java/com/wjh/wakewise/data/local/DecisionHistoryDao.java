package com.wjh.wakewise.data.local;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.Query;
import androidx.room.Update;

import java.util.List;

@Dao
public interface DecisionHistoryDao {

    @Query("SELECT * FROM decision_history WHERE planId = :planId")
    DecisionHistoryEntity findByPlanId(String planId);

    @Query("SELECT * FROM decision_history WHERE alarmId = :alarmId ORDER BY createdAt DESC LIMIT 1")
    DecisionHistoryEntity findLatestByAlarmId(String alarmId);

    /** 状态机推进前抢占：同 alarmId 的 PROPOSED/DISPATCHING/ARMED 计划被新计划顶替。 */
    @Query("SELECT * FROM decision_history WHERE alarmId = :alarmId AND status IN ('PROPOSED','DISPATCHING','ARMED')")
    List<DecisionHistoryEntity> findActiveByAlarmId(String alarmId);

    /** 同目标日的 PROPOSED 计划（作废旧提案用）。 */
    @Query("SELECT * FROM decision_history WHERE alarmId = :alarmId AND targetAt = :targetAtMillis AND status = :status")
    List<DecisionHistoryEntity> findByAlarmTargetStatus(String alarmId, long targetAtMillis, String status);

    /** pending 拉取：全部待下发计划（调用方按 alarmId 去重取最新）。 */
    @Query("SELECT * FROM decision_history WHERE status = :status ORDER BY createdAt DESC")
    List<DecisionHistoryEntity> findByStatus(String status);

    @Insert
    long insert(DecisionHistoryEntity history);

    @Update
    int update(DecisionHistoryEntity history);

    @Query("UPDATE decision_history SET status = :status, updatedAt = :nowMillis WHERE planId = :planId")
    int updateStatus(String planId, String status, long nowMillis);

    /** 终结计划（撤防清理用）：近期已 EXECUTED/SUPERSEDED/REVERTED 的计划。 */
    @Query("SELECT * FROM decision_history WHERE status IN ('EXECUTED','SUPERSEDED','REVERTED') "
            + "AND updatedAt >= :sinceMillis ORDER BY updatedAt DESC LIMIT 200")
    List<DecisionHistoryEntity> findRecentlyEnded(long sinceMillis);

    /** 统计：某时刻起创建的计划。 */
    @Query("SELECT * FROM decision_history WHERE createdAt >= :sinceMillis ORDER BY createdAt DESC")
    List<DecisionHistoryEntity> since(long sinceMillis);
}
