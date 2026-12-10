package com.wjh.wakewise.domain;

import com.wjh.wakewise.core.model.UserProfile;
import com.wjh.wakewise.core.travel.AmapClient;
import com.wjh.wakewise.core.travel.AmapResponseParser;
import com.wjh.wakewise.data.local.LiveWeatherSnapshotDao;
import com.wjh.wakewise.data.local.LiveWeatherSnapshotEntity;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 高德实况缓存语义（自 backend LiveWeatherServiceTest 移植）：纯 JUnit4 + 内存桩
 * （DAO 内存实现、AmapClient 子类化），不引入 Mockito/Spring 上下文。
 *
 * 覆盖：key 空白不触网 / city 空白不触网 / 缓存命中不触网 / 过期重拉落新缓存
 * （TTL 30 分钟、adcode 走缓存列优先不重新取码）/ 拉取失败不删旧行 /
 * 无行先 geocode 取码 / 取码失败降级 empty / 换城自然 miss 不串城 /
 * 快照写入 best-effort（写失败不影响本次结果）。
 */
public class CachedLiveWeatherSourceTest {

    private static final AmapResponseParser.LiveWeather LIVE =
            live("5", "小雨", "87", "东北", "≤3", "2026-12-10 06:32:18");

    private final MemoryLiveWeatherDao dao = new MemoryLiveWeatherDao();
    private final StubAmapClient client = new StubAmapClient();
    private final CachedLiveWeatherSource source = new CachedLiveWeatherSource(dao, client);

    // ------------------------------------------------------------------ 守卫

    @Test
    public void blankKeyReturnsEmptyWithoutNetwork() {
        // key 空白（BYOK 未启用/半值）或缺失：直接 empty，不发任何网络请求
        assertThat(source.get(user("杭州"), " ")).isEmpty();
        assertThat(source.get(user("杭州"), null)).isEmpty();
        assertThat(source.get(user("杭州"), "")).isEmpty();
        assertThat(client.adcodeCalls).isZero();
        assertThat(client.liveCalls).isZero();
        assertThat(dao.rows).isEmpty();
    }

    @Test
    public void blankCityReturnsEmptyWithoutNetwork() {
        // 守卫序在缓存查询之前：城市缺失（单机版未设置画像）同样不触网
        assertThat(source.get(user(null), "key")).isEmpty();
        assertThat(source.get(user("  "), "key")).isEmpty();
        assertThat(source.get(null, "key")).isEmpty();
        assertThat(client.adcodeCalls).isZero();
        assertThat(client.liveCalls).isZero();
    }

    // ------------------------------------------------------------------ 缓存

    @Test
    public void cacheHitReturnsRowWithoutNetwork() {
        long now = System.currentTimeMillis();
        dao.rows.add(row("fresh", "杭州", "330106",
                now - 10 * 60_000L, now + 20 * 60_000L));

        Optional<AmapResponseParser.LiveWeather> live = source.get(user("杭州"), "key");

        assertThat(live).isPresent();
        assertThat(live.get().temperatureC).isEqualTo("8");
        assertThat(live.get().weather).isEqualTo("晴");
        assertThat(live.get().humidity).isEqualTo("50");
        assertThat(live.get().windDirection).isEqualTo("东");
        assertThat(live.get().windPower).isEqualTo("3");
        assertThat(live.get().reportTime).isNull(); // reporttime 不落库，命中路径置 null
        assertThat(client.adcodeCalls).isZero();
        assertThat(client.liveCalls).isZero();
        assertThat(dao.rows).hasSize(1); // 命中不落新行
    }

