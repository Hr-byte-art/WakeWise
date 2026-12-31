package com.wjh.wakewise.core.attendance;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.time.LocalDate;
import java.time.LocalDateTime;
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
 * 企业微信打卡数据客户端（BYOK：corpid + secret + userid，存本地 Keystore）。
 *
 * 链路：access_token（gettoken，缓存 2h，7200s 有效）→ getcheckindata（打卡数据）。
 * 所有失败返回 Optional.empty()，由上层降级——"AI 可以失败，闹钟不能"。
 * 同步调用，须在工作线程（WorkManager）执行。
 *
 * 为后续钉钉/飞书扩展预留：本类只做"某日最早上班打卡时间"这一件事，
 * 上层（AttendanceSyncWorker）面向 AttendanceEndpoint 接口编程，新平台加实现即可。
 */
public class WecomAttendanceClient {

    static final String DEFAULT_TOKEN_URL = "https://qyapi.weixin.qq.com/cgi-bin/gettoken";
    static final String DEFAULT_CHECKIN_URL = "https://qyapi.weixin.qq.com/cgi-bin/checkin/getcheckindata";

    private static final DateTimeFormatter CHECKIN_TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US);

    private final String tokenUrl;
    private final String checkinUrl;
    private final OkHttpClient httpClient;

    /** token 内存缓存（进程内）；企业微信 token 有效期 7200s，保守取 2h。 */
    private String cachedToken;
    private long cachedTokenExpiresAt;

    public WecomAttendanceClient() {
        this(DEFAULT_TOKEN_URL, DEFAULT_CHECKIN_URL, new OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .build());
    }

    /** 测试注入用：MockWebServer 地址替换默认端点。 */
    public WecomAttendanceClient(String tokenUrl, String checkinUrl, OkHttpClient httpClient) {
        this.tokenUrl = tokenUrl;
        this.checkinUrl = checkinUrl;
        this.httpClient = httpClient;
    }

    /**
     * 某用户某日的最早上班打卡时间（多班次/多次补卡取当日最早一条 checkin_type=上班）。
     * 凭据缺失 / 网络失败 / 无打卡记录一律 Optional.empty()。
     */
    public Optional<LocalDateTime> earliestCheckin(String corpid, String secret, String userid,
                                                   LocalDate date) {
        if (blank(corpid) || blank(secret) || blank(userid) || date == null) {
            return Optional.empty();
        }
        try {
            String token = accessToken(corpid, secret);
            if (token == null) {
                return Optional.empty();
            }
            return fetchEarliestCheckin(token, userid, date);
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    private String accessToken(String corpid, String secret) throws IOException {
        long now = System.currentTimeMillis();
        if (cachedToken != null && now < cachedTokenExpiresAt) {
            return cachedToken;
        }
        HttpUrl url = HttpUrl.parse(tokenUrl).newBuilder()
                .addQueryParameter("corpid", corpid.trim())
                .addQueryParameter("corpsecret", secret.trim())
                .build();
        JsonElement root = executeGet(url);
        Optional<String> token = AmapLikeParser.extractString(root, "access_token");
        if (token.isEmpty()) {
            return null;
        }
        cachedToken = token.get();
        cachedTokenExpiresAt = now + TimeUnit.HOURS.toMillis(2);
        return cachedToken;
    }

    private Optional<LocalDateTime> fetchEarliestCheckin(String token, String userid,
                                                         LocalDate date) throws IOException {
        LocalDate end = date.plusDays(1); // 开区间：checkindata 的 end/endtime 不含当天，+1 天覆盖全日
        RequestBody body = RequestBody.create(
                String.format(Locale.US,
                        "{\"opencheckindatatype\":3,\"starttime\":%d,\"endtime\":%d,\"useridlist\":[\"%s\"]}",
                        epochSeconds(date), epochSeconds(end), userid.trim()),
                MediaType.parse("application/json; charset=utf-8"));
        Request request = new Request.Builder()
                .url(HttpUrl.parse(checkinUrl).newBuilder()
                        .addQueryParameter("access_token", token)
                        .build())
                .post(body)
                .build();
        try (Response response = httpClient.newCall(request).execute()) {
            if (!response.isSuccessful()) {
                return Optional.empty();
            }
            try (ResponseBody rb = response.body()) {
                if (rb == null) {
                    return Optional.empty();
                }
                return earliestFromCheckins(JsonParser.parseString(rb.string()));
            }
        }
    }

    /** 打卡记录解析（纯函数，单测直接喂 JSON）：取当日最早上班打卡；errcode≠0 → empty。 */
    public static Optional<LocalDateTime> earliestFromCheckins(JsonElement root) {
        if (root == null || !root.isJsonObject()) {
            return Optional.empty();
        }
        JsonObject obj = root.getAsJsonObject();
        int errcode = intOf(obj, "errcode", -1);
        if (errcode != 0) {
            return Optional.empty();
        }
        JsonElement data = obj.get("checkindata");
        if (data == null || !data.isJsonArray() || data.getAsJsonArray().isEmpty()) {
            return Optional.empty();
        }
        LocalDateTime earliest = null;
        for (JsonElement e : data.getAsJsonArray()) {
            if (!e.isJsonObject()) {
                continue;
            }
            JsonObject record = e.getAsJsonObject();
            // checkin_type：上班打卡（字符串"上班打卡"或数值 1 视实现而定，两者都接）
            String type = textOf(record, "checkin_type");
            if (!type.contains("上班") && !"1".equals(type)) {
                continue;
            }
            String time = textOf(record, "checkin_time");
            if (time.isBlank()) {
                continue;
            }
            try {
                LocalDateTime t = LocalDateTime.parse(time, CHECKIN_TIME);
                if (earliest == null || t.isBefore(earliest)) {
                    earliest = t;
                }
            } catch (Exception ignored) {
                // 畸形时刻跳过，不让整日数据降级
            }
        }
        return earliest == null ? Optional.empty() : Optional.of(earliest);
    }

    private JsonElement executeGet(HttpUrl url) throws IOException {
        Request request = new Request.Builder().url(url).get().build();
        try (Response response = httpClient.newCall(request).execute()) {
            if (!response.isSuccessful()) {
                return null;
            }
            try (ResponseBody body = response.body()) {
                return body == null ? null : JsonParser.parseString(body.string());
            }
        }
    }

    private static long epochSeconds(LocalDate date) {
        return date.atStartOfDay(java.time.ZoneId.systemDefault()).toEpochSecond();
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    // ------------------------------------------------------------------ 轻量 JSON 取值（与 AmapResponseParser 同风格，避免跨包依赖）

    static final class AmapLikeParser {
        static Optional<String> extractString(JsonElement root, String member) {
            if (root == null || !root.isJsonObject()) {
                return Optional.empty();
            }
            JsonElement node = root.getAsJsonObject().get(member);
            if (node == null || node.isJsonNull() || !node.isJsonPrimitive()) {
                return Optional.empty();
            }
            String value = node.getAsString();
            return value == null || value.isBlank() ? Optional.empty() : Optional.of(value);
        }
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
}
