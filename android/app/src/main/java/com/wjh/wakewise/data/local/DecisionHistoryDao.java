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

    @Insert
    long insert(DecisionHistoryEntity history);

    @Update
    int update(DecisionHistoryEntity history);

    @Query("UPDATE decision_history SET status = :status, updatedAt = :nowMillis WHERE planId = :planId")
    int updateStatus(String planId, String status, long nowMillis);
}
