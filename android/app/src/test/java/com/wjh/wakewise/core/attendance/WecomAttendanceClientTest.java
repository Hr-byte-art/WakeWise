package com.wjh.wakewise.core.attendance;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;

import org.junit.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 企微打卡解析纯函数测试（getcheckindata 响应 → 当日最早上班打卡）：
 * 只测 earliestFromCheckins（无网络），覆盖多次打卡取最早 / 下班打卡剔除 /
 * errcode≠0 / 空数组 / 畸形时刻跳过。
 */
public class WecomAttendanceClientTest {

    private static JsonElement json(String raw) {
        return JsonParser.parseString(raw);
    }

    @Test
    public void earliestCheckinAcrossMultipleRecords() {
        JsonElement root = json("""
                {"errcode":0,"errmsg":"ok","checkindata":[
                  {"userid":"jeffery","checkin_type":"上班打卡","checkin_time":"2026-12-31 09:01:23"},
                  {"userid":"jeffery","checkin_type":"上班打卡","checkin_time":"2026-12-31 08:52:10"},
                  {"userid":"jeffery","checkin_type":"下班打卡","checkin_time":"2026-12-31 18:30:00"}]}
                """);
        Optional<LocalDateTime> earliest = WecomAttendanceClient.earliestFromCheckins(root);
        assertThat(earliest).contains(LocalDateTime.of(2026, 12, 31, 8, 52, 10));
    }

    @Test
    public void onlyOffworkRecordsReturnsEmpty() {
        JsonElement root = json("""
                {"errcode":0,"errmsg":"ok","checkindata":[
                  {"userid":"jeffery","checkin_type":"下班打卡","checkin_time":"2026-12-31 18:30:00"}]}
                """);
        assertThat(WecomAttendanceClient.earliestFromCheckins(root)).isEmpty();
    }

    @Test
    public void errcodeNonZeroReturnsEmpty() {
        assertThat(WecomAttendanceClient.earliestFromCheckins(
                json("{\"errcode\":40029,\"errmsg\":\"invalid code\"}"))).isEmpty();
    }

    @Test
    public void emptyOrNullDataReturnsEmpty() {
        assertThat(WecomAttendanceClient.earliestFromCheckins(
                json("{\"errcode\":0,\"errmsg\":\"ok\",\"checkindata\":[]}"))).isEmpty();
        assertThat(WecomAttendanceClient.earliestFromCheckins(null)).isEmpty();
    }

    @Test
    public void malformedTimesAreSkipped() {
        JsonElement root = json("""
                {"errcode":0,"errmsg":"ok","checkindata":[
                  {"userid":"jeffery","checkin_type":"上班打卡","checkin_time":"not-a-time"},
                  {"userid":"jeffery","checkin_type":"上班打卡","checkin_time":"2026-12-31 09:15:00"}]}
                """);
        assertThat(WecomAttendanceClient.earliestFromCheckins(root))
                .contains(LocalDateTime.of(2026, 12, 31, 9, 15, 0));
    }

    @Test
    public void credentialCompleteness() {
        assertThat(WecomCredential.of(" corpid ", "secret", "userid").complete()).isTrue();
        assertThat(WecomCredential.of(null, "secret", "userid").complete()).isFalse();
        assertThat(WecomCredential.of("corpid", " ", "userid").complete()).isFalse();
        assertThat(WecomCredential.off().complete()).isFalse();
    }

    @Test
    public void blankCredentialsShortCircuitWithoutNetwork() {
        // 凭据缺失：直接 empty（不会发网络请求）
        WecomAttendanceClient client = new WecomAttendanceClient();
        assertThat(client.earliestCheckin(null, "s", "u", LocalDate.of(2026, 12, 31))).isEmpty();
        assertThat(client.earliestCheckin("c", "", "u", LocalDate.of(2026, 12, 31))).isEmpty();
        assertThat(client.earliestCheckin("c", "s", "u", null)).isEmpty();
    }
}
