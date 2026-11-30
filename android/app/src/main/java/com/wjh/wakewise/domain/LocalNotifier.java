package com.wjh.wakewise.domain;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;

import androidx.core.app.NotificationCompat;

import com.wjh.wakewise.R;

/**
 * Notifier 端口的本地通知装配（替代后端 notification 表 + 轮询）：
 * 计划调整的三类提示直接发系统通知，无需 App 在前台。
 */
public class LocalNotifier implements OfflineDecisionOrchestrator.Notifier {

    public static final String CHANNEL_ID = "wakewise_plan";

    private final Context context;

    public LocalNotifier(Context context) {
        this.context = context.getApplicationContext();
        NotificationChannel channel = new NotificationChannel(CHANNEL_ID, "晨间计划",
                NotificationManager.IMPORTANCE_DEFAULT);
        channel.setDescription("唤醒计划的调整与确认提醒");
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager != null) {
            manager.createNotificationChannel(channel);
        }
    }

    @Override
    public void planAutoAdjusted(String planId, String title, String explanation) {
        notify(1001, title, explanation);
    }

    @Override
    public void planAwaitingConfirmation(String planId, String title, String explanation) {
        notify(1002, title, explanation);
    }

    @Override
    public void planReverted(String planId, String title, String explanation) {
        notify(1003, title, explanation);
    }

    private void notify(int id, String title, String text) {
        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_alarm)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true);
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager != null) {
            manager.notify(id, builder.build());
        }
    }
}
