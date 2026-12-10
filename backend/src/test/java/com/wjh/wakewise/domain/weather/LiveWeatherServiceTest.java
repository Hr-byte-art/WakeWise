package com.wjh.wakewise.domain.weather;

import com.wjh.wakewise.domain.travel.AmapClient;
import com.wjh.wakewise.domain.travel.AmapResponseParser;
import com.wjh.wakewise.domain.user.CredentialService;
import com.wjh.wakewise.domain.user.UserAccount;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Example;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.repository.query.FluentQuery;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 高德实况服务缓存语义：纯 JUnit + 内存桩（仓储 Map 实现、AmapClient 子类化），
 * 不引入 Mockito/Spring 上下文。
 *
 * 覆盖：key 空白不触网 / 缓存命中不触网 / 过期重拉落新缓存（TTL 30 分钟、
 * adcode 走缓存列优先不重新取码）/ 拉取失败不删旧行 / 无行先 geocode 取码 /
 * 取码失败降级 empty / 换城自然 miss 不串城。
 */
class LiveWeatherServiceTest {

    private static final AmapResponseParser.LiveWeather LIVE =
            new AmapResponseParser.LiveWeather("5", "小雨", "87", "东北", "≤3", "2026-12-10 06:32:18");

    private static final CredentialService.AmapAccess OK_ACCESS =
            new CredentialService.AmapAccess(CredentialService.Source.SERVER, "server-key");

    private final InMemoryLiveWeatherRepository repository = new InMemoryLiveWeatherRepository();
    private final StubAmapClient amapClient = new StubAmapClient();
    private final LiveWeatherService service = new LiveWeatherService(repository, amapClient);

    // ------------------------------------------------------------------ 守卫

    @Test
    void keyBlankOrAccessUnavailableReturnsEmptyWithoutNetwork() {
        // key 空白（凭据未启用/半值）或 access 不可用：直接 empty，不发任何网络请求
        assertThat(service.getLive(user("杭州"),
                new CredentialService.AmapAccess(CredentialService.Source.SERVER, " "))).isEmpty();
        assertThat(service.getLive(user("杭州"),
                new CredentialService.AmapAccess(CredentialService.Source.OFF, null))).isEmpty();
        assertThat(service.getLive(user("杭州"), null)).isEmpty();
        assertThat(amapClient.adcodeCalls).isZero();
        assertThat(amapClient.liveCalls).isZero();
    }

    @Test
    void cityBlankReturnsEmptyWithoutNetwork() {
        assertThat(service.getLive(user(null), OK_ACCESS)).isEmpty();
        assertThat(service.getLive(user("  "), OK_ACCESS)).isEmpty();
        assertThat(amapClient.adcodeCalls).isZero();
        assertThat(amapClient.liveCalls).isZero();
    }

    // ------------------------------------------------------------------ 缓存

    @Test
    void cacheHitReturnsRowWithoutCallingAmap() {
        repository.save(row("fresh", "杭州", "330106",
                Instant.now().minus(Duration.ofMinutes(10)), Instant.now().plus(Duration.ofMinutes(20))));

        Optional<AmapResponseParser.LiveWeather> live = service.getLive(user("杭州"), OK_ACCESS);

        assertThat(live).isPresent();
        assertThat(live.get().temperatureC()).isEqualTo("8");
        assertThat(live.get().weather()).isEqualTo("晴");
        assertThat(live.get().humidity()).isEqualTo("50");
        assertThat(live.get().windDirection()).isEqualTo("东");
        assertThat(live.get().windPower()).isEqualTo("3");
        assertThat(live.get().reportTime()).isNull(); // 表未存 reporttime 列，命中路径置 null
        assertThat(amapClient.adcodeCalls).isZero();
        assertThat(amapClient.liveCalls).isZero();
        assertThat(repository.count()).isEqualTo(1); // 命中不落新行
    }

    @Test
    void expiredCacheRefetchesAndStoresNewRow() {
        repository.save(row("stale", "杭州", "330106",
                Instant.now().minus(Duration.ofMinutes(31)), Instant.now().minus(Duration.ofMinutes(1))));
        amapClient.liveResult = Optional.of(LIVE);

        Instant before = Instant.now();
        Optional<AmapResponseParser.LiveWeather> live = service.getLive(user("杭州"), OK_ACCESS);
        Instant after = Instant.now();

        assertThat(live).contains(LIVE);
        assertThat(amapClient.liveCalls).isEqualTo(1);
        assertThat(amapClient.adcodeCalls).isZero(); // adcode 缓存列优先，过期未重新地理编码
        assertThat(repository.count()).isEqualTo(2); // 旧行保留 + 新行

        LiveWeatherSnapshot saved = repository.findAll().stream()
                .max(Comparator.comparing(LiveWeatherSnapshot::getObservedAt)).orElseThrow();
        assertThat(saved.getCity()).isEqualTo("杭州");
        assertThat(saved.getAdcode()).isEqualTo("330106");
        assertThat(saved.getWeather()).isEqualTo("小雨");
        assertThat(saved.getTemperatureC()).isEqualTo("5");
        assertThat(saved.getExpiresAt()).isBetween(
                before.plus(Duration.ofMinutes(30)).minusSeconds(1),
                after.plus(Duration.ofMinutes(30)).plusSeconds(1));
    }

