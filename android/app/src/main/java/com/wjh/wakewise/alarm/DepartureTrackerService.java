package com.wjh.wakewise.alarm;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;

import com.wjh.wakewise.R;
import com.wjh.wakewise.WakeWiseApp;
import com.wjh.wakewise.domain.WifiPrefs;

/**
 * 出门/到达检测前台服务（WiFi 事件驱动，零轮询）。
 *
 * <p>关闹钟（{@link RingtoneService} 的 ACTION_STOP/ACK）时由挂接点启动：按
 * {@code TRANSPORT_WIFI} 注册一个泛 {@link ConnectivityManager.NetworkCallback}
 * （网络层事件、不读 SSID），出门侧把「断家网 ≥45 秒未回连」喂给
 * {@link DepartureStateMachine} 判出门并上报 {@code USER_LEFT_HOME}；到达侧在
 * 公司 SSID 已手填时启用——同一个回调的 onAvailable 里探当前 SSID 与目的地
 * 比对（{@link ArrivalSsidPolicy}），匹配即上报 {@code USER_ARRIVED} 并收摊。
 * 90 分钟无结论自动 stopSelf（不报出门）。</p>
 *
 * <p><b>红线（闹钟主链路保护）：任何异常静默——启动失败、监听注册失败、探针失败、
 * 超时，绝不影响闹钟主链路。</b>本服务在关闹钟之后才启动，所有副作用（升前台、
 * 注册监听、上报、撤通知）一律 try-catch 吞掉降级：自动判定失效当天，用户仍可用
 * 手动打卡通知兜底（先到先得幂等，不互相撤）。</p>
 *
 * <p>断连归属的口径：出门侧 callback 不看 SSID，「断的是不是家网」由状态机状态
 * 表达——只有 {@code CONNECTED_HOME}（启动探针确认或家网回连确认过）之后的断连
 * 才喂 {@code WIFI_LOST}；连上侧用 {@link CurrentSsidProbe} 探当前 SSID 与家 SSID
 * 比对，非家网/探不到一律不驱动状态机。家 SSID 未配置且启动时连着 WiFi →
 * {@link WifiPrefs#setHomeSsid} 一次性自动学习（只在未手填时兜底，不覆盖手填意图）；
 * 启动时未连 WiFi → {@code NOT_CONNECTED}，等家网 onAvailable 再起判。</p>
 *
 * <p>45 秒宽限由 {@link Handler#postDelayed} 延时重评，并用 {@link SystemClock#elapsedRealtime()}
 * 判断真实经过时长。延时任务不会唤醒深睡设备，因此网络回调也会在结束服务前重评宽限期；
 * 离家事件时间记为断连锚点 + 45 秒，而不是回调迟到时刻。网络回调投递到主线程，与计时任务
 * 串行处理，避免到达与离家事件竞态。无轮询、无后台计时线程。</p>
 *
 * <p>已知局限（设计接受，手动打卡兜底）：家内多 AP 异名 SSID 时，从家网切到其它
 * WiFi 会被当作家网断连而误判出门；探针拿不到 SSID 的机型（见
 * {@link CurrentSsidProbe} 的真机验证项）出门/到达自动判定整体降级为手动。</p>
 *
 * <p>出门时刻精度边界（2026-12-25 真机对照）：WiFi 断连测的是"离开家网覆盖"，
 * 不是"跨出家门"——路由覆盖超出楼道时，人已出门而手机仍连着，记录晚于真实
 * 出门（实测约 +5~8 分钟；45 秒宽限不是该误差来源）。系统性偏晚对 PREP 比率
 * 学习的影响部分被收缩平滑吸收；需要精确的早晨点通知栏打卡（手动优先，
 * first-write-wins）。</p>
 */
public class DepartureTrackerService extends Service {

    /** 前台通知 id：避开 RingtoneService 的 1001（响铃）/1002（出门打卡提醒）。 */
    private static final int NOTIFICATION_ID = 1003;
    /** 90 分钟兜底：无结论自动停服，不留常驻通知耗电。 */
    private static final long TIMEOUT_MILLIS = 90 * 60_000L;
    private static final String EVENT_USER_LEFT_HOME = "USER_LEFT_HOME";
    private static final String EVENT_USER_ARRIVED = "USER_ARRIVED";

