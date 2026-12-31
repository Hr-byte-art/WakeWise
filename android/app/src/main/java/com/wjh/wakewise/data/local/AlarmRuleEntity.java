package com.wjh.wakewise.data.local;

import androidx.annotation.NonNull;
import androidx.room.Entity;
import androidx.room.Index;
import androidx.room.PrimaryKey;

/**
 * 闹钟规则表（自 backend JPA AlarmRule 剥离，单机版去 userId）。
 */
@Entity(tableName = "alarm_rules",
        indices = @Index(value = "alarmId", unique = true))
public class AlarmRuleEntity {

    @PrimaryKey
    @NonNull
    public String id;

    @NonNull
    public String alarmId;

    public int prepDurationMin = 30;

    public int commuteMinutes = 0;

    public int maxAdvanceMin = 30;

    /** 计划变化成本阈值（分钟）：无雨时提前量低于此值不调整；0 = 任何有效提前都执行。 */
    public int minAdjustMin = 10;

    public int maxDelayMin = 10;

    public boolean allowAutoDelay = false;

    public int automationLevel = 1;

    public int snoozeIntervalMin = 5;

    public int maxSnoozeCount = 2;
}