    @Test
    void fetchFailureReturnsEmptyAndKeepsOldRow() {
        repository.save(row("stale", "杭州", "330106",
                Instant.now().minus(Duration.ofMinutes(45)), Instant.now().minus(Duration.ofMinutes(15))));
        amapClient.liveResult = Optional.empty(); // weatherInfo 失败（桩 empty）

        assertThat(service.getLive(user("杭州"), OK_ACCESS)).isEmpty();
        assertThat(amapClient.liveCalls).isEqualTo(1);
        assertThat(amapClient.adcodeCalls).isZero(); // 旧行的 adcode 列仍复用
        assertThat(repository.count()).isEqualTo(1); // 旧缓存行不误删
        assertThat(repository.findById("stale")).isPresent();
    }

    // ------------------------------------------------------------------ 取码

    @Test
    void noAdcodeRowGeocodesThenFetches() {
        amapClient.adcodeResult = Optional.of("330106");
        amapClient.liveResult = Optional.of(LIVE);

        Optional<AmapResponseParser.LiveWeather> live = service.getLive(user("杭州"), OK_ACCESS);

        assertThat(live).contains(LIVE);
        assertThat(amapClient.adcodeCalls).isEqualTo(1); // 无行才走 geocode 链取码
        assertThat(amapClient.liveCalls).isEqualTo(1);
        assertThat(repository.count()).isEqualTo(1);
        LiveWeatherSnapshot saved = repository.findAll().get(0);
        assertThat(saved.getCity()).isEqualTo("杭州");
        assertThat(saved.getAdcode()).isEqualTo("330106");
        assertThat(saved.getWeather()).isEqualTo("小雨");
    }

    @Test
    void geocodeFailureReturnsEmptyWithoutWeatherCall() {
        amapClient.adcodeResult = Optional.empty();

        assertThat(service.getLive(user("杭州"), OK_ACCESS)).isEmpty();
        assertThat(amapClient.adcodeCalls).isEqualTo(1);
        assertThat(amapClient.liveCalls).isZero(); // 取码失败不再打天气接口
        assertThat(repository.count()).isZero();
    }

    @Test
    void cityChangeMissesCacheAndRegeocodes() {
        repository.save(row("hz", "杭州", "330106",
                Instant.now().minus(Duration.ofMinutes(5)), Instant.now().plus(Duration.ofMinutes(25))));
        amapClient.adcodeResult = Optional.of("310000");
        amapClient.liveResult = Optional.of(LIVE);

        Optional<AmapResponseParser.LiveWeather> live = service.getLive(user("上海"), OK_ACCESS);

        // 换城自然 miss：杭州的缓存/adcode 不串到上海，重新取码落新行
        assertThat(live).contains(LIVE);
        assertThat(amapClient.adcodeCalls).isEqualTo(1);
        assertThat(amapClient.liveCalls).isEqualTo(1);
        LiveWeatherSnapshot saved = repository.findAll().stream()
                .filter(s -> "上海".equals(s.getCity())).findFirst().orElseThrow();
        assertThat(saved.getAdcode()).isEqualTo("310000");
    }

    // ------------------------------------------------------------------ 桩

    private static UserAccount user(String city) {
        UserAccount user = new UserAccount();
        user.setCity(city);
        return user;
    }

