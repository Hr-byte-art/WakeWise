package com.wjh.wakewise.core.travel;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.util.List;
import java.util.Optional;

import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;

import static org.assertj.core.api.Assertions.assertThat;

/** POI 搜索测试：请求形状、候选解析、key 短路、失败降级。 */
public class AmapPoiSearchTest {

    private MockWebServer server;
    private AmapPoiSearch search;

    @Before
    public void setUp() throws IOException {
        server = new MockWebServer();
        server.start();
        search = new AmapPoiSearch(server.url("/").toString(), new OkHttpClient());
    }

    @After
    public void tearDown() throws IOException {
        server.shutdown();
    }

    @Test
    public void parsesPoisWithLocationAndAddress() throws Exception {
        server.enqueue(new MockResponse().setBody("""
                {"status":"1","pois":[
                  {"name":"西溪国家湿地公园","address":"天目山路518号","location":"120.061159,30.255079","cityname":"杭州","adname":"西湖区"},
                  {"name":"西溪湿地北门","address":"","location":"120.06,30.26","cityname":"杭州","adname":"西湖区"}]}
                """));
        Optional<List<AmapPoiSearch.Poi>> result = search.search("西溪", "杭州", "test-key");

        assertThat(result).isPresent();
        List<AmapPoiSearch.Poi> pois = result.get();
        assertThat(pois).hasSize(2);
        assertThat(pois.get(0).name()).isEqualTo("西溪国家湿地公园");
        assertThat(pois.get(0).address()).isEqualTo("天目山路518号");
        assertThat(pois.get(0).lng()).isEqualTo("120.061159");
        assertThat(pois.get(0).lat()).isEqualTo("30.255079");
        assertThat(pois.get(0).city()).isEqualTo("杭州");
        // 地址为空回落 adname（区县），保证候选行可辨识
        assertThat(pois.get(1).address()).isEqualTo("西湖区");

        RecordedRequest recorded = server.takeRequest();
        String query = recorded.getPath();
        // 关键字/城市在 query 中是 URL 编码的（OkHttp 自动编码）
        assertThat(query).contains("keywords=%E8%A5%BF%E6%BA%AA").contains("city=%E6%9D%AD%E5%B7%9E")
                .contains("citylimit=true").contains("offset=10");
    }

    @Test
    public void cityNullSearchesNationwideWithoutCitylimit() throws Exception {
        server.enqueue(new MockResponse().setBody("{\"status\":\"1\",\"pois\":[]}"));
        search.search("西溪", null, "test-key");
        String query = server.takeRequest().getPath();
        assertThat(query).doesNotContain("citylimit");
    }

    @Test
    public void blankKeywordOrKeyShortCircuits() {
        assertThat(search.search("", "杭州", "k")).isEmpty();
        assertThat(search.search("西溪", "杭州", null)).isEmpty();
        assertThat(search.search("西溪", "杭州", " ")).isEmpty();
    }

    @Test
    public void failedStatusOrNoPoisYieldsEmptyList() {
        server.enqueue(new MockResponse().setBody("{\"status\":\"0\",\"info\":\"INVALID_USER_KEY\"}"));
        assertThat(search.search("西溪", "杭州", "bad")).isEmpty();

        server.enqueue(new MockResponse().setBody("{\"status\":\"1\",\"pois\":[]}"));
        Optional<List<AmapPoiSearch.Poi>> empty = search.search("不存在的地方", "杭州", "k");
        assertThat(empty).isPresent();
        assertThat(empty.get()).isEmpty();
    }

    @Test
    public void malformedEntriesSkipped() {
        // location 缺失/格式错的条目跳过，不拖垮整批
        server.enqueue(new MockResponse().setBody("""
                {"status":"1","pois":[
                  {"name":"坏的","location":"","cityname":"杭州"},
                  {"name":"好的","address":"x路","location":"120.1,30.2","cityname":"杭州"}]}
                """));
        Optional<List<AmapPoiSearch.Poi>> result = search.search("西溪", "杭州", "k");
        assertThat(result).isPresent();
        assertThat(result.get()).hasSize(1);
        assertThat(result.get().get(0).name()).isEqualTo("好的");
    }

    @Test
    public void serverErrorDegradesToEmpty() {
        server.enqueue(new MockResponse().setResponseCode(500));
        assertThat(search.search("西溪", "杭州", "k")).isEmpty();
    }
}
