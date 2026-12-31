package com.wjh.wakewise.core.attendance;

/**
 * 飞书凭据三元组（BYOK）：appId + appSecret + userId（employee_id）。
 * trim 后三项均非空才 complete()；不完整一律视为未配置。
 */
public record FeishuCredential(String appId, String appSecret, String userId) {

    public static FeishuCredential of(String appId, String appSecret, String userId) {
        return new FeishuCredential(
                appId == null ? "" : appId.strip(),
                appSecret == null ? "" : appSecret.strip(),
                userId == null ? "" : userId.strip());
    }

    public static FeishuCredential off() {
        return new FeishuCredential("", "", "");
    }

    public boolean complete() {
        return !appId.isBlank() && !appSecret.isBlank() && !userId.isBlank();
    }
}
