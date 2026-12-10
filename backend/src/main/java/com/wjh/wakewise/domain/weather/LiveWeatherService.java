package com.wjh.wakewise.domain.weather;

import com.wjh.wakewise.common.Ids;
import com.wjh.wakewise.domain.travel.AmapClient;
import com.wjh.wakewise.domain.travel.AmapResponseParser;
import com.wjh.wakewise.domain.user.CredentialService;
import com.wjh.wakewise.domain.user.UserAccount;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * 高德实况天气服务（镜像 TravelEtaService 模式）：缓存 → 取 adcode → 实况 → 落缓存。
 *
 * 30 分钟 TTL（高德实况每小时更新多次，新鲜度与配额的平衡点）；
 * key 空白（BYOK 未配置）直接 empty、不发网络请求。
 * adcode 优先复用缓存行内的列（含已过期行，取码与缓存失效解耦），
 * 该城无任何历史行才走 geocode 取码；换城自然 miss 重新取码，不串城。
 * 实况是纯展示增强：任何失败只 log.warn 返回 empty，绝不影响闹钟主链路
 * （"AI 可以失败，闹钟不能"）；拉取失败不删旧缓存行。
 */
@Service
public class LiveWeatherService {

    private static final Logger log = LoggerFactory.getLogger(LiveWeatherService.class);
    private static final Duration CACHE_TTL = Duration.ofMinutes(30);

    private final LiveWeatherSnapshotRepository repository;
    private final AmapClient amapClient;

    public LiveWeatherService(LiveWeatherSnapshotRepository repository, AmapClient amapClient) {
        this.repository = repository;
        this.amapClient = amapClient;
    }

    /**
     * 当前城市实况；key 空白 / 城市缺失 / 任何失败均返回 empty。
     * REQUIRES_NEW：调用方多为只读事务（晨间简报 forUser 是 readOnly），save 需独立读写事务
     * 才能真正落库（readOnly 下 Hibernate flush=MANUAL 会静默丢 INSERT，缓存表沦为死表）。
     * 注解必须落在 public getLive 上——跨 bean 调用代理才生效，私有 saveSnapshot 自调用绕过代理。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Optional<AmapResponseParser.LiveWeather> getLive(UserAccount user,
                                                             CredentialService.AmapAccess access) {
        try {
            if (access == null || !access.available()) {
                return Optional.empty();
            }
            String city = user == null ? null : user.getCity();
            if (city == null || city.isBlank()) {
                return Optional.empty();
            }
            String key = access.key();

            // 新鲜缓存命中：不发网络请求
            Optional<LiveWeatherSnapshot> cached = repository
                    .findFirstByCityAndExpiresAtAfterOrderByObservedAtDesc(city, Instant.now());
            if (cached.isPresent()) {
                return toLive(cached.get());
            }

            // adcode 优先复用历史行（含已过期行），无行才 geocode 取码
            Optional<String> adcode = repository.findFirstByCityOrderByObservedAtDesc(city)
                    .map(LiveWeatherSnapshot::getAdcode)
                    .filter(code -> code != null && !code.isBlank());
            if (adcode.isEmpty()) {
                adcode = amapClient.adcode(city, key);
                if (adcode.isEmpty()) {
                    return Optional.empty();
                }
            }

            Optional<AmapResponseParser.LiveWeather> live = amapClient.liveWeather(adcode.get(), key);
            if (live.isEmpty()) {
                return Optional.empty(); // 失败不删旧缓存行，留待下次过期窗口
            }
            saveSnapshot(city, adcode.get(), live.get());
            return live;
        } catch (Exception e) {
            // 实况增强链路：失败只记日志，绝不影响决策与闹钟主流程
            log.warn("Live weather failed for user {}: {}",
                    user == null ? "?" : user.getId(), e.getMessage());
            return Optional.empty();
        }
    }

    /** 缓存行 → LiveWeather；reporttime 不落库，命中路径返回 null（时效由 expires_at 保证）。 */
    private Optional<AmapResponseParser.LiveWeather> toLive(LiveWeatherSnapshot snapshot) {
        return Optional.of(new AmapResponseParser.LiveWeather(
                snapshot.getTemperatureC(), snapshot.getWeather(), snapshot.getHumidity(),
                snapshot.getWindDirection(), snapshot.getWindPower(), null));
    }

    /** 快照写入 best-effort：失败仅损失缓存、不影响本次结果（写入事务见 getLive 的 REQUIRES_NEW）。 */
    private void saveSnapshot(String city, String adcode, AmapResponseParser.LiveWeather live) {
        try {
            LiveWeatherSnapshot snapshot = new LiveWeatherSnapshot();
            snapshot.setId(Ids.newId());
            snapshot.setCity(city);
            snapshot.setAdcode(adcode);
            snapshot.setWeather(live.weather());
            snapshot.setTemperatureC(live.temperatureC());
            snapshot.setHumidity(live.humidity());
            snapshot.setWindDirection(live.windDirection());
            snapshot.setWindPower(live.windPower());
            Instant now = Instant.now();
            snapshot.setObservedAt(now);
            snapshot.setExpiresAt(now.plus(CACHE_TTL));
            repository.save(snapshot);
        } catch (Exception e) {
            log.warn("Live weather snapshot save failed (cache only): {}", e.getMessage());
        }
    }
}
