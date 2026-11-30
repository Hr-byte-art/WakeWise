package com.wjh.wakewise.data.local;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

@Dao
public interface AlarmRuleDao {

    @Query("SELECT * FROM alarm_rules WHERE alarmId = :alarmId")
    AlarmRuleEntity findByAlarmId(String alarmId);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void upsert(AlarmRuleEntity rule);

    @Query("DELETE FROM alarm_rules WHERE alarmId = :alarmId")
    int deleteByAlarmId(String alarmId);
}
