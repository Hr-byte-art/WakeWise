package com.wjh.wakewise.core.ai;

import com.wjh.wakewise.core.weather.OutfitAdvisor;
import com.wjh.wakewise.core.weather.OutfitAdvisor.Result;
import com.wjh.wakewise.core.weather.WeatherRisk;

import org.junit.Test;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 穿搭理由生成：端点未配置/失败/抛错一律回落模板，LLM 输出必净必截断，
 * prompt 事实锁定（数字只能来自输入清单）。
 */
public class OutfitReasonGeneratorTest {

    private static final LlmEndpoint ENDPOINT =
            LlmEndpoint.of("https://llm.example/v1", "sk-test", "test-model");

    /** 手写小替身（接口即测试缝，不引 Mockito）：记录最后一次 prompt。 */
    private static class FakeClient implements LlmChatClient {
        private final Optional<String> reply;
        String lastSystem;
        String lastUser;

        FakeClient(Optional<String> reply) {
            this.reply = reply;
        }

        @Override
        public Optional<String> chat(String systemPrompt, String userPrompt, LlmEndpoint endpoint) {
            this.lastSystem = systemPrompt;
            this.lastUser = userPrompt;
            return reply;
        }
    }

    private WeatherRisk weather() {
        return new WeatherRisk(true, WeatherRisk.LEVEL_NONE, 0, 0, 5, 0, null, 0.95, 3, 30, 42);
    }

    private Result outfit() {
        return OutfitAdvisor.advise(weather());
    }

    private OutfitReasonGenerator generator(LlmChatClient client) {
        return new OutfitReasonGenerator(client);
    }

    @Test
    public void fallsBackToTemplateWithoutEndpoint() {
        String text = generator(new FakeClient(Optional.of("不该被用")))
                .generate(weather(), outfit(), null, null, null);
        assertThat(text).contains("3℃");
    }

    @Test
    public void usesLlmTextWhenEndpointComplete() {
        String text = generator(new FakeClient(
                        Optional.of("**明早很冷又刮风**，穿厚外套再加毛衣更稳。")))
                .generate(weather(), outfit(), null, null, ENDPOINT);
        assertThat(text).doesNotContain("*").startsWith("明早");
    }

    @Test
    public void clientFailureFallsBackAndNeverThrows() {
        LlmChatClient boom = (s, u, e) -> {
            throw new RuntimeException("boom");
        };
        assertThat(generator(boom).generate(weather(), outfit(), null, null, ENDPOINT))
                .contains("3℃");
        assertThat(generator(new FakeClient(Optional.empty()))
                .generate(weather(), outfit(), null, null, ENDPOINT)).contains("3℃");
    }

    @Test
    public void promptLocksFactsAndLimits() {
        FakeClient fake = new FakeClient(Optional.of("润色后。"));
        generator(fake).generate(weather(), outfit(), 6.0, "藏青", ENDPOINT);
        assertThat(fake.lastSystem).contains("禁止编造");
        assertThat(fake.lastUser).contains("42"); // 阵风数字已注入，LLM 只能引用清单内的数字
    }

    @Test
    public void unavailableWeatherReturnsEmpty() {
        assertThat(generator(new FakeClient(Optional.of("x")))
                .generate(WeatherRisk.unavailable(), Result.unavailable(), null, null, ENDPOINT))
                .isEmpty();
    }

    @Test
    public void longLlmOutputIsTruncated() {
        String longText = "字".repeat(500);
        String text = generator(new FakeClient(Optional.of(longText)))
                .generate(weather(), outfit(), null, null, ENDPOINT);
        assertThat(text).hasSizeLessThanOrEqualTo(120);
    }
}