    private String planId;
    private DepartureStateMachine.State state = DepartureStateMachine.State.NOT_CONNECTED;
    /** 进入 LOST 时的单调时钟锚点（含深睡时间；非 LOST 归零）。 */
    private long lastLostAt = 0L;
    /** 进入 LOST 时的墙上时钟锚点，用于把出门事件记在 45 秒宽限期实际到点时。 */
    private long lastLostWallAt = 0L;
    private Handler handler;
    private Runnable timeoutTask;
    private Runnable graceTask;
    private ConnectivityManager.NetworkCallback departureCallback;
    /** 收摊后的回调护栏：stopSelf 到 onDestroy 之间迟到的事件不再改状态、不再上报。 */
    private boolean finished;

    /**
     * 静态便捷入口：关闹钟流程挂接点调用。planId 为空（本地兜底闹钟）直接跳过。
     * 整体 try-catch 吞异常——启动失败绝不影响关闹钟主流程（红线）。
     *
     * <p>无定位权限时不启动：判定「断的是不是家网」必须读当前 SSID，而 Android 16
     * 实测无 FINE 权限读不到（只返回 {@code <unknown ssid>}）。此时若仍启动，服务会
     * 永远等不到家网信号而静默失效——不如干脆不启动，由「我的」页提示用户授权
     * （宁可没有自动样本，也不产生误报样本；也不做「任意 WiFi 断开即出门」的降级，
     * 那会把客厅走动/双频切换当成出门）。</p>
     */
    public static void start(Context context, String planId) {
        try {
            if (planId == null || planId.isEmpty()) {
                return;
            }
            if (!hasLocationPermission(context)) {
                // 无权限：不启动服务，手动打卡照常可用（红线）
                return;
            }
            Intent intent = new Intent(context, DepartureTrackerService.class);
            intent.putExtra(AlarmReceiver.EXTRA_PLAN_ID, planId);
            ContextCompat.startForegroundService(context, intent);
        } catch (Exception ignored) {
            // 红线：出门检测启动失败静默降级，手动打卡兜底
        }
    }