    @Test
    public void expiredCacheRefetchesAndStoresNewRow() {
        long now = System.currentTimeMillis();
        dao.rows.add(row("stale", "杭州", "330106",
                now - 31 * 60_000L, now - 60_000L));
        client.liveResult = Optional.of(LIVE);

        long before = System.currentTimeMillis();
        Optional<AmapResponseParser.LiveWeather> live = source.get(user("杭州"), "key");
        long after = System.currentTimeMillis();

        assertThat(live).isPresent();
        assertThat(live.get().weather).isEqualTo("小雨");
        assertThat(live.get().temperatureC).isEqualTo("5");
        assertThat(client.liveCalls).isEqualTo(1);
        assertThat(client.adcodeCalls).isZero(); // adcode 缓存列优先，过期未重新地理编码
        assertThat(dao.rows).hasSize(2); // 旧行保留 + 新行

        LiveWeatherSnapshotEntity saved = dao.rows.stream()
                .max(Comparator.comparingLong(r -> r.observedAt)).orElseThrow();
        assertThat(saved.city).isEqualTo("杭州");
        assertThat(saved.adcode).isEqualTo("330106");
        assertThat(saved.weather).isEqualTo("小雨");
        assertThat(saved.temperatureC).isEqualTo("5");
        assertThat(saved.expiresAt).isBetween(
                before + 30 * 60_000L - 1_000L, after + 30 * 60_000L + 1_000L);
    }

    @Test
    public void fetchFailureReturnsEmptyAndKeepsOldRow() {
        long now = System.currentTimeMillis();
        dao.rows.add(row("stale", "杭州", "330106",
                now - 45 * 60_000L, now - 15 * 60_000L));
        client.liveResult = Optional.empty(); // weatherInfo 失败（桩 empty）

        assertThat(source.get(user("杭州"), "key")).isEmpty();
        assertThat(client.liveCalls).isEqualTo(1);
        assertThat(client.adcodeCalls).isZero(); // 旧行的 adcode 列仍复用
        assertThat(dao.rows).hasSize(1); // 旧缓存行不误删，留待下次过期窗口
        assertThat(dao.rows.get(0).id).isEqualTo("stale");
    }

    // ------------------------------------------------------------------ 取码

    @Test
    public void noAdcodeRowGeocodesThenFetches() {
        client.adcodeResult = Optional.of("330106");
        client.liveResult = Optional.of(LIVE);

        Optional<AmapResponseParser.LiveWeather> live = source.get(user("杭州"), "key");

        assertThat(live).isPresent();
        assertThat(live.get().weather).isEqualTo("小雨");
        assertThat(client.adcodeCalls).isEqualTo(1); // 无行才走 geocode 链取码
        assertThat(client.liveCalls).isEqualTo(1);
        assertThat(dao.rows).hasSize(1);
        LiveWeatherSnapshotEntity saved = dao.rows.get(0);
        assertThat(saved.city).isEqualTo("杭州");
        assertThat(saved.adcode).isEqualTo("330106");
        assertThat(saved.weather).isEqualTo("小雨");
        assertThat(saved.temperatureC).isEqualTo("5");
    }

    @Test
    public void geocodeFailureReturnsEmptyWithoutWeatherCall() {
        client.adcodeResult = Optional.empty();

        assertThat(source.get(user("杭州"), "key")).isEmpty();
        assertThat(client.adcodeCalls).isEqualTo(1);
        assertThat(client.liveCalls).isZero(); // 取码失败不再打天气接口
        assertThat(dao.rows).isEmpty();
    }

    @Test
    public void cityChangeMissesCacheAndRegeocodes() {
        long now = System.currentTimeMillis();
        dao.rows.add(row("hz", "杭州", "330106",
                now - 5 * 60_000L, now + 25 * 60_000L));
        client.adcodeResult = Optional.of("310000");
        client.liveResult = Optional.of(LIVE);

        Optional<AmapResponseParser.LiveWeather> live = source.get(user("上海"), "key");

        // 换城自然 miss：杭州的缓存/adcode 不串到上海，重新取码落新行
        assertThat(live).isPresent();
        assertThat(client.adcodeCalls).isEqualTo(1);
        assertThat(client.liveCalls).isEqualTo(1);
        LiveWeatherSnapshotEntity saved = dao.rows.stream()
                .filter(r -> "上海".equals(r.city)).findFirst().orElseThrow();
        assertThat(saved.adcode).isEqualTo("310000");
    }

