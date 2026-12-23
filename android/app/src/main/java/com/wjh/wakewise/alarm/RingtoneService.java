package com.wjh.wakewise.alarm;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
import android.os.VibrationEffect;
import android.os.Vibrator;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;

import com.wjh.wakewise.R;
import com.wjh.wakewise.WakeWiseApp;
import com.wjh.wakewise.common.Async;
import com.wjh.wakewise.data.LocalAlarmStore;
import com.wjh.wakewise.data.ScheduledAlarm;
import com.wjh.wakewise.ui.AlarmRingActivity;

/** 前台响铃服务：循环铃声 + 振动 + 全屏意图通知；支持关闭与贪睡。 */
public class RingtoneService extends Service {

    public static final String ACTION_STOP = "com.wjh.wakewise.action.STOP";
    public static final String ACTION_SNOOZE = "com.wjh.wakewise.action.SNOOZE";
    /** 通过唤醒确认挑战（算对题=真醒了）后停止：先报 ALARM_ACKED 再走关闭流程。 */
    public static final String ACTION_ACK = "com.wjh.wakewise.action.ACK";
    private static final long SNOOZE_MILLIS = 5 * 60_000L;
    private static final int NOTIFICATION_ID = 1001;
    public static final int NOTIFICATION_ID_LEAVE = 1002;
    private static final long LEAVE_NOTIFICATION_TIMEOUT_MILLIS = 2 * 60 * 60_000L;

    private MediaPlayer player;
    private Vibrator vibrator;
    private String planId;
    private String label;

    /** 渐进音量（参考 Fossify Clock）：30 秒从 20% 线性爬到 100%，被提前唤醒时更温和。 */
    private static final long RAMP_MILLIS = 30_000L;
    private static final float RAMP_FROM = 0.2f;
    private android.os.Handler rampHandler;
    private final Runnable volumeRamp = new Runnable() {
        private long startAt = 0;

        @Override
        public void run() {
            if (player == null) {
                return;
            }
            if (startAt == 0) {
                startAt = android.os.SystemClock.elapsedRealtime();
            }
            float progress = Math.min(1f,
                    (android.os.SystemClock.elapsedRealtime() - startAt) / (float) RAMP_MILLIS);
            float volume = RAMP_FROM + (1f - RAMP_FROM) * progress;
            try {
                player.setVolume(volume, volume);
            } catch (Exception ignored) {
                return; // 播放器异常（重新 prepare 等）：停爬坡，音量保持当前值
            }
            if (progress < 1f) {
                rampHandler.postDelayed(this, 500);
            }
        }
    };

    @Override
    public int onStartCommand(@Nullable Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        planId = intent == null ? null : intent.getStringExtra(AlarmReceiver.EXTRA_PLAN_ID);
        label = intent == null ? "" : intent.getStringExtra(AlarmReceiver.EXTRA_LABEL);
        String alarmId = intent == null ? null : intent.getStringExtra(AlarmReceiver.EXTRA_ALARM_ID);
        long scheduledAt = intent == null ? -1 : intent.getLongExtra(AlarmReceiver.EXTRA_WAKE_AT, -1);
        AlarmDiagnostics.record(this, "ring_service_entry", planId, alarmId,
                scheduledAt, System.currentTimeMillis(), "entered", "action=" + action);

        if (ACTION_STOP.equals(action)) {
            LocalEventReporter.report(this, planId, "ALARM_DISMISSED");
            stopRinging();
            showLeftHomeNotification(planId);
            startDepartureTracking(planId);
            return START_NOT_STICKY;
        }
        if (ACTION_SNOOZE.equals(action)) {
            LocalEventReporter.report(this, planId, "ALARM_SNOOZED");
            snooze();
            return START_NOT_STICKY;
        }
        if (ACTION_ACK.equals(action)) {
            // 先 ACK 后关：ALARM_ACKED 与 ALARM_DISMISSED 两条都要报，
            // ackedAt（真醒时刻）在 dismissedAt 之前，供行为学习拆出干净的 ackLatency
            LocalEventReporter.report(this, planId, "ALARM_ACKED");
            LocalEventReporter.report(this, planId, "ALARM_DISMISSED");
            stopRinging();
            showLeftHomeNotification(planId);
            startDepartureTracking(planId);
            return START_NOT_STICKY;
        }
        startRinging(intent);
        return START_STICKY;
    }

