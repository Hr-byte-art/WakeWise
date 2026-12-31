package com.wjh.wakewise.ui;

import android.Manifest;
import android.app.TimePickerDialog;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;

import com.wjh.wakewise.R;
import com.wjh.wakewise.calendar.TomorrowEventFinder;
import com.wjh.wakewise.common.Async;
import com.wjh.wakewise.core.travel.AmapPoiSearch;
import com.wjh.wakewise.core.decision.WakePlan;
import com.wjh.wakewise.core.model.Alarm;
import com.wjh.wakewise.core.model.AlarmRule;
import com.wjh.wakewise.data.LocalAlarmStore;
import com.wjh.wakewise.data.local.AlarmEntity;
import com.wjh.wakewise.data.local.AlarmRuleEntity;
import com.wjh.wakewise.data.local.CoreMappers;
import com.wjh.wakewise.databinding.FragmentAlarmEditBinding;
import com.wjh.wakewise.domain.HolidayTableRefresher;
import com.wjh.wakewise.domain.Wiring;
import com.wjh.wakewise.sync.PlanSyncWorker;

import java.math.BigDecimal;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.time.Instant;
import java.time.ZoneId;

/** 闹钟编辑页（单机版：Room 本地保存 + 本地编排器预览，无网络）。 */
public class AlarmEditFragment extends Fragment {

    private static final String[] TRAVEL_MODE_CODES = {"WALK", "BIKE", "TRANSIT", "DRIVE", "MIXED", "NONE"};
    private static final int[] AUTOMATION_LEVELS = {0, 1, 2};

    private FragmentAlarmEditBinding binding;
    private String selectedTime = "08:45";
    /** 编辑模式：非空表示更新该闹钟（null = 新建）。 */
    private String editingAlarmId;
    /** 节假日感知标记（null/false = 字面语义）：快捷 Chip 命中"工作日"时为 true。 */
    private Boolean dayHolidayAware = null;
    /** 选点得到的目的地坐标（POI 搜索选中后写入，保存时落库）；null 表示未选点。 */
    private String selectedDestLng;
    private String selectedDestLat;
    /** 目的地名称（选点/日历导入/手动输入后回显；保存时取此处）。 */
    private String destinationLabel = "";
    /** 目的地 WiFi SSID（卡片点选；空 = 未设置）。 */
    private String destWifiSsid = "";

    /** 编辑已有闹钟：载入现有字段，保存时更新。 */
    public static AlarmEditFragment forEdit(String alarmId) {
        AlarmEditFragment fragment = new AlarmEditFragment();
        android.os.Bundle args = new android.os.Bundle();
        args.putString("editingAlarmId", alarmId);
        fragment.setArguments(args);
        return fragment;
    }

