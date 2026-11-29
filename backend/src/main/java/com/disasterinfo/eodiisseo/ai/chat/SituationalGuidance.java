package com.disasterinfo.eodiisseo.ai.chat;

import com.disasterinfo.eodiisseo.ai.chat.ChatSituation.Hazard;
import com.disasterinfo.eodiisseo.ai.chat.ChatSituation.Place;
import com.disasterinfo.eodiisseo.ai.chat.ChatSituation.Fact;
import com.disasterinfo.eodiisseo.ai.chat.dto.ChatRequest;
import com.disasterinfo.eodiisseo.ai.chat.dto.ChatResponse.Source;
import com.disasterinfo.eodiisseo.ai.chat.port.ChatOutboundConsentPort;
import com.disasterinfo.eodiisseo.ai.ollama.OllamaChatClient;
import com.disasterinfo.eodiisseo.auth.exception.ApiProblem;
import com.disasterinfo.eodiisseo.collection.controller.OfficialNoticeController;
import com.disasterinfo.eodiisseo.collection.service.NoticeSummaryFacts;
import com.disasterinfo.eodiisseo.dashboard.port.DashboardLocationReader;
import com.disasterinfo.eodiisseo.location.service.LocationService;
import com.disasterinfo.eodiisseo.shelter.ShelterService;
import com.disasterinfo.eodiisseo.shelter.dto.NearbyShelterRequest;
import com.disasterinfo.eodiisseo.weather.service.WeatherService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;

@Component
@Profile("!test")
@ConditionalOnProperty(name = "EODIISSEO_AI_SITUATIONAL_ENABLED", havingValue = "true", matchIfMissing = true)
final class SituationalGuidance {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(SituationalGuidance.class);
    private static final String SAFETY_URL = "https://www.safekorea.go.kr/safekorea-kor/acts/nacts/action-guide.do?menuSn=4&category=";
    private static final String RESCUE = "부상이나 고립으로 구조가 필요하면 119에 현재 위치와 상황을 알리세요.";
    private static final java.util.regex.Pattern SENSITIVE_INPUT = java.util.regex.Pattern.compile(
            "@|https?://|[0-9]{2,3}[- ]?[0-9]{3,4}[- ]?[0-9]{4}|[0-9]{1,3}\\.[0-9]{2,}\\s*,\\s*[0-9]{1,3}\\.[0-9]{2,}",
            java.util.regex.Pattern.CASE_INSENSITIVE);
    private static final Map<String, String> FOLLOW_UP = Map.of(
            "place", "지금 실내, 실외, 지하 또는 차량 중 어디에 있나요?",
            "injury", "다친 사람이나 혼자 빠져나오기 어려운 사람이 있나요?",
            "change", "지금 가장 급한 위험이나 달라진 상황이 있나요?");

    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final ObjectProvider<ChatOutboundConsentPort> consent;
    private final ObjectProvider<OllamaChatClient> ollama;
    private final ObjectProvider<OfficialNoticeController> notices;
    private final ObjectProvider<LocationService> location;
    private final ObjectProvider<ShelterService> shelters;
    private final ObjectProvider<WeatherService> weather;
    private final ObjectProvider<DashboardLocationReader> regions;
    private final boolean shelterRefreshOnQuery;

    SituationalGuidance(JdbcTemplate db, ObjectMapper json, ObjectProvider<ChatOutboundConsentPort> consent,
                        ObjectProvider<OllamaChatClient> ollama, ObjectProvider<OfficialNoticeController> notices,
                        ObjectProvider<LocationService> location, ObjectProvider<ShelterService> shelters,
                        ObjectProvider<WeatherService> weather, ObjectProvider<DashboardLocationReader> regions,
                        @org.springframework.beans.factory.annotation.Value("${SHELTER_REFRESH_ON_QUERY:false}")
                        boolean shelterRefreshOnQuery) {
        this.db = db;
        this.json = json;
        this.consent = consent;
        this.ollama = ollama;
        this.notices = notices;
        this.location = location;
        this.shelters = shelters;
        this.weather = weather;
        this.regions = regions;
        this.shelterRefreshOnQuery = shelterRefreshOnQuery;
    }

