package com.disasterinfo.eodiisseo.ai.chat;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.assertThat;

class SituationExplanationTest {
    private static final String FOLLOW_UP = "지금 가장 급한 위험이나 달라진 상황이 있나요?";
    private static final String QUALIFICATION = "흔들리는 동안과 멈춘 뒤에 적용되는 요령이 달라요.";
    private static final String VALID = """
            {"explanation":"말씀하신 지진 상황에 맞춰 안내드릴게요.",
             "transition":"먼저 아래 내용을 확인해 보세요.",
             "qualification":"흔들리는 동안과 멈춘 뒤에 적용되는 요령이 달라요.",
             "ruleIds":["R1"],"factIds":["F1"],"sources":["S1"],
             "followUp":"지금 가장 급한 위험이나 달라진 상황이 있나요?"}
            """;
    private final ObjectMapper json = new ObjectMapper();
    private final SituationExplanation.Context plan = new SituationExplanation.Context(
            Map.of("R1", "검증된 안전수칙"), Map.of("F1", "공식 발표"), Set.of("지진"),
            List.of(FOLLOW_UP), List.of("S1"), List.of(QUALIFICATION));

    @Test void acceptsComposedTextWhileKeepingReviewedContentVerbatim() {
        var composed = plan.validate(json.readTree(VALID), "검증된 안전수칙");
        assertThat(composed).hasValueSatisfying(text ->
                assertThat(text).contains("지진 상황", QUALIFICATION, "\n검증된 안전수칙\n", FOLLOW_UP));
    }

    @Test void rejectsFabricatedTopicsInstructionsSourcesFactsAndQuestions() {
        for (String modified : List.of(VALID.replace("지진", "산불"),
                VALID.replace("먼저 아래 내용을 확인해 보세요.", "엘리베이터를 타세요."),
                VALID.replace("R1", "R2"), VALID.replace("F1", "F9"), VALID.replace("S1", "S9"),
                VALID.replace(QUALIFICATION, "규모 9.0이며 구조대가 출동했습니다."),
                VALID.replace(FOLLOW_UP, "엘리베이터를 타시겠어요?"))) {
            assertThat(plan.validate(json.readTree(modified), "검증된 안전수칙")).isEmpty();
        }
    }

    @Test void summaryMustBeAnExactPermutationIncludingMultilineOfficialFacts() {
        var facts = List.of("발표 시각: 1200", "통보문 내용: 첫째 줄\n둘째 줄");
        assertThat(SituationalGuidance.matchesFactInventory("통보문 내용: 첫째 줄\n둘째 줄\n발표 시각: 1200", facts)).isTrue();
        assertThat(SituationalGuidance.matchesFactInventory("통보문 내용: 첫째 줄\n발표 시각: 1200", facts)).isFalse();
        assertThat(SituationalGuidance.matchesFactInventory("통보문 내용: 첫째 줄\n둘째 줄\n발표 시각: 1201", facts)).isFalse();
    }
}
