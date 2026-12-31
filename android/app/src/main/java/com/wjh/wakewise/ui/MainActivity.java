package com.wjh.wakewise.ui;

import android.Manifest;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;

import com.wjh.wakewise.R;
import com.wjh.wakewise.sync.PlanSyncWorker;
import com.wjh.wakewise.databinding.ActivityMainBinding;

public class MainActivity extends AppCompatActivity {

    private ActivityMainBinding binding;

    private final ActivityResultLauncher<String> notificationPermission =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityMainBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        requestNotificationPermissionIfNeeded();
        binding.bottomNav.setOnItemSelectedListener(item -> {
            int id = item.getItemId();
            if (id == R.id.nav_home) {
                // 已在首页容器时只翻回首页页（负一屏可能停留），否则重建
                Fragment current = getSupportFragmentManager()
                        .findFragmentById(R.id.fragment_container);
                if (current instanceof HomePagerFragment pager) {
                    pager.showHomePage();
                } else {
                    show(new HomePagerFragment());
                }
                return true;
            } else if (id == R.id.nav_alarms) {
                show(new AlarmsFragment());
                return true;
            } else if (id == R.id.nav_stats) {
                show(new StatsFragment());
                return true;
            }
            return false;
        });

        // 单机版：无注册登录，直接进主界面（首次进入可到"我的"页补本地画像）
        showMain();
    }

    public void showMain() {
        binding.bottomNav.setVisibility(android.view.View.VISIBLE);
        // 打开即同步重排（不依赖 WorkManager 调度时延），并识别期间是否被系统强停
        // （ColorOS o-stop 会清掉 AlarmManager 布防，只有下次打开 App 才有机会补回）
        com.wjh.wakewise.alarm.AlarmGuard.onAppOpen(this);
        com.wjh.wakewise.alarm.AlarmDiagnostics.record(this, "app_open_sync_enqueue", null, null,
                -1, System.currentTimeMillis(), "attempt", "MainActivity.showMain");
        // 企微打卡同步：凭据未配置时安静返回（每 3 小时周期拉当日打卡 → 到达校准）
        com.wjh.wakewise.sync.AttendanceSyncWorker.enqueue(this);
        try {
            PlanSyncWorker.enqueue(this);
            com.wjh.wakewise.alarm.AlarmDiagnostics.record(this, "app_open_sync_enqueue", null, null,
                    -1, System.currentTimeMillis(), "complete", "PlanSyncWorker.enqueue returned");
        } catch (RuntimeException | Error error) {
            com.wjh.wakewise.alarm.AlarmDiagnostics.record(this, "app_open_sync_enqueue", null, null,
                    -1, System.currentTimeMillis(), "failed",
                    com.wjh.wakewise.alarm.AlarmDiagnostics.exceptionSummary(error));
            throw error;
        }
        show(new HomePagerFragment());
    }

    public void openEditAlarm() {
        show(new AlarmEditFragment());
    }

    /** 编辑已有目标（列表点条目进入）。 */
    public void openEditAlarm(String alarmId) {
        show(AlarmEditFragment.forEdit(alarmId));
    }

    public void openSettings() {
        show(new SettingsFragment());
    }

    public void openMorningRecords() {
        show(new MorningRecordsFragment());
    }

    public void openStats() {
        Fragment current = getSupportFragmentManager()
                .findFragmentById(R.id.fragment_container);
        if (current instanceof MorningRecordsFragment) {
            show(new StatsFragment());
        } else {
            binding.bottomNav.setSelectedItemId(R.id.nav_stats);
        }
    }

    private void show(Fragment fragment) {
        getSupportFragmentManager().beginTransaction()
                .replace(R.id.fragment_container, fragment)
                .setReorderingAllowed(true)
                .commit();
    }

    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS);
        }
    }
}