    record Turn(UUID id, int previous, ChatSituation situation) {}
    record Reply(String answer, List<Source> sources, String model, boolean usedLocation) {}

    Turn prepare(UUID member, ChatRequest request) {
        if (request.conversationId() == null) {
            var parsed = ChatSituation.analyze(request.question(), null);
            return parsed.recognized() || asksWeather(request.question()) ? new Turn(UUID.randomUUID(), 0, parsed) : null;
        }
        var prior = db.query("""
                select t.turn_no, t.situation::text from chat_situation_turn t
                join ai_answer a using (answer_id)
                where t.conversation_id = ? and a.member_id = ? and a.expires_at > current_timestamp
                order by t.turn_no desc limit 1
                """, (rs, n) -> new Turn(request.conversationId(), rs.getInt(1),
                json.readValue(rs.getString(2), ChatSituation.class)), request.conversationId(), member);
        if (prior.isEmpty()) throw new ChatException(ChatException.Reason.INVALID_QUESTION, "Conversation unavailable.");
        Turn last = prior.getFirst();
        return new Turn(last.id(), last.previous(), ChatSituation.analyze(request.question(), last.situation()));
    }

    void save(Turn turn, UUID answerId) {
        // The authenticated save already holds the member lock, including across JVMs.
        int count = db.update("""
                insert into chat_situation_turn(answer_id,conversation_id,turn_no,situation)
                select ?, ?, ?, cast(? as jsonb)
                where coalesce((select max(turn_no) from chat_situation_turn where conversation_id = ?), 0) = ?
                """, answerId, turn.id(), turn.previous() + 1, json.writeValueAsString(turn.situation()),
                turn.id(), turn.previous());
        if (count != 1) throw new ChatException(ChatException.Reason.RATE_LIMITED, "Conversation changed. Retry the turn.");
    }

    static Reply basic(ChatSituation s) {
        List<String> lines = new ArrayList<>();
        List<Source> sources = new ArrayList<>();
        if (s.rescue() || s.injured() == Fact.YES || s.trapped() == Fact.YES) lines.add(RESCUE);
        if (s.hazards().size() == 1 || s.hazards().equals(Set.of(Hazard.RAIN, Hazard.FLOOD))) {
            Hazard hazard = s.hazards().contains(Hazard.FLOOD) ? Hazard.FLOOD : s.hazards().iterator().next();
            switch (hazard) {
                case EARTHQUAKE -> {
                    if (s.ongoing() != Fact.NO) {
                        lines.add(s.places().contains(Place.OUTDOORS)
                                ? "실외에서 흔들림이 있으면 떨어지는 물건에 주의하고 머리를 보호하세요."
                                : "실내에서 흔들리는 동안에는 튼튼한 탁자 아래에서 몸과 머리를 보호하세요.");
                    }
                    lines.add("흔들림이 멈춘 뒤 대피가 필요하고 계단을 안전하게 이용할 수 있으면 엘리베이터 대신 계단을 이용하세요.");
                    source(lines, sources, "지진 국민행동요령", "earthQuake");
                }
                case RAIN, FLOOD -> {
                    if (s.trapped() != Fact.YES) {
                        if (s.places().contains(Place.UNDERGROUND)) {
                            lines.add("지하공간에 물이 들어오고 이용할 수 있는 출구가 있으면 사람부터 지상으로 대피하세요. 차량을 옮기거나 찾으러 지하로 돌아가지 마세요.");
                        }
                        lines.add("이미 물에 잠긴 도로나 지하차도로 들어가지 마세요.");
                    }
                    source(lines, sources, "침수 및 호우 국민행동요령", hazard == Hazard.FLOOD ? "inundation" : "heavyRain");
                }
                case WILDFIRE -> {
                    if (s.trapped() != Fact.YES) lines.add("산불이나 연기가 접근하면 공식 대피 안내를 확인하고 안내에 따라 산에서 떨어진 지정 대피장소로 이동하세요.");
                    source(lines, sources, "산불 국민행동요령", "forestFires");
                }
            }
        } else if (s.hazards().size() > 1) {
            lines.add("위험이 겹치면 한 가지 재난의 이동 요령을 그대로 적용하기 어려울 수 있습니다. 임의로 위험 구간을 지나지 말고 현장 구조·대피 지시에 따르세요.");
            if (lines.size() == 1) lines.add(RESCUE);
        }
        if (s.route()) lines.add("이동 경로의 통행 가능 여부와 안전은 확인할 수 없습니다.");
        if (lines.isEmpty()) lines.add("현재 상황에서 확인된 정보가 제한적입니다.");
        return new Reply(String.join("\n", lines), List.copyOf(sources), null, false);
    }

