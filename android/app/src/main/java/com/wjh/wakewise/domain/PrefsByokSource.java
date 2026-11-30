package com.wjh.wakewise.domain;

import android.content.Context;
import android.content.SharedPreferences;

import com.wjh.wakewise.core.ai.LlmEndpoint;

/**
 * ByokSource 端口的本地装配（一期用 SharedPreferences；key 换 Android Keystore
 * 加密是后续独立步骤——接口不变，替换实现即可）。
 * 语义与后端 BYOK 解析链对齐：显式禁用 ＞ 用户配置；未配置即 OFF（单机版无服务端默认层）。
 */
public class PrefsByokSource implements OfflineDecisionOrchestrator.ByokSource {

    private static final String PREFS = "wakewise_byok";

    private final SharedPreferences prefs;

    public PrefsByokSource(Context context) {
        this.prefs = context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    @Override
    public LlmEndpoint llmEndpoint() {
        boolean disabled = prefs.getBoolean("llm_disabled", false);
        if (disabled) {
            return LlmEndpoint.of(null, null, null);
        }
        return LlmEndpoint.of(prefs.getString("llm_base_url", null),
                prefs.getString("llm_api_key", null),
                prefs.getString("llm_model", null));
    }

    @Override
    public String amapKey() {
        boolean disabled = prefs.getBoolean("amap_disabled", false);
        if (disabled) {
            return null;
        }
        String key = prefs.getString("amap_key", null);
        return key == null || key.isBlank() ? null : key;
    }

    // ------------------------------------------------------------------ 设置页读写（供 UI 接线）

    public void saveLlm(String baseUrl, String apiKey, String model) {
        prefs.edit()
                .putString("llm_base_url", baseUrl)
                .putString("llm_api_key", apiKey)
                .putString("llm_model", model)
                .putBoolean("llm_disabled", false)
                .apply();
    }

    public void disableLlm() {
        prefs.edit().putBoolean("llm_disabled", true).apply();
    }

    public void clearLlm() {
        prefs.edit().remove("llm_base_url").remove("llm_api_key")
                .remove("llm_model").remove("llm_disabled").apply();
    }

    public void saveAmapKey(String key) {
        prefs.edit().putString("amap_key", key).putBoolean("amap_disabled", false).apply();
    }

    public void disableAmap() {
        prefs.edit().putBoolean("amap_disabled", true).apply();
    }

    public void clearAmap() {
        prefs.edit().remove("amap_key").remove("amap_disabled").apply();
    }
}
