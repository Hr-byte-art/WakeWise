package com.wjh.wakewise.domain;

import com.wjh.wakewise.core.model.UserProfile;
import com.wjh.wakewise.core.travel.AmapClient;
import com.wjh.wakewise.core.travel.AmapResponseParser;
import com.wjh.wakewise.data.local.LiveWeatherSnapshotDao;
import com.wjh.wakewise.data.local.LiveWeatherSnapshotEntity;

import java.time.Duration;
import java.util.Optional;

/**
 * 高德实况天气装配（自 backend LiveWeatherService 移植，镜像 CachedEtaSource 模式）：
 * 缓存 → 取 adcode → 实况 → 落缓存。
 *
 * 30 分钟 TTL（高德实况每小时更新多次，新鲜度与配额的平衡点）；
 * key 空白（BYOK 未配置）直接 empty、不发网络请求。
 * adcode 优先复用缓存行内的列（含已过期行，取码与缓存失效解耦），
 * 该城无任何历史行才走 geocode 取码；换城自然 miss 重新取码，不串城。
 * 实况是纯展示增强：任何失败只返回 empty，绝不影响闹钟主链路
 * （"AI 可以失败，闹钟不能"）。快照写入 best-effort（失败仅损失缓存）；
 * 拉取失败不删旧缓存行。
 *
 * 须在工作线程调用（与 CachedEtaSource 同一约束，geocode 同线程）。
 */
public class CachedLiveWeatherSource {

    private static final Duration CACHE_TTL = Duration.ofMinutes(30);

    private final LiveWeatherSnapshotDao dao;
    private final AmapClient client;

    /** 生产装配：Room DAO + 默认高德客户端。 */
    public CachedLiveWeatherSource(LiveWeatherSnapshotDao dao) {
        this.dao = dao;
        this.client = new AmapClient();
    }

    /** 测试注入用。 */
    CachedLiveWeatherSource(LiveWeatherSnapshotDao dao, AmapClient client) {
        this.dao = dao;
        this.client = client;
    }

    /** 当前城市实况；key 空白 / 城市缺失 / 任何失败均返回 empty。 */
    public Optional<AmapResponseParser.LiveWeather> get(UserProfile user, String amapKey) {
        try {
            if (amapKey == null || amapKey.isBlank()) {
                return Optional.empty();
            }
            String city = user == null ? null : user.getCity();
            if (city == null || city.isBlank()) {
                return Optional.empty();
            }

            // 新鲜缓存命中：不发网络请求
            long now = System.currentTimeMillis();
            LiveWeatherSnapshotEntity cached = dao.findFresh(city, now);
            if (cached != null) {
                return Optional.of(toLive(cached));
            }

            // adcode 优先复用历史行（含已过期行），无行才 geocode 取码
            Optional<String> adcode = latestAdcode(city);
            if (adcode.isEmpty()) {
                adcode = client.adcode(city, amapKey);
                if (adcode.isEmpty()) {
                    return Optional.empty();
                }
            }

            Optional<AmapResponseParser.LiveWeather> live = client.liveWeather(adcode.get(), amapKey);
            if (live.isEmpty()) {
                return Optional.empty(); // 失败不删旧缓存行，留待下次过期窗口
            }
            saveSnapshot(city, adcode.get(), live.get(), now);
            return live;
        } catch (Exception e) {
            // 实况增强链路：失败静默降级，绝不影响决策与闹钟主流程
            return Optional.empty();
        }
    }

    /** 该城最新行的 adcode 列（不限过期；空白列视为无码）。 */
    private Optional<String> latestAdcode(String city) {
        LiveWeatherSnapshotEntity latest = dao.findLatest(city);
        if (latest == null || latest.adcode == null || latest.adcode.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(latest.adcode);
    }

    /** 缓存行 → LiveWeather；reporttime 不落库，命中路径返回 null（时效由 expiresAt 保证）。 */
    private static AmapResponseParser.LiveWeather toLive(LiveWeatherSnapshotEntity snapshot) {
        AmapResponseParser.LiveWeather live = new AmapResponseParser.LiveWeather();
        live.temperatureC = snapshot.temperatureC;
        live.weather = snapshot.weather;
        live.humidity = snapshot.humidity;
        live.windDirection = snapshot.windDirection;
        live.windPower = snapshot.windPower;
        live.reportTime = null;
        return live;
    }

    /** 快照写入 best-effort：失败仅损失下次命中率，不影响本次结果。 */
    private void saveSnapshot(String city, String adcode,
                              AmapResponseParser.LiveWeather live, long now) {
        try {
            LiveWeatherSnapshotEntity entity = new LiveWeatherSnapshotEntity();
            entity.id = com.wjh.wakewise.core.common.Ids.newId();
            entity.city = city;
            entity.adcode = adcode;
            entity.weather = live.weather;
            entity.temperatureC = live.temperatureC;
            entity.humidity = live.humidity;
            entity.windDirection = live.windDirection;
            entity.windPower = live.windPower;
            entity.observedAt = now;
            entity.expiresAt = now + CACHE_TTL.toMillis();
            entity.createdAt = now;
            dao.insert(entity);
        } catch (Exception ignored) {
            // 缓存 only
        }
    }
}
