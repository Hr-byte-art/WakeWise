package com.wjh.wakewise.domain;

import com.wjh.wakewise.data.local.HolidayCacheDao;
import com.wjh.wakewise.data.local.HolidayCacheEntity;

import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 节假日表在线刷新测试（MockWebServer；DAO 用内存假实现——纯 JVM 测试无 Room）。 */
public class HolidayTableRefresherTest {

    private MockWebServer server;
    private FakeDao dao;
    private HolidayTableRefresher refresher;

    /** 按路径分发：refresh 对每年各发一个请求，全部由 Dispatcher 接住（不漏到真实网络）。 */
    private static class PathDispatcher extends Dispatcher {
        MockResponse responseFor(RecordedRequest request) {
            return new MockResponse().setResponseCode(404);
        }

        @Override
        public MockResponse dispatch(RecordedRequest request) {
            return responseFor(request);
        }
    }

    /** 内存假 DAO（记录写入请求，replaceYear 生效）。 */
    private static class FakeDao implements HolidayCacheDao {
        List<HolidayCacheEntity> rows = List.of();

        @Override
        public List<HolidayCacheEntity> listAll() {
            return rows;
        }

        @Override
        public List<HolidayCacheEntity> listRange(String from, String to) {
            return rows;
        }

        @Override
        public void deleteRange(String from, String to) {
        }

        @Override
        public void insertAll(List<HolidayCacheEntity> entities) {
            rows = List.copyOf(entities);
        }
    }

    private static String yearBody(String... dayEntries) {
        return "{\"year\":2026,\"days\":[" + String.join(",", dayEntries) + "]}";
    }

    private static String day(String date, boolean off) {
        return "{\"name\":\"春节\",\"date\":\"" + date + "\",\"isOffDay\":" + off + "}";
    }

    @Before
    public void setUp() throws Exception {
        server = new MockWebServer();
        server.start();
        dao = new FakeDao();
        refresher = new HolidayTableRefresher(dao, server.url("/").toString());
    }

    @After
    public void tearDown() throws Exception {
        server.shutdown();
    }

    @Test
    public void 正常响应_整年数据落缓存() {
        int thisYear = java.time.LocalDate.now().getYear();
        server.setDispatcher(new PathDispatcher() {
            @Override
            MockResponse responseFor(RecordedRequest request) {
                if (request.getPath().equals("/" + thisYear + ".json")) {
                    return new MockResponse().setBody(
                            yearBody(day(thisYear + "-02-14", false), day(thisYear + "-02-17", true)));
                }
                return new MockResponse().setResponseCode(404); // 其它年份（2027/2028）不提供
            }
        });
        var result = refresher.refresh();
        assertThat(result.ok()).isTrue();
        assertThat(dao.rows).extracting(r -> r.date + "|" + r.dayType)
                .containsExactlyInAnyOrder(
                        thisYear + "-02-14|SWAPPED_WORKDAY", thisYear + "-02-17|HOLIDAY");
    }

    @Test
    public void 服务器500_失败且不写缓存() {
        server.setDispatcher(new PathDispatcher() {
            @Override
            MockResponse responseFor(RecordedRequest request) {
                return new MockResponse().setResponseCode(500);
            }
        });
        var result = refresher.refresh();
        assertThat(result.ok()).isFalse();
        assertThat(dao.rows).isEmpty();
    }

    @Test
    public void 口径缺days_失败且不写缓存() {
        server.setDispatcher(new PathDispatcher() {
            @Override
            MockResponse responseFor(RecordedRequest request) {
                return new MockResponse().setBody("{\"year\":" + java.time.LocalDate.now().getYear() + "}");
            }
        });
        var result = refresher.refresh();
        assertThat(result.ok()).isFalse();
        assertThat(dao.rows).isEmpty();
    }

    @Test
    public void 断连_失败不抛() throws Exception {
        server.shutdown();
        var result = refresher.refresh();
        assertThat(result.ok()).isFalse();
        assertThat(result.message()).isNotBlank();
    }

    @Test
    public void 内置表落后多年时仍请求当年() {
        // Final review Important #3：years 循环曾以 coveredThroughYear+1 为上限，
        // 若设备年份远超内置表（如 2030 vs 覆盖到 2027），循环体为空、刷新永久失败。
        // 钉死：无论内置表多旧，至少请求当年。
        int thisYear = java.time.LocalDate.now().getYear();
        server.setDispatcher(new PathDispatcher() {
            @Override
            MockResponse responseFor(RecordedRequest request) {
                if (request.getPath().equals("/" + thisYear + ".json")) {
                    return new MockResponse().setBody(
                            yearBody(day(thisYear + "-02-14", false), day(thisYear + "-02-17", true)));
                }
                return new MockResponse().setResponseCode(404);
            }
        });
        var result = refresher.refresh();
        assertThat(result.ok()).isTrue();
        assertThat(result.updatedThroughYear()).isGreaterThanOrEqualTo(thisYear);
    }

    @Test
    public void 已有旧缓存行_刷新失败时原样保留() {
        dao.rows = List.of(new HolidayCacheEntity("2026-10-01", "HOLIDAY"));
        server.setDispatcher(new PathDispatcher() {
            @Override
            MockResponse responseFor(RecordedRequest request) {
                return new MockResponse().setResponseCode(503);
            }
        });
        var result = refresher.refresh();
        assertThat(result.ok()).isFalse();
        assertThat(dao.rows).extracting(r -> r.date + "|" + r.dayType)
                .containsExactly("2026-10-01|HOLIDAY");
    }
}
