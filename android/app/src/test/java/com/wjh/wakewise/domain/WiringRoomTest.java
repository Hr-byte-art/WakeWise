package com.wjh.wakewise.domain;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;

import androidx.room.Room;
import androidx.test.core.app.ApplicationProvider;

import com.wjh.wakewise.data.LocalAlarmStore;
import com.wjh.wakewise.data.local.DecisionHistoryEntity;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.Timeout;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 走真实 Wiring/Room/SQLite：观测事务状态，并从独立连接核对校准时事件已经可见。 */
@RunWith(RobolectricTestRunner.class)
// 普通 Application 避免启动预热线程与测试数据库注入竞争。
@Config(sdk = 34, application = android.app.Application.class)
public class WiringRoomTest {
    // 与生产调用约定一致，在工作线程使用 Wiring/Room。
    @Rule
    public final Timeout workerTimeout = Timeout.seconds(30);

    private Context context;
    private LocalAlarmStore db;
    private Wiring wiring;
    private Instant firedAt;
    private Instant dismissedAt;
    private Instant leftAt;
    private final List<Boolean> calibrationTransactions = new ArrayList<>();
    private final List<Integer> committedEventCounts = new ArrayList<>();
    private boolean failPrepRead;
    private String watchedEvent;

    @Before
    public void setUp() throws Exception {
        context = ApplicationProvider.getApplicationContext();
        context.deleteDatabase("wakewise.db");
        resetSingletons();
        db = Room.databaseBuilder(context, LocalAlarmStore.class, "wakewise.db")
                .setQueryCallback((sql, args) -> {
                    if (sql.startsWith("SELECT * FROM wake_history WHERE") && sql.contains("IS NOT NULL")) {
                        calibrationTransactions.add(db.inTransaction());
                        if (watchedEvent != null) {
                            try (SQLiteDatabase observer = SQLiteDatabase.openDatabase(
                                    context.getDatabasePath("wakewise.db").getPath(), null, SQLiteDatabase.OPEN_READONLY);
                                 Cursor cursor = observer.rawQuery(
                                         "SELECT COUNT(*) FROM device_events WHERE eventId = ?", new String[]{watchedEvent})) {
                                cursor.moveToFirst();
                                committedEventCounts.add(cursor.getInt(0));
                            }
                        }
                        if (failPrepRead && sql.contains("prepConfiguredMin > 0")) {
                            throw new SQLiteException("测试注入：准备样本查询失败");
                        }
                    }
                }, Runnable::run)
                .build();
        var field = LocalAlarmStore.class.getDeclaredField("instance");
        field.setAccessible(true);
        field.set(null, db);
        wiring = Wiring.get(context);
        var storeField = RoomStore.class.getDeclaredField("db");
        storeField.setAccessible(true);
        assertThat(storeField.get(wiring.store)).as("Wiring 必须使用当前测试数据库").isSameAs(db);
        firedAt = Instant.now().minusSeconds(7200);
        dismissedAt = firedAt.plusSeconds(240);
        leftAt = dismissedAt.plusSeconds(1800);
        DecisionHistoryEntity plan = new DecisionHistoryEntity();
        plan.id = "decision-1";
        plan.planId = "plan-1";
        plan.alarmId = "alarm-1";
        plan.baselineAt = firedAt.toEpochMilli();
        plan.recommendedAt = firedAt.toEpochMilli();
        plan.targetAt = firedAt.plusSeconds(7200).toEpochMilli();
        plan.createdAt = firedAt.minusSeconds(60).toEpochMilli();
        plan.updatedAt = plan.createdAt;
        plan.status = "ARMED";
        plan.prepConfiguredMin = 30;
        plan.commuteConfiguredMin = 40;
        db.decisionHistoryDao().insert(plan);
    }

    @After
    public void tearDown() throws Exception {
        if (db != null) db.close();
        resetSingletons();
        context.deleteDatabase("wakewise.db");
    }

    @Test
    public void recalibrationSeesCommittedEventFromAnotherConnection() {
        dismissAlarm();
        calibrationTransactions.clear();
        watchedEvent = "left-1";

        wiring.recordDeviceEvent("left-1", "plan-1", "USER_LEFT_HOME", leftAt.toString(), "MANUAL");

        assertThat(calibrationTransactions).as("校准必须在事件事务提交后执行").containsExactly(false);
        assertThat(committedEventCounts).containsExactly(1);
        assertThat(db.behaviorLearningDao().find("ALL", "PREP_DURATION").sampleCount).isEqualTo(1);
        var history = db.wakeHistoryDao().findByPlanId("plan-1");
        assertThat(history.prepConfiguredMin).isEqualTo(30);
        assertThat(history.commuteConfiguredMin).isEqualTo(40);
        assertThat(history.leftHomeAt).isEqualTo(leftAt.toEpochMilli());
        assertThat(history.leftHomeSource).isEqualTo("MANUAL");
    }

    @Test
    public void duplicateEventDoesNotQueryOrOverwriteCalibration() {
        dismissAlarm();
        wiring.recordDeviceEvent("left-1", "plan-1", "USER_LEFT_HOME", leftAt.toString(), "MANUAL");
        db.getOpenHelper().getWritableDatabase().execSQL(
                "UPDATE behavior_learning SET estimate = 9.0, sampleCount = 99 WHERE featureKey = 'PREP_DURATION'");
        calibrationTransactions.clear();

        wiring.recordDeviceEvent("left-1", "plan-1", "USER_LEFT_HOME", leftAt.plusSeconds(60).toString(), "WIFI_AUTO");

        assertThat(calibrationTransactions).isEmpty();
        assertThat(db.deviceEventDao().countByEventId("left-1")).isEqualTo(1);
        assertThat(db.behaviorLearningDao().find("ALL", "PREP_DURATION").estimate).isEqualTo(9.0);
        assertThat(db.behaviorLearningDao().find("ALL", "PREP_DURATION").sampleCount).isEqualTo(99);
        assertThat(db.wakeHistoryDao().findByPlanId("plan-1").leftHomeAt).isEqualTo(leftAt.toEpochMilli());
        assertThat(db.wakeHistoryDao().findByPlanId("plan-1").leftHomeSource).isEqualTo("MANUAL");
    }

