package com.wjh.wakewise.data;

import android.content.Context;

import androidx.room.Database;
import androidx.room.Room;
import androidx.room.RoomDatabase;

/**
 * 本地缓存库：含免服务器单机版八表（闹钟/规则/睡眠记录/决策历史/事件流水/
 * 行为学习/天气缓存/交通缓存，见 data/local）。
 * version 6：天气快照新增紫外线/湿度两列。
 * version 7：睡眠记录新增唤醒确认时刻（ackedAt，ALARM_ACKED 事件）。
 * version 8：天气快照新增全天体感画像（最高/最低/晚间均值三列）。
 * version 9：新增衣橱单品表与穿搭反馈表（手动录入，无照片）。
 * version 12：新增高德实况天气快照表（live_weather_snapshot，30 分钟 TTL）。
 * 开发期沿用破坏性迁移：升级清库后已布防闹钟需重建。
 */
@Database(entities = {ScheduledAlarm.class, MorningBriefCache.class,
        com.wjh.wakewise.data.local.AlarmEntity.class,
        com.wjh.wakewise.data.local.AlarmRuleEntity.class,
        com.wjh.wakewise.data.local.WakeHistoryEntity.class,
        com.wjh.wakewise.data.local.DecisionHistoryEntity.class,
        com.wjh.wakewise.data.local.DeviceEventEntity.class,
        com.wjh.wakewise.data.local.BehaviorLearningEntity.class,
        com.wjh.wakewise.data.local.WeatherSnapshotEntity.class,
        com.wjh.wakewise.data.local.TrafficSnapshotEntity.class,
        com.wjh.wakewise.data.local.WardrobeEntities.WardrobeItemEntity.class,
        com.wjh.wakewise.data.local.WardrobeEntities.OutfitFeedbackEntity.class,
        com.wjh.wakewise.data.local.LiveWeatherSnapshotEntity.class},
        version = 12, exportSchema = false)
public abstract class LocalAlarmStore extends RoomDatabase {

    private static volatile LocalAlarmStore instance;

    public abstract ScheduledAlarmDao scheduledAlarmDao();

    public abstract MorningBriefCacheDao morningBriefCacheDao();

    public abstract com.wjh.wakewise.data.local.AlarmDao alarmDao();

    public abstract com.wjh.wakewise.data.local.AlarmRuleDao alarmRuleDao();

    public abstract com.wjh.wakewise.data.local.WakeHistoryDao wakeHistoryDao();

    public abstract com.wjh.wakewise.data.local.DecisionHistoryDao decisionHistoryDao();

    public abstract com.wjh.wakewise.data.local.DeviceEventDao deviceEventDao();

    public abstract com.wjh.wakewise.data.local.BehaviorLearningDao behaviorLearningDao();

    public abstract com.wjh.wakewise.data.local.WeatherSnapshotDao weatherSnapshotDao();

    public abstract com.wjh.wakewise.data.local.TrafficSnapshotDao trafficSnapshotDao();

    public abstract com.wjh.wakewise.data.local.LiveWeatherSnapshotDao liveWeatherSnapshotDao();

    public abstract com.wjh.wakewise.data.local.WardrobeDao wardrobeDao();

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
