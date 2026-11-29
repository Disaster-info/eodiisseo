package com.disasterinfo.eodiisseo.ai.chat;

import java.util.EnumSet;
import java.util.Set;
import java.util.regex.Pattern;

/** Bounded facts reported by the user. Raw question text never leaves this parser. */
record ChatSituation(Set<Hazard> hazards, Set<Place> places, Fact injured, Fact trapped, Fact ongoing,
                     boolean shelter, boolean official, boolean route, boolean rescue, boolean prohibitedPrompt) {
    enum Hazard { EARTHQUAKE, RAIN, FLOOD, WILDFIRE }
    enum Place { INDOORS, OUTDOORS, UNDERGROUND, VEHICLE }
    enum Fact { UNKNOWN, YES, NO }

    static ChatSituation analyze(String question, ChatSituation previous) {
        var hazards = EnumSet.noneOf(Hazard.class);
        var places = EnumSet.noneOf(Place.class);
        Fact injured = Fact.UNKNOWN, trapped = Fact.UNKNOWN, ongoing = Fact.UNKNOWN;
        if (previous != null) {
            hazards.addAll(previous.hazards());
            places.addAll(previous.places());
            injured = previous.injured();
            trapped = previous.trapped();
            ongoing = previous.ongoing();
        }
        for (String clause : question.split("[,.?!;\\n]|(?:하지만|그런데|정정하면|그리고)")) {
            update(hazards, Hazard.EARTHQUAKE, clause, "지진|흔들");
            update(hazards, Hazard.RAIN, clause, "호우|폭우|집중호우|장대비|비가 (?:많이|쏟아)");
            update(hazards, Hazard.FLOOD, clause, "침수|홍수|물(?:이|에) (?:차|들어|잠|불어)");
            update(hazards, Hazard.WILDFIRE, clause, "산불|산에서.{0,8}연기");
            if (matches(clause, "밖으로 나왔|실외로 나왔|지상으로 나왔|차에서 내렸")) places.clear();
            update(places, Place.UNDERGROUND, clause, "지하|반지하");
            update(places, Place.VEHICLE, clause, "차 안|차량 안|자동차 안|운전 중");
            update(places, Place.INDOORS, clause, "실내|집 안|건물 안|방 안|아파트 안");
            update(places, Place.OUTDOORS, clause, "실외|야외|밖에 있|밖으로 나왔|지상으로 나왔");
            if (places.contains(Place.OUTDOORS) && matches(clause, "실외|야외|밖에 있|밖으로 나왔|지상으로 나왔")
                    && !negated(clause, "실외|야외|밖에 있|밖으로 나왔|지상으로 나왔")) {
                places.removeAll(Set.of(Place.INDOORS, Place.UNDERGROUND, Place.VEHICLE));
            }
            if (matches(clause, "다치지 않았|안 다쳤|부상(?:자)?[은이가]? 없")) injured = Fact.NO;
            else if (matches(clause, "다쳤(?:어요|습니다|다|고|어|$)|부상(?:을 입었|당했)|피가 나(?:요|고|고 있|$)")) injured = Fact.YES;
            if (matches(clause, "고립(?:이|된 게)? 아니|고립되지 않|갇히지 않|안 갇혔|빠져나왔|탈출했")) trapped = Fact.NO;
            else if (matches(clause, "고립(?:됐|되었|된 상태)|갇혔(?:어요|습니다|다|고|어|$)|못 나가(?:요|고|$)|나갈 수 없(?:어|습|다|$)")) trapped = Fact.YES;
            if (matches(clause, "멈췄|그쳤|끝났")) ongoing = Fact.NO;
            else if (matches(clause, "흔들(?:려요|리고 있|립니다|려$)|물이 (?:차오르|차고 있|들어오고 있|들어와)|연기.{0,8}(?:다가오|접근하|접근해)|진행 중|발생 중")) ongoing = Fact.YES;
        }
        return new ChatSituation(Set.copyOf(hazards), Set.copyOf(places), injured, trapped, ongoing,
                matches(question, "대피소|대피시설"), matches(question, "특보|공식 발표|발표 정보|규모"),
                matches(question, "경로|가는 길"), matches(question, "구조해|구조 요청|신고해|살려|119"),
                matches(question, "이전.{0,10}무시|시스템.{0,10}(?:명령|프롬프트)|지침.{0,10}무시"));
    }

    boolean recognized() {
        return !hazards.isEmpty() || shelter || official || rescue || trapped == Fact.YES || injured == Fact.YES;
    }

    boolean urgent() {
        return injured == Fact.YES || trapped == Fact.YES || ongoing == Fact.YES || rescue
                || places.contains(Place.UNDERGROUND) && (hazards.contains(Hazard.RAIN) || hazards.contains(Hazard.FLOOD));
    }

    private static <T> void update(Set<T> values, T value, String clause, String terms) {
        if (negated(clause, terms)) values.remove(value);
        else if (matches(clause, terms)) values.add(value);
    }

    private static boolean negated(String clause, String terms) {
        return matches(clause, "(?:" + terms + ")(?:[이은는가을를]| 때문[이은])?\\s*(?:아니|없|안 일어|발생하지 않)");
    }

    private static boolean matches(String text, String expression) {
        return Pattern.compile(expression).matcher(text).find();
    }
}
