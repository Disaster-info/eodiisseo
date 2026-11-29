package com.disasterinfo.eodiisseo.ai.chat;

import java.util.*;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/** The model composes explanatory transitions. Safety instructions and contextual claims stay verbatim. */
final class SituationExplanation {
    private static final Pattern TRANSITION = Pattern.compile(
            "(?:먼저|이어서|다음으로|함께|참고로) (?:아래|다음) 내용을 (?:확인해 보세요|살펴보세요|참고해 주세요)\\.");
    private static final Pattern REASON = Pattern.compile(
            "말씀하신 (지진|호우|침수|산불|실내|실외|지하공간|차량|대피시설|공식 발표|지역 날씨)(?: 상황| 문의| 조건)?(?:에 맞춰|을 바탕으로|를 바탕으로|에 대해) (?:안내드릴게요|확인할 내용을 정리했어요|도움이 될 내용을 정리했어요)\\.");

    record Context(Map<String, String> rules, Map<String, String> facts, Set<String> topics,
                   List<String> followUps, List<String> sources, List<String> qualifications) {
        Map<String, Object> schema() {
            var properties = new LinkedHashMap<String, Object>();
            properties.put("explanation", Map.of("type", "string", "maxLength", 100));
            properties.put("transition", Map.of("type", "string", "maxLength", 60));
            properties.put("qualification", option(qualifications));
            properties.put("ruleIds", strings(rules));
            properties.put("factIds", strings(facts));
            properties.put("sources", Map.of("type", "array", "items", option(sources),
                    "minItems", sources.size(), "maxItems", sources.size()));
            properties.put("followUp", option(followUps));
            return Map.of("type", "object", "additionalProperties", false,
                    "required", List.copyOf(properties.keySet()), "properties", properties);
        }

        private static Map<String, Object> option(Collection<String> values) {
            return values.isEmpty() ? Map.of("type", "string") : Map.of("type", "string", "enum", values);
        }

        private static Map<String, Object> strings(Map<String, String> entries) {
            return Map.of("type", "array", "items", option(entries.keySet()),
                    "minItems", entries.size(), "maxItems", entries.size());
        }

        Optional<String> validate(JsonNode output, String answer) {
            if (!output.isObject() || output.size() != 7
                    || !covers(output.path("ruleIds"), rules.keySet())
                    || !covers(output.path("factIds"), facts.keySet())
                    || !covers(output.path("sources"), Set.copyOf(sources))
                    || !output.path("followUp").isString() || !output.path("qualification").isString()
                    || !output.path("explanation").isString() || !output.path("transition").isString()) return Optional.empty();
            String follow = output.path("followUp").asText();
            String explanation = output.path("explanation").asText();
            String transition = output.path("transition").asText();
            String qualification = output.path("qualification").asText();
            var reason = REASON.matcher(explanation);
            if (!reason.matches() || !topics.contains(reason.group(1)) || !TRANSITION.matcher(transition).matches()
                    || !followUps.contains(follow) || !qualifications.contains(qualification)) return Optional.empty();
            return Optional.of(explanation + (qualification.isEmpty() ? " " : " " + qualification + " ")
                    + transition + "\n" + answer + "\n" + follow);
        }

        private static boolean covers(JsonNode values, Set<String> allowed) {
            if (!values.isArray() || values.size() != allowed.size()) return false;
            var present = new HashSet<String>();
            for (var value : values) {
                if (!value.isString() || !allowed.contains(value.asText()) || !present.add(value.asText())) return false;
            }
            return true;
        }
    }
}
