-- V6：高德实况天气缓存（extensions=base，30 分钟 TTL）
-- 定位是纯展示增强（"此刻天气"），Open-Meteo 继续管预报与决策，本表不参与 WeatherRisk。
-- 字段为高德原样字符串（真实响应数字字段是字符串，如 "5"）；reporttime 不落库，
-- 时效由 expires_at 保证；行内冗余存 adcode，过期重拉时复用免一次 geocode。
CREATE TABLE live_weather_cache (
    id            VARCHAR(26)   NOT NULL PRIMARY KEY,
    city          VARCHAR(80)   NOT NULL COMMENT '缓存键：用户城市名（与 user_account.city 同宽）',
    adcode        VARCHAR(8)    NOT NULL COMMENT '行政区划代码（过期重拉复用）',
    weather       VARCHAR(16)   NOT NULL COMMENT '天气现象（汉字，如 小雨）',
    temperature_c VARCHAR(16)   NOT NULL COMMENT '气温字符串（高德原样）',
    humidity      VARCHAR(16)   NOT NULL,
    wind_direction VARCHAR(16)  NOT NULL,
    wind_power    VARCHAR(16)   NOT NULL,
    observed_at   DATETIME(3)   NOT NULL,
    expires_at    DATETIME(3)   NOT NULL,
    created_at    DATETIME(3)   NOT NULL,
    KEY idx_live_weather (city, expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
