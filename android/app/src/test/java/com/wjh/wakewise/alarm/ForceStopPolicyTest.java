package com.wjh.wakewise.alarm;

import org.junit.Test;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 系统强停（force-stop / ColorOS o-stop）识别纯函数测试。
 * 真机取证口径（一加 NE2210/ColorOS）：
 * - 系统 o-stop：reason=13 (REASON_OTHER), description="stop com.wjh.wakewise due to o-stop(40)"
 * - 用户强停：reason=10 (REASON_USER_REQUESTED)
 * - 内存回收 o-kill(4008) 不是强停（不置 stopped、不清 AlarmManager）
 */
public class ForceStopPolicyTest {

    @Test
    public void coloros_o_stop_识别为强停() {
        ForceStopPolicy.ExitEvent e = new ForceStopPolicy.ExitEvent(
                1797249697157L, 13,
                "stop com.wjh.wakewise due to o-stop(40) state=empty trace=null");
        assertThat(ForceStopPolicy.isForceStop(e)).isTrue();
    }

    @Test
    public void 用户请求强停_识别为强停() {
        ForceStopPolicy.ExitEvent e =
                new ForceStopPolicy.ExitEvent(1796814023257L, 10, "stop com.wjh.wakewise");
        assertThat(ForceStopPolicy.isForceStop(e)).isTrue();
    }

    @Test
    public void 内存回收_o_kill_不算强停() {
        ForceStopPolicy.ExitEvent e =
                new ForceStopPolicy.ExitEvent(1797249697157L, 13,
                        "o-kill(4008) state=empty trace=null");
        assertThat(ForceStopPolicy.isForceStop(e)).isFalse();
    }

    @Test
    public void 崩溃和ANR不算强停() {
        assertThat(ForceStopPolicy.isForceStop(new ForceStopPolicy.ExitEvent(1L, 4, "crash")))
                .isFalse();
        assertThat(ForceStopPolicy.isForceStop(new ForceStopPolicy.ExitEvent(1L, 6, "ANR")))
                .isFalse();
        assertThat(ForceStopPolicy.isForceStop(new ForceStopPolicy.ExitEvent(1L, 3, "low memory")))
                .isFalse();
    }

    @Test
    public void 识别通用force_stop描述() {
        assertThat(ForceStopPolicy.isForceStop(new ForceStopPolicy.ExitEvent(
                1L, 13, "stop com.foo due to force stop"))).isTrue();
        assertThat(ForceStopPolicy.isForceStop(new ForceStopPolicy.ExitEvent(
                1L, 13, "stop com.foo due to force-stop"))).isTrue();
    }

    @Test
    public void null或空描述不崩且不算强停() {
        assertThat(ForceStopPolicy.isForceStop(null)).isFalse();
        assertThat(ForceStopPolicy.isForceStop(new ForceStopPolicy.ExitEvent(1L, 13, null)))
                .isFalse();
    }

    @Test
    public void 取ack之后最新的强停记录() {
        List<ForceStopPolicy.ExitEvent> events = List.of(
                new ForceStopPolicy.ExitEvent(1000L, 13, "stop due to o-stop(40)"), // 旧，已确认
                new ForceStopPolicy.ExitEvent(2000L, 13, "o-kill(4008)"),           // 内存杀，不算
                new ForceStopPolicy.ExitEvent(3000L, 13, "stop due to o-stop(40)"), // 新强停 1
                new ForceStopPolicy.ExitEvent(4000L, 13, "stop due to o-stop(40)")  // 最新强停
        );
        Optional<ForceStopPolicy.ExitEvent> latest =
                ForceStopPolicy.latestForceStopAfter(events, 1500L);
        assertThat(latest).isPresent();
        assertThat(latest.get().timestampMillis()).isEqualTo(4000L);
    }

    @Test
    public void ack之后没有强停则返回空() {
        List<ForceStopPolicy.ExitEvent> events = List.of(
                new ForceStopPolicy.ExitEvent(1000L, 13, "stop due to o-stop(40)"),
                new ForceStopPolicy.ExitEvent(2000L, 4, "crash")
        );
        assertThat(ForceStopPolicy.latestForceStopAfter(events, 1500L)).isEmpty();
        assertThat(ForceStopPolicy.latestForceStopAfter(events, 999L)).isPresent();
    }

    @Test
    public void 空列表返回空() {
        assertThat(ForceStopPolicy.latestForceStopAfter(List.of(), 0L)).isEmpty();
    }

    @Test
    public void evaluate_有上次布防时刻且之后发生强停_给出提示() {
        List<ForceStopPolicy.ExitEvent> events = List.of(
                new ForceStopPolicy.ExitEvent(1000L, 13, "stop due to o-stop(40)"));
        var warning = ForceStopPolicy.evaluate(500L, events);
        assertThat(warning).isPresent();
        assertThat(warning.get().forceStopAtMillis()).isEqualTo(1000L);
    }

    @Test
    public void evaluate_首次安装无布防记录_不提示() {
        List<ForceStopPolicy.ExitEvent> events = List.of(
                new ForceStopPolicy.ExitEvent(1000L, 13, "stop due to o-stop(40)"));
        assertThat(ForceStopPolicy.evaluate(0L, events)).isEmpty();
    }

    @Test
    public void evaluate_强停发生在上次布防之前_不提示() {
        List<ForceStopPolicy.ExitEvent> events = List.of(
                new ForceStopPolicy.ExitEvent(1000L, 13, "stop due to o-stop(40)"));
        assertThat(ForceStopPolicy.evaluate(2000L, events)).isEmpty();
    }

    @Test
    public void evaluate_之后只有普通崩溃_不提示() {
        List<ForceStopPolicy.ExitEvent> events = List.of(
                new ForceStopPolicy.ExitEvent(1000L, 13, "o-kill(4008)"),
                new ForceStopPolicy.ExitEvent(2000L, 4, "crash"));
        assertThat(ForceStopPolicy.evaluate(500L, events)).isEmpty();
    }

    @Test
    public void pendingAfterScan_取已确认与上次布防较晚者为基线_新强停写入pending() {
        List<ForceStopPolicy.ExitEvent> events = List.of(
                new ForceStopPolicy.ExitEvent(1000L, 13, "stop due to o-stop(40)"));
        long pending = ForceStopPolicy.nextPendingAfterScan(
                0L, 500L, 800L, events);
        assertThat(pending).isEqualTo(1000L);
    }

    @Test
    public void pendingAfterScan_已确认的强停不再重复提示() {
        List<ForceStopPolicy.ExitEvent> events = List.of(
                new ForceStopPolicy.ExitEvent(1000L, 13, "stop due to o-stop(40)"));
        // 用户已确认到 1000（dismissed=1000，pending 已清 0），之后无新强停 → 不提示
        long pending = ForceStopPolicy.nextPendingAfterScan(0L, 500L, 1000L, events);
        assertThat(pending).isZero();
    }

    @Test
    public void pendingAfterScan_保留更高pending不降级() {
        List<ForceStopPolicy.ExitEvent> events = List.of(
                new ForceStopPolicy.ExitEvent(1000L, 13, "stop due to o-stop(40)"));
        long pending = ForceStopPolicy.nextPendingAfterScan(5000L, 500L, 0L, events);
        assertThat(pending).isEqualTo(5000L);
    }
}
