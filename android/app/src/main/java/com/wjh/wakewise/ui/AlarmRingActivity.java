package com.wjh.wakewise.ui;

import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import androidx.appcompat.app.AppCompatActivity;

import com.wjh.wakewise.R;
import com.wjh.wakewise.alarm.AlarmReceiver;
import com.wjh.wakewise.alarm.RingtoneService;
import com.wjh.wakewise.common.Async;
import com.wjh.wakewise.data.MorningBriefStore;
import com.wjh.wakewise.databinding.ActivityAlarmRingBinding;
import com.wjh.wakewise.data.LocalDtos.MorningContextDto;
import com.wjh.wakewise.data.LocalDtos.WakePlanDto;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;


/** 晨间弱认知场景：大目标、少选项、高对比；简报只读不可点，三级兜底（网络 / 缓存 / 中性文案）。 */
public class AlarmRingActivity extends AppCompatActivity {

    private static final DateTimeFormatter CLOCK =
            DateTimeFormatter.ofPattern("HH:mm").withLocale(Locale.getDefault());
    private static final DateTimeFormatter HHMM =
            DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault());

    private ActivityAlarmRingBinding binding;
    private final Handler clockHandler = new Handler(Looper.getMainLooper());
    private final Runnable clockTick = new Runnable() {
        @Override
        public void run() {
            if (isDestroyed() || binding == null) {
                return;
            }
            binding.txtClock.setText(CLOCK.format(LocalTime.now()));
            // 对齐下一个分钟边界（+16ms 余量），唤醒时刻的时钟必须可信
            clockHandler.postDelayed(this, 60_000 - System.currentTimeMillis() % 60_000 + 16);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        }
        binding = ActivityAlarmRingBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        String label = getIntent().getStringExtra(AlarmReceiver.EXTRA_LABEL);
        long targetAt = getIntent().getLongExtra(AlarmReceiver.EXTRA_TARGET_AT, 0);
        binding.txtLabel.setText(label == null || label.isEmpty()
                ? getString(R.string.ring_default_title) : label);
        if (targetAt > 0) {
            binding.txtGoal.setText(getString(R.string.ring_goal,
                    CLOCK.format(Instant.ofEpochMilli(targetAt).atZone(ZoneId.systemDefault()))));
        }

        clockTick.run();
        binding.txtBrief.setText(R.string.ring_brief_loading);
        loadBrief();
        binding.btnSnooze.setOnClickListener(v -> sendToService(RingtoneService.ACTION_SNOOZE));
        // 点"关闭"不直接停：先出唤醒确认题，算对才算真醒了（参考 QRAlarm 轻量版）
        binding.btnDismiss.setOnClickListener(v -> showChallenge());
        binding.btnChallengeSubmit.setOnClickListener(v -> tryChallenge());
    }

    // ------------------------------------------------------------------ 唤醒确认挑战

    /** 当前算术题答案（null=未出题；a+b 或 a−b，两位数以内，睡眼可算）。 */
    private Integer challengeAnswer;

    private void showChallenge() {
        java.util.Random random = new java.util.Random();
        int a = 10 + random.nextInt(60);
        int b = 1 + random.nextInt(20);
        boolean add = random.nextBoolean();
        challengeAnswer = add ? a + b : a - b;
        binding.txtChallengeTitle.setText(getString(
                add ? R.string.ring_challenge_title : R.string.ring_challenge_title)
                + "\n" + a + (add ? " + " : " − ") + b + " = ?");
        binding.challengePanel.setVisibility(android.view.View.VISIBLE);
        binding.challengeInput.requestFocus();
    }

    /** 答对 → 上报 ALARM_ACKED（真醒了）再停铃；答错只提示，闹钟继续响。 */
    private void tryChallenge() {
        if (challengeAnswer == null) {
            return;
        }
        String text = binding.challengeInput.getText() == null
                ? "" : binding.challengeInput.getText().toString().trim();
        int answer;
        try {
            answer = Integer.parseInt(text);
        } catch (NumberFormatException e) {
            answer = Integer.MIN_VALUE;
        }
        if (answer != challengeAnswer) {
            binding.challengeInputLayout.setError(getString(R.string.ring_challenge_wrong));
            return;
        }
        sendToService(RingtoneService.ACTION_ACK);
    }

    @Override
    protected void onDestroy() {
        clockHandler.removeCallbacks(clockTick);
        super.onDestroy();
    }

    /** 简报：本地聚合成功先落缓存再渲染；失败读缓存；无缓存显示中性文案（闹钟不受影响）。 */
    private void loadBrief() {
        Async.run(() -> {
            MorningContextDto brief = null;
            try {
                brief = com.wjh.wakewise.domain.LocalMorningBrief.build(this);
                MorningBriefStore.write(this, brief);
            } catch (Exception ignored) {
                // 走缓存兜底
            }
            if (brief == null) {
                brief = MorningBriefStore.read(this);
            }
            MorningContextDto rendered = brief;
            Async.main(() -> {
                if (isDestroyed() || isFinishing() || binding == null) {
                    return;
                }
                if (rendered != null) {
                    renderBrief(rendered);
                } else {
                    binding.txtBrief.setText(R.string.ring_brief_offline);
                }
            });
        });
    }

    /** 简报最多三行：决策原因 + 天气 + 出门时间/首事件。 */
    private void renderBrief(MorningContextDto brief) {
        StringBuilder text = new StringBuilder();
        WakePlanDto plan = brief.wakePlan;
        if (plan != null) {
            String reason;
            if (plan.deltaMinutes == null || plan.deltaMinutes == 0) {
                reason = getString(R.string.ring_brief_keep);
            } else if (plan.deltaMinutes < 0) {
                reason = getString(R.string.ring_brief_early, -plan.deltaMinutes);
            } else {
                reason = getString(R.string.ring_brief_late, plan.deltaMinutes);
            }
            // 优先用用户视角的真实原因（"🌧 有较强降水"），比 LLM 解释更短更准；
            // 无原因时才回落 LLM 解释（增强链路，缺失不影响闹钟）
            String why = "";
            if (brief.reasons != null && !brief.reasons.isEmpty()) {
                com.wjh.wakewise.core.decision.ReasonExplainer.Reason top = brief.reasons.get(0);
                why = top.icon() + " " + top.title();
            } else if (plan.explanation != null) {
                why = trimTo(plan.explanation, 20);
            }
            text.append(why.isEmpty() ? reason : reason + " · " + why);
        }
        // 天气行：高德实况（"现在 X°C · …"）非空优先，缺失回落预报摘要（实况是纯展示增强）
        String liveSummary = brief.liveWeather == null ? null : brief.liveWeather.summary;
        if (liveSummary != null) {
            if (text.length() > 0) {
                text.append('\n');
            }
            text.append(liveSummary);
        } else if (brief.weather != null && brief.weather.summary != null) {
            if (text.length() > 0) {
                text.append('\n');
            }
            text.append(brief.weather.summary);
            if (brief.weather.alert != null && !brief.weather.alert.isEmpty()) {
                text.append(getString(R.string.ring_brief_alert_suffix));
            }
        }
        String lastLine = null;
        if (plan != null && plan.leaveBy != null) {
            lastLine = getString(R.string.ring_brief_leave_by, hhmm(plan.leaveBy));
        } else if (brief.firstEvent != null && brief.firstEvent.title != null) {
            lastLine = brief.firstEvent.title;
        }
        if (lastLine != null) {
            if (text.length() > 0) {
                text.append('\n');
            }
            text.append(lastLine);
        }
        binding.txtBrief.setText(text.length() == 0
                ? getString(R.string.ring_brief_keep) : text.toString());
    }

    private static String trimTo(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max) + "…";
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

    private void sendToService(String action) {
        Intent intent = new Intent(this, RingtoneService.class);
        intent.setAction(action);
        intent.putExtras(getIntent());
        startService(intent);
        finish();
    }
}
