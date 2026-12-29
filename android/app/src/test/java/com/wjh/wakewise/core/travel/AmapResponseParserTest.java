package com.wjh.wakewise.core.travel;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.Test;

import java.math.BigDecimal;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 高德响应解析与缓存键测试（自 backend AmapResponseParserTest 原样回放：
 * 纯函数，字面 JSON 夹具直接断言；Jackson path() → Gson 防御取值适配）。
 */
public class AmapResponseParserTest {

    private static JsonObject json(String raw) {
        return JsonParser.parseString(raw).getAsJsonObject();
    }

    @Test
    public void geocodeExtractsFirstLocation() {
        JsonObject root = json("""
                {"status":"1","info":"OK","geocodes":[
                  {"location":"116.481488,39.990464","level":"门址"},
                  {"location":"116.55,39.91"}]}
                """);
        assertThat(AmapResponseParser.extractGeocode(root)).contains("116.481488,39.990464");
    }

    @Test
    public void geocodeEmptyOrFailedReturnsEmpty() {
        assertThat(AmapResponseParser.extractGeocode(json("{\"status\":\"0\",\"info\":\"INVALID_USER_KEY\",\"geocodes\":[]}")))
                .isEmpty();
        assertThat(AmapResponseParser.extractGeocode(json("{\"status\":\"1\",\"geocodes\":[]}"))).isEmpty();
        assertThat(AmapResponseParser.extractGeocode(null)).isEmpty();
    }

    @Test
    public void regeocodeCityExtractsCityOrFallsBackToProvince() {
        JsonObject withCity = json("""
                {"status":"1","info":"OK","regeocode":{
                  "formatted_address":"浙江省嘉兴市海宁市长安镇某路1号",
                  "addressComponent":{"province":"浙江省","city":"嘉兴市","district":"海宁市"}}}
                """);
        assertThat(AmapResponseParser.extractRegeocodeCity(withCity)).contains("嘉兴市");

        // 直辖市/省直辖县级市：city 为空数组或空串时回落 province
        JsonObject municipality = json("""
                {"status":"1","info":"OK","regeocode":{
                  "formatted_address":"北京市朝阳区望京街道",
                  "addressComponent":{"province":"北京市","city":[],"district":"朝阳区"}}}
                """);
        assertThat(AmapResponseParser.extractRegeocodeCity(municipality)).contains("北京市");

        JsonObject directAdmin = json("""
                {"status":"1","info":"OK","regeocode":{
                  "addressComponent":{"province":"湖北省","city":"","district":"仙桃市"}}}
                """);
        assertThat(AmapResponseParser.extractRegeocodeCity(directAdmin)).contains("湖北省");

        assertThat(AmapResponseParser.extractRegeocodeCity(json("{\"status\":\"0\"}")))
                .isEmpty();
        assertThat(AmapResponseParser.extractRegeocodeCity(null)).isEmpty();
    }

    @Test
    public void regeocodeExtractsFormattedAddress() {
        JsonObject root = json("""
                {"status":"1","info":"OK","regeocode":{
                  "formatted_address":"北京市朝阳区望京街道阜通东大街6号"}}
                """);
        assertThat(AmapResponseParser.extractRegeocode(root)).contains("北京市朝阳区望京街道阜通东大街6号");
    }

    @Test
    public void regeocodeEmptyOrFailedReturnsEmpty() {
        assertThat(AmapResponseParser.extractRegeocode(
                json("{\"status\":\"0\",\"info\":\"INVALID_USER_KEY\",\"regeocode\":{}}"))).isEmpty();
        assertThat(AmapResponseParser.extractRegeocode(json("{\"status\":\"1\",\"regeocode\":{}}"))).isEmpty();
        assertThat(AmapResponseParser.extractRegeocode(null)).isEmpty();
    }

