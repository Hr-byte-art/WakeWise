package com.wjh.wakewise.data.local;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.Query;
import androidx.room.Transaction;

import java.util.ArrayList;
import java.util.List;

/** 节假日缓存 DAO（date 均为 yyyy-MM-dd 字符串，与实体列同构）。 */
@Dao
public interface HolidayCacheDao {

    @Query("SELECT * FROM holiday_cache")
    List<HolidayCacheEntity> listAll();

    /** 该年段内全部缓存行（边界含端点）。 */
    @Query("SELECT * FROM holiday_cache WHERE date >= :from AND date <= :to ORDER BY date")
    List<HolidayCacheEntity> listRange(String from, String to);

    @Query("DELETE FROM holiday_cache WHERE date >= :from AND date <= :to")
    void deleteRange(String from, String to);

    @Insert
    void insertAll(List<HolidayCacheEntity> rows);

    /** 整年覆盖写（事务内 delete+insert，避免半张表）。 */
    @Transaction
    default void replaceYear(String year, List<HolidayCacheEntity> rows) {
        deleteRange(year + "-01-01", year + "-12-31");
        List<HolidayCacheEntity> yearRows = new ArrayList<>();
        for (HolidayCacheEntity row : rows) {
            if (row.date.startsWith(year)) {
                yearRows.add(row);
            }
        }
        insertAll(yearRows);
    }
}
