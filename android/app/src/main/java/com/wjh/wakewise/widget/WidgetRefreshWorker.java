package com.wjh.wakewise.widget;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import com.wjh.wakewise.core.model.UserProfile;
import com.wjh.wakewise.core.weather.OutfitAdvisor;
import com.wjh.wakewise.core.weather.WeatherRisk;
import com.wjh.wakewise.data.LocalAlarmStore;
import com.wjh.wakewise.data.local.WeatherSnapshotEntity;
import com.wjh.wakewise.domain.CachedWeatherSource;
import com.wjh.wakewise.domain.Wiring;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/**
 * 小组件刷新 Worker：读天气快照缓存（或按需拉一次 Open-Meteo）→ OutfitAdvisor →
 * 渲染 RemoteViews。任何失败显示缓存值或中性占位，绝不崩。
 */
public class WidgetRefreshWorker extends Worker {

    public static final String KEY_PULL_NETWORK = "pullNetwork";
    private static final int WINDOW_START_HOUR = 5;

    public WidgetRefreshWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    @NonNull
    @Override
    public Result doWork() {
        Context context = getApplicationContext();
        // 桌面没有组件时直接退出：省掉每日任务里的天气拉取（用户移除组件后不再空转）
        if (!OutfitWidgetProvider.hasWidget(context)) {
            return Result.success();
        }
        try {
            Wiring wiring = Wiring.get(context);
            UserProfile user = wiring.loadProfile(context);
            ZoneId zone = ZoneId.of(user.getTimezone());
            LocalDate tomorrow = LocalDate.now(zone).plusDays(1);
            WeatherRisk risk = loadRisk(context, user, zone, tomorrow,
                    getInputData().getBoolean(KEY_PULL_NETWORK, false));
            OutfitWidgetProvider.render(context, buildContent(risk, tomorrow, zone));
            return Result.success();
        } catch (Exception e) {
            return Result.success(); // 组件刷新失败不重试，保持旧内容
        }
    }

    /** 先读快照缓存；pullNetwork 且缓存未命中时才走网络。 */
    private WeatherRisk loadRisk(Context context, UserProfile user, ZoneId zone,
                                 LocalDate targetDate, boolean pullNetwork) {
        if (user.getCity() == null || user.getCity().isBlank()) {
            return WeatherRisk.unavailable();
        }
        long windowStart = targetDate.atTime(WINDOW_START_HOUR, 0).atZone(zone).toInstant().toEpochMilli();
        WeatherSnapshotEntity cached = LocalAlarmStore.get(context).weatherSnapshotDao()
                .findFresh(user.getCity(), windowStart, System.currentTimeMillis());
        if (cached != null) {
            return com.wjh.wakewise.data.local.CoreMappers.toWeatherRisk(cached);
        }
        if (!pullNetwork) {
            return WeatherRisk.unavailable();
        }
        try {
            return new CachedWeatherSource(LocalAlarmStore.get(context))
                    .morningRisk(user, targetDate, zone);
        } catch (Exception e) {
            return WeatherRisk.unavailable();
        }
    }

    static OutfitWidgetProvider.WidgetContent buildContent(WeatherRisk risk, LocalDate date, ZoneId zone) {
        if (risk == null || !risk.available()) {
            return new OutfitWidgetProvider.WidgetContent(
                    "知晨 · 穿搭", "暂无天气数据", "打开 App 或点刷新获取", "");
        }
        OutfitAdvisor.Result advice = OutfitAdvisor.advise(risk);
        // 摘要：衣着主体一句话 + 第一条附加提示（风力或降水优先）
        StringBuilder detail = new StringBuilder(advice.summary() == null ? "" : advice.summary());
        List<OutfitAdvisor.Advice> items = advice.items();
        for (OutfitAdvisor.Advice item : items) {
            if (!OutfitAdvisor.KIND_CLOTHING.equals(item.kind())) {
                if (detail.length() > 0) {
                    detail.append('\n');
                }
                detail.append(item.text());
                break;
            }
        }
        String footer = String.format(Locale.US, "明早 %.0f°C（体感 %.0f°C）",
                risk.temperatureC(), risk.apparentTemperatureC());
        if (risk.windLevel() >= 2) {
            footer += " · 风力 " + risk.windLevel() + " 级";
        }
        String label = "知晨 · " + DateTimeFormatter.ofPattern("M月d日").format(date) + " 穿搭";
        return new OutfitWidgetProvider.WidgetContent(label, advice.title(), detail.toString(), footer);
    }
}
