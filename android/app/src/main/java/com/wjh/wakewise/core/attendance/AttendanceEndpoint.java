package com.wjh.wakewise.core.attendance;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Optional;

/**
 * 考勤数据源端口（钉钉/飞书预留扩展点）：
 * 「某用户某日的最早上班打卡时间」——映射为该日计划的 USER_ARRIVED（到达时间），
 * 与 WiFi 到达检测互为兜底（谁先来用谁）。
 *
 * 实现约定：凭据缺失 / 网络 / 解析失败一律 empty，绝不抛异常（增强链路，闹钟不能挂）。
 */
public interface AttendanceEndpoint {

    Optional<LocalDateTime> earliestCheckin(LocalDate date);

    /** 端点名称（设置页状态展示与日志用）。 */
    String name();
}
