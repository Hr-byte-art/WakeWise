package com.wjh.wakewise.domain;

import org.junit.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 刷新年份区间纯函数（Final review Important #3：内置表落后多年时不能永不请求）。 */
public class RefreshYearsTest {

    @Test
    public void 内置表领先于当年_请求到表覆盖年加一() {
        assertThat(HolidayTableRefresher.yearsToRefresh(2026, 2027))
                .containsExactly(2026, 2027, 2028);
    }

    @Test
    public void 内置表落后多年_仍至少请求当年() {
        assertThat(HolidayTableRefresher.yearsToRefresh(2030, 2027))
                .containsExactly(2030);
    }

    @Test
    public void 内置表与当年持平_请求当年与次年() {
        assertThat(HolidayTableRefresher.yearsToRefresh(2027, 2027))
                .containsExactly(2027, 2028);
    }

    @Test
    public void 表覆盖年早于当年_只请求当年() {
        assertThat(HolidayTableRefresher.yearsToRefresh(2028, 2026))
                .containsExactly(2028);
    }
}
