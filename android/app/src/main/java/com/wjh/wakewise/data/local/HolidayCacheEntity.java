package com.wjh.wakewise.data.local;

import androidx.annotation.NonNull;
import androidx.room.Entity;
import androidx.room.PrimaryKey;

/**
 * 节假日缓存表（在线刷新写入，镜像 WardrobeEntities.OutfitFeedbackEntity 的
 * date-as-ISO-string 惯例——全库无 TypeConverters，不为一张表引入）。
 *
 * date 为主键（yyyy-MM-dd）；dayType 为 "HOLIDAY"/"SWAPPED_WORKDAY" 字符串。
 * 整年覆盖写：刷新成功按年 delete+insert，同一年的数据要么内置、要么缓存最新版，不混。
 */
@Entity(tableName = "holiday_cache")
public class HolidayCacheEntity {

    @PrimaryKey
    @NonNull
    public String date;

    /** "HOLIDAY"（法定节假日）/ "SWAPPED_WORKDAY"（调休补班日）。 */
    public String dayType;

    public HolidayCacheEntity() {
    }

    public HolidayCacheEntity(@NonNull String date, @NonNull String dayType) {
        this.date = date;
        this.dayType = dayType;
    }
}
