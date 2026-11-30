package com.wjh.wakewise.widget;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

import androidx.work.ExistingWorkPolicy;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;

import com.wjh.wakewise.R;
import com.wjh.wakewise.ui.MainActivity;

/**
 * 晨间穿搭桌面小组件（2x2）：
 * - onUpdate / 点击刷新 → 派发 WidgetRefreshWorker 后台重算（纯本地快照 + OutfitAdvisor，不打网络）；
 * - 点击标题区域打开 App 首页；
 * - 无缓存数据时显示中性占位（"暂无天气数据"），不显示错误。
 */
public class OutfitWidgetProvider extends AppWidgetProvider {

    static final String ACTION_REFRESH = "com.wjh.wakewise.action.WIDGET_REFRESH";
    /** 手动刷新时额外触发一次天气拉取（网络在工作线程，失败静默）。 */
    static final String ACTION_REFRESH_ONLINE = "com.wjh.wakewise.action.WIDGET_REFRESH_ONLINE";

    static final String WORK_REFRESH = "wakewise-widget-refresh";

    @Override
    public void onUpdate(Context context, AppWidgetManager manager, int[] appWidgetIds) {
        enqueueRefresh(context, false);
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        String action = intent.getAction();
        if (ACTION_REFRESH_ONLINE.equals(action)) {
            enqueueRefresh(context, true);
        } else if (ACTION_REFRESH.equals(action)) {
            enqueueRefresh(context, false);
        }
    }

    /** 供 App 内数据变更后主动刷新（例如首页拉取完天气）。 */
    public static void requestUpdate(Context context, boolean pullNetwork) {
        if (!hasWidget(context)) {
            return;
        }
        enqueueRefresh(context, pullNetwork);
    }

    static boolean hasWidget(Context context) {
        AppWidgetManager manager = context.getSystemService(AppWidgetManager.class);
        if (manager == null) {
            return false;
        }
        int[] ids = manager.getAppWidgetIds(new ComponentName(context, OutfitWidgetProvider.class));
        return ids != null && ids.length > 0;
    }

    private static void enqueueRefresh(Context context, boolean pullNetwork) {
        WorkManager.getInstance(context).enqueueUniqueWork(WORK_REFRESH, ExistingWorkPolicy.REPLACE,
                new OneTimeWorkRequest.Builder(WidgetRefreshWorker.class)
                        .setInputData(new androidx.work.Data.Builder()
                                .putBoolean(WidgetRefreshWorker.KEY_PULL_NETWORK, pullNetwork)
                                .build())
                        .build());
    }

    /** 渲染入口：Worker 计算完调用，也可在无 WorkManager 场景（如 onUpdate 同步兜底）直接调用。 */
    static void render(Context context, WidgetContent content) {
        AppWidgetManager manager = context.getSystemService(AppWidgetManager.class);
        if (manager == null) {
            return;
        }
        int[] ids = manager.getAppWidgetIds(new ComponentName(context, OutfitWidgetProvider.class));
        for (int id : ids) {
            RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_outfit);
            views.setTextViewText(R.id.widget_label, content.label);
            views.setTextViewText(R.id.widget_title, content.title);
            views.setTextViewText(R.id.widget_detail, content.detail);
            views.setTextViewText(R.id.widget_footer, content.footer);

            // 点标题 → 打开 App
            Intent open = new Intent(context, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            views.setOnClickPendingIntent(R.id.widget_title,
                    PendingIntent.getActivity(context, 0, open, pendingFlags()));
            views.setOnClickPendingIntent(R.id.widget_root,
                    PendingIntent.getActivity(context, 1, open, pendingFlags()));

            // 点"刷新" → 拉一次天气并重算
            Intent refresh = new Intent(context, OutfitWidgetProvider.class)
                    .setAction(ACTION_REFRESH_ONLINE);
            views.setOnClickPendingIntent(R.id.widget_refresh,
                    PendingIntent.getBroadcast(context, 2, refresh, pendingFlags()));

            manager.updateAppWidget(id, views);
        }
    }

    private static int pendingFlags() {
        return PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
    }

    /** 组件展示内容（纯数据，便于测试）。 */
    static final class WidgetContent {
        final String label;
        final String title;
        final String detail;
        final String footer;

        WidgetContent(String label, String title, String detail, String footer) {
            this.label = label;
            this.title = title;
            this.detail = detail;
            this.footer = footer;
        }
    }
}