    private static LiveWeatherSnapshot row(String id, String city, String adcode,
                                           Instant observedAt, Instant expiresAt) {
        LiveWeatherSnapshot snapshot = new LiveWeatherSnapshot();
        snapshot.setId(id);
        snapshot.setCity(city);
        snapshot.setAdcode(adcode);
        snapshot.setWeather("晴");
        snapshot.setTemperatureC("8");
        snapshot.setHumidity("50");
        snapshot.setWindDirection("东");
        snapshot.setWindPower("3");
        snapshot.setObservedAt(observedAt);
        snapshot.setExpiresAt(expiresAt);
        return snapshot;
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

    /** 内存仓储桩：Map 实现，仅实现 service 触达的方法，其余测试不触达、命中即抛。 */
    private static class InMemoryLiveWeatherRepository implements LiveWeatherSnapshotRepository {

        private final Map<String, LiveWeatherSnapshot> rows = new LinkedHashMap<>();

        @Override
        public Optional<LiveWeatherSnapshot> findFirstByCityAndExpiresAtAfterOrderByObservedAtDesc(
                String city, Instant now) {
            return rows.values().stream()
                    .filter(s -> city.equals(s.getCity()) && s.getExpiresAt().isAfter(now))
                    .max(Comparator.comparing(LiveWeatherSnapshot::getObservedAt));
        }

        @Override
        public Optional<LiveWeatherSnapshot> findFirstByCityOrderByObservedAtDesc(String city) {
            return rows.values().stream()
                    .filter(s -> city.equals(s.getCity()))
                    .max(Comparator.comparing(LiveWeatherSnapshot::getObservedAt));
        }

        @Override
        public <S extends LiveWeatherSnapshot> S save(S entity) {
            rows.put(entity.getId(), entity);
            return entity;
        }

        @Override
        public List<LiveWeatherSnapshot> findAll() {
            return new ArrayList<>(rows.values());
        }

        @Override
        public Optional<LiveWeatherSnapshot> findById(String id) {
            return Optional.ofNullable(rows.get(id));
        }

        @Override
        public boolean existsById(String id) {
            return rows.containsKey(id);
        }

        @Override
        public long count() {
            return rows.size();
        }

        @Override
        public void deleteById(String id) {
            rows.remove(id);
        }

        @Override
        public void delete(LiveWeatherSnapshot entity) {
            rows.remove(entity.getId());
        }

        @Override
        public void deleteAll() {
            rows.clear();
        }

        // —— 以下派生方法 service 不触达，桩不实现 ——
        @Override public <S extends LiveWeatherSnapshot> List<S> saveAll(Iterable<S> entities) { throw new UnsupportedOperationException("桩未实现"); }
        @Override public List<LiveWeatherSnapshot> findAllById(Iterable<String> ids) { throw new UnsupportedOperationException("桩未实现"); }
        @Override public void deleteAllById(Iterable<? extends String> ids) { throw new UnsupportedOperationException("桩未实现"); }
        @Override public void deleteAll(Iterable<? extends LiveWeatherSnapshot> entities) { throw new UnsupportedOperationException("桩未实现"); }
        @Override public List<LiveWeatherSnapshot> findAll(Sort sort) { throw new UnsupportedOperationException("桩未实现"); }
        @Override public Page<LiveWeatherSnapshot> findAll(Pageable pageable) { throw new UnsupportedOperationException("桩未实现"); }
        @Override public <S extends LiveWeatherSnapshot> Optional<S> findOne(Example<S> example) { throw new UnsupportedOperationException("桩未实现"); }
        @Override public <S extends LiveWeatherSnapshot> List<S> findAll(Example<S> example) { throw new UnsupportedOperationException("桩未实现"); }
        @Override public <S extends LiveWeatherSnapshot> List<S> findAll(Example<S> example, Sort sort) { throw new UnsupportedOperationException("桩未实现"); }
        @Override public <S extends LiveWeatherSnapshot> Page<S> findAll(Example<S> example, Pageable pageable) { throw new UnsupportedOperationException("桩未实现"); }
        @Override public <S extends LiveWeatherSnapshot> long count(Example<S> example) { throw new UnsupportedOperationException("桩未实现"); }
        @Override public <S extends LiveWeatherSnapshot> boolean exists(Example<S> example) { throw new UnsupportedOperationException("桩未实现"); }
        @Override public <S extends LiveWeatherSnapshot, R> R findBy(Example<S> example, Function<FluentQuery.FetchableFluentQuery<S>, R> queryFunction) { throw new UnsupportedOperationException("桩未实现"); }
        @Override public void flush() { throw new UnsupportedOperationException("桩未实现"); }
        @Override public <S extends LiveWeatherSnapshot> S saveAndFlush(S entity) { throw new UnsupportedOperationException("桩未实现"); }
        @Override public <S extends LiveWeatherSnapshot> List<S> saveAllAndFlush(Iterable<S> entities) { throw new UnsupportedOperationException("桩未实现"); }
        @Override public void deleteAllInBatch(Iterable<LiveWeatherSnapshot> entities) { throw new UnsupportedOperationException("桩未实现"); }
        @Override public void deleteAllByIdInBatch(Iterable<String> ids) { throw new UnsupportedOperationException("桩未实现"); }
        @Override public void deleteAllInBatch() { throw new UnsupportedOperationException("桩未实现"); }
        @Override public LiveWeatherSnapshot getOne(String id) { throw new UnsupportedOperationException("桩未实现"); }
        @Override public LiveWeatherSnapshot getById(String id) { throw new UnsupportedOperationException("桩未实现"); }
        @Override public LiveWeatherSnapshot getReferenceById(String id) { throw new UnsupportedOperationException("桩未实现"); }
    }
}
