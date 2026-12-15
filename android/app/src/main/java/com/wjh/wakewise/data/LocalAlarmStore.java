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
 * version 13：alarms 新增 holidayAware 列 + 新增 holiday_cache 节假日缓存表。
 * version 14：计划/睡眠记录加设置快照；事件与睡眠记录加来源列（旧行回填 UNKNOWN）。
 * v13 起对加列/加表类变更用显式 Migration（非破坏，保用户已布防闹钟）；
 * Migration 之外的失败仍回落破坏兜底。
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
        com.wjh.wakewise.data.local.LiveWeatherSnapshotEntity.class,
        com.wjh.wakewise.data.local.HolidayCacheEntity.class},
        version = 14, exportSchema = false)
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

    public abstract com.wjh.wakewise.data.local.HolidayCacheDao holidayCacheDao();

    /** v12→v13：alarms 加 holidayAware 可空列 + 新建 holiday_cache（纯加列/加表，非破坏）。 */
    static final androidx.room.migration.Migration MIGRATION_12_13 =
            new androidx.room.migration.Migration(12, 13) {
                @Override
                public void migrate(@androidx.annotation.NonNull androidx.sqlite.db.SupportSQLiteDatabase db) {
                    db.execSQL("ALTER TABLE alarms ADD COLUMN holidayAware INTEGER");
                    // dayType 与实体一致：普通 String 字段 = 可空列（写 NOT NULL 会让
                    // Room 表校验不一致 → 启动即崩，真机验证发现过）
                    db.execSQL("CREATE TABLE IF NOT EXISTS holiday_cache ("
                            + "date TEXT NOT NULL, dayType TEXT, PRIMARY KEY(date))");
                }
            };

    /** v13→v14：计划/睡眠记录加设置快照列；事件与睡眠记录加来源列（旧行回填 UNKNOWN）。 */
    static final androidx.room.migration.Migration MIGRATION_13_14 =
            new androidx.room.migration.Migration(13, 14) {
                @Override
                public void migrate(@androidx.annotation.NonNull androidx.sqlite.db.SupportSQLiteDatabase db) {
                    db.execSQL("ALTER TABLE decision_history ADD COLUMN prepConfiguredMin INTEGER");
                    db.execSQL("ALTER TABLE decision_history ADD COLUMN commuteConfiguredMin INTEGER");
                    db.execSQL("ALTER TABLE wake_history ADD COLUMN prepConfiguredMin INTEGER");
                    db.execSQL("ALTER TABLE wake_history ADD COLUMN commuteConfiguredMin INTEGER");
                    db.execSQL("ALTER TABLE wake_history ADD COLUMN leftHomeSource TEXT");
                    db.execSQL("ALTER TABLE wake_history ADD COLUMN arrivedSource TEXT");
                    db.execSQL("ALTER TABLE device_events ADD COLUMN source TEXT");
                    // 旧事件不推测来源，统一 UNKNOWN
                    db.execSQL("UPDATE device_events SET source = 'UNKNOWN' WHERE source IS NULL");
                    // 旧比率缓存由无设置快照的历史算出，算法版本相同也不能继续采用。
                    // 仅清除这两类派生结果；闹钟、原始历史及起床延迟学习全部保留。
                    db.execSQL("DELETE FROM behavior_learning "
                            + "WHERE featureKey IN ('PREP_DURATION', 'COMMUTE_DURATION')");
                }
            };

    public static LocalAlarmStore get(Context context) {
        if (instance == null) {
            synchronized (LocalAlarmStore.class) {
                if (instance == null) {
                    instance = Room.databaseBuilder(context.getApplicationContext(),
                                    LocalAlarmStore.class, "wakewise.db")
                            .addMigrations(MIGRATION_12_13, MIGRATION_13_14)
                            .fallbackToDestructiveMigration()
                            .build();
                }
            }
        }
        return instance;
    }
}