    // ------------------------------------------------------------------ 写入 best-effort

    @Test
    public void snapshotSaveFailureStillReturnsLive() {
        dao.failInserts = true; // Room 写入失败（桩抛异常）
        client.adcodeResult = Optional.of("330106");
        client.liveResult = Optional.of(LIVE);

        Optional<AmapResponseParser.LiveWeather> live = source.get(user("杭州"), "key");

        // 缓存 only：写失败仅损失下次命中率，不影响本次结果
        assertThat(live).isPresent();
        assertThat(live.get().weather).isEqualTo("小雨");
    }

    // ------------------------------------------------------------------ 桩

    private static UserProfile user(String city) {
        UserProfile user = new UserProfile();
        user.setCity(city);
        return user;
    }

    private static AmapResponseParser.LiveWeather live(String temperatureC, String weather,
                                                        String humidity, String windDirection,
                                                        String windPower, String reportTime) {
        AmapResponseParser.LiveWeather snapshot = new AmapResponseParser.LiveWeather();
        snapshot.temperatureC = temperatureC;
        snapshot.weather = weather;
        snapshot.humidity = humidity;
        snapshot.windDirection = windDirection;
        snapshot.windPower = windPower;
        snapshot.reportTime = reportTime;
        return snapshot;
    }

    private static LiveWeatherSnapshotEntity row(String id, String city, String adcode,
                                                 long observedAt, long expiresAt) {
        LiveWeatherSnapshotEntity entity = new LiveWeatherSnapshotEntity();
        entity.id = id;
        entity.city = city;
        entity.adcode = adcode;
        entity.weather = "晴";
        entity.temperatureC = "8";
        entity.humidity = "50";
        entity.windDirection = "东";
        entity.windPower = "3";
        entity.observedAt = observedAt;
        entity.expiresAt = expiresAt;
        entity.createdAt = observedAt;
        return entity;
    }

    /** AmapClient 桩：geocode 取码链（adcode）与实况（liveWeather）按注入返回并计数。 */
    private static class StubAmapClient extends AmapClient {
        Optional<String> adcodeResult = Optional.empty();
        Optional<AmapResponseParser.LiveWeather> liveResult = Optional.empty();
        int adcodeCalls;
        int liveCalls;

        @Override
        public Optional<String> adcode(String address, String key) {
            adcodeCalls++;
            return adcodeResult;
        }

        @Override
        public Optional<AmapResponseParser.LiveWeather> liveWeather(String adcode, String key) {
            liveCalls++;
            return liveResult;
        }
    }

    /** 内存 DAO 桩：镜像 Room 查询语义（未过期最新 / 该城最新不限过期 / 插入）。 */
    private static class MemoryLiveWeatherDao implements LiveWeatherSnapshotDao {

        final List<LiveWeatherSnapshotEntity> rows = new ArrayList<>();
        boolean failInserts;

        @Override
        public LiveWeatherSnapshotEntity findFresh(String city, long nowMillis) {
            return rows.stream()
                    .filter(r -> city.equals(r.city) && r.expiresAt > nowMillis)
                    .max(Comparator.comparingLong(r -> r.observedAt))
                    .orElse(null);
        }

        @Override
        public LiveWeatherSnapshotEntity findLatest(String city) {
            return rows.stream()
                    .filter(r -> city.equals(r.city))
                    .max(Comparator.comparingLong(r -> r.observedAt))
                    .orElse(null);
        }

        @Override
        public long insert(LiveWeatherSnapshotEntity snapshot) {
            if (failInserts) {
                throw new IllegalStateException("insert 失败（桩）");
            }
            rows.add(snapshot);
            return rows.size();
        }
    }
}