    /** 出门检测能否工作：读当前 SSID（判家网归属）需要精确定位权限。 */
    public static boolean hasLocationPermission(Context context) {
        try {
            return ContextCompat.checkSelfPermission(context,
                    android.Manifest.permission.ACCESS_FINE_LOCATION)
                    == android.content.pm.PackageManager.PERMISSION_GRANTED;
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        handler = new Handler(Looper.getMainLooper());
    }

    @Override
    public int onStartCommand(@Nullable Intent intent, int flags, int startId) {
        String fromIntent = intent == null ? null : intent.getStringExtra(AlarmReceiver.EXTRA_PLAN_ID);
        if (fromIntent != null && !fromIntent.isEmpty()) {
            planId = fromIntent;
        }
        // startForegroundService 契约：5 秒内必须升前台，即使 planId 为空也不能拖
        startForegroundQuietly();
        if (planId == null || planId.isEmpty()) {
            stopSelf();
            return START_NOT_STICKY;
        }
        resetTracking();
        initHomeSsidAndState();
        armTimeout();
        registerDepartureCallback();
        // 粘性重建：2026-12-25 真机实证 o-kill(4008) 会收走进程（到达窗口内），
        // 到达侧样本随回调全丢。重建后 intent 为 null（planId 靠成员/新 intent 恢复），
        // 幂等重装配 + eventId 去重兜底，多活 90 分钟的代价可接受；正常收摊路径
        // 仍由 finishTracking/stopSelf 主动停，粘性不影响。
        return START_STICKY;
    }

    // -------------------------------------------------------------- 启动装配

    /**
     * 升前台（低优先级 ongoing 通知）。API 34+ 必须按 Manifest 声明的 specialUse
     * 类型升；被 OEM 拒绝时退回无类型升法（真机验证项），彻底失败则静默放弃检测。
     */
    private void startForegroundQuietly() {
        try {
            Notification notification = buildTrackingNotification();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                try {
                    startForeground(NOTIFICATION_ID, notification,
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
                    return;
                } catch (Exception ignored) {
                    // ColorOS 等拒 specialUse 类型：退回无类型升前台（真机验证项）
                }
            }
            startForeground(NOTIFICATION_ID, notification);
        } catch (Exception ignored) {
            // 升前台彻底失败：本就由 startForegroundService 拉起，静默放弃检测，
            // 不向上抛——绝不影响闹钟主链路（红线）
            stopSelf();
        }
    }

    /** 低优先级 ongoing 常驻通知：「正在检测出门」，低调但诚实（spec 文案级别）。 */
    private Notification buildTrackingNotification() {
        Intent open = getPackageManager().getLaunchIntentForPackage(getPackageName());
        PendingIntent openPi = open == null ? null : PendingIntent.getActivity(this, 2003, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new NotificationCompat.Builder(this, WakeWiseApp.CHANNEL_DEPARTURE)
                .setSmallIcon(R.drawable.ic_alarm)
                .setContentTitle(getString(R.string.departure_notification_title))
                .setContentText(getString(R.string.departure_notification_text))
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setOngoing(true)
                .setContentIntent(openPi)
                .build();
    }

    /** 启动时一次性：家 SSID 未配置且连着 WiFi → 自动学习兜底；再按当前连接定初始状态。 */
    private void initHomeSsidAndState() {
        try {
            String home = WifiPrefs.getHomeSsid(this);
            String current = CurrentSsidProbe.currentSsid(this);
            if (home == null && current != null) {
                // spec 兜底默认：响铃时连着的就是家（只在未手填时写，不覆盖手填意图）
                WifiPrefs.setHomeSsid(this, current);
                home = current;
            }
            state = (home != null && home.equals(current))
                    ? DepartureStateMachine.State.CONNECTED_HOME
                    : DepartureStateMachine.State.NOT_CONNECTED;
            lastLostAt = 0L;
            lastLostWallAt = 0L;
        } catch (Exception ignored) {
            // 探针/偏好读写失败：按"不在家"起判，后续家网 onAvailable 仍可起判
            state = DepartureStateMachine.State.NOT_CONNECTED;
            lastLostAt = 0L;
            lastLostWallAt = 0L;
        }
    }

    /** 重复启动（STOP 后紧跟 ACK 等）幂等：清干净旧装配再起新一轮。 */
    private void resetTracking() {
        removeTasks();
        unregisterQuietly(departureCallback);
        departureCallback = null;
        state = DepartureStateMachine.State.NOT_CONNECTED;
        lastLostAt = 0L;
        lastLostWallAt = 0L;
        finished = false;
    }

    // ------------------------------------------------------- 出门侧监听注册

    /**
     * 出门侧：按 {@code TRANSPORT_WIFI} 注册（网络层事件，无 SSID 读取——API 分层
     * 语义见类注释）。注册失败静默放弃：检测失效当天手动打卡兜底，不留空转前台。
     */
    private void registerDepartureCallback() {
        try {
            ConnectivityManager cm = getSystemService(ConnectivityManager.class);
            if (cm == null) {
                stopSelf();
                return;
            }
            NetworkRequest request = new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .build();
            departureCallback = new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(@NonNull Network network) {
                    onWifiUp();
                }

                @Override
                public void onLost(@NonNull Network network) {
                    onWifiDown();
                }
            };
            cm.registerNetworkCallback(request, departureCallback, handler);
        } catch (Exception ignored) {
            departureCallback = null;
            // 监听注册失败（系统服务异常/OEM 拦截）：静默放弃，手动打卡兜底（红线）
            stopSelf();
        }
    }

    /** WiFi 网络可用：先做出到侧判定（目的地 → 到达收摊），再探家网归属驱动状态机。 */
    private void onWifiUp() {
        if (finished) {
            return;
        }
        checkArrivalOnWifiUp();
        if (finished) {
            return; // 到达已收摊：不再驱动出门状态机
        }
        try {
            String home = WifiPrefs.getHomeSsid(this);
            String current = CurrentSsidProbe.currentSsid(this);
            if (home == null || current == null || !home.equals(current)) {
                return; // 探不到或非家网：不驱动状态机（多 AP 异名属已知局限）
            }
        } catch (Exception ignored) {
            return; // 探针异常视同探不到，不驱动状态机
        }
        DepartureStateMachine.Event event = state == DepartureStateMachine.State.LOST
                ? DepartureStateMachine.Event.WIFI_RECONNECTED
                : DepartureStateMachine.Event.WIFI_CONNECTED_HOME;
        feed(event);
    }

    /**
     * WiFi 网络断开：一律喂 {@code WIFI_LOST}，家网归属由状态机状态判定——只有
     * CONNECTED_HOME（确认过连的是家网）之后的断连才进宽限期，NOT_CONNECTED 态的
     * 断连被状态机吞为噪声（Review Focus #1 语义）。
     */
    private void onWifiDown() {
        if (finished) {
            return;
        }
        feed(DepartureStateMachine.Event.WIFI_LOST);
    }

    // ------------------------------------------------------- 到达侧判定

    /**
     * 到达侧：公司 SSID 已手填时启用（公司只手填不自动学）——判定不再单独注册
     * specifier 回调，而是与出门侧共用同一个泛 WiFi 回调：{@link #onWifiUp()}
     * 探当前 SSID，经 {@link ArrivalSsidPolicy} 与目的地比对，匹配即到达。
     *
     * <p>2026-12-25 真机实证淘汰旧方案（{@code WifiNetworkSpecifier} 按 SSID
     * 请求网络）：对"启动时已连目标网"不补发 {@code onAvailable}（specifier
     * 语义是请求新网络而非监听存量网络），且注册链路长、OEM 行为不可测——
     * 真实上班晨 {@code USER_ARRIVED} 未触发。泛回调 + 探针比对与出门侧
     * 同一模式（出门今晨已真机验证通过），少一条注册、少一类 OEM 差异。</p>
     */
    private boolean arrivalEnabled() {
        return resolveAlarmDestSsid(planId) != null;
    }

    /** 泛回调 onAvailable 时到达侧判定：当前 SSID == 目的地 → 到达收摊。 */
    private void checkArrivalOnWifiUp() {
        if (finished || !arrivalEnabled()) {
            return;
        }
        try {
            boolean arrived = ArrivalSsidPolicy.isArrived(
                    CurrentSsidProbe.currentSsid(this),
                    resolveAlarmDestSsid(planId),
                    WifiPrefs.getHomeSsid(this));
            if (arrived) {
                onArrivedAtWork();
            }
        } catch (Exception ignored) {
            // 探针/读配置失败：本次不判，等下一次 onAvailable（红线：异常不影响出门侧）
        }
    }

    /** 从 planId → 计划 → 闹钟，取该闹钟配置的目的地 WiFi；任何一步缺失归 null。 */
    private String resolveAlarmDestSsid(String planId) {
        try {
            if (planId == null || planId.isBlank()) {
                return null;
            }
            com.wjh.wakewise.domain.Wiring wiring =
                    com.wjh.wakewise.domain.Wiring.get(this);
            com.wjh.wakewise.domain.OfflineDecisionOrchestrator.PlanRow plan =
                    wiring.store.findPlanByPlanId(planId);
            if (plan == null || plan.alarmId() == null) {
                return null;
            }
            com.wjh.wakewise.data.local.AlarmEntity entity =
                    com.wjh.wakewise.data.LocalAlarmStore.get(this)
                            .alarmDao().findById(plan.alarmId());
            if (entity == null || entity.destWifiSsid == null) {
                return null;
            }
            String s = entity.destWifiSsid.trim();
            return s.isEmpty() ? null : s;
        } catch (Exception e) {
            return null; // 红线：读不到就不做到达检测
        }
    }

    /** 连上公司网：目的地到达确认出门，先上报出门再上报到达并收摊。 */
    private void onArrivedAtWork() {
        if (finished) {
            return;
        }
        if (state == DepartureStateMachine.State.LOST) {
            long elapsed = SystemClock.elapsedRealtime() - lastLostAt;
            if (elapsed >= DepartureStateMachine.GRACE_MILLIS) {
                // Handler 延时不唤醒深睡设备；到达回调可能先于延时任务，需在收摊前补结算。
                feed(DepartureStateMachine.Event.WIFI_LOST);
            } else {
                // 可信目的地到达优先于防抖宽限：短于 45 秒的通勤也要保留完整样本。
                feed(DepartureStateMachine.Event.DESTINATION_REACHED);
            }
        }
        if (finished) {
            return;
        }
        if (planId != null) {
            LocalEventReporter.report(this, planId, EVENT_USER_ARRIVED);
        }
        finishTracking();
    }

    // ------------------------------------------------------- 状态机驱动核心

    /**
     * 喂状态机并落副作用：迁移状态、宽限期起表/撤表（onLost 起表、onAvailable 撤表）、
     * 出门上报、判出门后撤掉出门侧监听（终态不再需要）。
     */
    private void feed(DepartureStateMachine.Event event) {
        long now = SystemClock.elapsedRealtime();
        long wallNow = System.currentTimeMillis();
        boolean destinationConfirmsDeparture = event == DepartureStateMachine.Event.DESTINATION_REACHED
                && state == DepartureStateMachine.State.LOST;
        long leftHomeAt = lastLostWallAt == 0L
                ? wallNow
                : lastLostWallAt + (destinationConfirmsDeparture ? 0L : DepartureStateMachine.GRACE_MILLIS);
        DepartureStateMachine.State prev = state;
        DepartureStateMachine.Result result =
                DepartureStateMachine.evaluate(state, lastLostAt, event, now);
        state = result.nextState();
        if (state == DepartureStateMachine.State.LOST) {
            if (prev != DepartureStateMachine.State.LOST) {
                // 单调时钟用于判定真实经过时长；墙上时钟锚点用于落事件时间。
                lastLostAt = now;
                lastLostWallAt = wallNow;
                disarmGrace();
                armGrace();
            }
            // 已在宽限内的重复断连：锚点不变，防止抖动无限续期。
        } else {
            // 离开/不在 LOST：锚点归零，撤宽限表
            lastLostAt = 0L;
            lastLostWallAt = 0L;
            disarmGrace();
        }
        if (result.shouldReportLeftHome()) {
            if (planId != null) {
                LocalEventReporter.report(this, planId, EVENT_USER_LEFT_HOME,
                        java.time.Instant.ofEpochMilli(leftHomeAt));
            }
            // 判出门即终态。2026-12-28 真机实证修正：泛回调同时承担到达判定
            // （2026-12-25 到达修复引入），出门后到达侧启用时必须保留——无差别
            // 撤会把到达判定一起带走（出门 09:06 报完后回调已死，到公司连上网
            // 再无 onAvailable，USER_ARRIVED 永远等不到）。未配目的地才撤，维持省电
            if (DepartureCallbackLifecycle.keepCallbackAfterLeftHome(arrivalEnabled())) {
                // 保留回调：到达判定仍需它触发（onWifiUp → checkArrivalOnWifiUp）
            } else {
                unregisterQuietly(departureCallback);
                departureCallback = null;
                finishTracking();
            }
        }
        if (result.shouldStopService()) {
            finishTracking();
        }
    }

    /** 宽限期起表：LOST 进来时挂一次 45 秒重评（无轮询，单次定时）。 */
    private void armGrace() {
        graceTask = this::onGraceElapsed;
        handler.postDelayed(graceTask, DepartureStateMachine.GRACE_MILLIS);
    }

    /** 宽限期撤表：宽限期内回连（onAvailable 撤表）或状态离开 LOST 时调用。 */
    private void disarmGrace() {
        if (graceTask != null) {
            handler.removeCallbacks(graceTask);
            graceTask = null;
        }
    }

    /**
     * 45 秒到点重评：仅仍处 LOST 才有效（回连已撤表，此处双保险）；喂
     * {@code WIFI_LOST} 是状态机「锚点不变的重评」分支——now−锚点 ≥ 45s 即判出门。
     */
    private void onGraceElapsed() {
        graceTask = null;
        if (finished || state != DepartureStateMachine.State.LOST) {
            return;
        }
        feed(DepartureStateMachine.Event.WIFI_LOST);
    }

    /** 90 分钟兜底起表：无结论自动停服（不报出门，状态机 TIMEOUT_90MIN 语义）。 */
    private void armTimeout() {
        timeoutTask = () -> {
            if (finished) {
                return;
            }
            feed(DepartureStateMachine.Event.TIMEOUT_90MIN);
        };
        handler.postDelayed(timeoutTask, TIMEOUT_MILLIS);
    }

    // ------------------------------------------------------------- 收摊清理

    /** 收摊：置终态护栏、撤全部任务、停服务（onDestroy 再做反注册与撤通知）。 */
    private void finishTracking() {
        finished = true;
        removeTasks();
        stopSelf();
    }

    private void removeTasks() {
        if (handler != null) {
            if (timeoutTask != null) {
                handler.removeCallbacks(timeoutTask);
                timeoutTask = null;
            }
            disarmGrace();
        }
    }

    private void unregisterQuietly(@Nullable ConnectivityManager.NetworkCallback callback) {
        if (callback == null) {
            return;
        }
        try {
            ConnectivityManager cm = getSystemService(ConnectivityManager.class);
            if (cm != null) {
                cm.unregisterNetworkCallback(callback);
            }
        } catch (Exception ignored) {
            // 反注册失败（未注册/系统已释放）：吞掉，不影响销毁流程
        }
    }

    @Override
    public void onDestroy() {
        finished = true;
        removeTasks();
        unregisterQuietly(departureCallback);
        departureCallback = null;
        try {
            NotificationManagerCompat.from(this).cancel(NOTIFICATION_ID);
        } catch (Exception ignored) {
            // 撤通知失败无碍：前台通知随服务销毁消失
        }
        super.onDestroy();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