    private void startRinging(Intent intent) {
        Intent ring = new Intent(this, AlarmRingActivity.class);
        ring.putExtras(intent == null ? new Intent() : intent);
        PendingIntent fullScreenPi = PendingIntent.getActivity(this, 2001, ring,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification notification = new NotificationCompat.Builder(this, WakeWiseApp.CHANNEL_ALARM)
                .setSmallIcon(R.drawable.ic_alarm)
                .setContentTitle(label == null || label.isEmpty()
                        ? getString(R.string.ring_default_title) : label)
                .setContentText(getString(R.string.ring_default_text))
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setOngoing(true)
                .setFullScreenIntent(fullScreenPi, true)
                .build();
        AlarmDiagnostics.record(this, "ring_foreground", planId, null,
                -1, System.currentTimeMillis(), "attempt", "startForeground");
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification,
                        android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            } else {
                startForeground(NOTIFICATION_ID, notification);
            }
            AlarmDiagnostics.record(this, "ring_foreground", planId, null,
                    -1, System.currentTimeMillis(), "complete", "startForeground returned");
        } catch (RuntimeException | Error error) {
            AlarmDiagnostics.record(this, "ring_foreground", planId, null,
                    -1, System.currentTimeMillis(), "failed",
                    AlarmDiagnostics.exceptionSummary(error));
            throw error;
        }

