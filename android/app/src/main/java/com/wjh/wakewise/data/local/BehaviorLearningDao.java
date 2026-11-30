package com.wjh.wakewise.data.local;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

@Dao
public interface BehaviorLearningDao {

    @Query("SELECT * FROM behavior_learning WHERE segmentKey = :segmentKey AND featureKey = :featureKey")
    BehaviorLearningEntity find(String segmentKey, String featureKey);

    /** (segmentKey, featureKey) 唯一索引兜底的 upsert。 */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void upsert(BehaviorLearningEntity learning);

    @Query("DELETE FROM behavior_learning WHERE segmentKey = :segmentKey AND featureKey = :featureKey")
    int delete(String segmentKey, String featureKey);
}