    @Test
    public void sampleQueryFailureKeepsEventAndNextNewEventRetriesCalibration() {
        dismissAlarm();
        failPrepRead = true;
        watchedEvent = "left-1";

        assertThatCode(() -> wiring.recordDeviceEvent(
                "left-1", "plan-1", "USER_LEFT_HOME", leftAt.toString(), "MANUAL")).doesNotThrowAnyException();

        assertThat(committedEventCounts).containsExactly(1);
        assertThat(db.deviceEventDao().countByEventId("left-1")).isEqualTo(1);
        assertThat(db.wakeHistoryDao().findByPlanId("plan-1").leftHomeAt).isEqualTo(leftAt.toEpochMilli());
        assertThat(db.behaviorLearningDao().find("ALL", "PREP_DURATION")).isNull();
        failPrepRead = false;
        wiring.recordDeviceEvent("left-2", "plan-1", "USER_LEFT_HOME", leftAt.plusSeconds(60).toString(), "WIFI_AUTO");
        assertThat(db.behaviorLearningDao().find("ALL", "PREP_DURATION").sampleCount).isEqualTo(1);
        assertThat(db.wakeHistoryDao().findByPlanId("plan-1").leftHomeSource).isEqualTo("MANUAL");
    }

    @Test
    public void calibrationWriteFailureKeepsEventAndHistoryCommitted() {
        dismissAlarm();
        db.getOpenHelper().getWritableDatabase().execSQL(
                "CREATE TRIGGER reject_calibration BEFORE INSERT ON behavior_learning "
                        + "WHEN NEW.featureKey = 'PREP_DURATION' BEGIN SELECT RAISE(ABORT, '测试注入：校准写入失败'); END");
        watchedEvent = "left-1";

        assertThatCode(() -> wiring.recordDeviceEvent(
                "left-1", "plan-1", "USER_LEFT_HOME", leftAt.toString(), "WIFI_AUTO")).doesNotThrowAnyException();

        assertThat(committedEventCounts).containsExactly(1);
        assertThat(db.deviceEventDao().countByEventId("left-1")).isEqualTo(1);
        assertThat(db.wakeHistoryDao().findByPlanId("plan-1").leftHomeSource).isEqualTo("WIFI_AUTO");
        assertThat(db.behaviorLearningDao().find("ALL", "PREP_DURATION")).isNull();
        db.getOpenHelper().getWritableDatabase().execSQL("DROP TRIGGER reject_calibration");
        wiring.recordDeviceEvent("left-2", "plan-1", "USER_LEFT_HOME", leftAt.plusSeconds(60).toString(), "MANUAL");
        assertThat(db.behaviorLearningDao().find("ALL", "PREP_DURATION").sampleCount).isEqualTo(1);
        assertThat(db.wakeHistoryDao().findByPlanId("plan-1").leftHomeSource).isEqualTo("WIFI_AUTO");
    }

    @Test
    public void eventWriteFailureRollsBackHistoryAndPlanWithoutRecalibrating() {
        db.getOpenHelper().getWritableDatabase().execSQL(
                "CREATE TRIGGER reject_event BEFORE INSERT ON device_events "
                        + "BEGIN SELECT RAISE(ABORT, '测试注入：事件写入失败'); END");

        assertThatThrownBy(() -> wiring.recordDeviceEvent(
                "dismissed-1", "plan-1", "ALARM_DISMISSED", dismissedAt.toString())).isInstanceOf(SQLiteException.class);

        assertThat(db.decisionHistoryDao().findByPlanId("plan-1").status).isEqualTo("ARMED");
        assertThat(db.wakeHistoryDao().findByPlanId("plan-1")).isNull();
        assertThat(db.deviceEventDao().countByEventId("dismissed-1")).isZero();
        assertThat(db.behaviorLearningDao().find("ALL", "WAKE_LATENCY")).isNull();
        assertThat(calibrationTransactions).isEmpty();
    }

    @Test
    public void unknownEventOnlyPersistsStreamWithoutRecalibrating() {
        wiring.recordDeviceEvent("unknown-1", "plan-1", "UNKNOWN_EVENT", firedAt.toString());

        assertThat(db.deviceEventDao().countByEventId("unknown-1")).isEqualTo(1);
        assertThat(db.wakeHistoryDao().findByPlanId("plan-1")).isNull();
        assertThat(db.decisionHistoryDao().findByPlanId("plan-1").status).isEqualTo("ARMED");
        assertThat(calibrationTransactions).isEmpty();
    }

    private void dismissAlarm() {
        wiring.recordDeviceEvent("fired-1", "plan-1", "ALARM_FIRED", firedAt.toString());
        wiring.recordDeviceEvent("dismissed-1", "plan-1", "ALARM_DISMISSED", dismissedAt.toString());
    }

    private void resetSingletons() throws Exception {
        for (Class<?> type : new Class<?>[]{Wiring.class, LocalAlarmStore.class}) {
            var field = type.getDeclaredField("instance");
            field.setAccessible(true);
            field.set(null, null);
        }
    }
}
