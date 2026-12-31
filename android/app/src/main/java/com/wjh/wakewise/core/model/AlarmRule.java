package com.wjh.wakewise.core.model;

/**
 * 闹钟规则（自 backend/domain/alarm 移植的纯 POJO，剥离 JPA；B 类阶段再映射 Room entity）。
 */
public class AlarmRule {

    private String id;

    private String alarmId;

    private int prepDurationMin = 30;

    private int commuteMinutes = 0;

    private int maxAdvanceMin = 30;

    /** 计划变化成本阈值（分钟）：无雨时提前量低于此值不调整（保持原计划）。0 = 任何有效提前都执行。 */
    private int minAdjustMin = 10;

    private int maxDelayMin = 10;

    private boolean allowAutoDelay = false;

    private int automationLevel = 1;

    private int snoozeIntervalMin = 5;

    private int maxSnoozeCount = 2;

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getAlarmId() { return alarmId; }
    public void setAlarmId(String alarmId) { this.alarmId = alarmId; }
    public int getPrepDurationMin() { return prepDurationMin; }
    public void setPrepDurationMin(int prepDurationMin) { this.prepDurationMin = prepDurationMin; }
    public int getCommuteMinutes() { return commuteMinutes; }
    public void setCommuteMinutes(int commuteMinutes) { this.commuteMinutes = commuteMinutes; }
    public int getMaxAdvanceMin() { return maxAdvanceMin; }
    public void setMaxAdvanceMin(int maxAdvanceMin) { this.maxAdvanceMin = maxAdvanceMin; }
    public int getMinAdjustMin() { return minAdjustMin; }
    public void setMinAdjustMin(int minAdjustMin) { this.minAdjustMin = minAdjustMin; }
    public int getMaxDelayMin() { return maxDelayMin; }
    public void setMaxDelayMin(int maxDelayMin) { this.maxDelayMin = maxDelayMin; }
    public boolean isAllowAutoDelay() { return allowAutoDelay; }
    public void setAllowAutoDelay(boolean allowAutoDelay) { this.allowAutoDelay = allowAutoDelay; }
    public int getAutomationLevel() { return automationLevel; }
    public void setAutomationLevel(int automationLevel) { this.automationLevel = automationLevel; }
    public int getSnoozeIntervalMin() { return snoozeIntervalMin; }
    public void setSnoozeIntervalMin(int snoozeIntervalMin) { this.snoozeIntervalMin = snoozeIntervalMin; }
    public int getMaxSnoozeCount() { return maxSnoozeCount; }
    public void setMaxSnoozeCount(int maxSnoozeCount) { this.maxSnoozeCount = maxSnoozeCount; }
}