        startSound();
        startVolumeRamp();
        startVibration();
    }

    /** 渐进音量爬坡（每次响铃从头爬：贪睡重响也是新一次唤醒）。 */
    private void startVolumeRamp() {
        if (player == null) {
            return; // 铃声初始化失败（静音闹钟）：不爬坡
        }
        rampHandler = new android.os.Handler(android.os.Looper.getMainLooper());
        try {
            player.setVolume(RAMP_FROM, RAMP_FROM);
        } catch (Exception ignored) {
        }
        rampHandler.post(volumeRamp);
    }

    /**
     * 关闭闹钟后发"出门打卡"提醒：为准备时长校准积累 USER_LEFT_HOME 样本。
     * 2 小时未点自动过期；本地兜底闹钟（无 planId）与通知权限被拒时静默跳过。
     */
    private void showLeftHomeNotification(String planId) {
        if (planId == null || planId.isEmpty()) {
            return;
        }
        NotificationManagerCompat nm = NotificationManagerCompat.from(this);
        if (!nm.areNotificationsEnabled()) {
            return;
        }
        Intent left = new Intent(this, LeftHomeReceiver.class);
        left.putExtra(AlarmReceiver.EXTRA_PLAN_ID, planId);
        PendingIntent leftPi = PendingIntent.getBroadcast(this, planId.hashCode(), left,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent open = getPackageManager().getLaunchIntentForPackage(getPackageName());
        PendingIntent openPi = open == null ? null : PendingIntent.getActivity(this, 2002, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification notification = new NotificationCompat.Builder(this, WakeWiseApp.CHANNEL_REMINDER)
                .setSmallIcon(R.drawable.ic_alarm)
                .setContentTitle(getString(R.string.ring_left_home_title))
                .setContentText(getString(R.string.ring_left_home_text))
                .addAction(0, getString(R.string.ring_left_home_action), leftPi)
                .setContentIntent(openPi)
                .setAutoCancel(true)
                .setTimeoutAfter(LEAVE_NOTIFICATION_TIMEOUT_MILLIS)
                .build();
        nm.notify(NOTIFICATION_ID_LEAVE, notification);
    }

    /**
     * 挂接点：关闹钟后顺带启动出门检测（WiFi 断连自动判出门，替代/增强手动打卡）。
     * planId 为空时 tracker 内部直接跳过。整体吞 Throwable——这里若抛错（含类加载
     * Error）绝不能影响已经完成的关闹钟主流程（红线：闹钟不能被出门检测拖死）。
     */
    private void startDepartureTracking(String planId) {
        try {
            DepartureTrackerService.start(this, planId);
        } catch (Throwable ignored) {
            // 出门检测挂接失败静默降级：手动打卡通知仍可用
        }
    }

    private void startSound() {
        // 先释放上一轮 player：双布防/重复 startRinging 会二次进入此处，
        // 旧代码直接 player = new MediaPlayer() 覆盖引用，前一个实例永久泄漏
        // 且 stopRinging() 只能停最后一个 → 用户点了关闭仍在响（真机事故 2026-12-09）
        releasePlayer();
        AlarmDiagnostics.record(this, "ring_audio", planId, null,
                -1, System.currentTimeMillis(), "attempt", "create and start MediaPlayer");
        try {
            // 用户在「我的」页选的自定义铃声优先；任何失败（未选/URI 失效/
            // 文件缺失）回落系统默认——铃声切换绝不能让闹钟不响（红线）
            Uri uri = null;
            String custom = RingtonePrefs.getAlarmUri(this);
            if (custom != null) {
                try {
                    uri = Uri.parse(custom);
                } catch (Exception ignored) {
                    // 坏 URI 走系统默认
                }
            }
            if (uri == null) {
                uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
            }
            if (uri == null) {
                uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
            }
            try {
                player = new MediaPlayer();
                player.setDataSource(this, uri);
            } catch (Exception badUri) {
                // 自定义铃声失效（文件被删/URI 过期）：释放后回落系统默认重试
                AlarmDiagnostics.record(this, "ring_audio", planId, null,
                        -1, System.currentTimeMillis(), "fallback",
                        "custom ringtone failed, using default: "
                                + AlarmDiagnostics.exceptionSummary(badUri));
                releasePlayer();
                uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
                if (uri == null) {
                    uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
                }
                player = new MediaPlayer();
                player.setDataSource(this, uri);
            }
            player.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build());
            player.setLooping(true);
            player.prepare();
            player.start();
            AlarmDiagnostics.record(this, "ring_audio", planId, null,
                    -1, System.currentTimeMillis(), "started", "MediaPlayer.start returned");
        } catch (Exception e) {
            AlarmDiagnostics.record(this, "ring_audio", planId, null,
                    -1, System.currentTimeMillis(), "failed",
                    AlarmDiagnostics.exceptionSummary(e));
            if (player != null) {
                player.release();
                player = null;
            }
        }
    }

    /** 释放当前 player（幂等；任何异常吞掉——释放失败不影响主链路）。 */
    private void releasePlayer() {
        if (player == null) {
            return;
        }
        try {
            if (player.isPlaying()) {
                player.stop();
            }
        } catch (Exception ignored) {
            // 已释放/未初始化：忽略
        }
        try {
            player.release();
        } catch (Exception ignored) {
            // 重复释放：忽略
        }
        player = null;
    }

    private void startVibration() {
        vibrator = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
        if (vibrator == null) {
            return;
        }
        long[] pattern = {0, 600, 400, 600, 2000};
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator.vibrate(VibrationEffect.createWaveform(pattern, 0));
        } else {
            vibrator.vibrate(pattern, 0);
        }
    }

    private void snooze() {
        final String id = planId;
        Async.run(() -> {
            if (id == null) {
                return;
            }
            LocalAlarmStore store = LocalAlarmStore.get(RingtoneService.this);
            ScheduledAlarm alarm = store.scheduledAlarmDao().findByPlanId(id);
            if (alarm != null) {
                alarm.wakeAtMillis = System.currentTimeMillis() + SNOOZE_MILLIS;
                store.scheduledAlarmDao().upsert(alarm);
                AlarmScheduler.schedule(RingtoneService.this, alarm);
            }
        });
        stopRinging();
    }

    private void stopRinging() {
        AlarmDiagnostics.record(this, "ring_stop", planId, null,
                -1, System.currentTimeMillis(), "start", "stopRinging");
        if (rampHandler != null) {
            rampHandler.removeCallbacksAndMessages(null);
            rampHandler = null;
        }
        releasePlayer();
        if (vibrator != null) {
            vibrator.cancel();
            vibrator = null;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } else {
            stopForeground(true);
        }
        stopSelf();
        AlarmDiagnostics.record(this, "ring_stop", planId, null,
                -1, System.currentTimeMillis(), "complete", "stopSelf called");
    }

    @Override
    public void onDestroy() {
        if (rampHandler != null) {
            rampHandler.removeCallbacksAndMessages(null);
            rampHandler = null;
        }
        releasePlayer();
        if (vibrator != null) {
            vibrator.cancel();
        }
        super.onDestroy();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
