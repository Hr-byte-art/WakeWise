package com.wjh.wakewise.alarm;

import org.junit.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 出门判定状态机测试（9 例，纯函数行为断言）：
 * WiFi 断连 45 秒宽限、90 分钟停服兜底、终态幂等与时钟倒退安全。
 */
public class DepartureStateMachineTest {

    private static final long T0 = 1_800_000_000_000L;

    @Test
    public void initialNotConnectedWhenNeverOnWifi() {
        // Review Focus #1：从未连上家庭 WiFi 时断连事件是噪声，不得启动宽限；
        // 之后 45 秒再收到任何事件也不得判出门（否则不在家的用户被误报出门）
        DepartureStateMachine.Result lost = DepartureStateMachine.evaluate(
                DepartureStateMachine.State.NOT_CONNECTED, 0,
                DepartureStateMachine.Event.WIFI_LOST, T0);
        assertThat(lost.nextState()).isEqualTo(DepartureStateMachine.State.NOT_CONNECTED);
        assertThat(lost.shouldReportLeftHome()).isFalse();
        assertThat(lost.shouldStopService()).isFalse();

        DepartureStateMachine.Result later = DepartureStateMachine.evaluate(
                lost.nextState(), 0,
                DepartureStateMachine.Event.WIFI_RECONNECTED, T0 + 60_000L);
        assertThat(later.nextState()).isEqualTo(DepartureStateMachine.State.NOT_CONNECTED);
        assertThat(later.shouldReportLeftHome()).isFalse();
        assertThat(later.shouldStopService()).isFalse();
    }

    @Test
    public void connectedHomeLostStartsGrace() {
        // 连上家庭 WiFi 进入 CONNECTED_HOME，随后断连进入 LOST 并开始 45 秒宽限，不报出门
        DepartureStateMachine.Result connect = DepartureStateMachine.evaluate(
                DepartureStateMachine.State.NOT_CONNECTED, 0,
                DepartureStateMachine.Event.WIFI_CONNECTED_HOME, T0);
        assertThat(connect.nextState()).isEqualTo(DepartureStateMachine.State.CONNECTED_HOME);
        assertThat(connect.shouldReportLeftHome()).isFalse();

        DepartureStateMachine.Result lost = DepartureStateMachine.evaluate(
                connect.nextState(), 0,
                DepartureStateMachine.Event.WIFI_LOST, T0 + 1_000L);
        assertThat(lost.nextState()).isEqualTo(DepartureStateMachine.State.LOST);
        assertThat(lost.shouldReportLeftHome()).isFalse();
        assertThat(lost.shouldStopService()).isFalse();
    }

    @Test
    public void lost45sElapsedReportsDeparture() {
        // LOST 状态 45 秒后收到任意 WiFi 事件 → 判出门、转 LEFT，只报一次
        for (DepartureStateMachine.Event event : new DepartureStateMachine.Event[]{
                DepartureStateMachine.Event.WIFI_CONNECTED_HOME,
                DepartureStateMachine.Event.WIFI_LOST,
                DepartureStateMachine.Event.WIFI_RECONNECTED}) {
            DepartureStateMachine.Result r = DepartureStateMachine.evaluate(
                    DepartureStateMachine.State.LOST, T0, event, T0 + 60_000L);
            assertThat(r.nextState()).isEqualTo(DepartureStateMachine.State.LEFT);
            assertThat(r.shouldReportLeftHome()).isTrue();
            assertThat(r.shouldStopService()).isFalse();
        }
    }

    @Test
    public void lostReconnectWithin45sCancels() {
        // Review Focus #2：宽限期内（30s）回连取消出门判定，回 CONNECTED_HOME；
        // 之后再次断连按新锚点重新进入宽限（可重入）
        DepartureStateMachine.Result reconnected = DepartureStateMachine.evaluate(
                DepartureStateMachine.State.LOST, T0,
                DepartureStateMachine.Event.WIFI_RECONNECTED, T0 + 30_000L);
        assertThat(reconnected.nextState()).isEqualTo(DepartureStateMachine.State.CONNECTED_HOME);
        assertThat(reconnected.shouldReportLeftHome()).isFalse();
        assertThat(reconnected.shouldStopService()).isFalse();

        DepartureStateMachine.Result reLost = DepartureStateMachine.evaluate(
                reconnected.nextState(), T0,
                DepartureStateMachine.Event.WIFI_LOST, T0 + 40_000L);
        assertThat(reLost.nextState()).isEqualTo(DepartureStateMachine.State.LOST);
        assertThat(reLost.shouldReportLeftHome()).isFalse();
    }

    @Test
    public void leftIsTerminal() {
        // LEFT 是终态：任何事件都不再改变状态、不再重复报出门；
        // shouldStopService 只由 90 分钟兜底触发，其余事件留给调用方按到达侧自行决定
        for (DepartureStateMachine.Event event : new DepartureStateMachine.Event[]{
                DepartureStateMachine.Event.WIFI_CONNECTED_HOME,
                DepartureStateMachine.Event.WIFI_LOST,
                DepartureStateMachine.Event.WIFI_RECONNECTED,
                DepartureStateMachine.Event.MANUAL_LEFT}) {
            DepartureStateMachine.Result r = DepartureStateMachine.evaluate(
                    DepartureStateMachine.State.LEFT, T0, event, T0 + 5_000L);
            assertThat(r.nextState()).isEqualTo(DepartureStateMachine.State.LEFT);
            assertThat(r.shouldReportLeftHome()).isFalse();
            assertThat(r.shouldStopService()).isFalse();
        }

        DepartureStateMachine.Result timeout = DepartureStateMachine.evaluate(
                DepartureStateMachine.State.LEFT, T0,
                DepartureStateMachine.Event.TIMEOUT_90MIN, T0 + 5_000L);
        assertThat(timeout.nextState()).isEqualTo(DepartureStateMachine.State.LEFT);
        assertThat(timeout.shouldReportLeftHome()).isFalse();
        assertThat(timeout.shouldStopService()).isTrue();
    }

