package com.wjh.wakewise.domain;

import android.content.Context;

import com.wjh.wakewise.core.ai.LlmExplanationGenerator;
import com.wjh.wakewise.core.ai.OutfitReasonGenerator;
import com.wjh.wakewise.core.ai.OpenAiCompatibleChatClient;
import com.wjh.wakewise.core.ai.TemplateExplanationGenerator;
import com.wjh.wakewise.core.decision.DecisionEngine;
import com.wjh.wakewise.core.decision.WakePlan;
import com.wjh.wakewise.core.model.Alarm;
import com.wjh.wakewise.core.model.UserProfile;
import com.wjh.wakewise.data.LocalAlarmStore;

import java.time.Instant;
import java.util.List;

/**
 * 单机版总装：把编排器与 Room/OkHttp/本地通知/本地 BYOK 装到一起。
 *
 * 事务边界（对齐后端 @Transactional）：编排入口整体包进 Room 单事务；
 * 天气/ETA 的网络调用在事务外先取好（core 客户端只返回值对象，天然无泄漏）。
 * 用法约定：所有 public 方法须在工作线程调用（WorkManager/executor）。
 */
public class Wiring {

    private static volatile Wiring instance;

    public final OfflineDecisionOrchestrator orchestrator;
    public final RoomStore store;
    public final PrefsByokSource byok;
    /** 穿搭理由生成（模板打底 + LLM 可选润色）；仅拉天气路径调用。 */
    public final OutfitReasonGenerator outfitReasoner;

    private final LocalAlarmStore db;

    private Wiring(Context context) {
        db = LocalAlarmStore.get(context);
        store = new RoomStore(db);
        byok = new PrefsByokSource(context);
        com.wjh.wakewise.core.ai.OpenAiCompatibleChatClient chatClient =
                new OpenAiCompatibleChatClient();
        outfitReasoner = new OutfitReasonGenerator(chatClient);
        orchestrator = new OfflineDecisionOrchestrator(
                store,
                new CachedWeatherSource(db),
                new CachedEtaSource(db),
                byok,
                new DecisionEngine(), // 安全余量默认 5/8/3，与后端一致
                new LlmExplanationGenerator(chatClient),
                new LocalNotifier(context),
                Instant::now,
                30, java.time.Duration.ofMinutes(2), java.time.Duration.ofMinutes(1),
                OfflineDecisionOrchestrator.BehaviorConfig.defaults(),
                // 节假日缓存源：每次现读 Room（排程低频，读一次无所谓，避免内存缓存失效）
                () -> com.wjh.wakewise.sync.PlanSyncWorker.loadHolidayOverrides(db.holidayCacheDao()));
    }

    public static Wiring get(Context context) {
        if (instance == null) {
            synchronized (Wiring.class) {
                if (instance == null) {
                    instance = new Wiring(context.getApplicationContext());
                }
            }
        }
        return instance;
    }

    // ------------------------------------------------------------------ 便捷门面（事务包裹）

    /** 评估并落库（夜间任务 / 手动评估入口，事务内）。 */
    public WakePlan evaluateAndPropose(Alarm alarm, UserProfile user, String trigger) {
        return store.inTx(() -> orchestrator.evaluateAndPropose(alarm, user, trigger));
    }

    /** 预览（只读，无事务副作用）：编辑页用表单规则估值（闹钟可能尚未保存、无 id 无库规则）。 */
    public WakePlan preview(Alarm alarm, UserProfile user,
                            com.wjh.wakewise.core.model.AlarmRule formRule) {
        return orchestrator.preview(alarm, user, formRule);
    }

    public OfflineDecisionOrchestrator.PlanRow confirm(String planId) {
        return store.inTx(() -> orchestrator.confirm(planId));
    }

    public OfflineDecisionOrchestrator.PlanRow revert(String planId) {
        return store.inTx(() -> orchestrator.revert(planId));
    }

    public OfflineDecisionOrchestrator.PlanRow ack(String planId) {
        return store.inTx(() -> orchestrator.ack(planId));
    }

    public List<OfflineDecisionOrchestrator.PlanRow> pending() {
        return orchestrator.pending();
    }

    /** 事件入口（旧签名：无来源，默认 UNKNOWN）。 */
    public void recordDeviceEvent(String eventId, String planId, String type, String occurredAtText) {
        recordDeviceEvent(eventId, planId, type, occurredAtText, null);
    }

    /**
     * 带来源的事件入口：事务内只做去重、状态迁移与事件/历史落库；
     * 事务成功提交且为需要校准的新事件时，才在事务外触发校准重算
     * （校准失败只影响下次评估先验，绝不回滚事件——"AI 可以失败，闹钟不能"）。
     */
    public void recordDeviceEvent(String eventId, String planId, String type,
                                  String occurredAtText, String source) {
        boolean needsRecalibration = store.inTx(() ->
                orchestrator.recordDeviceEvent(eventId, planId, type, occurredAtText, source));
        if (needsRecalibration) {
            orchestrator.recalibrateAfterCommit(type);
        }
    }

    // ------------------------------------------------------------------ 本地画像（单机版无注册登录）

    private static final String PROFILE_PREFS = "wakewise_profile";

    /** 本地用户画像（时区/城市/常驻地址/风险偏好），存 SharedPreferences 一行。 */
    public UserProfile loadProfile(Context context) {
        android.content.SharedPreferences prefs = context.getApplicationContext()
                .getSharedPreferences(PROFILE_PREFS, Context.MODE_PRIVATE);
        UserProfile user = new UserProfile();
        user.setTimezone(prefs.getString("timezone", "Asia/Shanghai"));
        user.setCity(prefs.getString("city", null));
        user.setHomeAddress(prefs.getString("homeAddress", null));
        user.setHomeLng(parseDecimal(prefs.getString("homeLng", null)));
        user.setHomeLat(parseDecimal(prefs.getString("homeLat", null)));
        user.setDisplayName(prefs.getString("displayName", null));
        user.setMainColor(prefs.getString("mainColor", null));
        user.setOccasion(prefs.getString("occasion", null));
        String risk = prefs.getString("riskPreference", null);
        if (risk != null) {
            try {
                user.setRiskPreference(UserProfile.RiskPreference.valueOf(risk));
            } catch (IllegalArgumentException ignored) {
                // 默认 BALANCED
            }
        }
        return user;
    }

    public void saveProfile(Context context, UserProfile user) {
        context.getApplicationContext()
                .getSharedPreferences(PROFILE_PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString("timezone", user.getTimezone())
                .putString("city", user.getCity())
                .putString("homeAddress", user.getHomeAddress())
                .putString("homeLng", user.getHomeLng() == null ? null : user.getHomeLng().toPlainString())
                .putString("homeLat", user.getHomeLat() == null ? null : user.getHomeLat().toPlainString())
                .putString("displayName", user.getDisplayName())
                .putString("mainColor", user.getMainColor())
                .putString("occasion", user.getOccasion())
                .putString("riskPreference", user.getRiskPreference() == null
                        ? null : user.getRiskPreference().name())
                .apply();
    }

    private static java.math.BigDecimal parseDecimal(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return new java.math.BigDecimal(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
