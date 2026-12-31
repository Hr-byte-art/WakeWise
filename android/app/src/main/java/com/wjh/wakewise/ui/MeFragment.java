package com.wjh.wakewise.ui;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;
import androidx.core.location.LocationManagerCompat;
import androidx.fragment.app.Fragment;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.wjh.wakewise.R;
import com.wjh.wakewise.common.Async;
import com.wjh.wakewise.core.travel.AmapClient;
import com.wjh.wakewise.databinding.DialogHomeLocationBinding;
import com.wjh.wakewise.databinding.FragmentMeBinding;
import com.wjh.wakewise.domain.WifiPrefs;
import com.wjh.wakewise.domain.Wiring;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 负一屏（我的）：本地画像 + 常驻地址/外部服务入口。
 * 单机版：无退出登录；画像存本地（Wiring.loadProfile/saveProfile），
 * 保存后主动触发一次本地重排（WAKE_AT 布防即时生效）。
 * 常驻地址：手动输入 + 定位选点（坐标无损保存；展示文本走高德逆地理
 * best-effort，未配 key 只存坐标不显示文本）。
 * 出门检测：家/公司 WiFi SSID 手填（可选），失焦/离开页面即写回 WifiPrefs
 * （trim 空串归 null 语义在 WifiPrefs 内部）。
 */
public class MeFragment extends Fragment {

    private FragmentMeBinding binding;
    private String currentHomeAddress;

