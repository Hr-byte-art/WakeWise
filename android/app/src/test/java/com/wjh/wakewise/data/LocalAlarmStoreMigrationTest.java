package com.wjh.wakewise.data;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import androidx.test.core.app.ApplicationProvider;

import com.wjh.wakewise.core.decision.DecisionEngine;
import com.wjh.wakewise.data.local.BehaviorLearningEntity;
import com.wjh.wakewise.domain.Wiring;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.Timeout;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/** 用冻结的旧版文件库跑生产升级入口；破坏性兜底、列约束不符和旧缓存泄漏都会失败。 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = android.app.Application.class)
public class LocalAlarmStoreMigrationTest {
    // 保持生产 Room 的主线程保护；JUnit 超时规则在工作线程执行用例。
    @Rule
    public final Timeout workerTimeout = Timeout.seconds(30);

    private Context context;
    private LocalAlarmStore db;

    @Before
    public void setUp() throws Exception {
        resetSingletons();
        context = ApplicationProvider.getApplicationContext();
        context.deleteDatabase("wakewise.db");
    }

    @After
    public void tearDown() throws Exception {
        if (db != null) db.close();
        resetSingletons();
        context.deleteDatabase("wakewise.db");
    }

    @Test
    public void upgradePreservesAlarmsPlansHistoryAndEventsWithoutGuessingSnapshots() throws Exception {
        createLegacyDatabase(13);
        db = LocalAlarmStore.get(context);

        assertThat(db.alarmDao().findById("alarm-1").nextTriggerAt).isEqualTo(3000L);
        assertThat(db.alarmRuleDao().findByAlarmId("alarm-1").prepDurationMin).isEqualTo(30);
        var plan = db.decisionHistoryDao().findByPlanId("plan-1");
        assertThat(plan.status).isEqualTo("ARMED");
        assertThat(plan.effectiveAt).isEqualTo(3000L);
        assertThat(plan.prepConfiguredMin).isNull();
        assertThat(plan.commuteConfiguredMin).isNull();
        var history = db.wakeHistoryDao().findByPlanId("plan-1");
        assertThat(history.triggeredAt).isEqualTo(3000L);
        assertThat(history.dismissedAt).isEqualTo(243000L);
        assertThat(history.leftHomeAt).isEqualTo(2043000L);
        assertThat(history.arrivedAt).isEqualTo(4443000L);
        assertThat(history.prepConfiguredMin).isNull();
        assertThat(history.commuteConfiguredMin).isNull();
        assertThat(history.leftHomeSource).isNull();
        assertThat(history.arrivedSource).isNull();
        assertThat(db.wakeHistoryDao().recentLatencySamples(30)).hasSize(1);
        assertThat(db.wakeHistoryDao().recentPrepSamples(30)).isEmpty();
        assertThat(db.wakeHistoryDao().recentCommuteSamples(30)).isEmpty();
        assertThat(db.wakeHistoryDao().recentCommuteSamplesForAlarm("alarm-1", 30)).isEmpty();
        assertThat(db.deviceEventDao().countByEventId("event-1")).isEqualTo(1);
        try (Cursor cursor = db.getOpenHelper().getReadableDatabase().query(
                "SELECT source, occurredAt FROM device_events WHERE eventId = 'event-1'")) {
            assertThat(cursor.moveToFirst()).isTrue();
            assertThat(cursor.getString(0)).isEqualTo("UNKNOWN");
            assertThat(cursor.getLong(1)).isEqualTo(2043000L);
        }
        try (Cursor cursor = db.getOpenHelper().getReadableDatabase().query(
                "SELECT wakeAtMillis FROM scheduled_alarms WHERE planId = 'plan-1'")) {
            assertThat(cursor.moveToFirst()).isTrue();
            assertThat(cursor.getLong(0)).isEqualTo(3000L);
        }
        assertThat(db.getOpenHelper().getReadableDatabase().getVersion()).isEqualTo(14);
    }

    @Test
    public void upgradeInvalidatesOldRatioLearningButPreservesWakeLearning() throws Exception {
        createLegacyDatabase(13);
        db = LocalAlarmStore.get(context);

        assertThat(db.behaviorLearningDao().find("ALL", "PREP_DURATION")).isNull();
        assertThat(db.behaviorLearningDao().find("ALARM:alarm-1", "COMMUTE_DURATION")).isNull();
        assertThat(db.behaviorLearningDao().find("ALARM:alarm-2", "COMMUTE_DURATION")).isNull();
        assertThat(db.behaviorLearningDao().find("ALL", "COMMUTE_DURATION")).isNull();
        BehaviorLearningEntity wake = db.behaviorLearningDao().find("ALL", "WAKE_LATENCY");
        assertThat(wake.estimate).isEqualTo(6.0);
        assertThat(wake.sampleCount).isEqualTo(6);
        assertThat(wake.algorithmVersion).isEqualTo("SHRINK_V1");
        assertThat(db.behaviorLearningDao().find("ALL", "OTHER_FEATURE").estimate).isEqualTo(2.0);

        // 算法版本不变时，旧缓存若残留会在首次评估前直接被采用。
        DecisionEngine.BehavioralPriors priors = Wiring.get(context).orchestrator.priorsFor("alarm-1");
        assertThat(priors.wakeLatencyP50Min()).isEqualTo(6.0);
        assertThat(priors.sampleCount()).isEqualTo(6);
        assertThat(priors.prepRatioP50()).isEqualTo(1.0);
        assertThat(priors.prepRatioP90()).isEqualTo(1.25);
        assertThat(priors.prepSampleCount()).isZero();
        assertThat(priors.commuteRatioP50()).isEqualTo(1.0);
        assertThat(priors.commuteSampleCount()).isZero();
    }

    @Test
    public void upgradeFrom12UsesBothNonDestructiveMigrations() throws Exception {
        createLegacyDatabase(12);
        db = LocalAlarmStore.get(context);

        assertThat(db.alarmDao().findById("alarm-1").holidayAware).isNull();
        assertThat(db.decisionHistoryDao().findByPlanId("plan-1").status).isEqualTo("ARMED");
        assertThat(db.deviceEventDao().countByEventId("event-1")).isEqualTo(1);
        assertThat(db.behaviorLearningDao().find("ALL", "WAKE_LATENCY").sampleCount).isEqualTo(6);
        assertThat(db.behaviorLearningDao().find("ALL", "PREP_DURATION")).isNull();
        assertThat(db.getOpenHelper().getReadableDatabase().getVersion()).isEqualTo(14);
        // 强制读取新表，确保 v12→v13 并未被破坏性重建掩盖。
        try (Cursor cursor = db.getOpenHelper().getReadableDatabase().query("SELECT * FROM holiday_cache")) {
            assertThat(cursor.getCount()).isZero();
        }
    }

    private void createLegacyDatabase(int version) throws Exception {
        String schema;
        try (var input = getClass().getResourceAsStream("/db/v13.sql")) {
            assertThat(input).isNotNull();
            schema = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        if (version == 12) {
            schema = schema.replace(", `holidayAware` INTEGER", "")
                    .replaceAll("CREATE TABLE IF NOT EXISTS `holiday_cache`[^;]+;", "");
        }
        try (SQLiteDatabase legacy = context.openOrCreateDatabase("wakewise.db", Context.MODE_PRIVATE, null)) {
            for (String sql : schema.split(";")) {
                if (!sql.isBlank()) legacy.execSQL(sql);
            }
            legacy.execSQL("INSERT INTO alarms (id, enabled, nextTriggerAt, createdAt, updatedAt) "
                    + "VALUES ('alarm-1', 1, 3000, 1000, 1000)");
            legacy.execSQL("INSERT INTO alarm_rules VALUES ('rule-1', 'alarm-1', 30, 40, 30, 10, 0, 1, 5, 2)");
            legacy.execSQL("INSERT INTO scheduled_alarms (planId, alarmId, wakeAtMillis, targetAtMillis, kind, exact) "
                    + "VALUES ('plan-1', 'alarm-1', 3000, 6000000, 0, 1)");
            legacy.execSQL("INSERT INTO decision_history (id, planId, alarmId, baselineAt, recommendedAt, targetAt, "
                    + "effectiveAt, status, deltaMinutes, lateProbabilityBefore, lateProbabilityAfter, riskScore, "
                    + "confidence, createdAt, updatedAt) VALUES "
                    + "('decision-1', 'plan-1', 'alarm-1', 3000, 3000, 6000000, 3000, 'ARMED', 0, 0.2, 0.1, 0, 0.9, 1000, 1000)");
            legacy.execSQL("INSERT INTO wake_history (id, alarmId, planId, scheduledAt, triggeredAt, dismissedAt, "
                    + "leftHomeAt, arrivedAt, snoozeCount, createdAt) VALUES "
                    + "('history-1', 'alarm-1', 'plan-1', 3000, 3000, 243000, 2043000, 4443000, 0, 1000)");
            legacy.execSQL("INSERT INTO device_events (id, eventId, planId, type, occurredAt, receivedAt) VALUES "
                    + "('device-1', 'event-1', 'plan-1', 'USER_LEFT_HOME', 2043000, 2043000)");
            insertLearning(legacy, "wake", "ALL", "WAKE_LATENCY", 6.0, "SHRINK_V1");
            insertLearning(legacy, "prep", "ALL", "PREP_DURATION", 1.8, "PREP_SHRINK_V1");
            insertLearning(legacy, "commute-1", "ALARM:alarm-1", "COMMUTE_DURATION", 1.6, "COMMUTE_SHRINK_V1");
            insertLearning(legacy, "commute-2", "ALARM:alarm-2", "COMMUTE_DURATION", 1.7, "COMMUTE_SHRINK_V1");
            insertLearning(legacy, "commute-all", "ALL", "COMMUTE_DURATION", 1.9, "COMMUTE_SHRINK_V1");
            insertLearning(legacy, "other", "ALL", "OTHER_FEATURE", 2.0, "OTHER_V1");
            legacy.setVersion(version);
        }
    }

    private void insertLearning(SQLiteDatabase legacy, String id, String segment, String feature,
                                double estimate, String algorithm) {
        legacy.execSQL("INSERT INTO behavior_learning VALUES (?, ?, ?, ?, 4.0, 6, 4443000, ?)",
                new Object[]{id, segment, feature, estimate, algorithm});
    }

    private void resetSingletons() throws Exception {
        for (Class<?> type : new Class<?>[]{Wiring.class, LocalAlarmStore.class}) {
            var field = type.getDeclaredField("instance");
            field.setAccessible(true);
            field.set(null, null);
        }
    }
}
