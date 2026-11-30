package com.disasterinfo.eodiisseo.dashboard;

import com.disasterinfo.eodiisseo.auth.exception.ApiProblem;
import com.disasterinfo.eodiisseo.collection.controller.OfficialNoticeController;
import com.disasterinfo.eodiisseo.collection.service.DisasterMessageReader;
import com.disasterinfo.eodiisseo.collection.service.WildfireRiskReader;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/** Nationwide source panels. Geographic relevance is only asserted by the existing incident reader. */
@Component @Profile("!test")
public class OfficialDashboardFeeds {
    private final OfficialNoticeController notices;
    private final DisasterMessageReader messages;
    private final WildfireRiskReader risk;

    public OfficialDashboardFeeds(OfficialNoticeController notices, DisasterMessageReader messages, WildfireRiskReader risk) {
        this.notices = notices;
        this.messages = messages;
        this.risk = risk;
    }

    public Map<String,Object> read() {
        var result = new LinkedHashMap<String,Object>();
        result.put("earthquakes", safe(() -> notices("KMA_EARTHQUAKE")));
        result.put("weatherWarnings", safe(() -> notices("KMA_WARNING")));
        result.put("disasterMessages", safe(() -> messages.list(0, 5, null, null, null, null)));
        result.put("wildfireMessages", safe(() -> messages.list(0, 5, null, null, "산불", null)));
        result.put("wildfireIncidents", Map.of("dataStatus", "CONTRACT_UNVERIFIED"));
        result.put("wildfireRisk", safe(() -> risk.latest(null)));
        return result;
    }

    private Map<String,Object> notices(String source) {
        var values = new LinkedHashMap<>(notices.list(source, 0, 5));
        if (values.get("notices") instanceof List<?> rows && !rows.isEmpty()
                && rows.getFirst() instanceof Map<?,?> head && head.get("noticeId") instanceof UUID id) {
            var summary = safe(() -> notices.summary(id));
            if (head.get("revision").equals(summary.get("revision"))) values.put("latestSummary", summary);
        }
        return values;
    }

    private static Map<String,Object> safe(Supplier<Map<String,Object>> reader) {
        try { return reader.get(); }
        catch (ApiProblem known) {
            return Map.of("dataStatus", known.code().startsWith("OFFICIAL_NOTICE_")
                    ? known.code().substring("OFFICIAL_NOTICE_".length()) : "UNAVAILABLE");
        }
        catch (RuntimeException failure) { return Map.of("dataStatus", "UNAVAILABLE"); }
    }
}