    private static void source(List<String> lines, List<Source> sources, String title, String category) {
        lines.add("국민안전24 " + SAFETY_URL + category);
        sources.add(new Source("행정안전부 국민안전24", title));
    }

    Reply respond(UUID member, ChatRequest request, Turn turn, Instant deadline, List<ChatEvidence> evidence) {
        var s = turn.situation();
        var base = basic(s);
        if (s.urgent() || s.prohibitedPrompt()) {
            LOG.info("situational guidance outcome={}", s.urgent() ? "IMMEDIATE_RULES" : "LOCAL_INPUT_POLICY");
            return clarify(base, questions(s).getFirst(), null);
        }
        Instant contextDeadline = Instant.now().plusMillis(1000);
        if (deadline.isBefore(contextDeadline)) contextDeadline = deadline;
        var budget = new ChatDeadline(Clock.systemUTC(), contextDeadline);
        var context = base;
        try {
            context = budget.await(() -> addContext(member, request, s, base));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return clarify(base, questions(s).getFirst(), null);
        } catch (ExecutionException | TimeoutException ex) {
            context = append(base, "공식 발표 또는 위치 정보를 제한 시간 안에 확인하지 못했습니다.", false);
        }
        var choices = questions(s);
        try {
            var client = ollama.getIfAvailable();
            if (client == null) LOG.info("situational guidance outcome=MODEL_UNAVAILABLE");
            else if (SENSITIVE_INPUT.matcher(request.question()).find() || !permits(member, consent))
                LOG.info("situational guidance outcome=LOCAL_INPUT_POLICY");
            else {
                var plan = explanation(s, request, base, context, choices, evidence);
                var prompt = Map.of("questionIntent", questionIntent(request.question(), s),
                        "userReported", s, "continuingConversation", turn.previous() > 0,
                        "topics", plan.topics(), "rules", plan.rules(), "facts", plan.facts(),
                        "sources", plan.sources(), "followUps", plan.followUps(),
                        "qualifications", plan.qualifications());
                var response = client.chat("""
                        Compose two short natural Korean sentences for this disaster chat. Use one exact topic from topics.
                        Write explanation as '말씀하신 {topic} 상황에 맞춰 안내드릴게요.' or
                        '말씀하신 {topic} 문의에 대해 확인할 내용을 정리했어요.' Choose the topic that best fits the intent.
                        Write transition as '먼저 아래 내용을 확인해 보세요.' or '참고로 다음 내용을 살펴보세요.'
                        You may vary the transitions and endings in that style. Do not add any advice, claims or locations.
                        Copy one applicable qualification from qualifications, including an empty string if that is the only option.
                        ruleIds and factIds must contain each input map key once. sources must match the input source IDs exactly.
                        Copy one relevant followUps question into followUp. Return only JSON.
                        """, json.writeValueAsString(prompt), plan.schema(), deadline);
                var validated = plan.validate(json.readTree(response.content()), context.answer());
                if (validated.isPresent() && permits(member, consent)) {
                    LOG.info("situational guidance outcome=MODEL_VALIDATED");
                    return new Reply(validated.orElseThrow(), context.sources(), response.modelName(), context.usedLocation());
                }
                LOG.info("situational guidance outcome=MODEL_REJECTED");
            }
        } catch (com.disasterinfo.eodiisseo.ai.ollama.OllamaException failure) {
            LOG.info("situational guidance outcome=MODEL_FALLBACK reason={}", failure.reason());
        } catch (RuntimeException failure) {
            LOG.info("situational guidance outcome=MODEL_FALLBACK reason=VALIDATION_OR_DEPENDENCY");
        }
        return clarify(context, choices.getFirst(), null);
    }

