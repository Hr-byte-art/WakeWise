package com.wjh.wakewise.core.ai;

import com.wjh.wakewise.core.decision.WakePlan;
import com.wjh.wakewise.core.model.Alarm;
import com.wjh.wakewise.core.weather.WeatherRisk;

import java.time.ZoneId;

/**
 * 解释生成端口（自 backend/ai 移植）。单机版当前实现：TemplateExplanationGenerator
 * （确定性模板）；后续 B 类阶段接 OkHttp 版 LLM 客户端——
 * LLM 只允许引用 WakePlan 中已存在的事实，不允许编造。
 */
public interface ExplanationGenerator {

    /**
     * llmEndpoint 为解析后的生效端点（用户级 BYOK，存本地 Keystore）；
     * null/不完整表示 LLM 未启用，LLM 实现回落确定性模板（模板实现忽略该参数）。
     */
    String generate(WakePlan plan, Alarm alarm, ZoneId zone, WeatherRisk weather, LlmEndpoint llmEndpoint);
}
