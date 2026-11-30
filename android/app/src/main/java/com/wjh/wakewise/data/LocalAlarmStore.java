package com.wjh.wakewise.data;

import android.content.Context;

import androidx.room.Database;
import androidx.room.Room;
import androidx.room.RoomDatabase;

/**
 * 本地缓存库：含免服务器单机版八表（闹钟/规则/睡眠记录/决策历史/事件流水/
 * 行为学习/天气缓存/交通缓存，见 data/local）。
 * version 4：天气快照新增体感温度/风速/阵风三列。
 * 开发期沿用破坏性迁移：升级清库后已布防闹钟需重建。
 */
@Database(entities = {ScheduledAlarm.class, OutboxEvent.class, MorningBriefCache.class,
        com.wjh.wakewise.data.local.AlarmEntity.class,
        com.wjh.wakewise.data.local.AlarmRuleEntity.class,
        com.wjh.wakewise.data.local.WakeHistoryEntity.class,
        com.wjh.wakewise.data.local.DecisionHistoryEntity.class,
        com.wjh.wakewise.data.local.DeviceEventEntity.class,
        com.wjh.wakewise.data.local.BehaviorLearningEntity.class,
        com.wjh.wakewise.data.local.WeatherSnapshotEntity.class,
        com.wjh.wakewise.data.local.TrafficSnapshotEntity.class},
        version = 4, exportSchema = false)
public abstract class LocalAlarmStore extends RoomDatabase {

    private static volatile LocalAlarmStore instance;

    public abstract ScheduledAlarmDao scheduledAlarmDao();

    public abstract OutboxEventDao outboxEventDao();

    public abstract MorningBriefCacheDao morningBriefCacheDao();

    public abstract com.wjh.wakewise.data.local.AlarmDao alarmDao();

    public abstract com.wjh.wakewise.data.local.AlarmRuleDao alarmRuleDao();

    public abstract com.wjh.wakewise.data.local.WakeHistoryDao wakeHistoryDao();

    public abstract com.wjh.wakewise.data.local.DecisionHistoryDao decisionHistoryDao();

    public abstract com.wjh.wakewise.data.local.DeviceEventDao deviceEventDao();

    public abstract com.wjh.wakewise.data.local.BehaviorLearningDao behaviorLearningDao();

    public abstract com.wjh.wakewise.data.local.WeatherSnapshotDao weatherSnapshotDao();

    public abstract com.wjh.wakewise.data.local.TrafficSnapshotDao trafficSnapshotDao();

    public static LocalAlarmStore get(Context context) {
        if (instance == null) {
            synchronized (LocalAlarmStore.class) {
                if (instance == null) {
                    instance = Room.databaseBuilder(context.getApplicationContext(),
                                    LocalAlarmStore.class, "wakewise.db")
                            .fallbackToDestructiveMigration()
                            .build();
                }
            }
        }
        return instance;
    }
}