    @Test
    public void walkingAndDrivingReadPathsDuration() {
        JsonObject walking = json("{\"status\":\"1\",\"route\":{\"origin\":\"0,0\",\"paths\":[{\"distance\":1500,\"duration\":1080}]}}");
        assertThat(AmapResponseParser.extractPathsDuration(walking)).contains(1080);

        JsonObject driving = json("{\"status\":\"1\",\"route\":{\"paths\":[{\"distance\":9800,\"duration\":1450}]}}");
        assertThat(AmapResponseParser.extractPathsDuration(driving)).contains(1450);

        // 高德真实响应：duration/distance 均为字符串数字（2026-10-30 真 key 冒烟发现）
        JsonObject realShape = json("{\"status\":\"1\",\"info\":\"OK\",\"count\":\"1\",\"route\":{\"origin\":\"116.316,39.984\","
                + "\"destination\":\"116.322,39.895\",\"taxi_cost\":\"38\","
                + "\"paths\":[{\"distance\":\"12169\",\"duration\":\"1343\",\"strategy\":\"速度最快\"}]}}");
        assertThat(AmapResponseParser.extractPathsDuration(realShape)).contains(1343);
    }

    @Test
    public void transitReadsTransitsDuration() {
        JsonObject transit = json("""
                {"status":"1","route":{"origin":"0,0","distance":8000,
                 "transits":[{"cost":"4.0","duration":1920,"nightflag":"0","walking_distance":600}]}}
                """);
        assertThat(AmapResponseParser.extractTransitDuration(transit)).contains(1920);
    }

    @Test
    public void bicyclingV4ReadsDataPathsDuration() {
        JsonObject v4 = json("""
                {"errcode":0,"errmsg":"OK","data":{"origin":"0,0","paths":[{"distance":3100,"duration":960}]}}
                """);
        assertThat(AmapResponseParser.extractBicyclingDuration(v4)).contains(960);

        JsonObject v4Failed = json("{\"errcode\":10001,\"errmsg\":\"INVALID_USER_KEY\"}");
        assertThat(AmapResponseParser.extractBicyclingDuration(v4Failed)).isEmpty();
    }

    @Test
    public void malformedOrZeroDurationsAreRejected() {
        // v3 失败 / 路径缺失 / 0 秒一律拒绝，调用方降级
        assertThat(AmapResponseParser.extractPathsDuration(json("{\"status\":\"0\"}"))).isEmpty();
        assertThat(AmapResponseParser.extractPathsDuration(json("{\"status\":\"1\",\"route\":{}}"))).isEmpty();
        assertThat(AmapResponseParser.extractPathsDuration(
                json("{\"status\":\"1\",\"route\":{\"paths\":[{\"duration\":0}]}}"))).isEmpty();
        // 非数字文本同样拒绝
        assertThat(AmapResponseParser.extractPathsDuration(
                json("{\"status\":\"1\",\"route\":{\"paths\":[{\"duration\":\"abc\"}]}}"))).isEmpty();
    }

    @Test
    public void parseLocationSplitsLngLat() {
        BigDecimal[] ll = AmapClient.parseLocation("116.481488,39.990464");
        assertThat(ll).isNotNull();
        assertThat(ll[0]).isEqualByComparingTo("116.481488");
        assertThat(ll[1]).isEqualByComparingTo("39.990464");

        assertThat(AmapClient.parseLocation("bad")).isNull();
        assertThat(AmapClient.parseLocation("116.4,39.9,0")).isNull();
        assertThat(AmapClient.parseLocation(null)).isNull();
    }

    @Test
    public void routeKeyCompactsTo4dpAndStaysWithinColumnWidth() {
        String key = RouteKey.of(
                "116.481488,39.990464", "116.588031,39.931101", "TRANSIT");
        assertThat(key).isEqualTo("o116.4815,39.9905|d116.5880,39.9311|mTRANSIT");
        assertThat(key.length()).isLessThanOrEqualTo(64);
    }

