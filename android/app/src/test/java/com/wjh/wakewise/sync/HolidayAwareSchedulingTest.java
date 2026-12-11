package com.wjh.wakewise.sync;

import com.wjh.wakewise.core.alarm.ChinaHolidayCalendar;
import com.wjh.wakewise.core.alarm.Recurrence;
import com.wjh.wakewise.data.local.HolidayCacheDao;
import com.wjh.wakewise.data.local.HolidayCacheEntity;

import org.junit.Test;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 排程接入节假日感知的纯函数级测试：loadHolidayOverrides 转换 + 调用点传参语义复测。
 * （in-memory Room 在纯 JVM 测试里需要 robolectric——项目测试全为纯 JVM，
 * 故 DAO 转换用可注入假 DAO 夹具验证同一逻辑。）
 */
public class HolidayAwareSchedulingTest {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final LocalTime TIME = LocalTime.of(7, 30);
    private static final EnumSet<DayOfWeek> DAYS_MO_FR =
            EnumSet.of(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY,
                    DayOfWeek.THURSDAY, DayOfWeek.FRIDAY);

    /** 内存假 DAO（仅 listAll 有数据，其余方法抛错——loadHolidayOverrides 只读）。 */
    private static class FakeDao implements HolidayCacheDao {
        final List<HolidayCacheEntity> rows;

        FakeDao(List<HolidayCacheEntity> rows) {
            this.rows = rows;
        }

        @Override
        public List<HolidayCacheEntity> listAll() {
            return rows;
        }

        @Override
        public List<HolidayCacheEntity> listRange(String from, String to) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void deleteRange(String from, String to) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void insertAll(List<HolidayCacheEntity> rows) {
            throw new UnsupportedOperationException();
        }
    }

    @Test
    public void 缓存行转overrides_Map口径正确() {
        List<HolidayCacheEntity> rows = List.of(
                new HolidayCacheEntity("2028-01-01", "HOLIDAY"),
                new HolidayCacheEntity("2028-01-03", "HOLIDAY"),
                new HolidayCacheEntity("2028-01-29", "SWAPPED_WORKDAY"));
        Map<LocalDate, ChinaHolidayCalendar.DayType> overrides =
                PlanSyncWorker.loadHolidayOverrides(new FakeDao(rows));
        assertThat(overrides).hasSize(3);
        assertThat(overrides.get(LocalDate.of(2028, 1, 1)))
                .isEqualTo(ChinaHolidayCalendar.DayType.HOLIDAY);
        assertThat(overrides.get(LocalDate.of(2028, 1, 29)))
                .isEqualTo(ChinaHolidayCalendar.DayType.SWAPPED_WORKDAY);
    }

    @Test
    public void 空缓存表返回null() {
        assertThat(PlanSyncWorker.loadHolidayOverrides(new FakeDao(List.of()))).isNull();
    }

    @Test
    public void 调用点语义_工作日闹钟补班周六命中() {
        // 排程链路最终落到的重载（PlanSyncWorker.nextOccurrenceMillis 内部同款调用形态）
        Instant result = Recurrence.nextOccurrence(
                DAYS_MO_FR, Boolean.TRUE, TIME, ZONE,
                LocalDate.of(2026, 2, 13).atTime(18, 0).atZone(ZONE).toInstant(), null);
        assertThat(result)
                .isEqualTo(LocalDate.of(2026, 2, 14).atTime(TIME).atZone(ZONE).toInstant());
    }

    @Test
    public void overrides注入改变跨边界结果() {
        Instant after = LocalDate.of(2027, 12, 31).atTime(18, 0).atZone(ZONE).toInstant();
        // 无 overrides：2028-01-03（表外降级字面周一）
        assertThat(Recurrence.nextOccurrence(DAYS_MO_FR, Boolean.TRUE, TIME, ZONE, after, null))
                .isEqualTo(LocalDate.of(2028, 1, 3).atTime(TIME).atZone(ZONE).toInstant());
        // 有 overrides：2028-01-01 与 01-03 都被标为假期 → 01-04
        Map<LocalDate, ChinaHolidayCalendar.DayType> overrides = new HashMap<>();
        overrides.put(LocalDate.of(2028, 1, 1), ChinaHolidayCalendar.DayType.HOLIDAY);
        overrides.put(LocalDate.of(2028, 1, 3), ChinaHolidayCalendar.DayType.HOLIDAY);
        assertThat(Recurrence.nextOccurrence(DAYS_MO_FR, Boolean.TRUE, TIME, ZONE, after, overrides))
                .isEqualTo(LocalDate.of(2028, 1, 4).atTime(TIME).atZone(ZONE).toInstant());
    }
}