    /** 定位授权：点"定位当前位置"时按需申请，拒绝只提示不阻塞。 */
    private final ActivityResultLauncher<String> locationPermission =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                if (granted) {
                    locateAndConfirm();
                } else {
                    Toast.makeText(requireContext(), R.string.me_location_denied, Toast.LENGTH_SHORT).show();
                }
            });

    /** 城市自动获取授权：授则自动定位 + 逆地理，拒绝回落手动输入。 */
    private final ActivityResultLauncher<String> cityLocationPermission =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                if (granted) {
                    autoDetectCity();
                } else {
                    Toast.makeText(requireContext(), R.string.me_location_denied, Toast.LENGTH_SHORT).show();
                    promptCity();
                }
            });

    /** WiFi 扫描授权：FINE 权限（getScanResults 强制要求），granted 后继续选点。 */
    private final ActivityResultLauncher<String> wifiScanPermission =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted ->
                    promptWifiPick(granted));

    /**
     * 闹钟铃声选择器：系统自带选铃声界面（与改系统闹钟声音同一入口）。
     * 取消/选"无声"（返回 null/空）视为保持现状或恢复系统默认，
     * RingtoneService 播放侧永远有系统默认兜底（"闹钟不能"红线）。
     */
    private final ActivityResultLauncher<android.content.Intent> ringtonePicker =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() != android.app.Activity.RESULT_OK
                        || result.getData() == null) {
                    return; // 用户取消：保持现状
                }
                android.net.Uri picked = result.getData().getParcelableExtra(
                        android.media.RingtoneManager.EXTRA_RINGTONE_PICKED_URI);
                com.wjh.wakewise.alarm.RingtonePrefs.setAlarmUri(requireContext(),
                        picked == null ? null : picked.toString());
                renderRingtoneState();
            });

    /** 地图选点页回传（家地址）：落库坐标 + 名称（同 POI 选点）。 */
    private final ActivityResultLauncher<android.content.Intent> mapPickLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() != android.app.Activity.RESULT_OK
                        || result.getData() == null) {
                    return;
                }
                android.content.Intent data = result.getData();
                String name = data.getStringExtra(MapPickerActivity.EXTRA_RESULT_NAME);
                double lat = data.getDoubleExtra(MapPickerActivity.EXTRA_RESULT_LAT, Double.NaN);
                double lng = data.getDoubleExtra(MapPickerActivity.EXTRA_RESULT_LNG, Double.NaN);
                if (name == null || Double.isNaN(lat) || Double.isNaN(lng)) {
                    return;
                }
                saveHomeMapPick(name, lng, lat);
            });

    /** 地图选点确认：坐标（ETA 出发点）+ 名称（展示）落库。 */
    private void saveHomeMapPick(String name, double lng, double lat) {
        Async.run(() -> {
            Wiring wiring = Wiring.get(requireContext());
            com.wjh.wakewise.core.model.UserProfile profile = wiring.loadProfile(requireContext());
            profile.setHomeLng(BigDecimal.valueOf(lng));
            profile.setHomeLat(BigDecimal.valueOf(lat));
            profile.setHomeAddress(name);
            wiring.saveProfile(requireContext(), profile);
            currentHomeAddress = name;
            Async.main(() -> {
                if (binding == null) {
                    return;
                }
                renderHomeAddress();
                Toast.makeText(requireContext(),
                        "家已设为：" + name + " · 坐标已锁定", Toast.LENGTH_LONG).show();
                PlanResync.request(requireContext());
            });
        });
    }

    /** 打开地图选点页（未配 SDK key 回落文字搜索选点并提示）。 */
    private void openHomeMapPicker(DialogHomeLocationBinding dialog) {
        String sdkKey = Wiring.get(requireContext()).byok.mapSdkKey();
        if (!com.wjh.wakewise.core.travel.MapSdkKey.isUsable(sdkKey)) {
            Toast.makeText(requireContext(), R.string.map_picker_no_key, Toast.LENGTH_LONG).show();
            searchHomePoi(dialog);
            return;
        }
        android.content.Intent intent = new android.content.Intent(requireContext(), MapPickerActivity.class);
        Wiring wiring = Wiring.get(requireContext());
        String address = dialog.inputAddress.getText() == null
                ? "" : dialog.inputAddress.getText().toString().trim();
        if (!address.isEmpty()) {
            intent.putExtra(MapPickerActivity.EXTRA_INITIAL_NAME, address);
        }
        BigDecimal homeLat = wiring.loadProfile(requireContext()).getHomeLat();
        BigDecimal homeLng = wiring.loadProfile(requireContext()).getHomeLng();
        if (homeLat != null && homeLng != null) {
            intent.putExtra(MapPickerActivity.EXTRA_INITIAL_LAT, homeLat.doubleValue());
            intent.putExtra(MapPickerActivity.EXTRA_INITIAL_LNG, homeLng.doubleValue());
        }
        mapPickLauncher.launch(intent);
    }

    /** 考勤打卡导入文件选择（SAF）：选 CSV/文本 → 解析 → 按日补录 USER_ARRIVED。 */
    private final ActivityResultLauncher<String[]> attendanceFilePicker =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
                if (uri != null) {
                    importAttendanceFile(uri);
                }
            });

    /** 导入考勤打卡文件：一列「打卡时间」（如 2026-12-31 08:41），同一天取最早一条作到达时间。 */
    private void importAttendanceFile(android.net.Uri uri) {
        final Context appContext = requireContext().getApplicationContext();
        Async.run(() -> {
            try (java.io.InputStream in = appContext.getContentResolver().openInputStream(uri)) {
                if (in == null) {
                    Async.main(() -> toastIfAlive(R.string.attendance_import_failed));
                    return;
                }
                java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
                byte[] chunk = new byte[8192];
                int n;
                while ((n = in.read(chunk)) > 0) {
                    buf.write(chunk, 0, n);
                }
                String text = com.wjh.wakewise.core.attendance.AttendanceImportParser.decode(buf.toByteArray());
                java.util.List<com.wjh.wakewise.core.attendance.AttendanceImportParser.DayCheckin> days =
                        com.wjh.wakewise.core.attendance.AttendanceImportParser.parse(text);
                if (days.isEmpty()) {
                    Async.main(() -> toastIfAlive(R.string.attendance_import_empty));
                    return;
                }
                Wiring wiring = Wiring.get(appContext);
                int applied = 0;
                for (com.wjh.wakewise.core.attendance.AttendanceImportParser.DayCheckin day : days) {
                    applied += com.wjh.wakewise.sync.AttendanceSyncWorker.applyArrivalForDate(
                            appContext, wiring, day.date(), day.earliestTime());
                }
                final int dayCount = days.size();
                final int appliedCount = applied;
                Async.main(() -> {
                    if (binding == null) {
                        return;
                    }
                    int msg = appliedCount > 0 ? R.string.attendance_import_done
                            : R.string.attendance_import_done_none;
                    Toast.makeText(requireContext(),
                            appliedCount > 0 ? getString(msg, dayCount, appliedCount)
                                    : getString(msg, dayCount),
                            Toast.LENGTH_LONG).show();
                    // 补录到达后重算通勤校准（事件落库异步，稍后再触发一次重排）
                    com.wjh.wakewise.sync.PlanSyncWorker.enqueue(requireContext());
                });
            } catch (Exception e) {
                Async.main(() -> toastIfAlive(R.string.attendance_import_failed));
            }
        });
    }

    private void toastIfAlive(int resId) {
        if (getContext() != null) {
            Toast.makeText(requireContext(), resId, Toast.LENGTH_LONG).show();
        }
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        binding = FragmentMeBinding.inflate(inflater, container, false);
        binding.btnHomeAddress.setOnClickListener(v -> promptHomeAddress());
        binding.btnImportAttendance.setOnClickListener(v ->
                attendanceFilePicker.launch(new String[]{"*/*"}));
        // 画像速览 chip：城市 / 常穿主色 / 场合，点开各自的既有对话框
        binding.chipCity.setOnClickListener(v -> detectCityOrPrompt());
        binding.chipColor.setOnClickListener(v -> promptMainColor());
        binding.chipOccasion.setOnClickListener(v -> promptOccasion());
        binding.btnWardrobe.setOnClickListener(v ->
                startActivity(new android.content.Intent(requireContext(), WardrobeActivity.class)));
        binding.btnSettings.setOnClickListener(v -> {
            if (getActivity() instanceof MainActivity main) {
                main.openSettings();
            }
        });
        binding.btnRecompute.setOnClickListener(v -> recomputeNow());
        binding.btnExactAlarm.setOnClickListener(v -> openExactAlarmSettings());
        binding.btnRingtone.setOnClickListener(v -> openRingtonePicker());
        // SSID 失焦即写回：WifiPrefs 内部 trim、空串归 null，直接传原文本
        binding.inputWifiHomeSsid.setOnFocusChangeListener((v, hasFocus) -> {
            if (!hasFocus) {
                WifiPrefs.setHomeSsid(requireContext(),
                        binding.inputWifiHomeSsid.getText().toString());
            }
        });
        // 「从附近 WiFi 中选」：FINE 权限按需申请 → 扫描列表点选（手填仍保留）
        // 目的地 WiFi 已移到每个闹钟自己的编辑页（不同闹钟不同目的地），全局只留出发地
        binding.layoutWifiHomeSsid.setEndIconOnClickListener(v -> beginWifiPick());
        // 无定位权限时出门检测整体不启动（读不到家 SSID），此处提示并可一键申请
        binding.txtWifiPermission.setOnClickListener(v -> {
            if (!com.wjh.wakewise.alarm.DepartureTrackerService.hasLocationPermission(requireContext())) {
                wifiScanPermission.launch(android.Manifest.permission.ACCESS_FINE_LOCATION);
            }
        });
        renderWifiPermissionState();
        renderExactAlarmState();
        renderRingtoneState();
        return binding.getRoot();
    }

    /** 闹钟铃声行状态回显：已自定义/系统默认。 */
    private void renderRingtoneState() {
        if (binding == null) {
            return;
        }
        int key = com.wjh.wakewise.alarm.RingtonePrefs.displayKey(
                com.wjh.wakewise.alarm.RingtonePrefs.getAlarmUri(requireContext()));
        binding.txtRingtoneValue.setText(key == com.wjh.wakewise.alarm.RingtonePrefs.DISPLAY_CUSTOM
                ? R.string.me_row_ringtone_sub_custom
                : R.string.me_row_ringtone_sub_default);
    }

    /** 拉起系统铃声选择器（TYPE_ALARM 池，带当前已选预勾选）。 */
    private void openRingtonePicker() {
        android.content.Intent intent = new android.content.Intent(
                android.media.RingtoneManager.ACTION_RINGTONE_PICKER);
        intent.putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_TYPE,
                android.media.RingtoneManager.TYPE_ALARM);
        intent.putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_TITLE,
                getString(R.string.me_row_ringtone_title));
        intent.putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true);
        intent.putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false);
        String current = com.wjh.wakewise.alarm.RingtonePrefs.getAlarmUri(requireContext());
        if (current != null) {
            intent.putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_EXISTING_URI,
                    android.net.Uri.parse(current));
        }
        ringtonePicker.launch(intent);
    }

    /**
     * 后台运行权限（电池优化白名单）状态回显：精确闹钟权限 Manifest 已声明
     * USE_EXACT_ALARM（恒 available），真机事故的真正原因是 ColorOS 深睡时
     * 把第三方闹钟扣到亮屏才投递（布防 08:23 → 亮屏 08:46 后 12 秒才响，两次复现）。
     * 另按 AOSP 惯例核对 canScheduleExactAlarms()：Android 14+ 用户可在设置里
     * 撤销精确闹钟权限（USE_EXACT_ALARM 理论恒 granted，此处兜底提示）。
     */
    private void renderExactAlarmState() {
        if (binding == null) {
            return;
        }
        // 检测到系统强停（o-stop/force-stop）优先显示警示：即使电池优化白名单已开，
        // ColorOS 仍可 o-stop 清掉布防（2026-12-15 真机取证），不能给虚假安全感
        if (com.wjh.wakewise.alarm.AlarmGuard.pendingWarningAt(requireContext()) > 0) {
            binding.txtExactAlarmValue.setText(
                    R.string.me_row_exact_alarm_sub_force_stopped);
            return;
        }
        boolean exactRevoked = android.os.Build.VERSION.SDK_INT >= 31 && !canScheduleExact();
        if (exactRevoked) {
            binding.txtExactAlarmValue.setText(R.string.me_row_exact_alarm_sub_exact_off);
            return;
        }
        boolean ignored = ((android.os.PowerManager) requireContext()
                .getSystemService(android.content.Context.POWER_SERVICE))
                .isIgnoringBatteryOptimizations(requireContext().getPackageName());
        binding.txtExactAlarmValue.setText(ignored
                ? R.string.me_row_exact_alarm_sub_on
                : R.string.me_row_exact_alarm_sub_off);
    }

    /** 出门检测权限状态：无 FINE 时显示「未启用 + 可点申请」，有则显示已启用。 */
    private void renderWifiPermissionState() {
        if (binding == null) {
            return;
        }
        boolean granted = com.wjh.wakewise.alarm.DepartureTrackerService
                .hasLocationPermission(requireContext());
        binding.txtWifiPermission.setText(granted
                ? R.string.me_wifi_perm_ok : R.string.me_wifi_perm_needed);
        // 已启用用次级灰，未授权才用警示橙
        binding.txtWifiPermission.setTextColor(androidx.core.content.ContextCompat.getColor(
                requireContext(), granted ? R.color.text_secondary : R.color.warn));
        binding.txtWifiPermission.setVisibility(android.view.View.VISIBLE);
    }

    private boolean canScheduleExact() {
        android.app.AlarmManager am = (android.app.AlarmManager) requireContext()
                .getSystemService(android.content.Context.ALARM_SERVICE);
        return am == null || am.canScheduleExactAlarms();
    }

    /** 申请电池优化白名单（系统弹窗；厂商 ROM 可能只跳应用详情页手动设置）。 */
    private void openExactAlarmSettings() {
        if (com.wjh.wakewise.alarm.AlarmGuard.pendingWarningAt(requireContext()) > 0) {
            // 系统强停过：即使电池优化白名单已开也可能再次被 o-stop，
            // 跳应用详情页让用户到 ColorOS 电池/自启动设置放行
            com.wjh.wakewise.alarm.AlarmGuard.dismissWarning(requireContext());
            try {
                startActivity(new android.content.Intent(
                        android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.parse("package:" + requireContext().getPackageName())));
            } catch (Exception ignored) {
                // 入口不可达时静默
            }
            renderExactAlarmState();
            return;
        }
        if (android.os.Build.VERSION.SDK_INT >= 31 && !canScheduleExact()) {
            // 精确闹钟权限被系统/用户关了：优先跳精确闹钟设置页
            try {
                startActivity(new android.content.Intent(
                        android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                        android.net.Uri.parse("package:" + requireContext().getPackageName())));
            } catch (Exception ignored) {
                // 入口不可达时静默
            }
            return;
        }
        android.os.PowerManager pm = (android.os.PowerManager) requireContext()
                .getSystemService(android.content.Context.POWER_SERVICE);
        if (pm.isIgnoringBatteryOptimizations(requireContext().getPackageName())) {
            android.widget.Toast.makeText(requireContext(),
                    R.string.me_row_exact_alarm_sub_on, android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            @SuppressWarnings("BatteryLife")
            android.content.Intent intent = new android.content.Intent(
                    android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    android.net.Uri.parse("package:" + requireContext().getPackageName()));
            startActivity(intent);
        } catch (Exception e) {
            // 部分 OEM 不允许直跳：回落应用详情页让用户手动开"允许后台运行/无限制"
            try {
                startActivity(new android.content.Intent(
                        android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.parse("package:" + requireContext().getPackageName())));
            } catch (Exception ignored) {
                // 入口不可达时静默
            }
        }
        android.widget.Toast.makeText(requireContext(),
                R.string.me_exact_alarm_toast, android.widget.Toast.LENGTH_LONG).show();
    }

    /**
     * 手动触发一次夜间评估（单机版应急/调试入口）：
     * 遍历启用目标逐个 evaluateAndPropose，然后重排布防。
     * 单目标失败隔离，与 NightlyPlanWorker 同语义。
     */
    private void recomputeNow() {
        Toast.makeText(requireContext(), R.string.me_recompute_running, Toast.LENGTH_SHORT).show();
        Async.run(() -> {
            Wiring wiring = Wiring.get(requireContext());
            com.wjh.wakewise.core.model.UserProfile profile = wiring.loadProfile(requireContext());
            java.util.List<com.wjh.wakewise.core.model.Alarm> alarms =
                    com.wjh.wakewise.data.local.CoreMappers.toCoreList(
                            com.wjh.wakewise.data.LocalAlarmStore.get(requireContext())
                                    .alarmDao().listAll());
            int done = 0;
            for (com.wjh.wakewise.core.model.Alarm alarm : alarms) {
                if (!alarm.isEnabled()) {
                    continue;
                }
                try {
                    if (wiring.evaluateAndPropose(alarm, profile, "MANUAL") != null) {
                        done++;
                    }
                } catch (Exception ignored) {
                    // 单目标失败隔离
                }
            }
            int count = done;
            com.wjh.wakewise.sync.PlanSyncWorker.enqueue(requireContext());
            Async.main(() -> {
                if (binding != null) {
                    Toast.makeText(requireContext(),
                            getString(R.string.me_recompute_done, count), Toast.LENGTH_LONG).show();
                }
            });
        });
    }

    @Override
    public void onResume() {
        super.onResume();
        load();
        // 从系统设置返回时刷新权限状态
        renderExactAlarmState();
    }

    @Override
    public void onPause() {
        super.onPause();
        // 失焦兜底没走到（如直接切走页面）时把未落盘的 SSID 也写回
        if (binding != null) {
            WifiPrefs.setHomeSsid(requireContext(), binding.inputWifiHomeSsid.getText().toString());
        }
    }

    private void load() {
        com.wjh.wakewise.core.model.UserProfile profile =
                Wiring.get(requireContext()).loadProfile(requireContext());
        if (binding == null) {
            return;
        }
        String mainColorShown = profile.getMainColor() == null ? null : profile.getMainColor().trim();
        binding.txtChipColor.setText(mainColorShown == null || mainColorShown.isBlank()
                        || !com.wjh.wakewise.core.weather.ColorHarmony.known(mainColorShown)
                ? getString(R.string.me_chip_unset) : mainColorShown);
        binding.txtChipOccasion.setText(occasionLabel(profile.getOccasion()));
        currentHomeAddress = profile.getHomeAddress();
        binding.txtChipCity.setText(profile.getCity() == null || profile.getCity().isBlank()
                ? getString(R.string.me_chip_unset)
                : profile.getCity());
        renderHomeAddress();
        // 出发地 SSID 回显（未配置显示空，hint 兜底）；正在编辑的字段不回灌，避免打断输入
        if (!binding.inputWifiHomeSsid.hasFocus()) {
            binding.inputWifiHomeSsid.setText(WifiPrefs.getHomeSsid(requireContext()));
        }
    }

    /** 场合代码 → 展示名（null 即日常，速览 chip 用短名，长说明只在对话框里）。 */
    private String occasionLabel(String occasion) {
        if ("COMMUTE".equals(occasion)) {
            return getString(R.string.me_occasion_commute);
        }
        if ("SPORT".equals(occasion)) {
            return getString(R.string.me_occasion_sport);
        }
        return getString(R.string.me_occasion_casual);
    }

    /** 场合偏好设置：单选对话框（通勤/日常/运动）；日常即清除场合（null）。 */
    private void promptOccasion() {
        String[] codes = {"COMMUTE", null, "SPORT"};
        String[] labels = {
                getString(R.string.me_occasion_commute),
                getString(R.string.me_occasion_casual),
                getString(R.string.me_occasion_sport)};
        com.wjh.wakewise.core.model.UserProfile current =
                Wiring.get(requireContext()).loadProfile(requireContext());
        int checked = 1;
        for (int i = 0; i < codes.length; i++) {
            if (codes[i] != null && codes[i].equals(current.getOccasion())) {
                checked = i;
                break;
            }
        }
        int[] selected = {checked};
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.me_occasion_dialog_title)
                .setSingleChoiceItems(labels, checked, (d, which) -> selected[0] = which)
                .setPositiveButton(R.string.confirm,
                        (d, w) -> saveOccasion(codes[selected[0]]))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /** 场合落库：写回画像并刷新行文案（不触发重算，首页下次进入生效）。 */
    private void saveOccasion(String occasion) {
        Async.run(() -> {
            Wiring wiring = Wiring.get(requireContext());
            com.wjh.wakewise.core.model.UserProfile profile = wiring.loadProfile(requireContext());
            profile.setOccasion(occasion);
            wiring.saveProfile(requireContext(), profile);
            Async.main(() -> {
                if (binding == null) {
                    return;
                }
                binding.txtChipOccasion.setText(occasionLabel(occasion));
                Toast.makeText(requireContext(),
                        getString(R.string.me_occasion_saved, occasionLabel(occasion)),
                        Toast.LENGTH_SHORT).show();
            });
        });
    }

    /** 常穿主色设置：单选对话框（调色板 + 不设置）；保存后穿搭卡片多一行配色提示。 */
    private void promptMainColor() {
        java.util.List<String> colors =
                com.wjh.wakewise.core.weather.ColorHarmony.paletteInOrder();
        String[] labels = new String[colors.size() + 1];
        for (int i = 0; i < colors.size(); i++) {
            labels[i] = colors.get(i);
        }
        labels[colors.size()] = getString(R.string.me_main_color_none);
        com.wjh.wakewise.core.model.UserProfile current =
                Wiring.get(requireContext()).loadProfile(requireContext());
        int checked = colors.indexOf(current.getMainColor() == null
                ? null : current.getMainColor().trim());
        if (checked < 0) {
            checked = colors.size(); // 未设置时预选「不设置」
        }
        int noneIndex = colors.size();
        int[] selected = {checked};
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.me_main_color_dialog_title)
                .setSingleChoiceItems(labels, checked, (d, which) -> selected[0] = which)
                .setPositiveButton(R.string.confirm, (d, w) -> saveMainColor(
                        selected[0] == noneIndex ? null : colors.get(selected[0])))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /** 主色落库：写回画像；不触发天气重拉（配色不依赖天气，首页下次进入即生效）。 */
    private void saveMainColor(String mainColor) {
        Async.run(() -> {
            Wiring wiring = Wiring.get(requireContext());
            com.wjh.wakewise.core.model.UserProfile profile = wiring.loadProfile(requireContext());
            profile.setMainColor(mainColor);
            wiring.saveProfile(requireContext(), profile);
            Async.main(() -> {
                if (binding == null) {
                    return;
                }
                binding.txtChipColor.setText(mainColor == null
                        ? getString(R.string.me_chip_unset) : mainColor);
                Toast.makeText(requireContext(),
                        mainColor == null ? getString(R.string.me_main_color_cleared)
                                : getString(R.string.me_main_color_saved, mainColor),
                        Toast.LENGTH_SHORT).show();
            });
        });
    }

    /** 城市入口：有定位权限直接自动获取，否则申请权限（拒绝回落手动输入）。 */
    private void detectCityOrPrompt() {
        if (ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.ACCESS_COARSE_LOCATION)
                == PackageManager.PERMISSION_GRANTED) {
            autoDetectCity();
            return;
        }
        cityLocationPermission.launch(Manifest.permission.ACCESS_COARSE_LOCATION);
    }

    /**
     * 自动获取城市：定位 → 逆地理（高德 Web 服务，失败回落系统 Geocoder）→ 保存。
     * 任何一步失败都回落手动输入对话框，不让城市卡在"定位中"。
     */
    private void autoDetectCity() {
        LocationManager lm = (LocationManager) requireContext()
                .getSystemService(Context.LOCATION_SERVICE);
        if (lm == null || !LocationManagerCompat.isLocationEnabled(lm)) {
            Toast.makeText(requireContext(), R.string.me_city_auto_failed, Toast.LENGTH_SHORT).show();
            promptCity();
            return;
        }
        if (binding != null) {
            binding.txtChipCity.setText(R.string.me_city_locating);
        }
        Async.run(() -> {
            Location located = null;
            try {
                located = getCurrentLocation(lm);
                if (located == null) {
                    located = lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER);
                }
                if (located == null) {
                    located = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER);
                }
            } catch (SecurityException | IllegalArgumentException ignored) {
            }
            if (located == null) {
                Async.main(this::onCityDetectFailed);
                return;
            }
            double lat = located.getLatitude();
            double lng = located.getLongitude();
            String city = null;
            Wiring wiring = Wiring.get(requireContext());
            String amapKey = wiring.byok.amapKey();
            if (amapKey != null) {
                city = new AmapClient().reGeocodeCity(lng + "," + lat, amapKey).orElse(null);
            }
            if (city == null) {
                city = cityFromSystemGeocoder(lat, lng);
            }
            String detected = city;
            Async.main(() -> {
                if (binding == null) {
                    return;
                }
                if (detected == null || detected.isBlank()) {
                    onCityDetectFailed();
                    return;
                }
                saveCity(detected);
            });
        });
    }

    private void onCityDetectFailed() {
        if (binding == null) {
            return;
        }
        // 还原当前城市展示（定位中… 不能留在界面上）
        renderCityChip();
        Toast.makeText(requireContext(), R.string.me_city_auto_failed, Toast.LENGTH_SHORT).show();
        promptCity();
    }

    /** 系统 Geocoder 兜底（部分 ROM 无服务时返回 null）。 */
    @SuppressWarnings("deprecation")
    private String cityFromSystemGeocoder(double lat, double lng) {
        try {
            android.location.Geocoder geocoder = new android.location.Geocoder(requireContext());
            java.util.List<android.location.Address> addresses =
                    geocoder.getFromLocation(lat, lng, 1);
            if (addresses != null && !addresses.isEmpty()) {
                android.location.Address a = addresses.get(0);
                String city = a.getLocality();
                if (city == null || city.isBlank()) {
                    city = a.getAdminArea();
                }
                if (city != null && !city.isBlank()) {
                    // 去掉"市"后缀，统一城市名（如"杭州市" → "杭州"），与天气/画像一致
                    return city.endsWith("市") ? city.substring(0, city.length() - 1) : city;
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /** 城市 chip 展示回填（定位失败还原用）。 */
    private void renderCityChip() {
        if (binding == null) {
            return;
        }
        com.wjh.wakewise.core.model.UserProfile profile =
                Wiring.get(requireContext()).loadProfile(requireContext());
        binding.txtChipCity.setText(profile.getCity() == null || profile.getCity().isBlank()
                ? getString(R.string.me_chip_unset) : profile.getCity());
    }

    /** 城市设置：天气数据的位置来源；保存后触发本地重排（刷新天气快照）。 */
    private void promptCity() {
        com.wjh.wakewise.core.model.UserProfile current =
                Wiring.get(requireContext()).loadProfile(requireContext());
        EditText input = new EditText(requireContext());
        input.setHint(R.string.me_city_dialog_hint);
        input.setText(current.getCity() == null ? "" : current.getCity());
        input.setPadding(48, 24, 48, 24);
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.me_city_dialog_title)
                .setView(input)
                .setPositiveButton(R.string.save, (d, w) -> saveCity(input.getText().toString().trim()))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void saveCity(String city) {
        if (city.isEmpty()) {
            Toast.makeText(requireContext(), R.string.me_city_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        Async.run(() -> {
            Wiring wiring = Wiring.get(requireContext());
            com.wjh.wakewise.core.model.UserProfile profile = wiring.loadProfile(requireContext());
            profile.setCity(city);
            wiring.saveProfile(requireContext(), profile);
            // 换城市：旧城市天气快照整体作废（否则首页仍显示旧城天气）
            com.wjh.wakewise.data.LocalAlarmStore.get(requireContext())
                    .weatherSnapshotDao().deleteAll();
            Async.main(() -> {
                if (binding == null) {
                    return;
                }
                binding.txtChipCity.setText(city);
                Toast.makeText(requireContext(), getString(R.string.me_city_saved, city),
                        Toast.LENGTH_SHORT).show();
                // 触发一次本地重排：天气快照作废重拉 + 评估计划
                com.wjh.wakewise.sync.PlanSyncWorker.enqueue(requireContext());
            });
        });
    }

    /** 常驻地址（家）设置：手动输入（留空清除）+ 定位当前位置（坐标选点）。 */
    // ------------------------------------------------------------------ 附近 WiFi 选择

    /** 入口：已有 FINE 权限直接选，否则带说明申请（拒绝即提示手填）。 */
    private void beginWifiPick() {
        if (androidx.core.content.ContextCompat.checkSelfPermission(requireContext(),
                android.Manifest.permission.ACCESS_FINE_LOCATION)
                == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            promptWifiPick(true);
            return;
        }
        new androidx.appcompat.app.AlertDialog.Builder(requireContext())
                .setTitle(getString(R.string.me_wifi_pick_title_home))
                .setMessage(R.string.me_wifi_scan_permission_rationale)
                .setPositiveButton(android.R.string.ok, (d, w) ->
                        wifiScanPermission.launch(android.Manifest.permission.ACCESS_FINE_LOCATION))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /** 扫描并弹列表（后台扫描，结果回主线程弹框）。 */
    private void promptWifiPick(boolean granted) {
        if (!granted) {
            Toast.makeText(requireContext(), R.string.me_wifi_scan_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        com.wjh.wakewise.common.Async.run(() -> {
            java.util.List<String> ssids =
                    com.wjh.wakewise.alarm.NearbyWifiScanner.scan(requireContext());
            String current = com.wjh.wakewise.alarm.CurrentSsidProbe.currentSsid(requireContext());
            com.wjh.wakewise.common.Async.main(() -> {
                if (binding == null) {
                    return;
                }
                if (ssids.isEmpty() && (current == null || current.isBlank())) {
                    Toast.makeText(requireContext(), R.string.me_wifi_scan_empty, Toast.LENGTH_LONG).show();
                    return;
                }
                showWifiPickDialog(ssids, current);
            });
        });
    }

    private void showWifiPickDialog(java.util.List<String> ssids, String current) {
        java.util.List<String> labels = new java.util.ArrayList<>();
        java.util.List<String> values = new java.util.ArrayList<>();
        if (current != null && !current.isBlank()) {
            labels.add(getString(R.string.me_wifi_use_current, current));
            values.add(current);
        }
        for (String s : ssids) {
            if (current != null && s.equals(current)) {
                continue; // 已作为快捷项出现，不重复列
            }
            labels.add(s);
            values.add(s);
        }
        new androidx.appcompat.app.AlertDialog.Builder(requireContext())
                .setTitle(getString(R.string.me_wifi_pick_title_home))
                .setItems(labels.toArray(new String[0]), (d, which) -> {
                    String ssid = values.get(which);
                    binding.inputWifiHomeSsid.setText(ssid);
                    com.wjh.wakewise.domain.WifiPrefs.setHomeSsid(requireContext(), ssid);
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void promptHomeAddress() {
        DialogHomeLocationBinding dialog = DialogHomeLocationBinding.inflate(getLayoutInflater());
        dialog.inputAddress.setText(currentHomeAddress == null ? "" : currentHomeAddress);
        AlertDialog showing = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.stats_home_address)
                .setView(dialog.getRoot())
                .setPositiveButton(R.string.save, (d, w) ->
                        saveHomeAddress(dialog.inputAddress.getText().toString().trim()))
                .setNegativeButton(R.string.cancel, null)
                .show();
        dialog.btnSearchHome.setOnClickListener(v -> searchHomePoi(dialog));
        dialog.btnPickHomeMap.setOnClickListener(v -> openHomeMapPicker(dialog));
        dialog.btnLocate.setOnClickListener(v -> {
            dialog.btnLocate.setText(R.string.me_home_locating);
            dialog.btnLocate.setEnabled(false);
            requestLocation();
            // 定位完成后重新可用（locate 流程内部会弹确认框，此处先禁用防连点）
            showing.setOnDismissListener(d -> {
                dialog.btnLocate.setEnabled(true);
                dialog.btnLocate.setText(R.string.me_home_locate);
            });
        });
    }

    /**
     * 家地址 POI 选点：高德 inputtips 搜索（与闹钟目的地同一套），
     * 选中后落库坐标（ETA 出发点用）+ 名称（展示用）。
     */
    private void searchHomePoi(DialogHomeLocationBinding dialog) {
        String keyword = dialog.inputAddress.getText().toString().trim();
        if (keyword.isEmpty()) {
            Toast.makeText(requireContext(), R.string.error_fill_all, Toast.LENGTH_SHORT).show();
            return;
        }
        Wiring wiring = Wiring.get(requireContext());
        String amapKey = wiring.byok.amapKey();
        if (amapKey == null) {
            Toast.makeText(requireContext(), R.string.poi_search_no_key, Toast.LENGTH_LONG).show();
            return;
        }
        String city = wiring.loadProfile(requireContext()).getCity();
        dialog.btnSearchHome.setEnabled(false);
        Async.run(() -> {
            java.util.Optional<java.util.List<com.wjh.wakewise.core.travel.AmapPoiSearch.Poi>> result =
                    new com.wjh.wakewise.core.travel.AmapPoiSearch().search(keyword, city, amapKey);
            Async.main(() -> {
                if (binding == null) {
                    return;
                }
                dialog.btnSearchHome.setEnabled(true);
                if (result.isEmpty()) {
                    Toast.makeText(requireContext(), R.string.poi_search_failed, Toast.LENGTH_SHORT).show();
                    return;
                }
                java.util.List<com.wjh.wakewise.core.travel.AmapPoiSearch.Poi> pois = result.get();
                if (pois.isEmpty()) {
                    Toast.makeText(requireContext(), R.string.poi_search_no_result, Toast.LENGTH_SHORT).show();
                    return;
                }
                showHomePoiDialog(dialog, pois);
            });
        });
    }

    private void showHomePoiDialog(DialogHomeLocationBinding dialog,
                                   java.util.List<com.wjh.wakewise.core.travel.AmapPoiSearch.Poi> pois) {
        String[] labels = new String[pois.size()];
        for (int i = 0; i < pois.size(); i++) {
            com.wjh.wakewise.core.travel.AmapPoiSearch.Poi poi = pois.get(i);
            String tag = poi.sameCity() ? "📍 " : "";
            String address = poi.address() == null || poi.address().isBlank() ? "" : " · " + poi.address();
            String cityLabel = poi.city() == null || poi.city().isBlank() ? "" : "（" + poi.city() + "）";
            labels[i] = tag + poi.name() + address + cityLabel;
        }
        int[] selected = {-1};
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.poi_search_title)
                .setSingleChoiceItems(labels, -1, (d, which) -> selected[0] = which)
                .setPositiveButton(R.string.confirm, (d, w) -> {
                    if (selected[0] >= 0) {
                        com.wjh.wakewise.core.travel.AmapPoiSearch.Poi poi = pois.get(selected[0]);
                        // 输入框回显"名称（行政区）"，用户能确认选中的是哪个
                        dialog.inputAddress.setText(poi.displayText());
                        android.text.Editable text = dialog.inputAddress.getText();
                        if (text != null) {
                            dialog.inputAddress.setSelection(text.length());
                        }
                        saveHomePoi(poi);
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /** 选点结果落库：坐标（ETA 出发点）+ 名称（展示）。 */
    private void saveHomePoi(com.wjh.wakewise.core.travel.AmapPoiSearch.Poi poi) {
        Async.run(() -> {
            Wiring wiring = Wiring.get(requireContext());
            com.wjh.wakewise.core.model.UserProfile profile = wiring.loadProfile(requireContext());
            profile.setHomeLng(new BigDecimal(poi.lng()));
            profile.setHomeLat(new BigDecimal(poi.lat()));
            profile.setHomeAddress(poi.name());
            wiring.saveProfile(requireContext(), profile);
            currentHomeAddress = poi.name();
            Async.main(() -> {
                if (binding == null) {
                    return;
                }
                renderHomeAddress();
                Toast.makeText(requireContext(),
                        "家已设为：" + poi.displayText() + " · 坐标已锁定", Toast.LENGTH_LONG).show();
                PlanResync.request(requireContext());
            });
        });
    }

    /** 权限已授则直接定位，否则按需申请（拒绝只提示）。 */
    private void requestLocation() {
        if (ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.ACCESS_COARSE_LOCATION)
                == PackageManager.PERMISSION_GRANTED) {
            locateAndConfirm();
        } else {
            locationPermission.launch(Manifest.permission.ACCESS_COARSE_LOCATION);
        }
    }

    /**
     * 系统定位（NETWORK_PROVIDER 粗定位，~5s 超时；失败回落最后已知位置）。
     * 定位拿到的是"当前所在地"，弹确认框防误把家设到别处；确认后坐标无损保存，
     * 展示文本走高德逆地理 best-effort。
     */
    private void locateAndConfirm() {
        LocationManager lm = (LocationManager) requireContext()
                .getSystemService(Context.LOCATION_SERVICE);
        if (lm == null || !LocationManagerCompat.isLocationEnabled(lm)) {
            Toast.makeText(requireContext(), R.string.me_location_failed, Toast.LENGTH_SHORT).show();
            return;
        }
        Async.run(() -> {
            Location located = null;
            try {
                located = getCurrentLocation(lm);
                if (located == null) {
                    located = lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER);
                }
                if (located == null) {
                    located = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER);
                }
            } catch (SecurityException | IllegalArgumentException ignored) {
                // 无权限（理论上不会到这，入口已检查）或 provider 不可用
            }
            Location found = located;
            Async.main(() -> {
                if (found == null) {
                    Toast.makeText(requireContext(), R.string.me_location_failed, Toast.LENGTH_SHORT).show();
                    return;
                }
                new MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.stats_home_address)
                        .setMessage(R.string.me_home_locate_confirm)
                        .setPositiveButton(R.string.confirm, (d, w) ->
                                saveHomeLocation(found.getLongitude(), found.getLatitude()))
                        .setNegativeButton(R.string.cancel, null)
                        .show();
            });
        });
    }

    /** 后台线程同步等待当前定位（网络 provider，5s 超时由 latch 计时兜底）。 */
    private Location getCurrentLocation(LocationManager lm) {
        CountDownLatch done = new CountDownLatch(1);
        Location[] result = new Location[1];
        try {
            LocationManagerCompat.getCurrentLocation(lm, LocationManager.NETWORK_PROVIDER,
                    (androidx.core.os.CancellationSignal) null,
                    ContextCompat.getMainExecutor(requireContext()), location -> {
                        result[0] = location;
                        done.countDown();
                    });
            done.await(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            return null;
        }
        return result[0];
    }

    /** 定位结果保存：坐标是事实直接保存；展示文本高德逆地理 best-effort（需 BYOK key）。 */
    private void saveHomeLocation(double longitude, double latitude) {
        Async.run(() -> {
            Wiring wiring = Wiring.get(requireContext());
            com.wjh.wakewise.core.model.UserProfile profile = wiring.loadProfile(requireContext());
            profile.setHomeLng(BigDecimal.valueOf(longitude));
            profile.setHomeLat(BigDecimal.valueOf(latitude));
            profile.setHomeAddress(null); // 坐标更新，旧文本作废
            // 逆地理补展示文本（未配 key 或失败则只存坐标，不阻塞）
            String amapKey = wiring.byok.amapKey();
            if (amapKey != null) {
                Optional<String> address = new AmapClient().reGeocode(
                        BigDecimal.valueOf(longitude).toPlainString() + ","
                                + BigDecimal.valueOf(latitude).toPlainString(), amapKey);
                address.ifPresent(profile::setHomeAddress);
            }
            wiring.saveProfile(requireContext(), profile);
            currentHomeAddress = profile.getHomeAddress();
            Async.main(() -> {
                if (binding == null) {
                    return;
                }
                renderHomeAddress();
                Toast.makeText(requireContext(), R.string.me_home_locate_saved, Toast.LENGTH_SHORT).show();
                PlanResync.request(requireContext());
            });
        });
    }

    private void saveHomeAddress(String address) {
        Async.run(() -> {
            Wiring wiring = Wiring.get(requireContext());
            com.wjh.wakewise.core.model.UserProfile profile = wiring.loadProfile(requireContext());
            profile.setHomeAddress(address.isEmpty() ? null : address);
            // 文本重设后旧坐标不再可信（ETA 起点跟随地址文本）
            profile.setHomeLng(null);
            profile.setHomeLat(null);
            wiring.saveProfile(requireContext(), profile);
            currentHomeAddress = profile.getHomeAddress();
            Async.main(() -> {
                if (binding == null) {
                    return;
                }
                renderHomeAddress();
                Toast.makeText(requireContext(), R.string.stats_home_saved, Toast.LENGTH_SHORT).show();
                PlanResync.request(requireContext());
            });
        });
    }

    private void renderHomeAddress() {
        binding.txtHomeValue.setText(currentHomeAddress == null || currentHomeAddress.isEmpty()
                ? getString(R.string.me_row_home_sub)
                : currentHomeAddress);
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }
}
