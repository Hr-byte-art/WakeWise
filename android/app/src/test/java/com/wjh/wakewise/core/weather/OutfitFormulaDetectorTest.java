package com.wjh.wakewise.core.weather;

import org.junit.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 穿搭公式检测：同一套穿 ≥3 次才成公式（参考 fashion-skill formulas 的 3 次门槛）。 */
public class OutfitFormulaDetectorTest {

    private static OutfitFormulaDetector.Feedback fb(String date, String sig, String title) {
        return new OutfitFormulaDetector.Feedback(date, sig, title);
    }

    @Test
    public void thirdWearingFormsFormula() {
        List<OutfitFormulaDetector.Feedback> all = List.of(
                fb("2026-12-01", "寒冷 · 羽绒|羽绒服 + 毛衣 · 加绒裤 · 保暖靴", "寒冷 · 羽绒"),
                fb("2026-12-02", "寒冷 · 羽绒|羽绒服 + 毛衣 · 加绒裤 · 保暖靴", "寒冷 · 羽绒"));
        assertThat(OutfitFormulaDetector.formulaFor("寒冷 · 羽绒|羽绒服 + 毛衣 · 加绒裤 · 保暖靴", all))
                .isEmpty();
        all = List.of(fb("2026-12-01", "A|B", "标题A"), fb("2026-12-02", "A|B", "标题A"),
                fb("2026-12-03", "A|B", "标题A"), fb("2026-12-03", "X|Y", "标题X"));
        assertThat(OutfitFormulaDetector.formulaFor("A|B", all))
                .get().extracting(OutfitFormulaDetector.Formula::title).isEqualTo("标题A");
        assertThat(OutfitFormulaDetector.formulaFor("A|B", all))
                .get().extracting(OutfitFormulaDetector.Formula::count).isEqualTo(3);
    }

    @Test
    public void blankSignatureNeverForms() {
        assertThat(OutfitFormulaDetector.formulaFor("", List.of(fb("2026-12-01", "", "t")))).isEmpty();
        assertThat(OutfitFormulaDetector.formulaFor(null, List.of())).isEmpty();
        assertThat(OutfitFormulaDetector.wearCount("A|B", List.of(fb("2026-12-01", "A|B", "t")))).isEqualTo(1);
    }
}
