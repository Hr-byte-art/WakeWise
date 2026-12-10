package com.wjh.wakewise.core.travel;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.wjh.wakewise.core.model.Alarm.TravelMode;

import java.io.IOException;
import java.util.Optional;

import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 高德客户端测试（后端无单测、仅真 key 冒烟；单机版用 MockWebServer 补齐：
 * 各方式的 URL/参数形状、key 空白短路、失败降级）。
 */
public class AmapClientTest {

    private MockWebServer server;
    private AmapClient client;
    private String baseUrl;

    @Before
    public void setUp() throws IOException {
        server = new MockWebServer();
        server.start();
        baseUrl = server.url("/").toString();
        client = new AmapClient(baseUrl + "geo", baseUrl + "regeo",
                baseUrl + "direction/", baseUrl + "bicycling", baseUrl + "weather",
                new OkHttpClient());
    }

    @After
    public void tearDown() throws IOException {
        server.shutdown();
    }

    @Test
    public void geocodeSendsKeyAndAddress() throws Exception {
        server.enqueue(new MockResponse().setBody(
                "{\"status\":\"1\",\"geocodes\":[{\"location\":\"116.48,39.99\"}]}"));
        Optional<String> location = client.geocode("北京市朝阳区望京", "test-key");

        assertThat(location).contains("116.48,39.99");
        RecordedRequest recorded = server.takeRequest();
        assertThat(recorded.getPath()).startsWith("/geo");
        assertThat(recorded.getPath()).contains("key=test-key").contains("address=");
    }

    @Test
    public void blankKeyShortCircuitsWithoutRequest() {
        assertThat(client.geocode("地址", " ")).isEmpty();
        assertThat(client.routeDurationSeconds("116.4,39.9", "116.5,39.9",
                TravelMode.DRIVE, "北京", null)).isEmpty();
        assertThat(server.getRequestCount()).isZero();
    }

    @Test
    public void reGeocodeExtractsAddress() throws Exception {
        server.enqueue(new MockResponse().setBody(
                "{\"status\":\"1\",\"regeocode\":{\"formatted_address\":\"北京市朝阳区\"}}"));
        Optional<String> address = client.reGeocode("116.48,39.99", "test-key");

        assertThat(address).contains("北京市朝阳区");
        assertThat(server.takeRequest().getPath()).contains("location=116.48%2C39.99");
    }

    @Test
    public void walkingRoutesToV3Walking() throws Exception {
        server.enqueue(new MockResponse().setBody(
                "{\"status\":\"1\",\"route\":{\"paths\":[{\"duration\":1080}]}}"));
        Optional<Integer> seconds = client.routeDurationSeconds(
                "116.4,39.9", "116.5,39.9", TravelMode.WALK, null, "test-key");

        assertThat(seconds).contains(1080);
        RecordedRequest recorded = server.takeRequest();
        assertThat(recorded.getPath()).startsWith("/direction/walking");
        assertThat(recorded.getPath()).contains("origin=").contains("destination=");
        // walking 不带 city 参数
        assertThat(recorded.getPath()).doesNotContain("city=");
    }

    @Test
    public void transitRoutesToV3IntegratedWithCity() throws Exception {
        server.enqueue(new MockResponse().setBody(
                "{\"status\":\"1\",\"route\":{\"transits\":[{\"duration\":1920}]}}"));
        Optional<Integer> seconds = client.routeDurationSeconds(
                "116.4,39.9", "116.5,39.9", TravelMode.TRANSIT, "北京", "test-key");

        assertThat(seconds).contains(1920);
        RecordedRequest recorded = server.takeRequest();
        assertThat(recorded.getPath()).startsWith("/direction/transit/integrated");
        assertThat(recorded.getPath()).contains("city=");
    }

    @Test
    public void bikeRoutesToV4Bicycling() throws Exception {
        server.enqueue(new MockResponse().setBody(
                "{\"errcode\":0,\"data\":{\"paths\":[{\"duration\":960}]}}"));
        Optional<Integer> seconds = client.routeDurationSeconds(
                "116.4,39.9", "116.5,39.9", TravelMode.BIKE, null, "test-key");

        assertThat(seconds).contains(960);
        assertThat(server.takeRequest().getPath()).startsWith("/bicycling");
    }

    @Test
    public void noneModeNeverQueries() {
        assertThat(client.routeDurationSeconds("116.4,39.9", "116.5,39.9",
                TravelMode.NONE, null, "test-key")).isEmpty();
        assertThat(server.getRequestCount()).isZero();
    }

    @Test
    public void serverErrorDegradesToEmpty() {
        server.enqueue(new MockResponse().setResponseCode(500));
        assertThat(client.geocode("地址", "test-key")).isEmpty();
    }

    @Test
    public void connectionFailureDegradesToEmpty() throws IOException {
        server.shutdown(); // 端口已关：连接失败必须静默降级
        assertThat(client.geocode("地址", "test-key")).isEmpty();
        assertThat(client.routeDurationSeconds("116.4,39.9", "116.5,39.9",
                TravelMode.DRIVE, "北京", "test-key")).isEmpty();
    }

    // ------------------------------------------------------------------ 实况天气（Task 4，镜像 geocode 的 URL/参数形状）

    @Test
    public void adcodeSendsKeyAndAddressToGeocode() throws Exception {
        server.enqueue(new MockResponse().setBody(
                "{\"status\":\"1\",\"geocodes\":[{\"location\":\"120.16,30.28\",\"adcode\":\"330106\"}]}"));
        Optional<String> adcode = client.adcode("浙江省杭州市西湖区", "test-key");

        assertThat(adcode).contains("330106");
        RecordedRequest recorded = server.takeRequest();
        assertThat(recorded.getPath()).startsWith("/geo");
        assertThat(recorded.getPath()).contains("key=test-key").contains("address=");
    }

    @Test
    public void liveWeatherSendsAdcodeWithExtensionsBase() throws Exception {
        server.enqueue(new MockResponse().setBody(
                "{\"status\":\"1\",\"lives\":[{\"weather\":\"小雨\",\"temperature\":\"5\","
                        + "\"winddirection\":\"东北\",\"windpower\":\"≤3\",\"humidity\":\"87\","
                        + "\"reporttime\":\"2026-12-10 06:32:18\"}]}"));
        Optional<AmapResponseParser.LiveWeather> live = client.liveWeather("330106", "test-key");

        assertThat(live).isPresent();
        assertThat(live.get().weather).isEqualTo("小雨");
        RecordedRequest recorded = server.takeRequest();
        assertThat(recorded.getPath()).startsWith("/weather");
        assertThat(recorded.getPath()).contains("key=test-key")
                .contains("city=330106").contains("extensions=base");
    }

    @Test
    public void liveWeatherBlankKeyOrAdcodeShortCircuits() {
        assertThat(client.liveWeather("330106", " ")).isEmpty();
        assertThat(client.liveWeather(" ", "test-key")).isEmpty();
        assertThat(client.adcode("地址", null)).isEmpty();
        assertThat(server.getRequestCount()).isZero();
    }

    @Test
    public void liveWeatherServerFailureDegradesToEmpty() {
        server.enqueue(new MockResponse().setResponseCode(500));
        assertThat(client.liveWeather("330106", "test-key")).isEmpty();
    }
}
