package com.wjh.wakewise.ui;

import android.content.Context;

import androidx.work.ExistingWorkPolicy;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;

import com.wjh.wakewise.sync.PlanSyncWorker;

/** 画像/闹钟变更后触发一次本地重排（WAKE_AT 布防即时生效）。 */
final class PlanResync {

    private PlanResync() {
    }

    static void request(Context context) {
        WorkManager.getInstance(context).enqueueUniqueWork("wakewise-plan-sync",
                ExistingWorkPolicy.REPLACE,
                new OneTimeWorkRequest.Builder(PlanSyncWorker.class).build());
    }
}