    /** 日历读取授权（点"从日历导入"时按需申请，拒绝只提示不阻塞）。 */
    private final ActivityResultLauncher<String> calendarPermission =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                if (granted) {
                    importFromCalendar();
                } else {
                    Toast.makeText(requireContext(), R.string.toast_calendar_denied, Toast.LENGTH_SHORT).show();
                }
            });

    /** 地图选点页回传（目的地）：回填名称与坐标（同 POI 选点）。 */
    private final ActivityResultLauncher<android.content.Intent> mapPickLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() != android.app.Activity.RESULT_OK
                        || result.getData() == null || binding == null) {
                    return;
                }
                android.content.Intent data = result.getData();
                String name = data.getStringExtra(MapPickerActivity.EXTRA_RESULT_NAME);
                double lat = data.getDoubleExtra(MapPickerActivity.EXTRA_RESULT_LAT, Double.NaN);
                double lng = data.getDoubleExtra(MapPickerActivity.EXTRA_RESULT_LNG, Double.NaN);
                if (name == null || Double.isNaN(lat) || Double.isNaN(lng)) {
                    return;
                }
                setDestination(name, lng, lat);
                Toast.makeText(requireContext(),
                        "已选：" + name + " · 坐标已锁定", Toast.LENGTH_LONG).show();
            });

    /** WiFi 卡片回显（空态用占位文案）。 */
    private void renderDestWifi() {
        if (binding == null) {
            return;
        }
        boolean empty = destWifiSsid == null || destWifiSsid.isBlank();
        binding.txtDestWifi.setText(empty
                ? getString(R.string.dest_wifi_empty) : destWifiSsid);
        binding.txtDestWifi.setTextColor(ContextCompat.getColor(requireContext(),
                empty ? R.color.text_secondary : R.color.text_primary));
    }

    /** 目的地卡片回显（空态用占位文案）。 */
    private void renderDestination() {
        if (binding == null) {
            return;
        }
        boolean empty = destinationLabel == null || destinationLabel.isBlank();
        binding.txtDestination.setText(empty
                ? getString(R.string.destination_empty) : destinationLabel);
        binding.txtDestination.setTextColor(ContextCompat.getColor(requireContext(),
                empty ? R.color.text_secondary : R.color.text_primary));
    }

    /** 地图选点回填后回显（选点/搜索/日历导入共用）。 */
    private void setDestination(String label, Double lng, Double lat) {
        destinationLabel = label == null ? "" : label;
        renderDestination();
        if (lng != null && lat != null) {
            selectedDestLng = BigDecimal.valueOf(lng).toPlainString();
            selectedDestLat = BigDecimal.valueOf(lat).toPlainString();
        }
    }

    /**
     * 选择地点（单一入口）：配了高德地图 SDK Key → 进地图选点页；
     * 未配 → 用输入框关键词走 POI 文字搜索，弹候选单选（保证永远可用）。
     */
    private void pickDestination() {
        Wiring wiring = Wiring.get(requireContext());
        String sdkKey = wiring.byok.mapSdkKey();
        if (!com.wjh.wakewise.core.travel.MapSdkKey.isUsable(sdkKey)) {
            // 未配地图 SDK Key：用输入框关键词走 POI 搜索；没填关键词时给明确指引
            String keyword = destinationLabel == null ? "" : destinationLabel.trim();
            if (keyword.isEmpty()) {
                Toast.makeText(requireContext(), R.string.poi_search_no_key_hint, Toast.LENGTH_LONG).show();
                return;
            }
            searchDestination();
            return;
        }
        android.content.Intent intent = new android.content.Intent(requireContext(), MapPickerActivity.class);
        if (selectedDestLat != null && selectedDestLng != null) {
            try {
                intent.putExtra(MapPickerActivity.EXTRA_INITIAL_LAT, Double.parseDouble(selectedDestLat));
                intent.putExtra(MapPickerActivity.EXTRA_INITIAL_LNG, Double.parseDouble(selectedDestLng));
            } catch (NumberFormatException ignored) {
            }
        }
        mapPickLauncher.launch(intent);
    }

    /** 目的地 WiFi 扫描授权（FINE 权限按需申请，拒绝即提示手填）。 */
    private final ActivityResultLauncher<String> wifiScanPermission =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(),
                    this::showDestWifiPicker);

    // ------------------------------------------------------- 目的地 WiFi 选择

    /** 入口：已有 FINE 权限直接选，否则带说明申请。 */
    private void pickDestWifi() {
        if (ContextCompat.checkSelfPermission(requireContext(),
                Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            showDestWifiPicker(true);
            return;
        }
        new AlertDialog.Builder(requireContext())
                .setTitle(R.string.label_dest_wifi)
                .setMessage(R.string.me_wifi_scan_permission_rationale)
                .setPositiveButton(android.R.string.ok, (d, w) ->
                        wifiScanPermission.launch(Manifest.permission.ACCESS_FINE_LOCATION))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /** 扫描并弹列表；结果回主线程弹框。 */
    private void showDestWifiPicker(boolean granted) {
        if (!granted) {
            Toast.makeText(requireContext(), R.string.me_wifi_scan_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        Async.run(() -> {
            java.util.List<String> ssids =
                    com.wjh.wakewise.alarm.NearbyWifiScanner.scan(requireContext());
            String current = com.wjh.wakewise.alarm.CurrentSsidProbe.currentSsid(requireContext());
            Async.main(() -> {
                if (binding == null) {
                    return;
                }
                if (ssids.isEmpty() && (current == null || current.isBlank())) {
                    Toast.makeText(requireContext(), R.string.me_wifi_scan_empty, Toast.LENGTH_LONG).show();
                    return;
                }
                java.util.List<String> labels = new java.util.ArrayList<>();
                java.util.List<String> values = new java.util.ArrayList<>();
                if (current != null && !current.isBlank()) {
                    labels.add(getString(R.string.me_wifi_use_current, current));
                    values.add(current);
                }
                for (String s : ssids) {
                    if (current != null && s.equals(current)) {
                        continue;
                    }
                    labels.add(s);
                    values.add(s);
                }
                new AlertDialog.Builder(requireContext())
                        .setTitle(R.string.label_dest_wifi)
                        .setItems(labels.toArray(new String[0]), (d, which) -> {
                            destWifiSsid = values.get(which);
                            renderDestWifi();
                        })
                        .setNegativeButton(android.R.string.cancel, null)
                        .show();
            });
        });
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        binding = FragmentAlarmEditBinding.inflate(inflater, container, false);

        ArrayAdapter<CharSequence> typeAdapter = ArrayAdapter.createFromResource(requireContext(),
                R.array.alarm_types, android.R.layout.simple_spinner_dropdown_item);
        binding.spinnerType.setAdapter(typeAdapter);

        ArrayAdapter<CharSequence> modeAdapter = ArrayAdapter.createFromResource(requireContext(),
                R.array.travel_modes, android.R.layout.simple_spinner_dropdown_item);
        binding.spinnerMode.setAdapter(modeAdapter);

        ArrayAdapter<CharSequence> automationAdapter = ArrayAdapter.createFromResource(requireContext(),
                R.array.automation_levels, android.R.layout.simple_spinner_dropdown_item);
        binding.spinnerAutomation.setAdapter(automationAdapter);

        binding.inputTime.setText(selectedTime);
        binding.inputTime.setOnClickListener(v -> {
            String[] parts = selectedTime.split(":");
            int hour = Integer.parseInt(parts[0]);
            int minute = Integer.parseInt(parts[1]);
            new TimePickerDialog(requireContext(), (picker, h, m) -> {
                selectedTime = String.format(Locale.US, "%02d:%02d", h, m);
                binding.inputTime.setText(selectedTime);
            }, hour, minute, true).show();
        });

        binding.btnImportCalendar.setOnClickListener(v -> {
            if (ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.READ_CALENDAR)
                    == PackageManager.PERMISSION_GRANTED) {
                importFromCalendar();
            } else {
                calendarPermission.launch(Manifest.permission.READ_CALENDAR);
            }
        });

        binding.btnSave.setOnClickListener(v -> save());
        setupRepeatChips();
        binding.btnRefreshHoliday.setOnClickListener(v -> refreshHolidays());
        binding.btnPreview.setOnClickListener(v -> preview());
        binding.btnPickDestination.setOnClickListener(v -> pickDestination());
        renderDestination();
        binding.rowDestWifi.setOnClickListener(v -> pickDestWifi());
        renderDestWifi();
        if (getArguments() != null) {
            editingAlarmId = getArguments().getString("editingAlarmId");
        }
        if (editingAlarmId != null) {
            loadExisting();
        }
        return binding.getRoot();
    }

    // ------------------------------------------------------- 重复日快捷 Chip

    /**
     * Chip 与周几复选框接线。程序化 setChecked 不触发 OnClickListener——
     * 复选框挂 OnClickListener 而非 OnCheckedChangeListener，天然区分用户点击，
     * 保证 Chip 自己批量勾选时不会走"手动改动→清 Chip"分支。
     */
    private void setupRepeatChips() {
        binding.chipWorkday.setOnClickListener(v -> applyQuick(RepeatChipLogic.Quick.WORKDAY));
        binding.chipWeekend.setOnClickListener(v -> applyQuick(RepeatChipLogic.Quick.WEEKEND));
        binding.chipEveryday.setOnClickListener(v -> applyQuick(RepeatChipLogic.Quick.EVERYDAY));

        android.widget.CompoundButton.OnClickListener manualClear = v -> {
            dayHolidayAware = RepeatChipLogic.onManualDayToggle(currentState()).holidayAware();
            binding.chipGroupRepeat.clearCheck();
            updateHolidayHint();
        };
        binding.chkMo.setOnClickListener(manualClear);
        binding.chkTu.setOnClickListener(manualClear);
        binding.chkWe.setOnClickListener(manualClear);
        binding.chkTh.setOnClickListener(manualClear);
        binding.chkFr.setOnClickListener(manualClear);
        binding.chkSa.setOnClickListener(manualClear);
        binding.chkSu.setOnClickListener(manualClear);
    }

    private void applyQuick(RepeatChipLogic.Quick quick) {
        RepeatChipLogic.State state = RepeatChipLogic.apply(quick);
        dayHolidayAware = state.holidayAware();
        java.util.Set<java.time.DayOfWeek> days = state.days();
        binding.chkMo.setChecked(days.contains(java.time.DayOfWeek.MONDAY));
        binding.chkTu.setChecked(days.contains(java.time.DayOfWeek.TUESDAY));
        binding.chkWe.setChecked(days.contains(java.time.DayOfWeek.WEDNESDAY));
        binding.chkTh.setChecked(days.contains(java.time.DayOfWeek.THURSDAY));
        binding.chkFr.setChecked(days.contains(java.time.DayOfWeek.FRIDAY));
        binding.chkSa.setChecked(days.contains(java.time.DayOfWeek.SATURDAY));
        binding.chkSu.setChecked(days.contains(java.time.DayOfWeek.SUNDAY));
        updateHolidayHint();
    }

    private RepeatChipLogic.State currentState() {
        return new RepeatChipLogic.State(
                com.wjh.wakewise.core.alarm.Recurrence.parse(collectRecurrence()),
                dayHolidayAware);
    }

    /**
     * 按覆盖范围切提示可见性与文案。缓存年份须在后台线程读 Room
     * （LocalAlarmStore 未开 allowMainThreadQueries，主线程查库会抛异常），
     * 读完后回主线程更新提示。
     */
    private void updateHolidayHint() {
        if (binding == null) {
            return;
        }
        final RepeatChipLogic.State state = currentState();
        Async.run(() -> {
            java.util.Set<Integer> coveredYears;
            try {
                coveredYears = RepeatChipLogic.yearsOf(
                        LocalAlarmStore.get(requireContext()).holidayCacheDao().listAll());
            } catch (Exception e) {
                // 读缓存失败：只按内置表判定（增强链路）
                coveredYears = java.util.Set.of();
            }
            final java.util.Set<Integer> years = coveredYears;
            Async.main(() -> {
                if (binding == null) {
                    return;
                }
                boolean hint = RepeatChipLogic.needsCoverageHint(
                        state, java.time.LocalDate.now(), years);
                int maxYear = RepeatChipLogic.maxCoveredYear(years);
                binding.textHolidayHint.setVisibility(hint ? View.VISIBLE : View.GONE);
                if (hint) {
                    binding.textHolidayHint.setText(
                            getString(R.string.holiday_hint_cover_until, maxYear));
                }
            });
        });
    }

    /** 手动刷新节假日表（增强链路：失败只 Toast，不动任何已布防闹钟）。 */
    private void refreshHolidays() {
        binding.btnRefreshHoliday.setEnabled(false);
        binding.btnRefreshHoliday.setText(R.string.holiday_refreshing);
        Async.run(() -> {
            HolidayTableRefresher.RefreshResult result =
                    new HolidayTableRefresher(LocalAlarmStore.get(requireContext()).holidayCacheDao())
                            .refresh();
            Async.main(() -> {
                if (binding == null) {
                    return;
                }
                binding.btnRefreshHoliday.setEnabled(true);
                binding.btnRefreshHoliday.setText(R.string.holiday_refresh);
                if (result.ok()) {
                    Toast.makeText(requireContext(),
                            getString(R.string.holiday_refresh_ok, result.updatedThroughYear()),
                            Toast.LENGTH_SHORT).show();
                    updateHolidayHint();
                } else {
                    Toast.makeText(requireContext(), R.string.holiday_refresh_failed,
                            Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    /** 编辑模式：从 Room 载入闹钟 + 规则，回填表单。 */
    private void loadExisting() {
        Async.run(() -> {
            try {
                com.wjh.wakewise.data.LocalAlarmStore store =
                        com.wjh.wakewise.data.LocalAlarmStore.get(requireContext());
                com.wjh.wakewise.data.local.AlarmEntity entity =
                        store.alarmDao().findById(editingAlarmId);
                if (entity == null) {
                    return;
                }
                com.wjh.wakewise.data.local.AlarmRuleEntity ruleEntity =
                        store.alarmRuleDao().findByAlarmId(editingAlarmId);
                Async.main(() -> {
                    if (binding == null) {
                        return;
                    }
                    binding.inputName.setText(entity.name == null ? "" : entity.name);
                    boolean arriveBy = "ARRIVE_BY".equals(entity.targetType);
                    binding.spinnerType.setSelection(arriveBy ? 0 : 1, false);
                    String time = arriveBy ? entity.targetLocalTime : entity.baselineTime;
                    if (time != null && time.length() >= 5) {
                        selectedTime = time.substring(0, 5);
                        binding.inputTime.setText(selectedTime);
                    }
                    if (entity.destinationLabel != null) {
                        destinationLabel = entity.destinationLabel == null
                            ? "" : entity.destinationLabel;
                    renderDestination();
                    }
                    selectedDestLng = entity.destLng;
                    selectedDestLat = entity.destLat;
                    destWifiSsid = entity.destWifiSsid == null ? "" : entity.destWifiSsid;
                    renderDestWifi();
                    if (entity.travelMode != null) {
                        for (int i = 0; i < TRAVEL_MODE_CODES.length; i++) {
                            if (TRAVEL_MODE_CODES[i].equals(entity.travelMode)) {
                                binding.spinnerMode.setSelection(i, false);
                                break;
                            }
                        }
                    }
                    if (ruleEntity != null) {
                        binding.inputPrep.setText(String.valueOf(ruleEntity.prepDurationMin));
                        binding.inputCommute.setText(String.valueOf(ruleEntity.commuteMinutes));
                        binding.inputMaxAdvance.setText(String.valueOf(ruleEntity.maxAdvanceMin));
                        binding.inputMinAdjust.setText(String.valueOf(ruleEntity.minAdjustMin));
                        for (int i = 0; i < AUTOMATION_LEVELS.length; i++) {
                            if (AUTOMATION_LEVELS[i] == ruleEntity.automationLevel) {
                                binding.spinnerAutomation.setSelection(i, false);
                                break;
                            }
                        }
                    }
                    // 重复规则回填：按已选天勾选复选框
                    dayHolidayAware = entity.holidayAware;
                    if (entity.recurrence != null) {
                        String[] days = entity.recurrence.split(",");
                        java.util.Set<String> daySet = new java.util.HashSet<>(java.util.Arrays.asList(days));
                        binding.chkMo.setChecked(daySet.contains("MO"));
                        binding.chkTu.setChecked(daySet.contains("TU"));
                        binding.chkWe.setChecked(daySet.contains("WE"));
                        binding.chkTh.setChecked(daySet.contains("TH"));
                        binding.chkFr.setChecked(daySet.contains("FR"));
                        binding.chkSa.setChecked(daySet.contains("SA"));
                        binding.chkSu.setChecked(daySet.contains("SU"));
                    }
                    // 快捷 Chip 状态回填（工作日/周末/每天；其他组合 = 自定义，全不选）
                    RepeatChipLogic.detect(currentState()).ifPresent(quick -> {
                        int chipId = switch (quick) {
                            case WORKDAY -> R.id.chip_workday;
                            case WEEKEND -> R.id.chip_weekend;
                            case EVERYDAY -> R.id.chip_everyday;
                        };
                        binding.chipGroupRepeat.check(chipId);
                    });
                    updateHolidayHint();
                });
            } catch (Exception ignored) {
                // 载入失败保持新建表单默认值，用户可手动填写保存
            }
        });
    }

    /**
     * 从系统日历读取明日首个非全天事件，自动填目标到达时间（名称/目的地为空时一并带上）。
     * 增强链路：无日程/查询失败只 Toast 提示，不影响手动建闹钟。
     */
    private void importFromCalendar() {
        Context context = requireContext().getApplicationContext();
        Async.run(() -> {
            TomorrowEventFinder.NextEvent event = TomorrowEventFinder.firstEventTomorrow(context);
            Async.main(() -> {
                if (binding == null) {
                    return;
                }
                if (event == null) {
                    Toast.makeText(context, R.string.toast_no_event_tomorrow, Toast.LENGTH_SHORT).show();
                    return;
                }
                selectedTime = String.format(Locale.US, "%02d:%02d",
                        event.start().getHour(), event.start().getMinute());
                binding.inputTime.setText(selectedTime);
                if (binding.inputName.getText().toString().trim().isEmpty()) {
                    binding.inputName.setText(event.title());
                }
                if (event.location() != null && destinationLabel.isBlank()) {
                    destinationLabel = event.location();
                    renderDestination();
                }
                Toast.makeText(context,
                        getString(R.string.toast_event_filled, selectedTime, event.title()),
                        Toast.LENGTH_LONG).show();
            });
        });
    }

    /** 目的地选点：高德 POI 关键字搜索（限定画像城市，压同名歧义），弹候选单选。 */
    private void searchDestination() {
        String keyword = destinationLabel == null ? "" : destinationLabel.trim();
        if (keyword.isEmpty()) {
            Toast.makeText(requireContext(), R.string.error_fill_all, Toast.LENGTH_SHORT).show();
            return;
        }
        String amapKey = com.wjh.wakewise.domain.Wiring.get(requireContext()).byok.amapKey();
        if (amapKey == null) {
            Toast.makeText(requireContext(), R.string.poi_search_no_key, Toast.LENGTH_LONG).show();
            return;
        }
        String city = com.wjh.wakewise.domain.Wiring.get(requireContext())
                .loadProfile(requireContext()).getCity();
        
        Async.run(() -> {
            // 一次全国召回，客户端内部按偏好城市排序（不做城市硬过滤，换城市自动适配）
            java.util.Optional<java.util.List<AmapPoiSearch.Poi>> result =
                    new AmapPoiSearch().search(keyword, city, amapKey);
            final java.util.Optional<java.util.List<AmapPoiSearch.Poi>> resolved = result;
            Async.main(() -> {
                if (binding == null) {
                    return;
                }
                
                if (resolved.isEmpty()) {
                    Toast.makeText(requireContext(), R.string.poi_search_failed, Toast.LENGTH_SHORT).show();
                    return;
                }
                java.util.List<AmapPoiSearch.Poi> pois = resolved.get();
                if (pois.isEmpty()) {
                    Toast.makeText(requireContext(), R.string.poi_search_no_result, Toast.LENGTH_SHORT).show();
                    return;
                }
                showPoiDialog(pois);
            });
        });
    }

    /** 候选弹窗：名称 + 地址（+城市）；选中回填名称与坐标。 */
    private void showPoiDialog(java.util.List<AmapPoiSearch.Poi> pois) {
        String[] labels = new String[pois.size()];
        for (int i = 0; i < pois.size(); i++) {
            AmapPoiSearch.Poi poi = pois.get(i);
            String address = poi.address() == null || poi.address().isBlank() ? "" : " · " + poi.address();
            // 同城项前置标记，异地项标出所在行政区——用户一眼分辨是否需要跨城
            String tag = poi.sameCity() ? "📍 " : "";
            String cityLabel = poi.city() == null || poi.city().isBlank() ? "" : "（" + poi.city() + "）";
            labels[i] = tag + poi.name() + address + cityLabel;
        }
        int[] selected = {-1};
        new androidx.appcompat.app.AlertDialog.Builder(requireContext())
                .setTitle(R.string.poi_search_title)
                .setSingleChoiceItems(labels, -1, (d, which) -> selected[0] = which)
                .setPositiveButton(R.string.confirm, (d, w) -> {
                    if (selected[0] >= 0) {
                        AmapPoiSearch.Poi poi = pois.get(selected[0]);
                        if (binding == null) {
                            return; // 页面已销毁，忽略
                        }
                        // 输入框写「名称（行政区）」：同名地点也能辨认选中了哪个；
                        // 保存时坐标已锁定，文本只作展示
                        setDestination(poi.displayText(),
                                Double.parseDouble(poi.lng()), Double.parseDouble(poi.lat()));
                        Toast.makeText(requireContext(),
                                "已选：" + poi.displayText() + " · 坐标已锁定", Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void save() {
        AlarmForm form = buildForm();
        if (form == null) {
            return; // 校验失败，Toast 已展示
        }
        binding.btnSave.setEnabled(false);
        Async.run(() -> {
            try {
                persistAlarm(form);
                PlanSyncWorker.enqueue(requireContext());
                Async.main(() -> {
                    // 单机版：编辑页是 replace 进来的、无 backstack，onBackPressed 会直接
                    // 退出 App——保存后显式回主界面（与设置页返回同款处理）
                    if (getActivity() instanceof MainActivity main) {
                        main.showMain();
                    }
                });
            } catch (Exception e) {
                Async.main(() -> {
                    if (binding != null) {
                        binding.btnSave.setEnabled(true);
                        Toast.makeText(requireContext(), "保存失败：" + e.getMessage(),
                                Toast.LENGTH_LONG).show();
                    }
                });
            }
        });
    }

    /** 预览：本地编排器直算（不落库），AlertDialog 展示，留在本页。 */
    private void preview() {
        AlarmForm form = buildForm();
        if (form == null) {
            return;
        }
        binding.btnPreview.setEnabled(false);
        Async.run(() -> {
            try {
                Wiring wiring = Wiring.get(requireContext());
                WakePlan plan = wiring.preview(form.toCore(),
                        wiring.loadProfile(requireContext()), form.toRule());
                Async.main(() -> showPreviewDialog(plan));
            } catch (Exception e) {
                Async.main(() -> {
                    if (binding != null) {
                        binding.btnPreview.setEnabled(true);
                        Toast.makeText(requireContext(), "预览失败：" + e.getMessage(),
                                Toast.LENGTH_LONG).show();
                    }
                });
            }
        });
    }

    /** 表单值对象（保存与预览共用）。 */
    private class AlarmForm {
        String name;
        String targetType;
        String targetLocalTime;
        String recurrence;
        Boolean holidayAware;
        String destinationLabel;
        String destWifiSsid;
        String travelMode;
        int prep;
        int commute;
        int maxAdvance;
        int minAdjust;
        int automationLevel;

        Alarm toCore() {
            Alarm alarm = new Alarm();
            alarm.setName(name);
            alarm.setTargetType(Alarm.AlarmType.valueOf(targetType));
            alarm.setTargetLocalTime(targetLocalTime == null ? null
                    : java.time.LocalTime.parse(targetLocalTime));
            alarm.setRecurrence(recurrence);
            alarm.setHolidayAware(holidayAware);
            alarm.setDestinationLabel(destinationLabel);
            alarm.setDestWifiSsid(destWifiSsid);
            alarm.setTravelMode(travelMode == null ? null : Alarm.TravelMode.valueOf(travelMode));
            // 选点坐标随表单一起进 core 模型：预览与保存同口径（ETA 直接用坐标，免再地理编码）
            if (selectedDestLng != null && selectedDestLat != null) {
                try {
                    alarm.setDestLng(new java.math.BigDecimal(selectedDestLng));
                    alarm.setDestLat(new java.math.BigDecimal(selectedDestLat));
                } catch (NumberFormatException ignored) {
                    // 坐标异常：回落地理编码
                }
            }
            alarm.setEnabled(true);
            return alarm;
        }

        AlarmRule toRule() {
            AlarmRule rule = new AlarmRule();
            rule.setPrepDurationMin(prep);
            rule.setCommuteMinutes(commute);
            rule.setMaxAdvanceMin(maxAdvance);
            rule.setMinAdjustMin(minAdjust);
            rule.setMaxDelayMin(10);
            rule.setAllowAutoDelay(false);
            rule.setAutomationLevel(automationLevel);
            return rule;
        }
    }

    /** 从表单构造；返回 null 表示校验失败。 */
    private AlarmForm buildForm() {
        String name = binding.inputName.getText().toString().trim();
        if (name.isEmpty()) {
            Toast.makeText(requireContext(), R.string.error_fill_all, Toast.LENGTH_SHORT).show();
            return null;
        }
        String recurrence = collectRecurrence();
        if (recurrence.isEmpty()) {
            Toast.makeText(requireContext(), R.string.error_pick_day, Toast.LENGTH_SHORT).show();
            return null;
        }
        boolean arriveBy = binding.spinnerType.getSelectedItemPosition() == 0;
        AlarmForm form = new AlarmForm();
        form.name = name;
        form.targetType = arriveBy ? "ARRIVE_BY" : "WAKE_AT";
        form.targetLocalTime = arriveBy ? selectedTime : null;
        form.recurrence = recurrence;
        form.holidayAware = dayHolidayAware;
        form.destinationLabel = destinationLabel == null || destinationLabel.isBlank()
                ? null : destinationLabel;
        form.destWifiSsid = destWifiSsid == null || destWifiSsid.isBlank()
                ? null : destWifiSsid;
        form.travelMode = TRAVEL_MODE_CODES[binding.spinnerMode.getSelectedItemPosition()];
        form.prep = parseInt(binding.inputPrep, 30);
        form.commute = parseInt(binding.inputCommute, 40);
        form.maxAdvance = parseInt(binding.inputMaxAdvance, 30);
        form.minAdjust = Math.max(0, parseInt(binding.inputMinAdjust, 10));
        form.automationLevel = AUTOMATION_LEVELS[binding.spinnerAutomation.getSelectedItemPosition()];
        return form;
    }

    /** WAKE_AT 用 baselineTime、ARRIVE_BY 用 targetLocalTime——单机版约定编辑页只填一个时间。 */
    private void persistAlarm(AlarmForm form) {
        LocalAlarmStore store = LocalAlarmStore.get(requireContext());
        Alarm alarm = form.toCore();
        if ("WAKE_AT".equals(form.targetType)) {
            alarm.setBaselineTime(java.time.LocalTime.parse(selectedTime));
        }
        AlarmEntity entity = CoreMappers.toEntity(alarm);
        if (editingAlarmId != null) {
            // 编辑模式：保留 id/创建时间/排程状态，更新其余字段
            AlarmEntity existing = store.alarmDao().findById(editingAlarmId);
            if (existing != null) {
                entity.id = existing.id;
                entity.createdAt = existing.createdAt;
                entity.enabled = existing.enabled;
                entity.nextTriggerAt = existing.nextTriggerAt;
            } else {
                entity.id = editingAlarmId;
                entity.createdAt = System.currentTimeMillis();
            }
        } else {
            entity.createdAt = System.currentTimeMillis();
        }
        entity.updatedAt = System.currentTimeMillis();
        store.alarmDao().upsert(entity);

        AlarmRuleEntity ruleEntity = CoreMappers.toEntity(form.toRule(), entity.id);
        // 编辑模式保留原规则 id（alarmId 唯一索引 upsert 兜底）
        if (editingAlarmId != null) {
            AlarmRuleEntity existingRule = store.alarmRuleDao().findByAlarmId(entity.id);
            if (existingRule != null) {
                ruleEntity.id = existingRule.id;
            }
        }
        store.alarmRuleDao().upsert(ruleEntity);

        // 编辑后立即重评估：作废旧 PROPOSED 计划（编排器语义），出新的推荐
        // 并让 DISPATCHING 的计划补布防——用户改完马上看到效果，不用等夜间任务
        try {
            com.wjh.wakewise.core.model.UserProfile profile =
                    com.wjh.wakewise.domain.Wiring.get(requireContext()).loadProfile(requireContext());
            com.wjh.wakewise.domain.Wiring.get(requireContext())
                    .evaluateAndPropose(com.wjh.wakewise.data.local.CoreMappers.toCore(entity), profile, "MANUAL");
        } catch (Exception ignored) {
            // 评估失败不影响保存（增强链路）
        }
    }

    private void showPreviewDialog(WakePlan plan) {
        if (binding == null) {
            return;
        }
        StringBuilder sb = new StringBuilder();
        sb.append(getString(R.string.preview_baseline, hhmm(plan.baselineWakeAt()))).append("\n");
        sb.append(getString(R.string.preview_recommended, hhmm(plan.recommendedWakeAt()))).append("\n\n");
        int delta = plan.deltaMinutes();
        String deltaText;
        if (delta < 0) {
            deltaText = getString(R.string.preview_delta_early, -delta);
        } else if (delta > 0) {
            deltaText = getString(R.string.preview_delta_late, delta);
        } else {
            deltaText = getString(R.string.preview_delta_zero);
        }
        sb.append(deltaText).append("\n\n");
        sb.append(getString(R.string.preview_prob_before,
                Math.round(plan.lateProbabilityBefore() * 100))).append("\n");
        sb.append(getString(R.string.preview_prob_after,
                Math.round(plan.lateProbabilityAfter() * 100))).append("\n");
        sb.append(getString(R.string.preview_confidence,
                Math.round(plan.confidence() * 100))).append("\n");
        if (plan.topFactors() != null && !plan.topFactors().isEmpty()) {
            List<String> labels = new ArrayList<>();
            for (WakePlan.Factor f : plan.topFactors()) {
                labels.add(f.label());
            }
            sb.append("\n").append(getString(R.string.preview_factors, String.join("、", labels)));
        }
        if (plan.explanation() != null && !plan.explanation().isEmpty()) {
            sb.append("\n\n").append(plan.explanation());
        }
        new AlertDialog.Builder(requireContext())
                // 标题日期跟计划走：周五预览算出下周一时，"明早预览"会误导（与首页同坑）
                .setTitle(previewTitle(plan.recommendedWakeAt()))
                .setMessage(sb.toString())
                .setPositiveButton(R.string.preview_close, null)
                .setOnDismissListener(d -> {
                    if (binding != null) {
                        binding.btnPreview.setEnabled(true);
                    }
                })
                .show();
    }

    private static String hhmm(Instant instant) {
        if (instant == null) {
            return "--:--";
        }
        return DateTimeFormatter.ofPattern("HH:mm")
                .withZone(ZoneId.systemDefault()).format(instant);
    }

    /** 预览标题：明天"明早计划预览"，隔多天"周X早上预览"。 */
    private String previewTitle(Instant wakeAt) {
        if (wakeAt == null) {
            return getString(R.string.preview_title);
        }
        java.time.LocalDate wakeDate = java.time.LocalDate.ofInstant(wakeAt, ZoneId.systemDefault());
        long days = java.time.temporal.ChronoUnit.DAYS.between(java.time.LocalDate.now(), wakeDate);
        if (days <= 1) {
            return getString(R.string.preview_title);
        }
        String[] week = getResources().getStringArray(R.array.week_days);
        return getString(R.string.preview_title_weekday, week[wakeDate.getDayOfWeek().getValue() - 1]);
    }

    private String collectRecurrence() {
        List<String> days = new ArrayList<>();
        if (binding.chkMo.isChecked()) days.add("MO");
        if (binding.chkTu.isChecked()) days.add("TU");
        if (binding.chkWe.isChecked()) days.add("WE");
        if (binding.chkTh.isChecked()) days.add("TH");
        if (binding.chkFr.isChecked()) days.add("FR");
        if (binding.chkSa.isChecked()) days.add("SA");
        if (binding.chkSu.isChecked()) days.add("SU");
        return String.join(",", days);
    }

    private int parseInt(com.google.android.material.textfield.TextInputEditText edit, int fallback) {
        try {
            return Integer.parseInt(edit.getText().toString().trim());
        } catch (Exception e) {
            return fallback;
        }
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }
}