    record ChatEvidence(String title, String publicExcerpt) {}

    private static String questionIntent(String question, ChatSituation s) {
        if (s.shelter()) return "주변 대피시설 후보 확인";
        if (s.official()) return "공식 재난 발표 확인";
        if (asksWeather(question)) return "좌표 기준 기상자료 확인";
        if (question.matches("(?s).*(?:왜|이유).*")) return "안전수칙의 적용 조건 확인";
        return s.route() ? "대피 경로 문의" : "사용자 상황에 맞는 기본 안전 행동 확인";
    }

    private static SituationExplanation.Context explanation(ChatSituation s, ChatRequest request, Reply base,
            Reply context, List<String> choices, List<ChatEvidence> evidence) {
        var rules = new LinkedHashMap<String, String>();
        base.answer().lines().filter(line -> !line.startsWith("국민안전24 https://"))
                .forEach(line -> rules.put("R" + (rules.size() + 1), line));
        var facts = new LinkedHashMap<String, String>();
        if (context.answer().length() > base.answer().length()) {
            context.answer().substring(base.answer().length()).lines().filter(line -> !line.isBlank())
                    .limit(10).forEach(line -> facts.put("F" + (facts.size() + 1),
                        context.usedLocation() ? "요청 위치에 따른 로컬 조회 결과. 값은 서버에서만 사용." :
                        line.length() <= 320 ? line : "서버에서 확인한 공식 정보."));
        }
        var sourceIds = new ArrayList<String>();
        for (int i = 0; i < context.sources().size(); i++) sourceIds.add("S" + (i + 1));
        for (int i = 0; i < evidence.size(); i++) {
            var item = evidence.get(i);
            facts.put("A" + (i + 1), item.title() + " · " + item.publicExcerpt());
            sourceIds.add("AS" + (i + 1));
        }
        var topics = new LinkedHashSet<String>();
        for (var item : s.hazards()) topics.add(switch (item) {
            case EARTHQUAKE -> "지진"; case RAIN -> "호우"; case FLOOD -> "침수"; case WILDFIRE -> "산불";
        });
        for (var item : s.places()) topics.add(switch (item) {
            case INDOORS -> "실내"; case OUTDOORS -> "실외"; case UNDERGROUND -> "지하공간"; case VEHICLE -> "차량";
        });
        if (s.shelter()) topics.add("대피시설");
        if (s.official()) topics.add("공식 발표");
        if (asksWeather(request.question())) topics.add("지역 날씨");
        var qualifications = new ArrayList<String>();
        String shown = context.answer();
        if (base.answer().contains("흔들리는 동안에는") && base.answer().contains("흔들림이 멈춘 뒤"))
            qualifications.add("흔들리는 동안과 멈춘 뒤에 적용되는 요령이 달라요.");
        if (base.answer().contains("공식 대피 안내를 확인하고 안내에 따라"))
            qualifications.add("산불 대응에서 이동 시점과 장소는 공식 대피 안내에 따라 달라져요.");
        if (shown.contains("사용자 위치의 관계는 확인되지 않았습니다."))
            qualifications.add("공식 발표만으로 현재 위치가 영향권인지 확인할 수 없어요.");
        if (shown.contains("이용 가능 여부와 이동 경로는 확인되지 않았습니다."))
            qualifications.add("시설 후보를 찾아도 실제 이용 가능 여부와 이동 경로는 별도 확인이 필요해요.");
        if (shown.contains("자료 기준 ") && shown.contains("기상청 좌표 기준 날씨"))
            qualifications.add("날씨 자료의 기준 시각과 특보 여부는 따로 확인해야 해요.");
        if (qualifications.isEmpty()) qualifications.add("");
        return new SituationExplanation.Context(rules, facts, topics, choices.stream().map(FOLLOW_UP::get).toList(),
                List.copyOf(sourceIds), List.copyOf(qualifications));
    }

