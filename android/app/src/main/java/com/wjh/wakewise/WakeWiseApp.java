package com.wjh.wakewise;

import android.app.Application;
import android.app.NotificationChannel;
import android.app.NotificationManager;

public class WakeWiseApp extends Application {

    public static final String CHANNEL_ALARM = "alarm_ring";
    public static final String CHANNEL_REMINDER = "leave_home_reminder";
    /** 出门检测前台服务的常驻通知渠道：低优先级、无声，不与闹钟/提醒抢存在感。 */
    public static final String CHANNEL_DEPARTURE = "departure_detection";

    @Override
    public void onCreate() {
        super.onCreate();
        // 高德地图 SDK 隐私合规：必须在初始化地图前声明已展示隐私政策并同意
        // （本应用无独立隐私弹窗，按合规 SDK 要求直接声明）
        try {
            com.amap.api.maps.MapsInitializer.updatePrivacyShow(this, true, true);
            com.amap.api.maps.MapsInitializer.updatePrivacyAgree(this, true);
        } catch (Throwable ignored) {
            // 地图 SDK 是增强能力：合规接口异常不阻塞启动（闹钟不能）
        }
        createChannels();
        // 预热单机版总装（Room 建库 + Keystore 握手 ~400-700ms）：后台线程提前初始化，
        // 首页进来时 Wiring.get() 已就绪，不再卡首屏渲染关键路径
        new Thread(() -> {
            try {
                com.wjh.wakewise.domain.Wiring.get(this);
            } catch (Exception ignored) {
                // 预热失败不阻塞启动；首次使用时会再初始化并按需报错
            }
        }, "wiring-warmup").start();
    }

    private void createChannels() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null) {
            return;
        }
        NotificationChannel alarm = new NotificationChannel(CHANNEL_ALARM,
                getString(R.string.channel_alarm_name), NotificationManager.IMPORTANCE_HIGH);
        alarm.setDescription(getString(R.string.channel_alarm_desc));
        alarm.enableVibration(true);
        alarm.setBypassDnd(true);
        nm.createNotificationChannel(alarm);

        NotificationChannel reminder = new NotificationChannel(CHANNEL_REMINDER,
                getString(R.string.channel_reminder_name), NotificationManager.IMPORTANCE_DEFAULT);
        reminder.setDescription(getString(R.string.channel_reminder_desc));
        nm.createNotificationChannel(reminder);

        NotificationChannel departure = new NotificationChannel(CHANNEL_DEPARTURE,
                getString(R.string.channel_departure_name), NotificationManager.IMPORTANCE_LOW);
        departure.setDescription(getString(R.string.channel_departure_desc));
        departure.setShowBadge(false);
        nm.createNotificationChannel(departure);
    }
}
