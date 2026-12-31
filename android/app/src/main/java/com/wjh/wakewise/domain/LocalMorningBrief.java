package com.wjh.wakewise.domain;

import android.content.Context;

import com.wjh.wakewise.calendar.TomorrowEventFinder;
import com.wjh.wakewise.core.decision.DecisionEngine;
import com.wjh.wakewise.core.model.Alarm;
import com.wjh.wakewise.core.model.AlarmRule;
import com.wjh.wakewise.core.model.UserProfile;
import com.wjh.wakewise.core.travel.TravelTime;
import com.wjh.wakewise.core.weather.WeatherRisk;
import com.wjh.wakewise.data.local.BehaviorLearningEntity;
import com.wjh.wakewise.data.local.CoreMappers;
import com.wjh.wakewise.data.LocalAlarmStore;
import com.wjh.wakewise.data.LocalDtos.CalibrationDto;
import com.wjh.wakewise.data.LocalDtos.EventDto;
import com.wjh.wakewise.data.LocalDtos;
import com.wjh.wakewise.data.LocalDtos.MorningContextDto;
import com.wjh.wakewise.data.LocalDtos.TrafficDto;
import com.wjh.wakewise.data.LocalDtos.WakePlanDto;
import com.wjh.wakewise.data.LocalDtos.WeatherDto;
import com.wjh.wakewise.data.MorningBriefStore;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/**
 * 本地晨间简报构建（自 backend MorningContextService 移植为本地聚合）：
 * 下一个计划（DISPATCHING/ARMED 最新）+ 建议出门 + 天气摘要 + 首个明日日程 + 校准信息。
 * 复用既有 DTO 形状（MorningContextDto 等），首页/响铃页渲染代码零改动。
 * 输出同时落 MorningBriefStore 缓存，响铃页兜底沿用。
 */
public final class LocalMorningBrief {

    private LocalMorningBrief() {
    }

    /** 聚合本地数据为晨间简报（后台线程调用；任何子链失败降级为缺省）。预报走只读缓存；高德实况链路缓存过期时打网络。 */
    public static MorningContextDto build(Context context) {
        return build(context, false);
    }