    boolean stillPermitted(UUID member, Reply reply) {
        return (reply.model() == null || permits(member, consent))
                && (!reply.usedLocation() || locationPermitted(member));
    }

    private static boolean permits(UUID member, ObjectProvider<ChatOutboundConsentPort> provider) {
        var policy = provider.getIfAvailable();
        return policy != null && policy.permits(member);
    }

    private boolean locationPermitted(UUID member) {
        var service = location.getIfAvailable();
        return service != null && Boolean.TRUE.equals(service.consentStatus(member).get("consented"));
    }

    private Reply addContext(UUID member, ChatRequest req, ChatSituation s, Reply base) {
        var policy = consent.getIfAvailable();
        if (policy != null && policy.localPersistenceRevoked(member)) return base;
        Reply result = base;
        if (s.official()) {
            if (s.hazards().contains(Hazard.EARTHQUAKE)) result = official(result, "KMA_EARTHQUAKE", "지진");
            if (!s.hazards().equals(Set.of(Hazard.EARTHQUAKE))) result = official(result, "KMA_WARNING", "기상특보");
        }
        boolean asksWeather = asksWeather(req.question());
        if (!s.shelter() && !asksWeather) return result;
        var point = req.location();
        if (point == null || point.latitude() == null || point.longitude() == null || !locationPermitted(member)) {
            return append(result, (s.shelter() ? "주변 대피시설을" : "지역 날씨를")
                    + " 확인하려면 위치 이용 동의와 이번 요청의 위치가 필요합니다.", false);
        }
        if (asksWeather) result = localWeather(member, point, result);
        if (!s.shelter()) return result;
        if (!locationPermitted(member)) return append(result, "주변 대피시설 조회에는 위치 이용 동의가 필요합니다.", false);
        var reader = shelters.getIfAvailable();
        if (reader == null || shelterRefreshOnQuery)
            return append(result, "대피시설 읽기 전용 조회를 사용할 수 없습니다.", false);
        try {
            LocationService.coordinates(point.latitude(), point.longitude());
            var nearby = reader.findNearby(member, new NearbyShelterRequest(point.latitude(), point.longitude(), null));
            var candidates = nearby.shelters().stream().limit(3)
                    .map(item -> item.name() + " · " + item.address() + " · " + item.distanceMeters() + "m")
                    .toList();
            if (!locationPermitted(member)) return result;
            var nearbyResult = append(result, candidates.isEmpty() ? "조회 범위에서 대피시설 후보를 찾지 못했습니다."
                    : "등록된 지진 대피시설 후보입니다. 현재 이용 가능 여부와 이동 경로는 확인되지 않았습니다.\n"
                    + String.join("\n", candidates), true);
            return candidates.isEmpty() ? nearbyResult : withSource(nearbyResult, "행정안전부", "지진옥외대피장소");
        } catch (RuntimeException unavailable) {
            return append(result, "위치 또는 대피시설 정보를 확인할 수 없습니다.", false);
        }
    }

    private static boolean asksWeather(String question) {
        return question.contains("날씨") || question.contains("기온") || question.contains("기상 실황");
    }

    private Reply localWeather(UUID member, ChatRequest.Location point, Reply reply) {
        var reader = weather.getIfAvailable();
        if (reader == null) return append(reply, "지역 날씨 조회를 사용할 수 없습니다.", false);
        try {
            LocationService.coordinates(point.latitude(), point.longitude());
            var data = reader.currentCoordinates(point.latitude(), point.longitude());
            var regionReader = regions.getIfAvailable();
            String area = "";
            if (regionReader != null) {
                try {
                    var resolved = regionReader.resolveCoordinates(point.latitude(), point.longitude());
                    if (resolved.name() != null && resolved.name().matches("[가-힣0-9 ·-]{1,80}")) area = resolved.name() + " · ";
                } catch (RuntimeException unknownRegion) {
                    // The verified grid observation can still be displayed.
                }
            }
            if (!locationPermitted(member)) return reply;
            String basis = switch (Objects.toString(data.get("conditionBasis"), "")) {
                case "FORECAST" -> "예보"; case "OBSERVATION" -> "관측"; default -> "미확인";
            };
            var observation = append(reply, "기상청 좌표 기준 날씨 " + area + data.get("weatherText") + " · "
                    + data.get("temperature") + "°C · 자료 기준 " + data.get("observedAt")
                    + " · 상태 근거 " + basis
                    + (Boolean.TRUE.equals(data.get("stale")) ? " · 오래되었거나 대체 캐시 자료" : "")
                    + ". 특보 영향과 현지 안전 여부는 별도로 확인해야 합니다.", true);
            return withSource(observation, "기상청", "초단기실황·예보");
        } catch (RuntimeException unavailable) {
            return append(reply, "지역 기상자료를 확인할 수 없습니다.", false);
        }
    }

