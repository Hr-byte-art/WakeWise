package com.wjh.wakewise.domain;

import com.wjh.wakewise.core.alarm.ChinaHolidayCalendar;
import com.wjh.wakewise.core.alarm.HolidayApiParser;
import com.wjh.wakewise.data.local.HolidayCacheDao;
import com.wjh.wakewise.data.local.HolidayCacheEntity;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 节假日表手动在线刷新（增强链路：任何失败只返回 ok=false，绝不影响排程主链路）。
 *
 * 数据源 NateScarlet/holiday-cn（已与官方通知逐日核对零差异）；
 * 请求当年（内置表若已覆盖当年则跳过该年、只请求表外年份——但手动刷新
 * 也允许强制覆盖缓存段，语义简单化：每年都请求，成功即整年覆盖写缓存）。
 * 须在工作线程调用（与 CachedLiveWeatherSource 同约束，镜像 AmapClient 的 OkHttp 用法）。
 */
public class HolidayTableRefresher {

    /** 数据源：NateScarlet/holiday-cn 每年一个 JSON（抓取国务院公告自动生成）。 */
    static final String DEFAULT_BASE =
            "https://raw.githubusercontent.com/NateScarlet/holiday-cn/master/";

    private static final OkHttpClient CLIENT = new OkHttpClient.Builder()
            .callTimeout(java.time.Duration.ofSeconds(10))
            .connectTimeout(java.time.Duration.ofSeconds(10))
            .readTimeout(java.time.Duration.ofSeconds(10))
            .build();

    private final HolidayCacheDao dao;
    private final String baseUrl;

    /** 生产装配（默认数据源）。 */
    public HolidayTableRefresher(HolidayCacheDao dao) {
        this(dao, DEFAULT_BASE);
    }

    /** 测试注入用。 */
    HolidayTableRefresher(HolidayCacheDao dao, String baseUrl) {
        this.dao = dao;
        this.baseUrl = baseUrl;
    }

    /** 刷新结果：ok=false 时 message 为中文提示（直接可 Toast）。 */
    public record RefreshResult(boolean ok, int updatedThroughYear, String message) {
    }

    /**
     * 需要请求的年份区间：当年起、直到内置表覆盖年 + 1，且**永远至少含当年**。
     * 独立成纯函数便于单测"内置表落后多年"的边界（设备年份不可注入，见 RefreshYearsTest）。
     */
    static List<Integer> yearsToRefresh(int currentYear, int throughYear) {
        int last = Math.max(throughYear + 1, currentYear);
        List<Integer> years = new ArrayList<>();
        for (int y = currentYear; y <= last; y++) {
            years.add(y);
        }
        return years;
    }

    /**
     * 拉取当年 + 内置表外的年份（至少当年），成功年份整年覆盖写缓存。
     * 口径校验失败/网络失败的年份直接跳过；全部失败 → ok=false。
     */
    public RefreshResult refresh() {
        int currentYear = java.time.LocalDate.now().getYear();
        int throughYear = ChinaHolidayCalendar.coveredThroughYear().orElse(currentYear - 1);
        List<Integer> years = yearsToRefresh(currentYear, throughYear);
        int maxUpdated = Integer.MIN_VALUE;
        List<String> updated = new ArrayList<>();
        for (int year : years) {
            Optional<HolidayApiParser.YearData> data = fetchYear(year);
            if (data.isPresent()) {
                writeYear(data.get());
                updated.add(String.valueOf(year));
                maxUpdated = Math.max(maxUpdated, year);
            }
        }
        if (updated.isEmpty()) {
            return new RefreshResult(false, 0, "刷新失败，继续使用当前规则");
        }
        return new RefreshResult(true, maxUpdated,
                "已更新至 " + maxUpdated + " 年（" + String.join("、", updated) + "）");
    }

    /** 单年拉取 + 口径校验（失败 empty，不写任何缓存）。 */
    private Optional<HolidayApiParser.YearData> fetchYear(int year) {
        try {
            Request request = new Request.Builder()
                    .url(baseUrl + year + ".json")
                    .get()
                    .build();
            try (Response response = CLIENT.newCall(request).execute()) {
                if (!response.isSuccessful()) {
                    return Optional.empty();
                }
                try (ResponseBody body = response.body()) {
                    if (body == null) {
                        return Optional.empty();
                    }
                    return HolidayApiParser.parse(body.string(), year);
                }
            }
        } catch (IOException e) {
            return Optional.empty();
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    /** 整年覆盖写（DAO @Transaction 默认方法，失败不抛——写失败仅损失缓存）。 */
    private void writeYear(HolidayApiParser.YearData data) {
        try {
            List<HolidayCacheEntity> rows = new ArrayList<>();
            for (Map.Entry<java.time.LocalDate, ChinaHolidayCalendar.DayType> e
                    : data.days().entrySet()) {
                rows.add(new HolidayCacheEntity(
                        e.getKey().toString(), e.getValue().name()));
            }
            dao.replaceYear(String.valueOf(data.year()), rows);
        } catch (Exception ignored) {
            // 缓存 only
        }
    }
}