    /**
     * @param pullWeather true 时主动拉一次天气预报（首页下拉/进入刷新用），并把结果写回快照缓存；
     *                    false 只读 2h 预报快照缓存（响铃页/组件用）。
     *                    注意实况链路（fetchLiveWeather）不受此开关控制、无条件执行：
     *                    缓存过期时会打高德网络（30min TTL；BYOK key 未配置时零网络）。
     */
    public static MorningContextDto build(Context context, boolean pullWeather) {
        Wiring wiring = Wiring.get(context);
        UserProfile user = wiring.loadProfile(context);
        ZoneId zone = ZoneId.of(user.getTimezone());
        LocalAlarmStore db = LocalAlarmStore.get(context);

        MorningContextDto dto = new MorningContextDto();
        dto.date = LocalDate.now(zone).toString();
        dto.updatedAt = Instant.now().toString();

        // 0. 天气目标日 = 下一个要响的计划的日期（跨假期/周末时是下个工作日，不一定是明天）；
        //    没有活跃计划才回落明天（"明早"）
        LocalDate targetDate = weatherTargetDate(wiring, zone);
        dto.weatherDate = targetDate.toString();
        // 1. 天气先于计划：fillReasons 需要 weatherRisk 才能把"下雨"翻译成
        //    用户第一眼看到的原因（原先顺序导致降水原因丢在因子类原因之后）
        CachedWeatherSource.DayRisk day = pullWeather
                ? pullWeather(wiring, user, zone, context, dto, targetDate)
                : fillWeather(wiring, user, zone, context, dto, targetDate);
        WeatherRisk risk = day.risk();
        dto.weatherRisk = risk;
        // 昨日均值：本次拉到就用本次的；缓存重建时复用上一份简报（天气未变时），避免对比提示闪烁
        Double previous = day.previousApparentC() != null
                ? day.previousApparentC()
                : reusedPreviousApparent(risk, MorningBriefStore.read(context));
        dto.previousApparentC = previous;
        // 1.5 高德实况天气（纯展示增强）：同步查询（build 已在后台线程），
        //     失败（key 未配/网络/解析）一律 null，UI 回落现状，绝不影响闹钟主链路
        dto.liveWeather = fetchLiveWeather(wiring, user, db);
        // 1.6 穿搭建议（天气可用时；纯函数，无额外网络；昨日均值可能为 null，跳过昨对比）
        if (risk != null && risk.available()) {
            // 衣橱单品（手动录入）：读失败当空衣橱，不影响建议主链路
            java.util.List<com.wjh.wakewise.core.weather.OutfitAdvisor.OwnedItem> owned = loadOwned(db);
            dto.outfit = com.wjh.wakewise.core.weather.OutfitAdvisor.advise(
                    risk, previous, user.getMainColor(), user.getOccasion(), owned);
            // 个人穿搭公式：同签名穿≥3 次时在卡片提示（反馈数据缺失则不提示）
            dto.outfitFormula = outfitFormulaOf(dto.outfit, db);
            // 穿搭理由：拉天气路径才调生成器（含 LLM）；只读缓存路径复用缓存/模板现算，不打网络
            dto.outfitReasonsKey = reasonsKey(risk, user.getMainColor());
            if (pullWeather) {
                dto.outfitReasons = wiring.outfitReasoner.generate(
                        risk, dto.outfit, previous, user.getMainColor(), wiring.byok.llmEndpoint());
            } else {
                String reused = reusedOutfitReasons(
                        risk, MorningBriefStore.read(context), user.getMainColor());
                dto.outfitReasons = reused != null ? reused
                        : com.wjh.wakewise.core.weather.OutfitReasoner.joinTemplates(
                                com.wjh.wakewise.core.weather.OutfitReasoner.templateReasons(
                                        risk, dto.outfit, previous, user.getMainColor()));
            }
        }
        // 2. 下一个计划：同闹钟取最新活跃计划（后端 pending 语义）；内含原因装配
        fillPlan(context, wiring, db, dto);
        // 3. 明日首个日程（本地 CalendarProvider，增强链路）
        fillFirstEvent(context, dto);
        // 4. 校准信息
        fillCalibration(db, dto);

        return dto;
    }

    private static void fillPlan(Context context, Wiring wiring, LocalAlarmStore db, MorningContextDto dto) {
        // 首页要展示"待确认的计划"（PROPOSED）——pending() 只含 DISPATCHING，故并查两类
        java.util.List<OfflineDecisionOrchestrator.PlanRow> candidates =
                new java.util.ArrayList<>(wiring.pending());
        candidates.addAll(wiring.store.findPlansByStatus("PROPOSED"));
        candidates.addAll(wiring.store.findPlansByStatus("ARMED"));
        candidates.sort(java.util.Comparator.comparing(
                OfflineDecisionOrchestrator.PlanRow::createdAt).reversed());
        for (OfflineDecisionOrchestrator.PlanRow row : candidates) {
            if ("PROPOSED".equals(row.status()) || "DISPATCHING".equals(row.status())
                    || "ARMED".equals(row.status())) {
                WakePlanDto plan = new WakePlanDto();
                plan.planId = row.planId();
                plan.wakeAt = row.recommendedAt().toString();
                plan.arriveBy = row.targetAt().toString();
                plan.deltaMinutes = row.deltaMinutes();
                plan.explanation = row.explanation();
                plan.requiresConfirmation = "PROPOSED".equals(row.status());
                // PROPOSED 的 delta 归因也要展示（待确认卡片里解释为什么调整）
                // 建议出门：推荐唤醒 + 起床延迟 P90 + 准备 P50（引擎同口径）
                AlarmRule rule = wiring.store.findRuleByAlarmId(row.alarmId());
                if (rule != null) {
                    DecisionEngine engine = new DecisionEngine();
                    Instant leaveBy = engine.leaveBy(rule, row.recommendedAt(),
                            wiring.orchestrator.priorsFor(row.alarmId()));
                    plan.leaveBy = leaveBy.toString();
                }
                dto.wakePlan = plan;
                fillTraffic(context, wiring, db, row, dto);
                fillReasons(db, row, plan, dto);
                return; // pending 已按闹钟去重取最新，第一条即最近计划
            }
        }
    }