    // ------------------------------------------------------------------ 实况天气（Task 4，自 Task 1 后端用例回放）

    @Test
    public void adcodeExtractsFromGeocodeResponse() {
        JsonObject root = json("""
                {"status":"1","info":"OK","geocodes":[
                  {"location":"120.16,30.28","adcode":"330106"}]}
                """);
        assertThat(AmapResponseParser.extractAdcode(root)).contains("330106");
    }

    @Test
    public void adcodeEmptyOrFailedReturnsEmpty() {
        // status=0（key 非法）/ 空数组 / 缺 adcode 字段全部 empty
        assertThat(AmapResponseParser.extractAdcode(json("{\"status\":\"0\",\"geocodes\":[]}"))).isEmpty();
        assertThat(AmapResponseParser.extractAdcode(json("{\"status\":\"1\",\"geocodes\":[]}"))).isEmpty();
        assertThat(AmapResponseParser.extractAdcode(
                json("{\"status\":\"1\",\"geocodes\":[{\"location\":\"120.1,30.2\"}]}"))).isEmpty();
        assertThat(AmapResponseParser.extractAdcode(null)).isEmpty();
    }

    @Test
    public void liveWeatherParsesLivesZero() {
        JsonObject root = json("""
                {"status":"1","count":"1","info":"OK","infocode":"10000","lives":[
                  {"province":"浙江","city":"杭州","adcode":"330106",
                   "weather":"小雨","temperature":"5",
                   "winddirection":"东北","windpower":"≤3",
                   "humidity":"87","reporttime":"2026-12-10 06:32:18"}]}
                """);
        Optional<AmapResponseParser.LiveWeather> live = AmapResponseParser.parseLiveWeather(root);
        assertThat(live).isPresent();
        assertThat(live.get().temperatureC).isEqualTo("5");
        assertThat(live.get().weather).isEqualTo("小雨");
        assertThat(live.get().humidity).isEqualTo("87");
        assertThat(live.get().windDirection).isEqualTo("东北");
        assertThat(live.get().windPower).isEqualTo("≤3");
        assertThat(live.get().reportTime).isEqualTo("2026-12-10 06:32:18");
    }

    @Test
    public void liveWeatherNumericFieldsStillParse() {
        // 夹具数字型字段（temperature/humidity 为数字节点而非字符串）：
        // Gson getAsString 天然转字符串，与真实响应的 "5"/"87" 行为一致
        JsonObject root = json("""
                {"status":"1","count":"1","info":"OK","infocode":"10000","lives":[
                  {"province":"浙江","city":"杭州","adcode":"330106",
                   "weather":"晴","temperature":18,
                   "winddirection":"东南","windpower":"3",
                   "humidity":62,"reporttime":"2026-12-10 06:32:18"}]}
                """);
        Optional<AmapResponseParser.LiveWeather> live = AmapResponseParser.parseLiveWeather(root);
        assertThat(live).isPresent();
        assertThat(live.get().temperatureC).isEqualTo("18");
        assertThat(live.get().humidity).isEqualTo("62");
        assertThat(live.get().weather).isEqualTo("晴");
    }

    @Test
    public void liveWeatherFailedOrEmptyReturnsEmpty() {
        // status=0（key 非法/类型错误）、lives 空数组、缺字段、null root 全部 empty
        assertThat(AmapResponseParser.parseLiveWeather(
                json("{\"status\":\"0\",\"info\":\"INVALID_USER_KEY\",\"lives\":[]}"))).isEmpty();
        assertThat(AmapResponseParser.parseLiveWeather(
                json("{\"status\":\"1\",\"lives\":[]}"))).isEmpty();
        assertThat(AmapResponseParser.parseLiveWeather(
                json("{\"status\":\"1\",\"lives\":[{\"weather\":\"小雨\"}]}"))).isEmpty();
        assertThat(AmapResponseParser.parseLiveWeather(null)).isEmpty();
    }
}
