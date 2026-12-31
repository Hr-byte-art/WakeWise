package com.wjh.wakewise.core.attendance;

/**
 * 钉钉凭据三元组（BYOK）：appKey + appSecret + userid。
 * trim 后三项均非空才 complete()；不完整一律视为未配置。
 */
public record DingtalkCredential(String appKey, String appSecret, String userid) {

    public static DingtalkCredential of(String appKey, String appSecret, String userid) {
        return new DingtalkCredential(
                appKey == null ? "" : appKey.strip(),
                appSecret == null ? "" : appSecret.strip(),
                userid == null ? "" : userid.strip());
    }

    public static DingtalkCredential off() {
        return new DingtalkCredential("", "", "");
    }

    public boolean complete() {
        return !appKey.isBlank() && !appSecret.isBlank() && !userid.isBlank();
    }
}