    private static void fillTraffic(Context context, Wiring wiring, LocalAlarmStore db,
                                    OfflineDecisionOrchestrator.PlanRow row, MorningContextDto dto) {
        try {
            com.wjh.wakewise.data.local.AlarmEntity entity = db.alarmDao().findById(row.alarmId());
            if (entity == null || entity.travelMode == null || "NONE".equals(entity.travelMode)) {
                return;
            }
            // 只读快照缓存展示（不在首页打外部请求）：缓存命中才展示 ETA 行
            String routeKey = trafficRouteKey(context, wiring, entity);
            if (routeKey == null) {
                return;
            }
            com.wjh.wakewise.data.local.TrafficSnapshotEntity snapshot =
                    db.trafficSnapshotDao().findFresh(routeKey, System.currentTimeMillis());
            if (snapshot == null) {
                return;
            }
            TrafficDto traffic = new TrafficDto();
            traffic.mode = snapshot.travelMode;
            traffic.etaP50Minutes = (snapshot.etaP50Sec + 59) / 60;
            traffic.etaP90Minutes = snapshot.etaP90Sec == null
                    ? traffic.etaP50Minutes : (snapshot.etaP90Sec + 59) / 60;
            traffic.etaSource = "AMAP";
            dto.traffic = traffic;
        } catch (Exception ignored) {
            // traffic 是增强链路
        }
    }

    /**
     * 「为什么调整」的用户视角原因：把决策历史里 factors JSON + 天气 + 真实 ETA
     * 喂给 ReasonExplainer 纯函数，翻译成"下雨/大风/路况波动"这类人话。
     * 增强链路：任何一步失败都不影响简报主体（reason 为空时首页隐藏该区块）。
     */
    private static void fillReasons(LocalAlarmStore db, OfflineDecisionOrchestrator.PlanRow row,
                                    WakePlanDto plan, MorningContextDto dto) {
        try {
            int delta = plan.deltaMinutes == null ? 0 : plan.deltaMinutes;
            java.util.List<com.wjh.wakewise.core.decision.WakePlan.Factor> factors =
                    parseFactorsJson(factorsJsonOf(row.planId(), db));
            com.wjh.wakewise.core.travel.TravelTime travel = travelFromSnapshot(db, dto);
            dto.reasons = com.wjh.wakewise.core.decision.ReasonExplainer.explain(
                    dto.weatherRisk, travel, factors, delta);
        } catch (Exception ignored) {
            // 原因是增强链路：失败则不展示，绝不影响闹钟
        }
    }

    /** 从决策历史取 factors JSON 原文（Room 里存的就是 CoreMappers.factorsJson 的输出）。 */
    private static String factorsJsonOf(String planId, LocalAlarmStore db) {
        try {
            com.wjh.wakewise.data.local.DecisionHistoryEntity history =
                    db.decisionHistoryDao().findByPlanId(planId);
            return history == null ? null : history.factorContributionJson;
        } catch (Exception e) {
            return null;
        }
    }

    /** factors JSON → Factor 列表（纯解析，供装配与测试共用；畸形/空一律返回空表）。 */
    static java.util.List<com.wjh.wakewise.core.decision.WakePlan.Factor> parseFactorsJson(String json) {
        java.util.List<com.wjh.wakewise.core.decision.WakePlan.Factor> factors = new java.util.ArrayList<>();
        if (json == null || json.isBlank()) {
            return factors;
        }
        try {
            com.google.gson.JsonArray arr = com.google.gson.JsonParser.parseString(json).getAsJsonArray();
            for (com.google.gson.JsonElement el : arr) {
                if (!el.isJsonObject()) {
                    continue;
                }
                com.google.gson.JsonObject obj = el.getAsJsonObject();
                factors.add(new com.wjh.wakewise.core.decision.WakePlan.Factor(
                        obj.get("code").getAsString(),
                        obj.get("impactMinutes").getAsInt(),
                        obj.get("label").getAsString()));
            }
        } catch (Exception e) {
            return new java.util.ArrayList<>(); // 畸形 JSON：退化为空，不抛
        }
        return factors;
    }