    private Reply official(Reply reply, String key, String label) {
        var reader = notices.getIfAvailable();
        if (reader == null) return append(reply, label + " 공식 발표 조회를 사용할 수 없습니다.", false);
        try {
            var page = reader.list(key, 0, 1);
            var rows = (List<?>) page.get("notices");
            if (rows.isEmpty()) return append(reply, label + " 확인된 수집 범위에 발표가 없습니다. 현지 안전 여부는 알 수 없습니다.", false);
            var row = (Map<?, ?>) rows.getFirst();
            var displayed = append(reply, label + " 공식 발표 " + row.get("noticeId") + " (개정 " + row.get("revision")
                    + ", 발표시각 KST " + row.get("issuedAtKst") + ", 수집 " + status(page.get("dataStatus"))
                    + ", 국내 영향 " + switch (Objects.toString(row.get("domesticImpact"), "")) {
                        case "EXPLICITLY_NONE" -> "공식 발표에 없음으로 명시";
                        case "EXPLICITLY_REPORTED" -> "공식 발표에 있음으로 명시";
                        default -> "확인되지 않음";
                    }
                    + ", 상세정보 " + switch (Objects.toString(row.get("detailStatus"), "")) {
                        case "AVAILABLE" -> "공식 상세정보 있음";
                        case "NO_EXACT_MATCH" -> "정확히 연결된 상세정보 없음";
                        case "PENDING" -> "상세 수집 대기";
                        default -> "별도 상세 없음";
                    }
                    + "). 공식 발표와 사용자 위치의 관계는 확인되지 않았습니다. " + row.get("sourceUrl"), false);
            if ("KMA_EARTHQUAKE".equals(key) && row.get("officialPayload") instanceof tools.jackson.databind.JsonNode payload) {
                var time = payload.path("tmEqk").asText("");
                var magnitude = payload.path("mt").asText("");
                if (time.matches("[0-9]{12,14}")) displayed = append(displayed, "공식 발생시각 KST " + time, false);
                if (magnitude.matches("[0-9]{1,2}(?:\\.[0-9]{1,2})?"))
                    displayed = append(displayed, "공식 발표 규모 " + magnitude, false);
            }
            if ("AVAILABLE".equals(row.get("detailStatus")) && row.get("warningDetails") instanceof List<?> details) {
                for (Object item : details.stream().limit(3).toList()) {
                    if (!(item instanceof Map<?,?> detail)
                            || !(detail.get("officialCode") instanceof tools.jackson.databind.JsonNode code)) continue;
                    String area = code.path("areaName").asText("");
                    if (area.matches("[가-힣0-9 (),·\\-]{1,100}")) {
                        displayed = append(displayed, "공식 특보구역 " + area + " · " + warningLabel(detail.get("hazard"))
                                + " · " + warningLabel(detail.get("level")) + " · " + warningLabel(detail.get("action"))
                                + " (사용자 행정구역과의 연결 미확인)", false);
                    }
                }
            }
            if (row.get("noticeId") instanceof UUID id
                    && row.get("officialPayload") instanceof tools.jackson.databind.JsonNode payload) {
                displayed = verifiedSummary(reader, id, key, row, payload, displayed);
            }
            return withSource(displayed, "기상청", label + " 공식 발표");
        } catch (ApiProblem unavailable) {
            return append(reply, label + " 공식 발표 확인 상태 " + status(unavailable.code().replace("OFFICIAL_NOTICE_", ""))
                    + ". 현지 안전 여부는 알 수 없습니다.", false);
        }
    }

