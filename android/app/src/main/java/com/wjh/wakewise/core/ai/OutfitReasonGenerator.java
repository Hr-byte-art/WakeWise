package com.wjh.wakewise.core.ai;

import com.wjh.wakewise.core.weather.ColorHarmony;
import com.wjh.wakewise.core.weather.OutfitAdvisor;
import com.wjh.wakewise.core.weather.OutfitReasoner;
import com.wjh.wakewise.core.weather.WeatherRisk;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * 穿搭理由生成（增强链路）：规则模板打底，LLM 只做文案润色。
 *
 * 与唤醒解释同一红线：LLM 只能引用输入事实清单中已存在的数字与措辞，
 * 禁止编造/推算温度、风速、降水与颜色结论。端点未配置、调用失败、输出空白
 * 或抛异常，一律回落确定性模板——"AI 可以失败，闹钟不能"（此处仅文案降级）。
 */
public final class OutfitReasonGenerator {

    static final int HARD_COLUMN_LIMIT = 1000;

    private final LlmChatClient client;
    private final int maxChars;

    public OutfitReasonGenerator(LlmChatClient client) {
        this(client, 120);
    }

    public OutfitReasonGenerator(LlmChatClient client, int maxChars) {
        this.client = client;
        this.maxChars = Math.min(Math.max(maxChars, 50), HARD_COLUMN_LIMIT);
    }

    public String generate(WeatherRisk weather, OutfitAdvisor.Result outfit,
                           Double previousDayApparentC, String mainColor, LlmEndpoint endpoint) {
        List<String> templates = OutfitReasoner.templateReasons(
                weather, outfit, previousDayApparentC, mainColor);
        if (templates.isEmpty()) {
            return "";
        }
        String fallback = OutfitReasoner.joinTemplates(templates);
        if (endpoint == null || !endpoint.complete()) {
            return fallback;
        }
        try {
            Optional<String> generated = client.chat(
                            systemPrompt(maxChars),
                            facts(weather, outfit, previousDayApparentC, mainColor, templates),
                            endpoint)
                    .map(this::sanitize)
                    .filter(s -> !s.isBlank());
            return generated.orElse(fallback);
        } catch (Exception e) {
            return fallback;
        }
    }

    /** 系统提示词：角色、铁律与语气基准（同唤醒解释口径）。 */
    static String systemPrompt(int maxChars) {
        return "你是 AI 晨间助手\"知晨\"的文案生成器。唯一任务：把给定的穿搭理由要点"
                + "改写成一小段自然、温和、简短的中文解释（说明为什么这样穿）。"
                + "铁律：1）只能使用输入事实中给出的时间、数字与措辞，禁止编造、推算或更改任何温度、风速、降水数字与颜色结论；"
                + "2）你不参与任何计算，判断已由确定性规则完成；"
                + "3）输出一段话，不超过 " + maxChars + " 字，不使用 Markdown、列表或换行；"
                + "4）语气直接、具体、安抚但不夸张。";
    }

    /** 用户提示词：结构化事实清单（LLM 只能引用清单），外加模板要点供改写。 */
    static String facts(WeatherRisk weather, OutfitAdvisor.Result outfit,
                        Double previousDayApparentC, String mainColor, List<String> templates) {
        double feels = weather.apparentTemperatureC() > -100
                ? weather.apparentTemperatureC() : weather.temperatureC();
        StringBuilder sb = new StringBuilder("【穿搭理由事实】\n");
        sb.append("档位标题: ").append(outfit.title()).append('\n');
        sb.append("成套摘要: ").append(outfit.summary()).append('\n');
        sb.append(String.format(Locale.US, "体感温度: %.0f℃（气温 %.0f℃）\n",
                feels, weather.temperatureC()));
        sb.append(String.format(Locale.US, "风力: %d 级（风速 %.0f km/h，阵风 %.0f km/h）\n",
                weather.windLevel(), weather.windSpeedKmh(), weather.windGustKmh()));
        sb.append(String.format(Locale.US, "降水: 概率 %.0f%%，雨量 %.1fmm\n",
                weather.precipProbability() * 100, weather.precipMm()));
        if (previousDayApparentC != null) {
            sb.append(String.format(Locale.US, "昨日晨间体感: %.0f℃\n", previousDayApparentC));
        }
        if (mainColor != null && ColorHarmony.known(mainColor)) {
            sb.append("常穿主色: ").append(mainColor.trim())
                    .append("，可配: ").append(String.join("、", ColorHarmony.suggest(mainColor)))
                    .append('\n');
        }
        sb.append("模板要点（按此改写，不得新增数字）:\n");
        for (int i = 0; i < templates.size(); i++) {
            sb.append(i + 1).append(". ").append(templates.get(i)).append('\n');
        }
        return sb.toString().trim();
    }

    /** 净化：折叠空白、去常见 Markdown 记号，硬截断到上限以内。 */
    private String sanitize(String raw) {
        String s = raw.replaceAll("\\s+", " ")
                .replace("**", "")
                .replace("`", "")
                .replace("#", "")
                .trim();
        return s.length() > maxChars ? s.substring(0, maxChars) : s;
    }
}
