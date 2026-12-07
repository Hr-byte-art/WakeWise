package com.wjh.wakewise.core.weather;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.time.LocalDate;
import java.util.Optional;

import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Open-Meteo 客户端测试（后端无单测、仅真机冒烟；单机版用 MockWebServer
 * 回放真实响应形状补齐：成功解析、空结果、字段缺测、非 2xx、异常全降级 empty）。
 */
public class OpenMeteoClientTest {

    private MockWebServer server;
    private OpenMeteoClient client;

    @Before
    public void setUp() throws IOException {
        server = new MockWebServer();
        server.start();
        String baseUrl = server.url("/").toString();
        client = new OpenMeteoClient(baseUrl, baseUrl, new OkHttpClient());
    }

    @After
    public void tearDown() throws IOException {
        server.shutdown();
    }

    @Test
    public void geocodeParsesFirstResult() throws InterruptedException {
        server.enqueue(new MockResponse().setBody("""
                {"results":[{"latitude":39.9042,"longitude":116.4074,"name":"北京"}]}
                """));
        Optional<OpenMeteoClient.GeoLocation> geo = client.geocode("北京");

        assertThat(geo).isPresent();
        assertThat(geo.get().latitude()).isEqualTo(39.9042);
        assertThat(geo.get().longitude()).isEqualTo(116.4074);
        assertThat(geo.get().name()).isEqualTo("北京");
        // 请求参数与后端一致：zh 语言 + count=1
        String query = server.takeRequest().getPath();
        assertThat(query).contains("name=").contains("count=1").contains("language=zh");
    }

    @Test
    public void geocodeNoResultsReturnsEmpty() {
        server.enqueue(new MockResponse().setBody("{}"));
        assertThat(client.geocode("不存在的城市")).isEmpty();
    }

    @Test
    public void geocodeServerFailureDegradesToEmpty() {
        server.enqueue(new MockResponse().setResponseCode(500));
        assertThat(client.geocode("北京")).isEmpty();
    }

    @Test
    public void forecastParsesHourlyArrays() throws InterruptedException {
        // 真实响应形状：timezone=auto 时 time 为本地 ISO 时刻；precipitation_probability 可能缺测（null）
        server.enqueue(new MockResponse().setBody("""
                {"hourly":{
                  "time":["2026-11-17T05:00","2026-11-17T06:00"],
                  "temperature_2m":[3.2,4.1],
                  "precipitation_probability":[30,null],
                  "precipitation":[0.4,0.0],
                  "weather_code":[61,1]}}
                """));
        Optional<OpenMeteoClient.HourlyForecast> forecast =
                client.forecast(39.9, 116.4, LocalDate.of(2026, 11, 17));

        assertThat(forecast).isPresent();
        OpenMeteoClient.HourlyForecast hourly = forecast.get();
        assertThat(hourly.time()).containsExactly("2026-11-17T05:00", "2026-11-17T06:00");
        assertThat(hourly.temperatureC()).containsExactly(3.2, 4.1);
        // null 缺测兜底 0（与后端 readInts 的 isNull→0 语义一致）
        assertThat(hourly.precipProbability()).containsExactly(30, 0);
        assertThat(hourly.precipMm()).containsExactly(0.4, 0.0);
        assertThat(hourly.weatherCode()).containsExactly(61, 1);
        String query = server.takeRequest().getPath();
        // start_date 前移一天（拿昨日+今日 48 小时）；不用 past_days（会与 start_date 冲突）
        assertThat(query).contains("hourly=temperature_2m").contains("timezone=auto")
                .contains("start_date=2026-11-16").contains("end_date=2026-11-17")
                .doesNotContain("past_days");
    }

    @Test
    public void forecastWithoutHourlyReturnsEmpty() {
        server.enqueue(new MockResponse().setBody("{\"error\":true}"));
        assertThat(client.forecast(39.9, 116.4, LocalDate.of(2026, 11, 17))).isEmpty();
    }

    @Test
    public void forecastConnectionFailureDegradesToEmpty() throws IOException {
        server.shutdown(); // 端口已关：连接失败必须静默降级
        assertThat(client.forecast(39.9, 116.4, LocalDate.of(2026, 11, 17))).isEmpty();
        assertThat(client.geocode("北京")).isEmpty();
    }
}
