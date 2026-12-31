package com.wjh.wakewise.core.attendance;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;

import org.junit.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 飞书打卡流水解析纯函数测试：code≠0 → empty；取最早 check_time（秒级戳）。
 */
public class FeishuAttendanceClientTest {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private static JsonElement json(String raw) {
        return JsonParser.parseString(raw);
    }

    @Test
    public void earliestFlowAcrossMultipleRecords() {
        // 秒级戳：1798677690 = 2026-12-31 08:41:30 上海
        JsonElement root = json("""
                {"code":0,"msg":"success","data":{"user_flow_results":[
                  {"user_id":"ou_123","check_time":"1798679490"},
                  {"user_id":"ou_123","check_time":"1798677690"}]}
                }
                """);
        Optional<LocalDateTime> earliest = FeishuAttendanceClient.earliestFromFlows(root, ZONE);
        assertThat(earliest).contains(LocalDateTime.of(2026, 12, 31, 8, 41, 30));
    }

    @Test
    public void codeNonZeroReturnsEmpty() {
        assertThat(FeishuAttendanceClient.earliestFromFlows(
                json("{\"code\":1220005,\"msg\":\"no permission\"}"), ZONE)).isEmpty();
    }

    @Test
    public void emptyOrMissingDataReturnsEmpty() {
        assertThat(FeishuAttendanceClient.earliestFromFlows(
                json("{\"code\":0,\"data\":{}}"), ZONE)).isEmpty();
        assertThat(FeishuAttendanceClient.earliestFromFlows(null, ZONE)).isEmpty();
    }

    @Test
    public void malformedSecondsAreSkipped() {
        JsonElement root = json("""
                {"code":0,"data":{"user_flow_results":[
                  {"user_id":"ou_123","check_time":"not-a-number"},
                  {"user_id":"ou_123","check_time":"1798677690"}]}
                }
                """);
        assertThat(FeishuAttendanceClient.earliestFromFlows(root, ZONE))
                .contains(LocalDateTime.of(2026, 12, 31, 8, 41, 30));
    }

    @Test
    public void credentialCompleteness() {
        assertThat(FeishuCredential.of(" cli_x ", "secret", "ou_123").complete()).isTrue();
        assertThat(FeishuCredential.of(null, "secret", "ou_123").complete()).isFalse();
        assertThat(FeishuCredential.off().complete()).isFalse();
    }

    @Test
    public void blankCredentialsShortCircuitWithoutNetwork() {
        FeishuAttendanceClient client = new FeishuAttendanceClient();
        assertThat(client.earliestCheckin(null, "s", "u", LocalDate.of(2026, 12, 31), ZONE)).isEmpty();
        assertThat(client.earliestCheckin("app", "", "u", LocalDate.of(2026, 12, 31), ZONE)).isEmpty();
    }
}
