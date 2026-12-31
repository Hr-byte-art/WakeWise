package com.wjh.wakewise.domain;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.security.crypto.EncryptedSharedPreferences;
import androidx.security.crypto.MasterKey;

import com.wjh.wakewise.core.ai.LlmEndpoint;
import com.wjh.wakewise.core.attendance.DingtalkCredential;
import com.wjh.wakewise.core.attendance.FeishuCredential;
import com.wjh.wakewise.core.attendance.WecomCredential;

/**
 * ByokSource 端口的本地装配：凭据存 {@link EncryptedSharedPreferences}
 * （Android Keystore 生成的主密钥，AES-256-GCM 加密值），替代服务端 SecretCipher。
 *
 * 语义与后端 BYOK 解析链对齐：显式禁用 ＞ 用户配置；未配置即 OFF（单机版无服务端默认层）。
 *
 * 迁移：v3 及更早版本把 key 明文存在 "wakewise_byok"；首次初始化时若检测到明文库，
 * 读入并写入加密库，然后删除明文库。
 *
 * 加密库初始化失败（Keystore 异常/设备兼容性问题）时降级为普通 SharedPreferences，
 * 保证设置页与估算链路不因加密层故障而完全不可用——凭据是增强链路，"闹钟不能"。
 */
public class PrefsByokSource implements OfflineDecisionOrchestrator.ByokSource {

    private static final String ENCRYPTED_PREFS = "wakewise_byok_enc";
    private static final String LEGACY_PREFS = "wakewise_byok";

    private final SharedPreferences prefs;
    private final Context appContext;

    public PrefsByokSource(Context context) {
        this.appContext = context.getApplicationContext();
        this.prefs = openPreferences(appContext);
        migrateLegacyPlaintext(appContext);
    }

    /** 加密库优先；初始化失败降级明文库（可用性优先，加密是尽力而为）。 */
    private static SharedPreferences openPreferences(Context context) {
        try {
            MasterKey masterKey = new MasterKey.Builder(context)
                    .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                    .build();
            return EncryptedSharedPreferences.create(
                    context,
                    ENCRYPTED_PREFS,
                    masterKey,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM);
        } catch (Exception e) {
            return context.getSharedPreferences(LEGACY_PREFS, Context.MODE_PRIVATE);
        }
    }

