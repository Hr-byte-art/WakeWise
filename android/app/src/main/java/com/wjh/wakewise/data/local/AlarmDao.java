package com.wjh.wakewise.data.local;

import androidx.room.Dao;
import androidx.room.Delete;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import androidx.room.Update;

import java.util.List;

@Dao
public interface AlarmDao {

    @Query("SELECT * FROM alarms ORDER BY createdAt DESC")
    List<AlarmEntity> listAll();

    @Query("SELECT * FROM alarms WHERE id = :id")
    AlarmEntity findById(String id);

    @Query("SELECT * FROM alarms WHERE enabled = 1 AND nextTriggerAt IS NOT NULL ORDER BY nextTriggerAt ASC")
    List<AlarmEntity> listEnabledScheduled();

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void upsert(AlarmEntity alarm);

    @Update
    void update(AlarmEntity alarm);

    @Query("DELETE FROM alarms WHERE id = :id")
    int deleteById(String id);
}
