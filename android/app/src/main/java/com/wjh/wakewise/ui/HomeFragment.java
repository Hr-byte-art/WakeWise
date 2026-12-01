package com.wjh.wakewise.ui;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.wjh.wakewise.R;
import com.wjh.wakewise.common.Async;
import com.wjh.wakewise.data.MorningBriefStore;
import com.wjh.wakewise.databinding.FragmentHomeBinding;
import com.wjh.wakewise.data.LocalDtos.MorningContextDto;
import com.wjh.wakewise.data.LocalDtos.WakePlanDto;
import com.wjh.wakewise.domain.LocalMorningBrief;
import com.wjh.wakewise.domain.Wiring;
import com.wjh.wakewise.sync.PlanSyncWorker;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;


/** 首页：明早几点起、为什么、是否可靠——一次回答三个问题。 */
public class HomeFragment extends Fragment {

    private static final DateTimeFormatter HHMM =
            DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault());

    private FragmentHomeBinding binding;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        binding = FragmentHomeBinding.inflate(inflater, container, false);
        binding.btnConfirm.setOnClickListener(v -> act(true));
        binding.btnRevert.setOnClickListener(v -> act(false));
        return binding.getRoot();
    }

    @Override
    public void onResume() {
        super.onResume();
        refresh();
    }

    private void refresh() {
        binding.txtOffline.setVisibility(View.GONE);
        // 第一段：秒显缓存（纯本地 Room 读取，不打网络）——消除每次进首页的 --:-- 闪烁
        Async.run(() -> {
            MorningContextDto cached = null;
            try {
                cached = LocalMorningBrief.build(requireContext(), false);
            } catch (Exception ignored) {
                // 缓存读失败就等下面的网络刷新
            }
            MorningContextDto first = cached;
            if (first != null) {
                Async.main(() -> render(first));
            }
            // 第二段：后台拉最新天气，成功再覆盖渲染（失败静默保留缓存内容）
            MorningContextDto fresh = null;
            try {
                fresh = LocalMorningBrief.build(requireContext(), true);
                MorningBriefStore.write(requireContext(), fresh);
                // 天气快照可能已更新，顺带刷新桌面小组件（无组件时为空操作）
                com.wjh.wakewise.widget.OutfitWidgetProvider.requestUpdate(requireContext(), false);
            } catch (Exception ignored) {
                // 网络失败：保留缓存渲染，不显示错误（缓存本身就是兜底）
            }
            MorningContextDto second = fresh;
            if (second != null) {
                Async.main(() -> render(second));
            } else if (first == null) {
                // 缓存与网络都失败：才显示离线提示
                Async.main(() -> {
                    if (binding != null) {
                        binding.txtOffline.setVisibility(View.VISIBLE);
                        binding.txtOffline.setText(R.string.offline_hint);
                    }
                });
            }
        });
    }

    private void render(MorningContextDto context) {
        if (binding == null) {
            return;
        }
        WakePlanDto plan = context.wakePlan;
        currentPlan = plan;
        if (plan == null) {
            binding.txtWakeTime.setText("--:--");
            binding.txtEvent.setText(R.string.home_no_plan);
            binding.txtLeaveBy.setVisibility(View.GONE);
            binding.cardPlan.setVisibility(View.GONE);
        } else {
            binding.txtWakeTime.setText(hhmm(plan.wakeAt));
            if (context.firstEvent != null) {
                String line = getString(R.string.home_for_event,
                        context.firstEvent.title,
                        context.firstEvent.locationLabel == null ? "" : context.firstEvent.locationLabel);
                binding.txtEvent.setText(line.trim());
            } else {
                binding.txtEvent.setText("");
            }
            if (plan.leaveBy != null) {
                binding.txtLeaveBy.setVisibility(View.VISIBLE);
                binding.txtLeaveBy.setText(getString(R.string.home_leave_by, hhmm(plan.leaveBy)));
            } else {
                binding.txtLeaveBy.setVisibility(View.GONE);
            }

            boolean awaiting = plan.planId != null
                    && plan.requiresConfirmation != null && plan.requiresConfirmation;
            boolean adjustable = plan.planId != null
                    && plan.deltaMinutes != null && plan.deltaMinutes != 0;
            if (plan.planId != null && (awaiting || adjustable)) {
                binding.cardPlan.setVisibility(View.VISIBLE);
                binding.txtExplanation.setText(plan.explanation == null ? "" : plan.explanation);
                binding.txtDelta.setText(plan.deltaMinutes == null ? ""
                        : (plan.deltaMinutes < 0
                        ? getString(R.string.home_delta_early, -plan.deltaMinutes)
                        : getString(R.string.home_delta_late, plan.deltaMinutes)));
                binding.btnConfirm.setVisibility(awaiting ? View.VISIBLE : View.GONE);
                binding.btnRevert.setVisibility(!awaiting && adjustable ? View.VISIBLE : View.GONE);
            } else {
                binding.cardPlan.setVisibility(View.GONE);
            }
        }

        // 穿搭与出行建议卡片（天气可用时显示；纯本地方案无额外请求）
        com.wjh.wakewise.core.weather.OutfitAdvisor.Result outfit = context.outfit;
        if (outfit != null && outfit.available()) {
            binding.cardOutfit.setVisibility(View.VISIBLE);
            binding.txtOutfitTitle.setText(outfit.title());
            binding.txtOutfitSummary.setText(outfit.summary());
            StringBuilder items = new StringBuilder();
            for (com.wjh.wakewise.core.weather.OutfitAdvisor.Advice advice : outfit.items()) {
                if (items.length() > 0) {
                    items.append('\n');
                }
                // 风力/降水/提示行加圆点，主衣着行不加（视觉主次）
                if (!com.wjh.wakewise.core.weather.OutfitAdvisor.KIND_CLOTHING.equals(advice.kind())) {
                    items.append("· ");
                }
                items.append(advice.text());
            }
            binding.txtOutfitItems.setText(items.toString());
        } else {
            binding.cardOutfit.setVisibility(View.GONE);
        }

        if (context.weather != null || context.traffic != null) {
            binding.cardWeather.setVisibility(View.VISIBLE);
            binding.txtWeather.setText(context.weather == null ? "" : context.weather.summary);
            String suggestion = context.weather == null
                    || context.weather.suggestions == null
                    || context.weather.suggestions.isEmpty()
                    ? "" : " · " + String.join("、", context.weather.suggestions);
            binding.txtSuggestion.setText(suggestion);
        } else {
            binding.cardWeather.setVisibility(View.GONE);
        }
        if (context.traffic != null && context.traffic.etaP50Minutes > 0) {
            String line = getString(R.string.home_traffic, context.traffic.etaP50Minutes,
                    context.traffic.etaP90Minutes);
            binding.txtTraffic.setVisibility(View.VISIBLE);
            binding.txtTraffic.setText(line);
        } else {
            binding.txtTraffic.setVisibility(View.GONE);
        }

        // 行为学习校准提示（后端样本足够时才有；起床延迟与准备时长任一达标即显示）
        boolean wakeCalibrated = context.calibration != null && context.calibration.sampleCount >= 5;
        boolean prepCalibrated = context.calibration != null
                && context.calibration.prepSampleCount != null
                && context.calibration.prepSampleCount >= 5;
        if (wakeCalibrated || prepCalibrated) {
            StringBuilder hint = new StringBuilder();
            if (wakeCalibrated) {
                hint.append(getString(R.string.home_calibrated, context.calibration.sampleCount));
            }
            if (prepCalibrated) {
                if (hint.length() > 0) {
                    hint.append('\n');
                }
                hint.append(getString(R.string.home_prep_calibrated,
                        context.calibration.prepSampleCount,
                        String.format(Locale.US, "%.1f", context.calibration.prepRatioP50)));
            }
            binding.txtCalibration.setVisibility(View.VISIBLE);
            binding.txtCalibration.setText(hint);
        } else {
            binding.txtCalibration.setVisibility(View.GONE);
        }
    }

    /** awaiting=true 时为确认计划，否则为撤销至原计划。 */
    private void act(boolean confirm) {
        WakePlanDto plan = currentPlan;
        if (plan == null || plan.planId == null) {
            return;
        }
        String planId = plan.planId;
        binding.btnConfirm.setEnabled(false);
        binding.btnRevert.setEnabled(false);
        Async.run(() -> {
            String failure = null;
            try {
                Wiring wiring = Wiring.get(requireContext());
                if (confirm) {
                    wiring.confirm(planId);
                } else {
                    wiring.revert(planId);
                }
            } catch (Exception e) {
                failure = e.getMessage() == null ? "操作失败" : e.getMessage();
            }
            String message = failure;
            PlanSyncWorker.enqueue(requireContext());
            Async.main(() -> {
                if (binding != null) {
                    binding.btnConfirm.setEnabled(true);
                    binding.btnRevert.setEnabled(true);
                    if (message != null) {
                        Toast.makeText(requireContext(), message, Toast.LENGTH_LONG).show();
                    }
                }
                refresh();
            });
        });
    }

    private WakePlanDto currentPlan;

    private static String hhmm(String iso) {
        if (iso == null || iso.isEmpty()) {
            return "--:--";
        }
        try {
            return HHMM.format(Instant.parse(iso));
        } catch (Exception e) {
            return iso;
        }
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }
}