    private Reply verifiedSummary(OfficialNoticeController reader, UUID id, String key, Map<?, ?> row,
            tools.jackson.databind.JsonNode payload, Reply reply) {
        try {
            var summary = reader.summary(id);
            if (!Objects.equals(row.get("revision"), summary.get("revision"))
                    || !(summary.get("summary") instanceof String text) || text.length() > 1800) return reply;
            var bulletin = json.valueToTree(row.get("bulletin"));
            var codes = new ArrayList<Object>();
            if (row.get("warningDetails") instanceof List<?> details)
                for (var detail : details) if (detail instanceof Map<?, ?> typed) codes.add(typed.get("officialCode"));
            var original = NoticeSummaryFacts.from(key, payload, bulletin, json.valueToTree(codes));
            // Check the full current source fact set. Omitted, injected or modified facts invalidate reuse.
            if (!matchesFactInventory(text, original)) return reply;
            return append(reply, "기상청 발표 요약 (현재 원본 대조 완료)\n" + text, false);
        } catch (RuntimeException unavailable) {
            return reply;
        }
    }

    static boolean matchesFactInventory(String text, List<String> facts) {
        var remaining = new ArrayList<>(facts);
        remaining.sort(Comparator.comparingInt(String::length).reversed());
        int offset = 0;
        while (!remaining.isEmpty()) {
            int start = offset;
            var next = remaining.stream().filter(fact -> text.startsWith(fact, start)
                    && (start + fact.length() == text.length()
                    || text.charAt(start + fact.length()) == '\n')).findFirst();
            if (next.isEmpty()) return false;
            String matched = next.orElseThrow();
            remaining.remove(matched);
            offset += matched.length();
            if (!remaining.isEmpty()) offset++;
        }
        return offset == text.length();
    }

    private static String warningLabel(Object value) {
        return switch (Objects.toString(value, "")) {
            case "HEAVY_RAIN" -> "호우";
            case "STRONG_WIND" -> "강풍";
            case "HIGH_SEAS" -> "풍랑";
            case "ADVISORY" -> "주의보";
            case "WARNING" -> "경보";
            case "ISSUE" -> "발표";
            case "LIFT" -> "해제";
            case "EXTEND" -> "연장";
            case "CORRECT" -> "정정";
            case "CHANGE_ISSUE" -> "변경 발표";
            case "CHANGE_LIFT" -> "변경 해제";
            default -> "미확인";
        };
    }

    private static String status(Object state) {
        return switch (Objects.toString(state, "")) {
            case "LATEST" -> "최신";
            case "NOT_STARTED" -> "수집 전";
            case "FAILED" -> "수집 실패";
            case "COVERAGE_UNVERIFIED" -> "수집 범위 미확인";
            case "STALE" -> "최신성 기준 초과";
            default -> "확인 불가";
        };
    }

    private static List<String> questions(ChatSituation s) {
        var choices = new ArrayList<String>();
        if (s.places().isEmpty()) choices.add("place");
        if (s.injured() == Fact.UNKNOWN || s.trapped() == Fact.UNKNOWN) choices.add("injury");
        choices.add("change");
        return choices;
    }

    private static Reply clarify(Reply reply, String choice, String model) {
        return new Reply(reply.answer() + "\n" + FOLLOW_UP.get(choice), reply.sources(), model, reply.usedLocation());
    }

    private static Reply append(Reply reply, String line, boolean usedLocation) {
        return new Reply(reply.answer() + "\n" + line, reply.sources(), reply.model(), reply.usedLocation() || usedLocation);
    }

    private static Reply withSource(Reply reply, String organization, String title) {
        var sources = new ArrayList<>(reply.sources());
        sources.add(new Source(organization, title));
        return new Reply(reply.answer(), List.copyOf(sources), reply.model(), reply.usedLocation());
    }
}
