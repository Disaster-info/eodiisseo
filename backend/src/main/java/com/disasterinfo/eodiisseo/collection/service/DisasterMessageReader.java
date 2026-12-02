package com.disasterinfo.eodiisseo.collection.service;

import com.disasterinfo.eodiisseo.auth.exception.ApiProblem;
import com.disasterinfo.eodiisseo.auth.repository.OwnedDatabase;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.*;
import java.util.*;

@Service @Profile("!test")
public class DisasterMessageReader {
    private static final ZoneId KOREA = ZoneId.of("Asia/Seoul");
    private static final String SOURCE = "https://www.safetydata.go.kr/V2/api/DSSP-IF-00247";
    private static final String READ = """
            select r.record_id, r.source_record_key, r.collected_at, s.name, v.revision_no, v.payload::text as payload,
                   case when length(v.payload->>'CRT_DT') in (16,19)
                         and (v.payload->>'CRT_DT') ~ '^[0-9]{4}(/|-)[0-9]{2}(/|-)[0-9]{2} [0-9]{2}:[0-9]{2}(:[0-9]{2})?$'
                         and pg_input_is_valid(replace(v.payload->>'CRT_DT','/','-'),'timestamp')
                        then replace(v.payload->>'CRT_DT','/','-')::timestamp end as message_time,
                   v.payload->>'DST_SE_NM' as disaster_type, v.payload->>'RCPTN_RGN_ID' as recipient_ids
            from collection_raw_record r join data_source s using(source_id)
            join lateral (select revision_no,content_hash,payload from collection_raw_revision
                          where record_id=r.record_id order by revision_no desc limit 1) v on v.content_hash=r.content_hash
            where s.endpoint_key='SAFETYDATA_DISASTER_MESSAGE'
            """;
    private final OwnedDatabase db;
    private final ObjectMapper json;
    private final Clock clock;

    public DisasterMessageReader(OwnedDatabase db, ObjectMapper json, Clock clock) {
        this.db = db;
        this.json = json;
        this.clock = clock;
    }

    @Transactional(readOnly=true, isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Map<String,Object> list(int page, int size, LocalDate from, LocalDate to, String type, String recipient) {
        if (page < 0 || size < 1 || size > 100 || (type != null && (type.isBlank() || type.length() > 50))
                || (recipient != null && !recipient.matches("[0-9]{1,20}"))) throw ApiProblem.bad("Invalid disaster message query.");
        var today = LocalDate.now(clock.withZone(KOREA));
        var upper = to == null ? today : to;
        var lower = from == null ? upper.minusDays(1) : from;
        if (lower.isBefore(LocalDate.of(1900,1,1)) || upper.isAfter(today) || lower.isAfter(upper)
                || java.time.temporal.ChronoUnit.DAYS.between(lower, upper) > 30) throw ApiProblem.bad("Invalid disaster message date range.");
        var query = new StringBuilder("select * from (").append(READ)
                .append(") m where message_time>=? and message_time<?");
        var params = new ArrayList<Object>(List.of(lower.atStartOfDay(), upper.plusDays(1).atStartOfDay()));
        if (type != null) { query.append(" and disaster_type=?"); params.add(type); }
        if (recipient != null) {
            query.append(" and ?=any(regexp_split_to_array(trim(recipient_ids), '[,[:space:]]+'))");
            params.add(recipient);
        }
        query.append(" order by message_time desc,record_id desc limit ? offset ?");
        params.add(size + 1);
        params.add((long) page * size);
        var rows = db.rows(query.toString(), params.toArray());
        var run = db.one("""
                select s.active,s.collection_interval_minutes,r.status,r.finished_at
                from data_source s left join lateral (
                    select status,finished_at from collection_run
                    where source_id=s.source_id and mode='LIVE' and status in ('SUCCESS','FAILED')
                    order by started_at desc,run_id desc limit 1
                ) r on true where s.endpoint_key='SAFETYDATA_DISASTER_MESSAGE'
                """);
        Instant last = run == null ? null : OwnedDatabase.instant(run.get("finished_at"));
        String state = state(run, last);
        var matcher = rows.isEmpty() ? null : new MessageRecipientAreas(db);
        return OwnedDatabase.object("messages", rows.stream().limit(size).map(row->message(row,matcher)).toList(), "page", page,
                "size", size, "hasNext", rows.size() > size, "fromDay", lower, "toDay", upper,
                "collectionStatus", state, "lastRunFinishedAt", last, "coverage", "UNVERIFIED");
    }

    private String state(Map<String,Object> run, Instant last) {
        if (run == null || !Boolean.TRUE.equals(run.get("active"))) return "INACTIVE";
        String status = Objects.toString(run.get("status"), "NOT_STARTED");
        if (!"SUCCESS".equals(status)) return status;
        long interval = run.get("collection_interval_minutes") instanceof Number n ? n.longValue() : 0;
        return interval > 0 && last != null && !last.isAfter(clock.instant())
                && last.plus(Duration.ofMinutes(interval)).plusSeconds(90).isAfter(clock.instant()) ? "RECENT_SUCCESS" : "STALE";
    }

    public Map<String,Object> detail(UUID id) {
        var row = db.one(READ + " and r.record_id=?", id);
        if (row == null) throw ApiProblem.missing("DISASTER_MESSAGE_NOT_FOUND");
        return message(row,new MessageRecipientAreas(db));
    }

    private Map<String,Object> message(Map<String,Object> row, MessageRecipientAreas matcher) {
        var payload = json.readTree((String) row.get("payload"));
        return OwnedDatabase.object("messageId", row.get("record_id"), "announcementKey", row.get("source_record_key"),
                "revision", row.get("revision_no"), "collectedAt", OwnedDatabase.instant(row.get("collected_at")),
                "classification", "OFFICIAL_DISASTER_MESSAGE", "sourceUrl", SOURCE, "organization", row.get("name"),
                "officialPayload", payload, "recipientMapping", matcher.inspect(payload.path("RCPTN_RGN_NM").asText(null)));
    }
}
