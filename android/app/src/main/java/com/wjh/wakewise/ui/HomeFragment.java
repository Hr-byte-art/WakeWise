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
    private WakePlanDto currentPlan;
    /** 最近一次渲染的穿搭签名/标题（「今天穿这套」按钮记录用）。 */
    private String currentOutfitSignature;
    private String currentOutfitTitle;
    /** 本进程生命周期内是否已拉过一次天气：预报更新粒度 5-10 分钟，
     *  App 冷启动拉一次足够，页面往返（onResume）只读缓存不打网络。 */
    private static boolean weatherFetchedThisSession = false;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        binding = FragmentHomeBinding.inflate(inflater, container, false);
        binding.txtTopDate.setText(java.time.LocalDate.now().format(
                java.time.format.DateTimeFormatter.ofPattern("M月d日 · EEEE", Locale.CHINA)));
        binding.btnConfirm.setOnClickListener(v -> act(true));
        binding.btnRevert.setOnClickListener(v -> act(false));
        binding.btnOutfitWorn.setOnClickListener(v -> recordOutfitWorn());
        binding.txtForceStopWarning.setOnClickListener(v -> {
            requireContext().startActivity(new android.content.Intent(
                    android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.parse("package:" + requireContext().getPackageName())));
            com.wjh.wakewise.alarm.AlarmGuard.dismissWarning(requireContext());
            binding.txtForceStopWarning.setVisibility(View.GONE);
        });
        return binding.getRoot();
    }

    /** 系统强停（o-stop / force-stop）警示条：有记录才显示。 */
    private void renderForceStopWarning() {
        if (binding == null) {
            return;
        }
        long at = com.wjh.wakewise.alarm.AlarmGuard.pendingWarningAt(requireContext());
        if (at <= 0) {
            binding.txtForceStopWarning.setVisibility(View.GONE);
            return;
        }
        String time = new java.text.SimpleDateFormat("M月d日 HH:mm",
                java.util.Locale.getDefault()).format(new java.util.Date(at));
        binding.txtForceStopWarning.setText(
                getString(R.string.force_stop_warning_home, time));
        binding.txtForceStopWarning.setVisibility(View.VISIBLE);
    }

    /** 记录「今天穿这套」：写入反馈表（公式沉淀数据源）；失败静默不打扰。 */
    private void recordOutfitWorn() {
        String signature = currentOutfitSignature;
        String title = currentOutfitTitle;
        if (signature == null) {
            return;
        }
        com.wjh.wakewise.common.Async.run(() -> {
            try {
                com.wjh.wakewise.data.local.WardrobeEntities.OutfitFeedbackEntity e =
                        new com.wjh.wakewise.data.local.WardrobeEntities.OutfitFeedbackEntity();
                e.date = java.time.LocalDate.now().toString();
                e.signature = signature;
                e.title = title;
                e.createdAt = System.currentTimeMillis();
                com.wjh.wakewise.data.LocalAlarmStore.get(requireContext()).wardrobeDao()
                        .insertFeedback(e);
                com.wjh.wakewise.common.Async.main(() -> {
                    if (getContext() != null) {
                        android.widget.Toast.makeText(getContext(),
                                com.wjh.wakewise.R.string.outfit_worn_recorded,
                                android.widget.Toast.LENGTH_SHORT).show();
                    }
                });
            } catch (Exception ignored) {
                // 反馈是增强链路：失败不提示
            }
        });
    }

    @Override
    public void onResume() {
        super.onResume();
        // 每次 onResume 都渲染（缓存秒显），但天气网络请求每个进程只发一次
        refresh(!weatherFetchedThisSession);
    }

    private void refresh(boolean fetchWeather) {
        binding.txtOffline.setVisibility(View.GONE);
        renderForceStopWarning();
        // 第一段：秒显缓存（本地 Room 读取为主——高德实况链路例外：缓存过期时打一次网络，
        // 30min TTL，BYOK key 未配置时零网络）——消除每次进首页的 --:-- 闪烁
        Async.run(() -> {
            // 第零段：上次渲染结果直接上屏（MorningBriefStore 一条主键读 + Gson，
            // 无 Wiring 依赖——Wiring 冷初始化 700ms 是旧方案 --:-- 的元凶）
            MorningContextDto last = null;
            try {
                last = MorningBriefStore.read(requireContext());
            } catch (Exception ignored) {
            }
            MorningContextDto displayed = last;
            if (displayed != null) {
                Async.main(() -> {
                    if (binding != null) {
                        render(displayed);
                    }
                });
            }
            android.util.Log.d("HomeRefresh", "phase0 done, hasData=" + (last != null));
            MorningContextDto cached = null;
            try {
                cached = LocalMorningBrief.build(requireContext(), false);
            } catch (Exception ignored) {
                // 缓存读失败就等下面的网络刷新
            }
            android.util.Log.d("HomeRefresh", "phase1 done, hasData=" + (cached != null));
            MorningContextDto first = cached;
            if (first != null) {
                Async.main(() -> render(first));
            }
            // 第二段：每个进程第一次进首页拉一次最新天气（预报更新粒度远大于
            // 进程生命周期内的页面往返），之后 onResume 只走缓存，秒显零网络。
            // 天气快照的 2h TTL 缓存兜底跨次启动的时效性。
            android.util.Log.d("HomeRefresh", "phase2 start, fetch=" + fetchWeather);
            MorningContextDto fresh = null;
            try {
                fresh = LocalMorningBrief.build(requireContext(), fetchWeather);
                if (fetchWeather) {
                    weatherFetchedThisSession = true;
                    MorningBriefStore.write(requireContext(), fresh);
                    // 天气快照可能已更新，顺带刷新桌面小组件（无组件时为空操作）
                    com.wjh.wakewise.widget.OutfitWidgetProvider.requestUpdate(requireContext(), false);
                }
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
            binding.labelPlan.setVisibility(View.GONE);
            binding.cardPlan.setVisibility(View.GONE);
        } else {
            binding.labelPlan.setVisibility(View.VISIBLE);
            // 日期前缀跟计划走：明天才是"明早"，跨周末/隔几天要写实际星期（如"周一早上"），
            // 否则周五评估出下周一的计划时文案误导
            binding.txtWakeLabel.setText(wakeLabel(plan.wakeAt));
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
                binding.txtExplanation.setVisibility(View.VISIBLE);
                binding.txtExplanation.setText(plan.explanation == null ? "" : plan.explanation);
                binding.txtDelta.setText(plan.deltaMinutes == null ? ""
                        : (plan.deltaMinutes < 0
                        ? getString(R.string.home_delta_early, -plan.deltaMinutes)
                        : getString(R.string.home_delta_late, plan.deltaMinutes)));
                // 用户视角的原因列表（替代引擎数学项）：图标 + 加粗标题 + 量化依据
                if (context.reasons != null && !context.reasons.isEmpty()) {
                    StringBuilder sb = new StringBuilder();
                    for (com.wjh.wakewise.core.decision.ReasonExplainer.Reason r : context.reasons) {
                        if (sb.length() > 0) {
                            sb.append('\n');
                        }
                        sb.append(r.icon()).append(' ')
                                .append("**").append(r.title()).append("**");
                        if (r.detail() != null && !r.detail().isBlank()) {
                            sb.append(" — ").append(r.detail());
                        }
                    }
                    // 用 SpannableString 让标题加粗（Markdown 在 TextView 不生效）
                    binding.txtReasons.setText(boldTitles(sb.toString()));
                    binding.txtReasons.setVisibility(View.VISIBLE);
                } else {
                    binding.txtReasons.setVisibility(View.GONE);
                }

                binding.rowPlanActions.setVisibility(View.VISIBLE);
                binding.btnConfirm.setVisibility(awaiting ? View.VISIBLE : View.GONE);
                binding.btnRevert.setVisibility(!awaiting && adjustable ? View.VISIBLE : View.GONE);
            } else if (plan.planId != null) {
                // 有计划但没有待确认/可调整项：卡片保持展示，给一句平静的结论
                binding.cardPlan.setVisibility(View.VISIBLE);
                binding.txtDelta.setText(R.string.home_plan_calm);
                binding.txtReasons.setVisibility(View.GONE);
                binding.txtExplanation.setVisibility(View.GONE);
                binding.rowPlanActions.setVisibility(View.GONE);
            } else {
                binding.labelPlan.setVisibility(View.GONE);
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
            // 「为什么这样穿」理由行：有才显示（模板或 LLM 润色，空则隐藏）
            if (context.outfitReasons != null && !context.outfitReasons.isBlank()) {
                binding.txtOutfitReasons.setVisibility(View.VISIBLE);
                binding.txtOutfitReasons.setText("为什么这样穿：" + context.outfitReasons);
            } else {
                binding.txtOutfitReasons.setVisibility(View.GONE);
            }
            currentOutfitSignature = outfit.title() + "|" + outfit.summary();
            currentOutfitTitle = outfit.title();
            if (context.outfitFormula != null && !context.outfitFormula.isBlank()) {
                binding.txtOutfitFormula.setVisibility(View.VISIBLE);
                binding.txtOutfitFormula.setText("你的常穿公式：" + context.outfitFormula);
            } else {
                binding.txtOutfitFormula.setVisibility(View.GONE);
            }
        } else {
            binding.cardOutfit.setVisibility(View.GONE);
        }

        if (context.weather != null || context.traffic != null) {
            binding.cardWeather.setVisibility(View.VISIBLE);
            // 标题是目标日（下一个计划的唤醒日，可能是跨假期的下个工作日）05-10 点平均，
            // 与下方「现在」实况区分开，避免把两个时刻/两个日期混着读
            binding.txtWeather.setText(context.weather == null ? ""
                    : getString(R.string.home_weather_title,
                            weatherDayLabel(context.weatherDate), context.weather.summary));
            String suggestion = context.weather == null
                    || context.weather.suggestions == null
                    || context.weather.suggestions.isEmpty()
                    ? "" : " · " + String.join("、", context.weather.suggestions);
            binding.txtSuggestion.setText(suggestion);
        } else {
            binding.cardWeather.setVisibility(View.GONE);
        }
        // 天气明细：实况一行在前（高德"现在"天气，纯展示增强），预报明细在后，换行分隔
        com.wjh.wakewise.core.weather.WeatherRisk risk = context.weatherRisk;
        String liveSummary = context.liveWeather == null ? null : context.liveWeather.summary;
        if (liveSummary != null || (risk != null && risk.available())) {
            StringBuilder detail = new StringBuilder();
            if (liveSummary != null) {
                detail.append(liveSummary);
            }
            if (risk != null && risk.available()) {
                if (detail.length() > 0) {
                    detail.append('\n');
                }
                // 预报明细（目标日 05-10 点）：平均气温 · 体感 · 风力 · 紫外线 · 湿度
                detail.append(String.format(java.util.Locale.US, "%s 05-10 点：平均 %s · 体感 %.0f°C",
                        weatherDayLabel(context.weatherDate), fmtTemp(risk.temperatureC()),
                        risk.apparentTemperatureC()));
                if (risk.windLevel() >= 2) {
                    detail.append(String.format(java.util.Locale.US, " · 风力 %d 级", risk.windLevel()));
                }
                if (risk.uvIndex() > 0) {
                    String[] uvLabels = {"低", "中", "高", "很高"};
                    detail.append(" · 紫外线").append(uvLabels[Math.min(3, risk.uvLevel())]);
                    detail.append(String.format(java.util.Locale.US, "（%.1f）", risk.uvIndex()));
                }
                if (risk.humidity() > 0) {
                    detail.append(String.format(java.util.Locale.US, " · 湿度 %.0f%%", risk.humidity()));
                }
            }
            binding.txtWeatherDetail.setText(detail.toString());
            binding.txtWeatherDetail.setVisibility(View.VISIBLE);
        } else {
            binding.txtWeatherDetail.setVisibility(View.GONE);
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
                refresh(true);  // 用户主动操作后允许再拉一次（确认/恢复改变了计划）
            });
        });
    }

    /** 把 "**标题**" 转成加粗 Spannable（TextView 不解析 Markdown）。 */
    private static CharSequence boldTitles(String text) {
        android.text.SpannableString spannable = new android.text.SpannableString(text);
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\*\\*(.+?)\\*\\*")
                .matcher(spannable);
        while (m.find()) {
            spannable.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD),
                    m.start(), m.end(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        // 去掉标记符号（从后往前删，避免位移）
        String plain = spannable.toString();
        java.util.List<int[]> ranges = new java.util.ArrayList<>();
        java.util.regex.Matcher m2 = java.util.regex.Pattern.compile("\\*\\*").matcher(plain);
        while (m2.find()) {
            ranges.add(new int[]{m2.start(), m2.end()});
        }
        android.text.SpannableStringBuilder builder = new android.text.SpannableStringBuilder(spannable);
        for (int i = ranges.size() - 1; i >= 0; i--) {
            builder.delete(ranges.get(i)[0], ranges.get(i)[1]);
        }
        return builder;
    }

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

    /** 零下零点几度格式化成 "-0.3°C" 而不是 "-0°C"（%.0f 会把 -0.3 显示成 -0）。 */
    private static String fmtTemp(double c) {
        if (c < 0 && c > -0.5) {
            return String.format(java.util.Locale.US, "%.1f°C", c);
        }
        return String.format(java.util.Locale.US, "%.0f°C", c);
    }

    /**
     * 天气/穿搭目标日的短前缀：明天（含今天）"明早"，一周内"周X"，更远"M月d日"。
     * 跨假期/周末时目标日是下个工作日（如 1月4日周一），不能一律写"明早"。
     */
    private String weatherDayLabel(String isoDate) {
        String tomorrow = getString(R.string.home_wake_label_tomorrow);
        if (isoDate == null || isoDate.isEmpty()) {
            return tomorrow;
        }
        try {
            java.time.LocalDate date = java.time.LocalDate.parse(isoDate);
            long days = java.time.temporal.ChronoUnit.DAYS.between(
                    java.time.LocalDate.now(), date);
            if (days <= 1) {
                return tomorrow;
            }
            if (days <= 7) {
                String[] week = getResources().getStringArray(R.array.week_days);
                return "周" + week[date.getDayOfWeek().getValue() - 1];
            }
            return date.getMonthValue() + "月" + date.getDayOfMonth() + "日";
        } catch (Exception e) {
            return tomorrow;
        }
    }

    /** 唤醒时刻的日期前缀：明天（含今天）"明早"，后天及以上"周X早上"。 */
    private String wakeLabel(String wakeAtIso) {
        String tomorrow = getString(R.string.home_wake_label_tomorrow);
        if (wakeAtIso == null || wakeAtIso.isEmpty()) {
            return tomorrow;
        }
        try {
            java.time.LocalDate wakeDate = java.time.LocalDate.ofInstant(
                    Instant.parse(wakeAtIso), ZoneId.systemDefault());
            long days = java.time.temporal.ChronoUnit.DAYS.between(
                    java.time.LocalDate.now(), wakeDate);
            if (days <= 1) {
                return tomorrow;
            }
            String[] week = getResources().getStringArray(R.array.week_days);
            return getString(R.string.home_wake_label_weekday,
                    week[wakeDate.getDayOfWeek().getValue() - 1]);
        } catch (Exception e) {
            return tomorrow;
        }
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }
}
