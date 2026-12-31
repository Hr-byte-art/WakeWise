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
 * 钉钉打卡结果解析纯函数测试：errcode≠0 → empty；只认 OnDuty；
 * userCheckTime=0（未打卡 NotSigned）跳过；毫秒戳取最早。
 */
public class DingtalkAttendanceClientTest {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private static JsonElement json(String raw) {
        return JsonParser.parseString(raw);
    }

    @Test
    public void earliestOnDutyIgnoresOffDutyAndUnsigned() {
        // 1798677690000 = 2026-12-31 08:41:30 上海（毫秒）
        JsonElement root = json("""
                {"errcode":0,"errmsg":"success","result":{
                  "hasMore":false,"recordresult":[
                    {"userId":"u1","checkType":"OffDuty","userCheckTime":1798738890000,"timeResult":"Normal"},
                    {"userId":"u1","checkType":"OnDuty","userCheckTime":0,"timeResult":"NotSigned"},
                    {"userId":"u1","checkType":"OnDuty","userCheckTime":1798677690000,"timeResult":"Normal"}]}
                }
                """);
        Optional<LocalDateTime> earliest = DingtalkAttendanceClient.earliestOnDutyFromList(root, ZONE);
        assertThat(earliest).contains(LocalDateTime.of(2026, 12, 31, 8, 41, 30));
    }

    @Test
    public void onlyOffDutyReturnsEmpty() {
        JsonElement root = json("""
                {"errcode":0,"result":{"recordresult":[
                  {"userId":"u1","checkType":"OffDuty","userCheckTime":1798738890000}]}
                }
                """);
        assertThat(DingtalkAttendanceClient.earliestOnDutyFromList(root, ZONE)).isEmpty();
    }

    @Test
    public void errcodeNonZeroReturnsEmpty() {
        assertThat(DingtalkAttendanceClient.earliestOnDutyFromList(
                json("{\"errcode\":88,\"errmsg\":\"no permission\"}"), ZONE)).isEmpty();
    }

    @Test
    public void emptyOrNullRecordsReturnEmpty() {
        assertThat(DingtalkAttendanceClient.earliestOnDutyFromList(
                json("{\"errcode\":0,\"result\":{\"recordresult\":[]}}"), ZONE)).isEmpty();
        assertThat(DingtalkAttendanceClient.earliestOnDutyFromList(null, ZONE)).isEmpty();
    }

    @Test
    public void credentialCompleteness() {
        assertThat(DingtalkCredential.of("ding_key", "secret", "u1").complete()).isTrue();
        assertThat(DingtalkCredential.of("ding_key", " ", "u1").complete()).isFalse();
        assertThat(DingtalkCredential.off().complete()).isFalse();
    }

    @Test
    public void blankCredentialsShortCircuitWithoutNetwork() {
        DingtalkAttendanceClient client = new DingtalkAttendanceClient();
        assertThat(client.earliestCheckin(null, "s", "u", LocalDate.of(2026, 12, 31), ZONE)).isEmpty();
        assertThat(client.earliestCheckin("k", "s", "", LocalDate.of(2026, 12, 31), ZONE)).isEmpty();
    }
}