    /** 与 CachedEtaSource 同口径的缓存键（起点=家坐标/地址，终点=闹钟坐标/名称）。 */
    private static String trafficRouteKey(Context context, Wiring wiring,
                                          com.wjh.wakewise.data.local.AlarmEntity entity) {
        com.wjh.wakewise.core.model.UserProfile user = wiring.loadProfile(context);
        if (user == null) {
            return null;
        }
        String origin = user.getHomeLng() != null && user.getHomeLat() != null
                ? user.getHomeLng().toPlainString() + "," + user.getHomeLat().toPlainString()
                : null;
        String destination = entity.destLng != null && entity.destLat != null
                ? entity.destLng + "," + entity.destLat
                : null;
        if (origin == null || destination == null) {
            return null; // 坐标缺失时需地理编码，首页不触发外部请求
        }
        return com.wjh.wakewise.core.travel.RouteKey.of(origin, destination, entity.travelMode);
    }

    /** 强制网络拉取（CachedWeatherSource 内部写快照缓存）；失败回落只读缓存。 */
    private static CachedWeatherSource.DayRisk pullWeather(Wiring wiring, UserProfile user, ZoneId zone,
                                                           Context context, MorningContextDto dto,
                                                           LocalDate targetDate) {
        try {
            // 城市为空时无从拉取，直接走缓存读
            if (user.getCity() == null || user.getCity().isBlank()) {
                return fillWeather(wiring, user, zone, context, dto, targetDate);
            }
            // 先清掉本窗口的旧快照，让 CachedWeatherSource 走下网络分支
            // （快照 TTL 2h 内可能仍是旧值；用户主动刷新应看到最新预报）
            purgeFreshWeather(context, user, zone, targetDate);
            return fillWeather(wiring, user, zone, context, dto, targetDate);
        } catch (Exception ignored) {
            return fillWeather(wiring, user, zone, context, dto, targetDate);
        }
    }

    private static void purgeFreshWeather(Context context, UserProfile user, ZoneId zone,
                                          LocalDate targetDate) {
        try {
            long windowStart = targetDate.atTime(5, 0).atZone(zone).toInstant().toEpochMilli();
            LocalAlarmStore.get(context).weatherSnapshotDao()
                    .deleteFor(user.getCity(), windowStart);
        } catch (Exception ignored) {
            // 清理失败只会让本次读到旧缓存，可接受
        }
    }

    /**
     * 缓存重建时复用上一份简报的昨日均值：仅当天气快照未变（同体感）才复用，
     * 避免首页 phase0（带提示）→ phase1（缓存无历史）之间对比提示闪烁。
     * 任一为空或天气已变返回 null（不提示）。
     */
    /**
     * 缓存重建时复用上一份简报的穿搭理由：仅当天气快照未变（同体感）且理由非空白才复用，
     * 避免首页 phase0（带理由）→ phase1（重建无理由）之间理由行闪烁。否则返回 null（用模板现算）。
     */
    /** 理由复用键：体感|风力等级|降水等级|主色——任一变化都视为天气/偏好已变，缓存理由作废。 */
    static String reasonsKey(WeatherRisk risk, String mainColor) {
        return risk.apparentTemperatureC() + "|" + risk.windLevel() + "|" + risk.level()
                + "|" + (mainColor == null ? "" : mainColor.trim());
    }

    static String reusedOutfitReasons(WeatherRisk current, MorningContextDto last, String mainColor) {
        if (current == null || last == null || last.weatherRisk == null) {
            return null;
        }
        if (last.outfitReasons == null || last.outfitReasons.isBlank()) {
            return null;
        }
        // 有复用键（新缓存）：全键相等才复用；旧缓存无键时回落体感相等（兼容）
        if (last.outfitReasonsKey != null) {
            return last.outfitReasonsKey.equals(reasonsKey(current, mainColor))
                    ? last.outfitReasons : null;
        }
        return Double.compare(current.apparentTemperatureC(),
                last.weatherRisk.apparentTemperatureC()) == 0
                ? last.outfitReasons : null;
    }

    static Double reusedPreviousApparent(WeatherRisk current, MorningContextDto last) {
        if (current == null || last == null || last.weatherRisk == null) {
            return null;
        }
        if (last.previousApparentC == null) {
            return null;
        }
        return Double.compare(current.apparentTemperatureC(),
                last.weatherRisk.apparentTemperatureC()) == 0
                ? last.previousApparentC : null;
    }

