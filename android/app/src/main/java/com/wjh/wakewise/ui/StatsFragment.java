package com.wjh.wakewise.ui;

import android.content.Context;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.wjh.wakewise.R;
import com.wjh.wakewise.common.Async;
import com.wjh.wakewise.data.LocalAlarmStore;
import com.wjh.wakewise.data.LocalDtos.WeeklyStatsDto;
import com.wjh.wakewise.databinding.FragmentStatsBinding;
import com.wjh.wakewise.domain.LocalStats;

import java.util.Locale;

/** 统计页：展示本周个人晨间表现、行为时长与建议影响因素。 */
public class StatsFragment extends Fragment {

    private FragmentStatsBinding binding;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        binding = FragmentStatsBinding.inflate(inflater, container, false);
        binding.btnViewRecords.setOnClickListener(view ->
                ((MainActivity) requireActivity()).openMorningRecords());
        return binding.getRoot();
    }

    @Override
    public void onResume() {
        super.onResume();
        load();
    }

    private void load() {
        Context context = requireContext();
        Async.run(() -> {
            try {
                WeeklyStatsDto stats = LocalStats.week(LocalAlarmStore.get(context));
                Async.main(() -> {
                    if (binding == null) {
                        return;
                    }
                    binding.txtOnTime.setText(stats.trackedMornings == 0
                            ? getString(R.string.stats_no_data)
                            : String.format(Locale.US, "%.0f%%", stats.onTimeRate * 100));
                    binding.txtTracked.setText(String.format(Locale.US, "%d", stats.trackedMornings));
                    binding.txtAdjust.setText(stats.adjustmentSamples == 0
                            ? getString(R.string.stats_no_data)
                            : String.format(Locale.US, "%.1f 分钟", stats.averageAdjustmentMinutes));
                    binding.txtSnoozes.setText(String.format(Locale.US, "%d 次", stats.totalSnoozes));
                    setDuration(binding.txtWakeMinutes, stats.averageWakeMinutes, stats.wakeSamples);
                    setDuration(binding.txtPrepMinutes, stats.averagePrepMinutes, stats.prepSamples);
                    setDuration(binding.txtCommuteMinutes, stats.averageCommuteMinutes, stats.commuteSamples);
                    binding.txtAcceptance.setText(stats.decisionSamples == 0
                            ? getString(R.string.stats_no_data)
                            : String.format(Locale.US, "%.0f%%", stats.recommendationAcceptanceRate * 100));
                    binding.txtRiskFactors.setText(stats.topRiskFactors == null || stats.topRiskFactors.isEmpty()
                            ? getString(R.string.stats_no_risk)
                            : String.join("、", stats.topRiskFactors));
                });
            } catch (Exception e) {
                Async.main(() -> {
                    if (binding != null) {
                        Toast.makeText(context, "统计加载失败", Toast.LENGTH_SHORT).show();
                    }
                });
            }
        });
    }

    private void setDuration(TextView view, double minutes, int samples) {
        view.setText(samples == 0
                ? getString(R.string.stats_no_data)
                : String.format(Locale.US, "%.0f 分钟", minutes));
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }
}