    /** 一次性迁移：明文库有数据且加密库没有时，搬运后清空明文库。 */
    private void migrateLegacyPlaintext(Context context) {
        try {
            SharedPreferences legacy = context.getSharedPreferences(LEGACY_PREFS, Context.MODE_PRIVATE);
            if (legacy.getAll().isEmpty()) {
                return;
            }
            if (prefs == legacy) {
                return; // 降级模式：本就在用明文库，无需迁移
            }
            if (!prefs.getAll().isEmpty()) {
                legacy.edit().clear().apply(); // 加密库已有数据：明文库视为陈旧副本
                return;
            }
            SharedPreferences.Editor editor = prefs.edit();
            for (java.util.Map.Entry<String, ?> entry : legacy.getAll().entrySet()) {
                Object value = entry.getValue();
                if (value instanceof String s) {
                    editor.putString(entry.getKey(), s);
                } else if (value instanceof Boolean b) {
                    editor.putBoolean(entry.getKey(), b);
                } else if (value instanceof Integer i) {
                    editor.putInt(entry.getKey(), i);
                } else if (value instanceof Long l) {
                    editor.putLong(entry.getKey(), l);
                } else if (value instanceof Float f) {
                    editor.putFloat(entry.getKey(), f);
                }
            }
            editor.apply();
            if (!editor.commit()) {
                return; // 写入失败保留明文库，下次再试
            }
            legacy.edit().clear().apply();
        } catch (Exception ignored) {
            // 迁移失败不影响读取：加密库为空时用户重新填一次即可
        }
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

    /** 高德 Android 地图 SDK key（选点地图用）；未配置/已禁用返回 null。 */
    public String mapSdkKey() {
        boolean disabled = prefs.getBoolean("map_sdk_disabled", false);
        if (disabled) {
            return null;
        }
        String key = prefs.getString("map_sdk_key", null);
        return key == null || key.isBlank() ? null : key.trim();
    }

    /** 企业微信打卡三元组（BYOK）：corpid + secret + userid；任一缺失视为未配置。 */
    public WecomCredential wecomCredential() {
        boolean disabled = prefs.getBoolean("wecom_disabled", false);
        if (disabled) {
            return WecomCredential.off();
        }
        return WecomCredential.of(
                prefs.getString("wecom_corpid", null),
                prefs.getString("wecom_secret", null),
                prefs.getString("wecom_userid", null));
    }

    /** 钉钉打卡三元组（BYOK）：appKey + appSecret + userid；任一缺失视为未配置。 */
    public DingtalkCredential dingtalkCredential() {
        boolean disabled = prefs.getBoolean("dingtalk_disabled", false);
        if (disabled) {
            return DingtalkCredential.off();
        }
        return DingtalkCredential.of(
                prefs.getString("dingtalk_app_key", null),
                prefs.getString("dingtalk_app_secret", null),
                prefs.getString("dingtalk_userid", null));
    }

    /** 飞书打卡三元组（BYOK）：appId + appSecret + userId；任一缺失视为未配置。 */
    public FeishuCredential feishuCredential() {
        boolean disabled = prefs.getBoolean("feishu_disabled", false);
        if (disabled) {
            return FeishuCredential.off();
        }
        return FeishuCredential.of(
                prefs.getString("feishu_app_id", null),
                prefs.getString("feishu_app_secret", null),
                prefs.getString("feishu_user_id", null));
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

    public void saveMapSdkKey(String key) {
        prefs.edit().putString("map_sdk_key", key).putBoolean("map_sdk_disabled", false).apply();
    }

    public void disableMapSdk() {
        prefs.edit().putBoolean("map_sdk_disabled", true).apply();
    }

    public void clearMapSdk() {
        prefs.edit().remove("map_sdk_key").remove("map_sdk_disabled").apply();
    }

    public void saveDingtalk(String appKey, String appSecret, String userid) {
        prefs.edit()
                .putString("dingtalk_app_key", appKey)
                .putString("dingtalk_app_secret", appSecret)
                .putString("dingtalk_userid", userid)
                .putBoolean("dingtalk_disabled", false)
                .apply();
    }

    public void disableDingtalk() {
        prefs.edit().putBoolean("dingtalk_disabled", true).apply();
    }

    public void clearDingtalk() {
        prefs.edit().remove("dingtalk_app_key").remove("dingtalk_app_secret")
                .remove("dingtalk_userid").remove("dingtalk_disabled").apply();
    }

    public void saveFeishu(String appId, String appSecret, String userId) {
        prefs.edit()
                .putString("feishu_app_id", appId)
                .putString("feishu_app_secret", appSecret)
                .putString("feishu_user_id", userId)
                .putBoolean("feishu_disabled", false)
                .apply();
    }

    public void disableFeishu() {
        prefs.edit().putBoolean("feishu_disabled", true).apply();
    }

    public void clearFeishu() {
        prefs.edit().remove("feishu_app_id").remove("feishu_app_secret")
                .remove("feishu_user_id").remove("feishu_disabled").apply();
    }

    public void saveWecom(String corpid, String secret, String userid) {
        prefs.edit()
                .putString("wecom_corpid", corpid)
                .putString("wecom_secret", secret)
                .putString("wecom_userid", userid)
                .putBoolean("wecom_disabled", false)
                .apply();
    }

    public void disableWecom() {
        prefs.edit().putBoolean("wecom_disabled", true).apply();
    }

    public void clearWecom() {
        prefs.edit().remove("wecom_corpid").remove("wecom_secret")
                .remove("wecom_userid").remove("wecom_disabled").apply();
    }
}
