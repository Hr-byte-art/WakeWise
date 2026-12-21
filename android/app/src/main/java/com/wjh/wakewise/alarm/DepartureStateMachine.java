package com.wjh.wakewise.alarm;

import java.util.Objects;

/**
 * 出门判定状态机（纯函数、事件驱动，无 Android 依赖）。
 *
 * <p>解决的核心问题：家庭 WiFi 瞬断（路由器重启、信号抖动）会被误判成"出门"。
 * 因此 WiFi 断连后不立即报出门，而是进入 {@link State#LOST} 宽限期；
 * 宽限期内没有回连且后续事件距断连锚点已满 {@link #GRACE_MILLIS}（45 秒）时判定出门；
 * 若已处于 LOST 且收到目的地到达事件，则以更强证据立即确认出门，不必等待宽限期。</p>
 *
 * <p><b>45 秒是设计定值（用户拍板）</b>：覆盖最常见的"走出门前 RSSI 抖动几秒"
 * 场景，同时不至于让出门上报晚到影响通勤 ETA 样本质量。硬编码、不做配置。</p>
 *
 * <p><b>事件驱动语义（无轮询、无后台计时线程）</b>：状态机不在内部计时，
 * 每次设备事件（WiFi 变化、90 分钟兜底、手动出门）到达时由调用方调
 * {@link #evaluate} 重算一次。宽限期是否已满，用"当前事件时刻 now − 断连锚点
 * lastLostAt"在事件到来那一刻判定；两次事件之间状态机完全静止。</p>
 *
 * <p><b>红线上抛说明</b>：本状态机位于闹钟/出门主链路上（对应项目红线
 * "AI 可以失败，闹钟不能"的镜像——出门判定属于主链路）。非法入参
 * （state/event 为 null）不做静默兜底、直接上抛 NPE，让缺陷在开发期暴露；
 * 静默吞错会让出门判定悄悄失效且无迹可查。时钟值异常（now 倒退）则安全降级：
 * 负的宽限差值永不满足出门条件，状态不变、不报、不炸。</p>
 *
 * <p>调用方约定：进入 {@link State#LOST} 时把 {@code lastLostAt = now} 随状态一起
 * 保存（Result 不携带时间字段）；重复评估同一事件必须得到相同结果（纯函数）。</p>
 */
public final class DepartureStateMachine {

    /** 宽限期：WiFi 断连后持续这么久未回连才判出门（设计定值，用户拍板，边界含）。 */
    public static final long GRACE_MILLIS = 45_000L;

    private DepartureStateMachine() {
    }

    /** 出门段状态。到达侧（到家）在服务层独立处理，本状态机只管"出门"这一段。 */
    public enum State {
        /** 尚未连上家庭 WiFi（从未在家连网，断连是噪声）。 */
        NOT_CONNECTED,
        /** 已连上家庭 WiFi，判定用户在家。 */
        CONNECTED_HOME,
        /** 家庭 WiFi 断连，45 秒宽限期中（lastLostAt 由调用方保存）。 */
        LOST,
        /** 已判定出门，终态：状态不再变化、出门不再重复上报。 */
        LEFT
    }

    /** 驱动状态机的设备事件。 */
    public enum Event {
        /** 连上家庭 WiFi。 */
        WIFI_CONNECTED_HOME,
        /** 家庭 WiFi 断连。 */
        WIFI_LOST,
        /** 宽限期内回连家庭 WiFi（取消出门判定）。 */
        WIFI_RECONNECTED,
        /** 90 分钟兜底超时：无论处于什么状态都停掉前台服务（不报出门）。 */
        TIMEOUT_90MIN,
        /** 用户手动"我出门了"：直接转 LEFT，不重复报（触发方已上报）。 */
        MANUAL_LEFT,
        /** 到达目的地确认已经离家：仅 LOST 状态转 LEFT 并上报，不受 45 秒宽限限制。 */
        DESTINATION_REACHED
    }

    /**
     * 一次事件评估的结果。
     *
     * @param nextState          迁移后的新状态（调用方保存）
     * @param shouldReportLeftHome 是否需要上报"用户已出门"（宽限期满或目的地到达确认时为 true）
     * @param shouldStopService  是否停掉前台服务（只在 90 分钟兜底超时为 true）
     */
    public record Result(State nextState, boolean shouldReportLeftHome, boolean shouldStopService) {
    }

    /**
     * 评估一个事件，返回新状态与副作用标志。
     *
     * @param state      当前状态
     * @param lastLostAt 上次断连锚点（进入 LOST 时的 now；非 LOST 状态调用方可传 0）
     * @param event      本次到达的设备事件
     * @param nowMillis  本次评估时刻
     * @return 评估结果（纯函数：同入参必同输出）
     */
    public static Result evaluate(State state, long lastLostAt, Event event, long nowMillis) {
        Objects.requireNonNull(state, "state 不能为 null（红线：主链路不做静默兜底）");
        Objects.requireNonNull(event, "event 不能为 null（红线：主链路不做静默兜底）");

        // 90 分钟兜底：任何状态（含 LEFT）都停服务，不报出门、状态不变
        if (event == Event.TIMEOUT_90MIN) {
            return new Result(state, false, true);
        }

        // 手动出门：任意状态转 LEFT，但不再报（手动已由触发方上报，幂等让先验保手动）
        // 注：该分支当前无生产接线（TODO 待在 LeftHomeReceiver 桥接服务）。手动打卡后服务
        // 空转至 90 分钟兜底收摊属已知无害行为（幂等保手动值）。
        if (event == Event.MANUAL_LEFT) {
            return new Result(State.LEFT, false, false);
        }

        // 到达目的地是比 WiFi 宽限更强的出门证据；仅能从已确认在家的断连态推断出门。
        if (event == Event.DESTINATION_REACHED) {
            return state == State.LOST
                    ? new Result(State.LEFT, true, false)
                    : new Result(state, false, false);
        }

        // 终态：LEFT 之后任何 WiFi 事件都不再改变状态、不再上报
        if (state == State.LEFT) {
            return new Result(State.LEFT, false, false);
        }

        // 从未连上家庭 WiFi：断连/回连都是噪声，保持 NOT_CONNECTED（Review Focus #1）
        if (state == State.NOT_CONNECTED) {
            if (event == Event.WIFI_CONNECTED_HOME) {
                return new Result(State.CONNECTED_HOME, false, false);
            }
            return new Result(State.NOT_CONNECTED, false, false);
        }

        if (state == State.CONNECTED_HOME) {
            if (event == Event.WIFI_LOST) {
                // 进入宽限期；lastLostAt = now 由调用方保存
                return new Result(State.LOST, false, false);
            }
            // 已在家又收到回连/连上事件：幂等，状态不变
            return new Result(State.CONNECTED_HOME, false, false);
        }

        // state == LOST：宽限期判定。锚点差值在事件到来那一刻算，
        // >= 45_000 即出门（边界含）；now 倒退时差值为负，永不满足（时钟倒退安全）。
        if (nowMillis - lastLostAt >= GRACE_MILLIS) {
            return new Result(State.LEFT, true, false);
        }
        if (event == Event.WIFI_LOST) {
            // 仍在宽限内的重复断连：保持 LOST，锚点不变（首次断连起算，防抖动无限续期）
            return new Result(State.LOST, false, false);
        }
        // 宽限期内回连（含直接连上）：取消出门判定，回 CONNECTED_HOME（Review Focus #2）
        return new Result(State.CONNECTED_HOME, false, false);
    }
}
