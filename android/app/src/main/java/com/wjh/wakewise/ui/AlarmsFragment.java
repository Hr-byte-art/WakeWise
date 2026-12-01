package com.wjh.wakewise.ui;

import android.app.AlertDialog;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.wjh.wakewise.R;
import com.wjh.wakewise.common.Async;
import com.wjh.wakewise.data.LocalAlarmStore;
import com.wjh.wakewise.data.local.AlarmEntity;
import com.wjh.wakewise.databinding.FragmentAlarmsBinding;
import com.wjh.wakewise.databinding.ItemAlarmBinding;
import com.wjh.wakewise.sync.PlanSyncWorker;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/** 闹钟列表（单机版：Room 本地读写，无网络）。 */
public class AlarmsFragment extends Fragment {

    private static final DateTimeFormatter NEXT_TIME =
            DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault());

    private FragmentAlarmsBinding binding;
    private final AlarmAdapter adapter = new AlarmAdapter();

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        binding = FragmentAlarmsBinding.inflate(inflater, container, false);
        binding.recyclerView.setLayoutManager(new LinearLayoutManager(requireContext()));
        binding.recyclerView.setAdapter(adapter);
        binding.swipeRefresh.setOnRefreshListener(this::load);
        binding.fabAdd.setOnClickListener(v -> {
            if (getActivity() instanceof MainActivity main) {
                main.openEditAlarm();
            }
        });
        return binding.getRoot();
    }

    @Override
    public void onResume() {
        super.onResume();
        load();
    }

    private void load() {
        Async.run(() -> {
            List<AlarmEntity> alarms = LocalAlarmStore.get(requireContext())
                    .alarmDao().listAll();
            Async.main(() -> {
                if (binding == null) {
                    return;
                }
                binding.swipeRefresh.setRefreshing(false);
                binding.txtEmpty.setVisibility(alarms.isEmpty() ? View.VISIBLE : View.GONE);
                adapter.submit(alarms);
            });
        });
    }

    private class AlarmAdapter extends RecyclerView.Adapter<AlarmViewHolder> {

        private final List<AlarmEntity> items = new ArrayList<>();

        void submit(List<AlarmEntity> alarms) {
            items.clear();
            items.addAll(alarms);
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public AlarmViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            ItemAlarmBinding itemBinding = ItemAlarmBinding.inflate(
                    getLayoutInflater(), parent, false);
            return new AlarmViewHolder(itemBinding);
        }

        @Override
        public void onBindViewHolder(@NonNull AlarmViewHolder holder, int position) {
            holder.bind(items.get(position));
        }

        @Override
        public int getItemCount() {
            return items.size();
        }
    }

    private class AlarmViewHolder extends RecyclerView.ViewHolder {

        private final ItemAlarmBinding item;

        AlarmViewHolder(ItemAlarmBinding itemBinding) {
            super(itemBinding.getRoot());
            item = itemBinding;
        }

        void bind(AlarmEntity alarm) {
            item.txtName.setText(alarm.name);
            item.txtDetail.setText(typeLabel(alarm) + " · " + displayTime(alarm)
                    + (alarm.destinationLabel == null ? "" : " · " + alarm.destinationLabel));
            item.txtNext.setText(alarm.nextTriggerAt == null
                    ? (alarm.enabled ? getString(R.string.alarm_pending_eval)
                                     : getString(R.string.alarm_paused))
                    : getString(R.string.alarm_next, NEXT_TIME.format(
                            Instant.ofEpochMilli(alarm.nextTriggerAt))));
            item.switchEnabled.setOnCheckedChangeListener(null);
            item.switchEnabled.setChecked(alarm.enabled);
            item.switchEnabled.setOnCheckedChangeListener((buttonView, isChecked) ->
                    toggle(alarm, isChecked));
            item.getRoot().setOnClickListener(v -> {
                if (getActivity() instanceof MainActivity main) {
                    main.openEditAlarm(alarm.id);
                }
            });
            item.getRoot().setOnLongClickListener(v -> {
                confirmDelete(alarm);
                return true;
            });
        }

        private String displayTime(AlarmEntity alarm) {
            if ("ARRIVE_BY".equals(alarm.targetType)) {
                return "到达 " + hhmm(alarm.targetLocalTime);
            }
            return "起床 " + hhmm(alarm.baselineTime);
        }

        private String hhmm(String time) {
            return time == null ? "--:--" : time.length() >= 5 ? time.substring(0, 5) : time;
        }

        private String typeLabel(AlarmEntity alarm) {
            return "ARRIVE_BY".equals(alarm.targetType) ? "目标到达" : "固定起床";
        }

        private void toggle(AlarmEntity alarm, boolean enabled) {
            Async.run(() -> {
                AlarmEntity fresh = LocalAlarmStore.get(requireContext())
                        .alarmDao().findById(alarm.id);
                if (fresh != null) {
                    fresh.enabled = enabled;
                    if (!enabled) {
                        fresh.nextTriggerAt = null; // 停用即取消排程
                    }
                    fresh.updatedAt = System.currentTimeMillis();
                    LocalAlarmStore.get(requireContext()).alarmDao().update(fresh);
                }
                PlanSyncWorker.enqueue(requireContext());
                Async.main(this::loadReload);
            });
        }

        private void loadReload() {
            if (binding != null) {
                load();
            }
        }

        private void confirmDelete(AlarmEntity alarm) {
            new AlertDialog.Builder(requireContext())
                    .setTitle(R.string.delete_alarm_title)
                    .setMessage(getString(R.string.delete_alarm_message, alarm.name))
                    .setPositiveButton(R.string.delete, (dialog, which) -> {
                        Async.run(() -> {
                            LocalAlarmStore store = LocalAlarmStore.get(requireContext());
                            // 真删除：alarm + rule 级联（历史按 alarmId 保留，行为学习不受影响）
                            store.alarmDao().deleteById(alarm.id);
                            store.alarmRuleDao().deleteByAlarmId(alarm.id);
                            // 清掉本地已布防的闹钟，避免删除后仍响铃
                            PlanSyncWorker.enqueue(requireContext());
                            Async.main(this::loadReload);
                        });
                    })
                    .setNegativeButton(R.string.cancel, null)
                    .show();
        }
    }
}
