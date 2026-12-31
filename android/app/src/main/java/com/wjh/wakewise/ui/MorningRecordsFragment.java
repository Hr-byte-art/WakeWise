package com.wjh.wakewise.ui;

import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.content.Context;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.wjh.wakewise.R;
import com.wjh.wakewise.common.Async;
import com.wjh.wakewise.data.LocalAlarmStore;
import com.wjh.wakewise.data.local.AlarmEntity;
import com.wjh.wakewise.data.local.WakeHistoryEntity;
import com.wjh.wakewise.databinding.FragmentMorningRecordsBinding;
import com.wjh.wakewise.databinding.ItemMorningRecordBinding;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/** 本机晨间记录只读列表，支持日期、闹钟和结果筛选。 */
public class MorningRecordsFragment extends Fragment {

    private static final int PAGE_SIZE = 50;
    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter DATE_TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm");

    private FragmentMorningRecordsBinding binding;
    private final List<WakeHistoryEntity> records = new ArrayList<>();
    private final List<AlarmEntity> alarms = new ArrayList<>();
    private final MorningRecordsAdapter adapter = new MorningRecordsAdapter();
    private LocalDate customStart;
    private LocalDate customEnd;
    private int dateMode;
    private String selectedAlarmId = "";
    private int selectedOutcome;
    private int requestGeneration;
    private int totalCount;
    private boolean loadFinished;
    private boolean loadFailed;
    private boolean loadingPage;
    private boolean hasMore = true;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        binding = FragmentMorningRecordsBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        requireActivity().getOnBackPressedDispatcher().addCallback(
                getViewLifecycleOwner(), new OnBackPressedCallback(true) {
                    @Override
                    public void handleOnBackPressed() {
                        ((MainActivity) requireActivity()).openStats();
                    }
                });
        binding.btnBackStats.setOnClickListener(v ->
                ((MainActivity) requireActivity()).openStats());
        binding.recyclerView.setLayoutManager(new LinearLayoutManager(requireContext()));
        binding.recyclerView.setAdapter(adapter);
        binding.recyclerView.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                super.onScrolled(recyclerView, dx, dy);
                RecyclerView.LayoutManager manager = recyclerView.getLayoutManager();
                if (manager instanceof LinearLayoutManager linearLayoutManager
                        && linearLayoutManager.findLastVisibleItemPosition()
                        >= adapter.getItemCount() - 10) {
                    loadNextPage();
                }
            }
        });
        setupDateFilter();
        setupOutcomeFilter();
        binding.spinnerAlarm.setAdapter(spinnerAdapter(List.of(getString(R.string.records_alarm_all))));
        binding.spinnerAlarm.setOnItemSelectedListener(new SimpleItemSelectedListener(position -> {
            String alarmId = position == 0 || position > alarms.size()
                    ? "" : alarms.get(position - 1).id;
            if (!alarmId.equals(selectedAlarmId)) {
                selectedAlarmId = alarmId;
                restartQuery();
            }
        }));
        binding.btnStartDate.setOnClickListener(v -> showDatePicker(true));
        binding.btnEndDate.setOnClickListener(v -> showDatePicker(false));
        updateCustomDateLabels();
    }

    private void setupDateFilter() {
        String[] options = {
                getString(R.string.records_date_all),
                getString(R.string.records_date_7_days),
                getString(R.string.records_date_30_days),
                getString(R.string.records_date_custom)
        };
        binding.spinnerDateRange.setAdapter(spinnerAdapter(List.of(options)));
        binding.spinnerDateRange.setSelection(dateMode);
        binding.spinnerDateRange.setOnItemSelectedListener(new SimpleItemSelectedListener(position -> {
            if (dateMode != position) {
                dateMode = position;
                binding.customDateContainer.setVisibility(position == 3 ? View.VISIBLE : View.GONE);
                restartQuery();
            }
        }));
    }

    private void setupOutcomeFilter() {
        String[] options = {
                getString(R.string.records_result_all),
                getString(R.string.records_result_success),
                getString(R.string.records_result_late),
                getString(R.string.records_result_unknown)
        };
        binding.spinnerOutcome.setAdapter(spinnerAdapter(List.of(options)));
        binding.spinnerOutcome.setSelection(selectedOutcome);
        binding.spinnerOutcome.setOnItemSelectedListener(new SimpleItemSelectedListener(position -> {
            if (selectedOutcome != position) {
                selectedOutcome = position;
                restartQuery();
            }
        }));
    }

    private ArrayAdapter<String> spinnerAdapter(List<String> options) {
        ArrayAdapter<String> adapter = new ArrayAdapter<>(requireContext(),
                android.R.layout.simple_spinner_item, options);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        return adapter;
    }

    private void restartQuery() {
        requestGeneration++;
        records.clear();
        adapter.replace(records);
        totalCount = 0;
        loadFinished = false;
        loadFailed = false;
        loadingPage = false;
        hasMore = true;
        renderStatus();
        loadFirstPage(requestGeneration, currentFilter());
    }

    private void loadFirstPage(int generation, QueryFilter filter) {
        Context context = requireContext();
        loadingPage = true;
        Async.run(() -> {
            try {
                LocalAlarmStore db = LocalAlarmStore.get(context);
                int count = db.wakeHistoryDao().countFiltered(
                        filter.startAt, filter.endAtExclusive, filter.alarmId, filter.outcome);
                List<AlarmEntity> loadedAlarms = db.alarmDao().listAll();
                List<WakeHistoryEntity> page = db.wakeHistoryDao().filteredPage(
                        filter.startAt, filter.endAtExclusive, filter.alarmId, filter.outcome,
                        null, null, PAGE_SIZE);
                Async.main(() -> {
                    if (binding == null || generation != requestGeneration) {
                        return;
                    }
                    records.clear();
                    records.addAll(page);
                    totalCount = count;
                    alarms.clear();
                    alarms.addAll(loadedAlarms);
                    loadFinished = true;
                    loadFailed = false;
                    loadingPage = false;
                    hasMore = page.size() == PAGE_SIZE;
                    adapter.replace(records);
                    updateAlarmOptions();
                    if (filter.alarmId != null && selectedAlarmId.isEmpty()) {
                        restartQuery();
                        return;
                    }
                    renderStatus();
                });
            } catch (Exception e) {
                Async.main(() -> {
                    if (binding == null || generation != requestGeneration) {
                        return;
                    }
                    loadFinished = true;
                    loadFailed = true;
                    loadingPage = false;
                    hasMore = true;
                    renderStatus();
                });
            }
        });
    }

    private void loadNextPage() {
        if (binding == null || !loadFinished || loadingPage || loadFailed
                || !hasMore || records.isEmpty()) {
            return;
        }
        int generation = requestGeneration;
        QueryFilter filter = currentFilter();
        WakeHistoryEntity last = records.get(records.size() - 1);
        loadingPage = true;
        loadFailed = false;
        renderStatus();
        Context context = requireContext();
        Async.run(() -> {
            try {
                List<WakeHistoryEntity> page = LocalAlarmStore.get(context).wakeHistoryDao().filteredPage(
                        filter.startAt, filter.endAtExclusive, filter.alarmId, filter.outcome,
                        last.scheduledAt, last.id, PAGE_SIZE);
                Async.main(() -> {
                    if (binding == null || generation != requestGeneration) {
                        return;
                    }
                    records.addAll(page);
                    adapter.append(page);
                    hasMore = page.size() == PAGE_SIZE;
                    loadingPage = false;
                    loadFailed = false;
                });
            } catch (Exception e) {
                Async.main(() -> {
                    if (binding == null || generation != requestGeneration) {
                        return;
                    }
                    loadingPage = false;
                    loadFailed = true;
                    renderStatus();
                });
            }
        });
    }

    private QueryFilter currentFilter() {
        LocalDate from = null;
        LocalDate to = null;
        ZoneId zone = ZoneId.systemDefault();
        LocalDate today = LocalDate.now(zone);
        if (dateMode == 1) {
            from = today.minusDays(6);
            to = today;
        } else if (dateMode == 2) {
            from = today.minusDays(29);
            to = today;
        } else if (dateMode == 3) {
            from = customStart;
            to = customEnd;
        }
        Long startAt = from == null ? null : from.atStartOfDay(zone).toInstant().toEpochMilli();
        Long endAtExclusive = to == null ? null
                : to.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli();
        String alarmId = selectedAlarmId.isEmpty() ? null : selectedAlarmId;
        return new QueryFilter(startAt, endAtExclusive, alarmId, selectedOutcome);
    }

    private void updateAlarmOptions() {
        List<String> labels = new ArrayList<>();
        labels.add(getString(R.string.records_alarm_all));
        int selectedPosition = 0;
        boolean selectedFound = selectedAlarmId.isEmpty();
        for (int i = 0; i < alarms.size(); i++) {
            AlarmEntity alarm = alarms.get(i);
            labels.add(alarm.name == null || alarm.name.isBlank()
                    ? getString(R.string.records_deleted_alarm) : alarm.name);
            if (alarm.id.equals(selectedAlarmId)) {
                selectedPosition = i + 1;
                selectedFound = true;
            }
        }
        if (!selectedFound) {
            selectedAlarmId = "";
        }
        binding.spinnerAlarm.setAdapter(spinnerAdapter(labels));
        binding.spinnerAlarm.setSelection(selectedPosition);
    }

    private void showDatePicker(boolean startDate) {
        LocalDate initial = startDate ? customStart : customEnd;
        if (initial == null) {
            LocalDate today = LocalDate.now();
            customStart = today.minusDays(6);
            customEnd = today;
            initial = startDate ? customStart : customEnd;
        }
        new DatePickerDialog(requireContext(), (picker, year, month, day) -> {
            LocalDate selected = LocalDate.of(year, month + 1, day);
            if (startDate) {
                customStart = selected;
                if (customEnd == null || customStart.isAfter(customEnd)) {
                    customEnd = customStart;
                }
            } else {
                customEnd = selected;
                if (customStart == null || customEnd.isBefore(customStart)) {
                    customStart = customEnd;
                }
            }
            updateCustomDateLabels();
            if (dateMode == 3) {
                restartQuery();
            }
        }, initial.getYear(), initial.getMonthValue() - 1, initial.getDayOfMonth()).show();
    }

    private void updateCustomDateLabels() {
        LocalDate today = LocalDate.now();
        if (customStart == null) {
            customStart = today.minusDays(6);
        }
        if (customEnd == null) {
            customEnd = today;
        }
        binding.btnStartDate.setText(getString(R.string.records_start_date, DATE_FORMAT.format(customStart)));
        binding.btnEndDate.setText(getString(R.string.records_end_date, DATE_FORMAT.format(customEnd)));
    }

    private void renderStatus() {
        if (binding == null) {
            return;
        }
        binding.txtRecordsCount.setText(getString(R.string.records_count, totalCount));
        if (loadFailed) {
            binding.txtRecordsEmpty.setText(R.string.records_load_failed);
            binding.txtRecordsEmpty.setVisibility(View.VISIBLE);
        } else if (loadFinished && records.isEmpty()) {
            boolean noFilters = dateMode == 0 && selectedAlarmId.isEmpty() && selectedOutcome == 0;
            binding.txtRecordsEmpty.setText(noFilters
                    ? R.string.records_empty_all : R.string.records_empty_filter);
            binding.txtRecordsEmpty.setVisibility(View.VISIBLE);
        } else {
            binding.txtRecordsEmpty.setVisibility(View.GONE);
        }
    }

    private String findAlarmName(String alarmId) {
        for (AlarmEntity alarm : alarms) {
            if (alarm.id.equals(alarmId)) {
                return alarm.name == null || alarm.name.isBlank()
                        ? getString(R.string.records_deleted_alarm) : alarm.name;
            }
        }
        return getString(R.string.records_deleted_alarm);
    }

    private String resultLabel(String outcome) {
        if ("SUCCESS".equals(outcome)) {
            return getString(R.string.records_result_success);
        }
        if ("LATE".equals(outcome)) {
            return getString(R.string.records_result_late);
        }
        return getString(R.string.records_result_unknown);
    }

    private void bindRecord(ItemMorningRecordBinding item, WakeHistoryEntity record) {
        ZoneId zone = ZoneId.systemDefault();
        item.txtTitle.setText(findAlarmName(record.alarmId) + " · " + resultLabel(record.outcome));
        item.txtDate.setText(getString(R.string.records_date,
                DATE_FORMAT.format(Instant.ofEpochMilli(record.scheduledAt).atZone(zone))));
        item.txtScheduled.setText(getString(R.string.records_scheduled,
                TIME_FORMAT.format(Instant.ofEpochMilli(record.scheduledAt).atZone(zone))));
        if (record.triggeredAt == null) {
            item.txtTriggered.setVisibility(View.GONE);
        } else {
            item.txtTriggered.setText(getString(R.string.records_triggered,
                    DATE_TIME_FORMAT.format(Instant.ofEpochMilli(record.triggeredAt).atZone(zone))));
            item.txtTriggered.setVisibility(View.VISIBLE);
        }
        if (record.dismissedAt == null) {
            item.txtDismissed.setVisibility(View.GONE);
        } else {
            item.txtDismissed.setText(getString(R.string.records_dismissed,
                    DATE_TIME_FORMAT.format(Instant.ofEpochMilli(record.dismissedAt).atZone(zone))));
            item.txtDismissed.setVisibility(View.VISIBLE);
        }
        if (record.leftHomeAt == null) {
            item.txtLeftHome.setVisibility(View.GONE);
        } else {
            item.txtLeftHome.setText(getString(R.string.records_left_home,
                    DATE_TIME_FORMAT.format(Instant.ofEpochMilli(record.leftHomeAt).atZone(zone))));
            item.txtLeftHome.setVisibility(View.VISIBLE);
        }
        if (record.arrivedAt == null) {
            item.txtArrived.setVisibility(View.GONE);
        } else {
            item.txtArrived.setText(getString(R.string.records_arrived,
                    DATE_TIME_FORMAT.format(Instant.ofEpochMilli(record.arrivedAt).atZone(zone))));
            item.txtArrived.setVisibility(View.VISIBLE);
        }
        item.txtSnoozes.setText(getString(R.string.records_snoozes, Math.max(0, record.snoozeCount)));
        bindDuration(item.txtPrep, R.string.records_prep, record.dismissedAt, record.leftHomeAt);
        bindDuration(item.txtCommute, R.string.records_commute, record.leftHomeAt, record.arrivedAt);
        item.btnDelete.setOnClickListener(v -> confirmDeleteRecord(record));
    }

    /** 删除脏记录确认：删掉后同步从行为学习校准移除该样本（见 Wiring.deleteWakeHistory）。 */
    private void confirmDeleteRecord(WakeHistoryEntity record) {
        new AlertDialog.Builder(requireContext())
                .setTitle(R.string.records_delete_title)
                .setMessage(R.string.records_delete_message)
                .setPositiveButton(R.string.delete, (dialog, which) -> deleteRecord(record))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void deleteRecord(WakeHistoryEntity record) {
        Context context = requireContext();
        Async.run(() -> {
            boolean deleted;
            try {
                deleted = com.wjh.wakewise.domain.Wiring.get(context)
                        .deleteWakeHistory(record.planId);
            } catch (Exception e) {
                deleted = false;
            }
            boolean ok = deleted;
            Async.main(() -> {
                if (binding == null) {
                    return;
                }
                Toast.makeText(context,
                        ok ? R.string.records_delete_done : R.string.records_delete_failed,
                        Toast.LENGTH_SHORT).show();
                if (ok) {
                    restartQuery();
                }
            });
        });
    }

    private void bindDuration(android.widget.TextView view, int label, Long start, Long end) {
        if (start == null || end == null || end < start) {
            view.setVisibility(View.GONE);
            return;
        }
        long minutes = Math.round((end - start) / 60_000.0);
        view.setText(getString(label, minutes));
        view.setVisibility(View.VISIBLE);
    }

    @Override
    public void onResume() {
        super.onResume();
        if (binding != null && isAdded()) {
            // 保留筛选条件，只重置分页并刷新数据。
            restartQuery();
        }
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }

    private final class MorningRecordsAdapter extends RecyclerView.Adapter<RecordViewHolder> {

        private final List<WakeHistoryEntity> items = new ArrayList<>();

        void replace(List<WakeHistoryEntity> newItems) {
            items.clear();
            items.addAll(newItems);
            notifyDataSetChanged();
        }

        void append(List<WakeHistoryEntity> newItems) {
            if (newItems.isEmpty()) {
                return;
            }
            int start = items.size();
            items.addAll(newItems);
            notifyItemRangeInserted(start, newItems.size());
        }

        @NonNull
        @Override
        public RecordViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            ItemMorningRecordBinding item = ItemMorningRecordBinding.inflate(
                    getLayoutInflater(), parent, false);
            return new RecordViewHolder(item);
        }

        @Override
        public void onBindViewHolder(@NonNull RecordViewHolder holder, int position) {
            bindRecord(holder.item, items.get(position));
        }

        @Override
        public int getItemCount() {
            return items.size();
        }
    }

    private static final class QueryFilter {
        final Long startAt;
        final Long endAtExclusive;
        final String alarmId;
        final int outcome;

        QueryFilter(Long startAt, Long endAtExclusive, String alarmId, int outcome) {
            this.startAt = startAt;
            this.endAtExclusive = endAtExclusive;
            this.alarmId = alarmId;
            this.outcome = outcome;
        }
    }

    private final class RecordViewHolder extends RecyclerView.ViewHolder {
        private final ItemMorningRecordBinding item;

        RecordViewHolder(ItemMorningRecordBinding itemBinding) {
            super(itemBinding.getRoot());
            item = itemBinding;
        }
    }

    private interface ItemSelectedAction {
        void onSelected(int position);
    }

    private static final class SimpleItemSelectedListener
            implements android.widget.AdapterView.OnItemSelectedListener {
        private final ItemSelectedAction action;

        SimpleItemSelectedListener(ItemSelectedAction action) {
            this.action = action;
        }

        @Override
        public void onItemSelected(android.widget.AdapterView<?> parent, View view,
                                   int position, long id) {
            action.onSelected(position);
        }

        @Override
        public void onNothingSelected(android.widget.AdapterView<?> parent) {
        }
    }
}
