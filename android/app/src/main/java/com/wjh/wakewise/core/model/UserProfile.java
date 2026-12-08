package com.wjh.wakewise.core.model;

import java.math.BigDecimal;

/**
 * 本地用户画像（自 backend UserAccount 移植）：单机版无注册/登录，
 * 只保留决策链需要的画像字段——时区/城市/常驻地址/风险偏好。
 */
public class UserProfile {

    public enum RiskPreference { BALANCED, CONSERVATIVE, SLEEP_FIRST }

    private String displayName;

    private String timezone = "Asia/Shanghai";

    private String locale = "zh-CN";

    private String city;

    /** 常驻地址（家）文本与地理编码坐标缓存（真实 ETA 的起点）。 */
    private String homeAddress;

    private BigDecimal homeLng;

    private BigDecimal homeLat;

    private RiskPreference riskPreference = RiskPreference.BALANCED;

    private int automationLevel = 1;

    /** 常穿主色（调色板中文名，如"藏青"）；null 表示未设置，穿搭卡片不给配色提示。 */
    private String mainColor;

    /** 场合偏好代码（COMMUTE/SPORT）；null 表示日常（无场合调整）。 */
    private String occasion;

    public String getDisplayName() { return displayName; }
    public void setDisplayName(String displayName) { this.displayName = displayName; }
    public String getTimezone() { return timezone; }
    public void setTimezone(String timezone) { this.timezone = timezone; }
    public String getLocale() { return locale; }
    public void setLocale(String locale) { this.locale = locale; }
    public String getCity() { return city; }
    public void setCity(String city) { this.city = city; }
    public String getHomeAddress() { return homeAddress; }
    public void setHomeAddress(String homeAddress) { this.homeAddress = homeAddress; }
    public BigDecimal getHomeLng() { return homeLng; }
    public void setHomeLng(BigDecimal homeLng) { this.homeLng = homeLng; }
    public BigDecimal getHomeLat() { return homeLat; }
    public void setHomeLat(BigDecimal homeLat) { this.homeLat = homeLat; }
    public RiskPreference getRiskPreference() { return riskPreference; }
    public void setRiskPreference(RiskPreference riskPreference) { this.riskPreference = riskPreference; }
    public String getMainColor() { return mainColor; }
    public String getOccasion() { return occasion; }
    public void setOccasion(String occasion) { this.occasion = occasion; }
    public void setMainColor(String mainColor) { this.mainColor = mainColor; }
    public int getAutomationLevel() { return automationLevel; }
    public void setAutomationLevel(int automationLevel) { this.automationLevel = automationLevel; }
}
