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
                {"status":"1","tips":[
                  {"name":"西溪国家湿地公园","address":"天目山路518号","location":"120.061159,30.255079","district":"浙江省杭州市西湖区"},
                  {"name":"南京西溪花园","address":"","location":"118.7,32.0","district":"江苏省南京市鼓楼区"},
                  {"name":"西溪湿地北门","address":"","location":"120.06,30.26","district":"浙江省杭州市西湖区"}]}
                """));
        Optional<List<AmapPoiSearch.Poi>> result = search.search("西溪", "杭州", "test-key");

        assertThat(result).isPresent();
        List<AmapPoiSearch.Poi> pois = result.get();
        assertThat(pois).hasSize(3);
        assertThat(pois.get(0).name()).isEqualTo("西溪国家湿地公园");
        assertThat(pois.get(0).address()).isEqualTo("天目山路518号");
        assertThat(pois.get(0).lng()).isEqualTo("120.061159");
        assertThat(pois.get(0).lat()).isEqualTo("30.255079");
        assertThat(pois.get(0).city()).contains("杭州市");
        assertThat(pois.get(0).sameCity()).isTrue();
        // 偏好城市命中项置顶：杭州的两条在前，南京那条排最后
        assertThat(pois.get(1).sameCity()).isTrue();
        assertThat(pois.get(2).name()).isEqualTo("南京西溪花园");
        assertThat(pois.get(2).sameCity()).isFalse();
        // 地址为空回落 district，保证候选行可辨识
        assertThat(pois.get(2).address()).contains("南京市");

        RecordedRequest recorded = server.takeRequest();
        String query = recorded.getPath();
        // 关键字/城市在 query 中是 URL 编码的（OkHttp 自动编码）
        assertThat(query).contains("keywords=%E8%A5%BF%E6%BA%AA").contains("city=%E6%9D%AD%E5%B7%9E")
                // 关键：citylimit=false —— 城市只做排序参考，绝不做硬过滤
                .contains("citylimit=false").contains("datatype=all");
    }

    @Test
    public void noPreferredCitySendsNoCityParams() throws Exception {
        server.enqueue(new MockResponse().setBody("{\"status\":\"1\",\"tips\":[]}"));
        search.search("西溪", null, "test-key");
        String query = server.takeRequest().getPath();
        assertThat(query).doesNotContain("city=").doesNotContain("citylimit");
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

        server.enqueue(new MockResponse().setBody("{\"status\":\"1\",\"tips\":[]}"));
        Optional<List<AmapPoiSearch.Poi>> empty = search.search("不存在的地方", "杭州", "k");
        assertThat(empty).isPresent();
        assertThat(empty.get()).isEmpty();
    }

    @Test
    public void malformedEntriesSkipped() {
        // location 缺失/格式错的条目跳过，不拖垮整批
        server.enqueue(new MockResponse().setBody("""
                {"status":"1","tips":[
                  {"name":"坏的","location":"","district":"浙江省杭州市"},
                  {"name":"好的","address":"x路","location":"120.1,30.2","district":"浙江省杭州市"}]}
                """));
        Optional<List<AmapPoiSearch.Poi>> result = search.search("西溪", "杭州", "k");
        assertThat(result).isPresent();
        assertThat(result.get()).hasSize(1);
        assertThat(result.get().get(0).name()).isEqualTo("好的");
    }

    @Test
    public void relevanceFilterDropsUnrelatedNames() {
        // 真实场景：搜"数橙科技"，高德返回大量字形相近的无关地点
        assertThat(AmapPoiSearch.matchesKeyword("数橙科技", "数橙科技")).isTrue();
        assertThat(AmapPoiSearch.matchesKeyword("杭州数橙科技有限公司", "数橙科技")).isTrue();
        assertThat(AmapPoiSearch.matchesKeyword("数橙", "数橙科技")).isTrue();
        // 只共享"科技"（通用后缀）不算相关
        assertThat(AmapPoiSearch.matchesKeyword("某某科技有限公司", "数橙科技")).isFalse();
        // 完全无关（字形相近但无共同连续片段）
        assertThat(AmapPoiSearch.matchesKeyword("廊坊曙成科技有限公司", "数橙科技")).isFalse();
        assertThat(AmapPoiSearch.matchesKeyword("南京曙程科技", "数橙科技")).isFalse();
        assertThat(AmapPoiSearch.matchesKeyword("无锡术成科技有限公司", "数橙科技")).isFalse();
        // 瑞幸咖啡案例：只命中"科技"（通用）→ 剔除（用户报的问题就是这个）
        assertThat(AmapPoiSearch.matchesKeyword("瑞幸咖啡(数码科技大厦店)", "数橙科技")).isFalse();
        assertThat(AmapPoiSearch.matchesKeyword("瑞幸咖啡(万象城店)", "数橙科技")).isFalse();
    }

    @Test
    public void relevanceFilterKeepsResultsWhenAllFiltered() {
        // 过滤后全空时保留原始结果（宁可多不可空）
        server.enqueue(new MockResponse().setBody(
                "{\"status\":\"1\",\"tips\":[" +
                "{\"name\":\"完全无关的地点\",\"address\":\"x\",\"location\":\"120.1,30.2\"," +
                "\"district\":\"浙江省杭州市\"}]}"));
        Optional<List<AmapPoiSearch.Poi>> result = search.search("独特关键词", "杭州", "k");
        assertThat(result).isPresent();
        assertThat(result.get()).hasSize(1);
    }

    @Test
    public void serverErrorDegradesToEmpty() {
        server.enqueue(new MockResponse().setResponseCode(500));
        assertThat(search.search("西溪", "杭州", "k")).isEmpty();
    }
}
