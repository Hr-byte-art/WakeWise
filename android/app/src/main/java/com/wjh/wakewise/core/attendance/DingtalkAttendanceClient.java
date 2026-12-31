package com.wjh.wakewise.core.attendance;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 钉钉打卡数据客户端（BYOK：appKey + appSecret + userid，存本地 Keystore）。
 *
 * 链路：access_token（GET /gettoken?appkey=&appsecret=，缓存 2h）
 * → 获取打卡结果（POST /attendance/list，请求体 workDateFrom/To 为
 * "yyyy-MM-dd HH:mm:ss" 字符串，checkType=OnDuty 上班，userCheckTime 毫秒戳）。
 * 只取 OnDuty 的最早 userCheckTime；接口每人每班次至多一条（本身即"最早上班"）。
 * 分页 limit=50 单页足够（单人单日）；hasMore 理论不会出现，出现时也只取本页最早。
 * 所有失败返回 empty（增强链路，闹钟不能挂）。同步调用，须工作线程执行。
 */
public class DingtalkAttendanceClient {

    static final String DEFAULT_TOKEN_URL = "https://oapi.dingtalk.com/gettoken";
    static final String DEFAULT_LIST_URL = "https://oapi.dingtalk.com/attendance/list";

    private static final DateTimeFormatter WORK_DATE =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US);

    private final String tokenUrl;
    private final String listUrl;
    private final OkHttpClient httpClient;

    private String cachedToken;
    private long cachedTokenExpiresAt;

    public DingtalkAttendanceClient() {
        this(DEFAULT_TOKEN_URL, DEFAULT_LIST_URL, new OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .build());
    }

    /** 测试注入用：MockWebServer 地址替换默认端点。 */
    public DingtalkAttendanceClient(String tokenUrl, String listUrl, OkHttpClient httpClient) {
        this.tokenUrl = tokenUrl;
        this.listUrl = listUrl;
        this.httpClient = httpClient;
    }

    /** 某用户某日的最早上班打卡（OnDuty 最早 userCheckTime 毫秒）。凭据缺失/失败一律 empty。 */
    public Optional<LocalDateTime> earliestCheckin(String appKey, String appSecret, String userid,
                                                   LocalDate date, ZoneId zone) {
        if (blank(appKey) || blank(appSecret) || blank(userid) || date == null) {
            return Optional.empty();
        }
        try {
            String token = accessToken(appKey, appSecret);
            if (token == null) {
                return Optional.empty();
            }
            return fetchEarliestOnDuty(token, userid, date, zone == null ? ZoneId.systemDefault() : zone);
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    private String accessToken(String appKey, String appSecret) throws IOException {
        long now = System.currentTimeMillis();
        if (cachedToken != null && now < cachedTokenExpiresAt) {
            return cachedToken;
        }
        HttpUrl url = HttpUrl.parse(tokenUrl).newBuilder()
                .addQueryParameter("appkey", appKey.trim())
                .addQueryParameter("appsecret", appSecret.trim())
                .build();
        Request request = new Request.Builder().url(url).get().build();
        try (Response response = httpClient.newCall(request).execute()) {
            if (!response.isSuccessful()) {
                return null;
            }
            try (ResponseBody rb = response.body()) {
                if (rb == null) {
                    return null;
                }
                JsonObject root = JsonParser.parseString(rb.string()).getAsJsonObject();
                if (intOf(root, "errcode", -1) != 0) {
                    return null;
                }
                String token = textOf(root, "access_token");
                if (token.isBlank()) {
                    return null;
                }
                cachedToken = token;
                cachedTokenExpiresAt = now + TimeUnit.HOURS.toMillis(2);
                return cachedToken;
            }
        }
    }

    private Optional<LocalDateTime> fetchEarliestOnDuty(String token, String userid,
                                                        LocalDate date, ZoneId zone) throws IOException {
        // workDate 区间传 00:00:00~23:59:59（返回当日全天考勤结果）
        String body = String.format(Locale.US,
                "{\"workDateFrom\":\"%s\",\"workDateTo\":\"%s\",\"userIdList\":[\"%s\"],\"offset\":0,\"limit\":50}",
                date.atStartOfDay().format(WORK_DATE),
                date.atTime(23, 59, 59).format(WORK_DATE),
                userid.trim());
        Request request = new Request.Builder()
                .url(HttpUrl.parse(listUrl).newBuilder()
                        .addQueryParameter("access_token", token)
                        .build())
                .post(RequestBody.create(body, MediaType.parse("application/json; charset=utf-8")))
                .build();
        try (Response response = httpClient.newCall(request).execute()) {
            if (!response.isSuccessful()) {
                return Optional.empty();
            }
            try (ResponseBody rb = response.body()) {
                if (rb == null) {
                    return Optional.empty();
                }
                return earliestOnDutyFromList(JsonParser.parseString(rb.string()), zone);
            }
        }
    }

    /** 打卡结果解析（纯函数，单测直接喂 JSON）：errcode≠0 → empty；取 OnDuty 最早 userCheckTime（毫秒）。 */
    public static Optional<LocalDateTime> earliestOnDutyFromList(JsonElement root, ZoneId zone) {
        if (root == null || !root.isJsonObject()) {
            return Optional.empty();
        }
        JsonObject obj = root.getAsJsonObject();
        if (intOf(obj, "errcode", -1) != 0) {
            return Optional.empty();
        }
        JsonElement result = obj.get("result");
        if (result == null || !result.isJsonObject()) {
            return Optional.empty();
        }
        JsonElement records = result.getAsJsonObject().get("recordresult");
        if (records == null || !records.isJsonArray() || records.getAsJsonArray().isEmpty()) {
            return Optional.empty();
        }
        LocalDateTime earliest = null;
        for (JsonElement e : records.getAsJsonArray()) {
            if (!e.isJsonObject()) {
                continue;
            }
            JsonObject record = e.getAsJsonObject();
            if (!"OnDuty".equals(textOf(record, "checkType"))) {
                continue; // 只认上班打卡
            }
            long checkMillis = longOf(record, "userCheckTime");
            if (checkMillis <= 0) {
                continue; // 未打卡（NotSigned）时 userCheckTime 为 0
            }
            try {
                LocalDateTime t = LocalDateTime.ofInstant(
                        java.time.Instant.ofEpochMilli(checkMillis), zone);
                if (earliest == null || t.isBefore(earliest)) {
                    earliest = t;
                }
            } catch (Exception ignored) {
            }
        }
        return earliest == null ? Optional.empty() : Optional.of(earliest);
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static String textOf(JsonObject obj, String member) {
        JsonElement node = obj == null ? null : obj.get(member);
        if (node == null || node.isJsonNull() || !node.isJsonPrimitive()) {
            return "";
        }
        return node.getAsString();
    }

    private static int intOf(JsonObject obj, String member, int fallback) {
        JsonElement node = obj == null ? null : obj.get(member);
        if (node == null || node.isJsonNull() || !node.isJsonPrimitive()) {
            return fallback;
        }
        try {
            return node.getAsInt();
        } catch (Exception e) {
            return fallback;
        }
    }

    private static long longOf(JsonObject obj, String member) {
        JsonElement node = obj == null ? null : obj.get(member);
        if (node == null || node.isJsonNull() || !node.isJsonPrimitive()) {
            return 0L;
        }
        try {
            return node.getAsLong();
        } catch (Exception e) {
            return 0L;
        }
    }
}