    /**
     * 高德实况（30min TTL 缓存，CachedLiveWeatherSource 内部含 geocode/实况网络调用）。
     * 增强链路：任何失败返回 null，绝不外溢异常。key 未配置时 get 内部直接 empty、零网络。
     */
    private static LocalDtos.LiveWeatherDto fetchLiveWeather(Wiring wiring, UserProfile user,
                                                             LocalAlarmStore db) {
        try {
            return LocalDtos.LiveWeatherDto.of(
                    new CachedLiveWeatherSource(db.liveWeatherSnapshotDao())
                            .get(user, wiring.byok.amapKey())
                            .orElse(null));
        } catch (Exception ignored) {
            // 实况是增强链路
            return null;
        }
    }

    private static CachedWeatherSource.DayRisk fillWeather(Wiring wiring, UserProfile user, ZoneId zone,
                                                           android.content.Context context,
                                                           MorningContextDto dto, LocalDate targetDate) {
        try {
            CachedWeatherSource.DayRisk day = new CachedWeatherSource(LocalAlarmStore.get(context))
                    .morningRiskWithHistory(user, targetDate, zone);
            WeatherRisk risk = day.risk();
            if (risk == null || !risk.available()) {
                return new CachedWeatherSource.DayRisk(null, null);
            }
            WeatherDto weather = new WeatherDto();
            weather.level = risk.level();
            weather.summary = weatherSummary(risk);
            weather.suggestions = weatherSuggestions(risk);
            weather.alert = risk.alertLevel();
            dto.weather = weather;
            return day;
        } catch (Exception ignored) {
            // 天气是增强链路
            return new CachedWeatherSource.DayRisk(null, null);
        }
    }

    /**
     * 天气与穿搭针对的日期：下一个活跃计划（PROPOSED/DISPATCHING/ARMED）的唤醒日；
     * 没有活跃计划回落明天。与 fillPlan 取计划的排序口径一致（createdAt 降序取首条）。
     */
    public static LocalDate weatherTargetDate(Wiring wiring, ZoneId zone) {
        try {
            List<OfflineDecisionOrchestrator.PlanRow> candidates = new ArrayList<>(wiring.pending());
            candidates.addAll(wiring.store.findPlansByStatus("PROPOSED"));
            candidates.addAll(wiring.store.findPlansByStatus("ARMED"));
            candidates.sort(java.util.Comparator.comparing(
                    OfflineDecisionOrchestrator.PlanRow::createdAt).reversed());
            for (OfflineDecisionOrchestrator.PlanRow row : candidates) {
                if (("PROPOSED".equals(row.status()) || "DISPATCHING".equals(row.status())
                        || "ARMED".equals(row.status())) && row.recommendedAt() != null) {
                    return LocalDate.ofInstant(row.recommendedAt(), zone);
                }
            }
        } catch (Exception ignored) {
            // 查询失败回落明天
        }
        return LocalDate.now(zone).plusDays(1);
    }

    /** 衣橱单品加载（异常降级空列表）。 */
    static java.util.List<com.wjh.wakewise.core.weather.OutfitAdvisor.OwnedItem> loadOwned(LocalAlarmStore db) {
        try {
            java.util.List<com.wjh.wakewise.core.weather.OutfitAdvisor.OwnedItem> owned =
                    new java.util.ArrayList<>();
            for (com.wjh.wakewise.data.local.WardrobeEntities.WardrobeItemEntity e
                    : db.wardrobeDao().listItems()) {
                owned.add(new com.wjh.wakewise.core.weather.OutfitAdvisor.OwnedItem(e.category, e.color));
            }
            return owned;
        } catch (Exception ignored) {
            return java.util.List.of();
        }
    }