    @Test
    public void manualLeftBeforeWifi() {
        // MANUAL_LEFT 任意状态转 LEFT 且不再报（手动出门已由触发方上报，幂等让先验保手动）
        DepartureStateMachine.Result fromNotConnected = DepartureStateMachine.evaluate(
                DepartureStateMachine.State.NOT_CONNECTED, 0,
                DepartureStateMachine.Event.MANUAL_LEFT, T0);
        assertThat(fromNotConnected.nextState()).isEqualTo(DepartureStateMachine.State.LEFT);
        assertThat(fromNotConnected.shouldReportLeftHome()).isFalse();
        assertThat(fromNotConnected.shouldStopService()).isFalse();

        DepartureStateMachine.Result fromConnected = DepartureStateMachine.evaluate(
                DepartureStateMachine.State.CONNECTED_HOME, 0,
                DepartureStateMachine.Event.MANUAL_LEFT, T0);
        assertThat(fromConnected.nextState()).isEqualTo(DepartureStateMachine.State.LEFT);
        assertThat(fromConnected.shouldReportLeftHome()).isFalse();

        DepartureStateMachine.Result fromLost = DepartureStateMachine.evaluate(
                DepartureStateMachine.State.LOST, T0,
                DepartureStateMachine.Event.MANUAL_LEFT, T0 + 10_000L);
        assertThat(fromLost.nextState()).isEqualTo(DepartureStateMachine.State.LEFT);
        assertThat(fromLost.shouldReportLeftHome()).isFalse();
    }

    @Test
    public void timeout90minStopsService() {
        // 任意状态收到 90 分钟兜底超时 → 停服务、不报出门、状态不变
        DepartureStateMachine.State[] states = {
                DepartureStateMachine.State.NOT_CONNECTED,
                DepartureStateMachine.State.CONNECTED_HOME,
                DepartureStateMachine.State.LOST,
                DepartureStateMachine.State.LEFT};
        for (DepartureStateMachine.State state : states) {
            DepartureStateMachine.Result r = DepartureStateMachine.evaluate(
                    state, T0, DepartureStateMachine.Event.TIMEOUT_90MIN, T0 + 90 * 60_000L);
            assertThat(r.nextState()).isEqualTo(state);
            assertThat(r.shouldReportLeftHome()).isFalse();
            assertThat(r.shouldStopService()).isTrue();
        }
    }

    @Test
    public void clockNotMonotonicSafe() {
        // 时钟倒退 5 秒：now - lastLostAt 为负，永不满足 >= 45_000，
        // 状态不变、不报出门、不抛异常（红线：值异常安全降级）
        DepartureStateMachine.Result r = DepartureStateMachine.evaluate(
                DepartureStateMachine.State.LOST, T0,
                DepartureStateMachine.Event.WIFI_LOST, T0 - 5_000L);
        assertThat(r.nextState()).isEqualTo(DepartureStateMachine.State.LOST);
        assertThat(r.shouldReportLeftHome()).isFalse();
        assertThat(r.shouldStopService()).isFalse();
    }

    @Test
    public void destinationReachedDuringGraceConfirmsDeparture() {
        // 可信目的地到达可确认不足 45 秒的通勤已离家，生成完整通勤样本。
        DepartureStateMachine.Result r = DepartureStateMachine.evaluate(
                DepartureStateMachine.State.LOST, T0,
                DepartureStateMachine.Event.DESTINATION_REACHED, T0 + 10_000L);
        assertThat(r.nextState()).isEqualTo(DepartureStateMachine.State.LEFT);
        assertThat(r.shouldReportLeftHome()).isTrue();
        assertThat(r.shouldStopService()).isFalse();
    }

    @Test
    public void destinationReachedWithoutWifiLossDoesNotInferDeparture() {
        DepartureStateMachine.Result r = DepartureStateMachine.evaluate(
                DepartureStateMachine.State.CONNECTED_HOME, 0,
                DepartureStateMachine.Event.DESTINATION_REACHED, T0 + 10_000L);
        assertThat(r.nextState()).isEqualTo(DepartureStateMachine.State.CONNECTED_HOME);
        assertThat(r.shouldReportLeftHome()).isFalse();
        assertThat(r.shouldStopService()).isFalse();
    }

    @Test
    public void graceBoundaryExactly45s() {
        // 边界含：恰 45_000ms 即判出门（最刁钻的是此刻回连也算出门）
        DepartureStateMachine.Result r = DepartureStateMachine.evaluate(
                DepartureStateMachine.State.LOST, T0,
                DepartureStateMachine.Event.WIFI_RECONNECTED, T0 + 45_000L);
        assertThat(r.nextState()).isEqualTo(DepartureStateMachine.State.LEFT);
        assertThat(r.shouldReportLeftHome()).isTrue();
        assertThat(r.shouldStopService()).isFalse();
    }
}
