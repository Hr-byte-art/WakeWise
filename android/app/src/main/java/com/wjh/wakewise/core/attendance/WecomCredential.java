package com.wjh.wakewise.core.attendance;

/**
 * 企业微信凭据三元组（BYOK，镜像 LlmEndpoint 的规范化语义）：
 * trim 后三项均非空才 complete()；不完整一律视为未配置，考勤同步回落 WiFi 检测。
 */
public record WecomCredential(String corpid, String secret, String userid) {

    public static WecomCredential of(String corpid, String secret, String userid) {
        return new WecomCredential(
                corpid == null ? "" : corpid.strip(),
                secret == null ? "" : secret.strip(),
                userid == null ? "" : userid.strip());
    }

    public static WecomCredential off() {
        return new WecomCredential("", "", "");
    }

    public boolean complete() {
        return !corpid.isBlank() && !secret.isBlank() && !userid.isBlank();
    }
}
