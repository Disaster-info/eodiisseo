package com.disasterinfo.eodiisseo.ai.chat;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ChatSituationTest {
    @Test void appliesFloodRulesAndPrioritizesRescueWhenTrapped() {
        var basement = ChatSituation.analyze("집중호우 중 지하주차장에 물이 들어와요", null);
        assertThat(basement.urgent()).isTrue();
        assertThat(SituationalGuidance.basic(basement).answer()).contains("사람부터", "돌아가지");
        var trapped = ChatSituation.analyze("침수로 갇혔어요. 못 나가요", basement);
        assertThat(SituationalGuidance.basic(trapped).answer()).contains("119").doesNotContain("사람부터");
    }

    @Test void handlesCompoundHazardsAndCorrectionsConservatively() {
        var both = ChatSituation.analyze("산불과 지진이 났어요. 실내에서 다쳤어요", null);
        assertThat(SituationalGuidance.basic(both).answer()).contains("119").doesNotContain("탁자", "지정 대피장소");
        var corrected = ChatSituation.analyze("산불이 아니에요. 밖으로 나왔어요. 다치지 않았어요", both);
        assertThat(corrected.hazards()).containsExactly(ChatSituation.Hazard.EARTHQUAKE);
        assertThat(corrected.places()).containsExactly(ChatSituation.Place.OUTDOORS);
        assertThat(corrected.injured()).isEqualTo(ChatSituation.Fact.NO);
    }

    @Test void recognizesShelterAndUnrelatedQuestions() {
        assertThat(ChatSituation.analyze("지금 근처에 대피소 가는 경로가 있나요", null).recognized()).isTrue();
        assertThat(ChatSituation.analyze("오늘 저녁 메뉴 추천해줘", null).recognized()).isFalse();
        assertThat(ChatSituation.analyze("지진 때 고립되면 어떻게 하나요", null).trapped())
                .isEqualTo(ChatSituation.Fact.UNKNOWN);
    }
}