    /** 当前建议命中个人公式（≥3 次）时返回展示文案，否则 null。 */
    static String outfitFormulaOf(com.wjh.wakewise.core.weather.OutfitAdvisor.Result outfit,
                                  LocalAlarmStore db) {
        if (outfit == null || !outfit.available()) {
            return null;
        }
        try {
            String signature = outfit.title() + "|" + outfit.summary();
            java.util.List<com.wjh.wakewise.core.weather.OutfitFormulaDetector.Feedback> feedbacks =
                    new java.util.ArrayList<>();
            for (com.wjh.wakewise.data.local.WardrobeEntities.OutfitFeedbackEntity e
                    : db.wardrobeDao().listFeedback()) {
                feedbacks.add(new com.wjh.wakewise.core.weather.OutfitFormulaDetector.Feedback(
                        e.date, e.signature, e.title));
            }
            return com.wjh.wakewise.core.weather.OutfitFormulaDetector.formulaFor(signature, feedbacks)
                    .map(f -> "「" + f.title() + "」（已穿 " + f.count() + " 次）")
                    .orElse(null);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static void fillFirstEvent(Context context, MorningContextDto dto) {
        try {
            TomorrowEventFinder.NextEvent event =
                    TomorrowEventFinder.firstEventTomorrow(context.getApplicationContext());
            if (event != null) {
                EventDto firstEvent = new EventDto();
                firstEvent.title = event.title();
                firstEvent.locationLabel = event.location();
                dto.firstEvent = firstEvent;
            }
        } catch (Exception ignored) {
            // 日历是增强链路
        }
    }

    /** 从交通快照还原 TravelTime（判断是否用了真实 ETA）。 */
    private static com.wjh.wakewise.core.travel.TravelTime travelFromSnapshot(
            LocalAlarmStore db, MorningContextDto dto) {
        try {
            if (dto.traffic == null || dto.traffic.etaP50Minutes <= 0) {
                return com.wjh.wakewise.core.travel.TravelTime.unavailable();
            }
            return new com.wjh.wakewise.core.travel.TravelTime(
                    true, dto.traffic.etaP50Minutes, 0.90);
        } catch (Exception e) {
            return com.wjh.wakewise.core.travel.TravelTime.unavailable();
        }
    }

    private static void fillCalibration(LocalAlarmStore db, MorningContextDto dto) {
        try {
            BehaviorLearningEntity wake = db.behaviorLearningDao()
                    .find(BehaviorLearningEntity.SEGMENT_ALL, BehaviorLearningEntity.FEATURE_WAKE_LATENCY);
            BehaviorLearningEntity prep = db.behaviorLearningDao()
                    .find(BehaviorLearningEntity.SEGMENT_ALL, BehaviorLearningEntity.FEATURE_PREP_DURATION);
            if (wake == null && prep == null) {
                return;
            }
            CalibrationDto calibration = new CalibrationDto();
            if (wake != null) {
                calibration.sampleCount = wake.sampleCount;
                calibration.estimateMinutes = wake.estimate;
                calibration.algorithmVersion = wake.algorithmVersion;
            }
            if (prep != null && prep.sampleCount >= 5) {
                calibration.prepSampleCount = prep.sampleCount;
                calibration.prepRatioP50 = prep.estimate;
            }
            dto.calibration = calibration;
        } catch (Exception ignored) {
        }
    }

    static String weatherSummary(WeatherRisk risk) {
        String level = risk.heavy() ? "大雨" : risk.moderate() ? "中雨" : risk.light() ? "小雨" : "无降水";
        // 有晨间气温区间时展示区间（如 -1~4°C），比单一平均温更有参考性且不会与「现在」实况混淆
        String temp = risk.hasMorningRange()
                ? String.format(java.util.Locale.US, "%.0f~%.0f°C",
                        risk.morningTempMinC(), risk.morningTempMaxC())
                : String.format(java.util.Locale.US, "%.0f°C", risk.temperatureC());
        StringBuilder sb = new StringBuilder(String.format(java.util.Locale.US,
                "%s，%s（体感 %.0f°C）", level, temp, risk.apparentTemperatureC()));
        if (risk.windLevel() >= 2) {
            sb.append(String.format(java.util.Locale.US, " · 风力 %d 级", risk.windLevel()));
        }
        return sb.toString();
    }

    private static List<String> weatherSuggestions(WeatherRisk risk) {
        List<String> suggestions = new ArrayList<>();
        if (risk.heavy()) {
            suggestions.add("预留雨天的额外通勤时间");
        } else if (risk.moderate()) {
            suggestions.add("出门带伞");
        }
        if (risk.severeAlert()) {
            suggestions.add("关注天气预警");
        }
        return suggestions;
    }
}
