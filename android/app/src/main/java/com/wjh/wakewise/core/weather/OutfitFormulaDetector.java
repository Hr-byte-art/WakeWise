package com.wjh.wakewise.core.weather;

import java.util.List;
import java.util.Optional;

/**
 * 穿搭公式检测（纯函数）：同一套（签名 title|summary）被记录 ≥3 次即成"个人公式"。
 *
 * 参考 fashion-skill 的 formulas 思路：不学理论、学用户自己的历史——
 * 反馈数据由「今天穿这套」按钮写入，检测只做计数，失败/不足都不打扰。
 */
public final class OutfitFormulaDetector {

    /** 一条穿搭反馈（核心值对象）：signature 为 title|summary，title 为档位标题。 */
    public record Feedback(String date, String signature, String title) {
    }

    /** 命中的个人公式：标题 + 已穿次数。 */
    public record Formula(String title, int count) {
    }

    private OutfitFormulaDetector() {
    }

    /** 签名出现次数（空白签名恒 0）。 */
    public static int wearCount(String signature, List<Feedback> feedbacks) {
        if (signature == null || signature.isBlank() || feedbacks == null) {
            return 0;
        }
        int count = 0;
        for (Feedback fb : feedbacks) {
            if (fb != null && signature.equals(fb.signature())) {
                count++;
            }
        }
        return count;
    }

    /** 当前签名 ≥3 次时返回公式（标题取首条命中的标题）。 */
    public static Optional<Formula> formulaFor(String signature, List<Feedback> feedbacks) {
        int count = wearCount(signature, feedbacks);
        if (count < 3) {
            return Optional.empty();
        }
        for (Feedback fb : feedbacks) {
            if (fb != null && signature.equals(fb.signature())) {
                return Optional.of(new Formula(fb.title(), count));
            }
        }
        return Optional.empty();
    }
}
