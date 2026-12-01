package com.disasterinfo.eodiisseo.ai.resource.adapter;

import com.disasterinfo.eodiisseo.ai.resource.port.OfficialResourceStore;
import com.disasterinfo.eodiisseo.ai.resource.vector.RagChunkGroup;
import com.disasterinfo.eodiisseo.auth.repository.OwnedDatabase;
import com.disasterinfo.eodiisseo.disaster.collection.CollectionFailure;
import com.disasterinfo.eodiisseo.disaster.collection.OfficialHttp;
import java.nio.charset.StandardCharsets;
import java.net.URI;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@Component
@Profile("!test")
@ConditionalOnProperty(name = "EODIISSEO_GUIDANCE_COLLECTION_ENABLED", havingValue = "true")
public class GuidanceCollectionWorker implements AutoCloseable {
    private static final org.slf4j.Logger LOG = LoggerFactory.getLogger(GuidanceCollectionWorker.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final OwnedDatabase db;
    private final OfficialResourceStore resources;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final OfficialHttp http;
    private final Fetch fetch;
    private final Duration timeout;
    private final Duration retry;
    private final int maxRetries;
    @Autowired private org.springframework.core.env.Environment environment;

    @FunctionalInterface
    interface Fetch {
        OfficialHttp.HeadersReply get(URI uri, Duration timeout, String etag, String modified);
    }

    @Autowired
    public GuidanceCollectionWorker(OwnedDatabase db, OfficialResourceStore resources,
            PlatformTransactionManager manager, Clock clock,
            @Value("${EODIISSEO_GUIDANCE_COLLECTION_CONNECT_TIMEOUT_MS:5000}") long connectMs,
            @Value("${EODIISSEO_GUIDANCE_COLLECTION_REQUEST_TIMEOUT_MS:15000}") long requestMs,
            @Value("${EODIISSEO_GUIDANCE_COLLECTION_RETRY_MS:900000}") long retryMs,
            @Value("${EODIISSEO_GUIDANCE_COLLECTION_MAX_RETRIES:2}") int maxRetries) {
        this(db,resources,manager,clock,connectMs,requestMs,retryMs,maxRetries,null);
    }

    GuidanceCollectionWorker(OwnedDatabase db, OfficialResourceStore resources,
            PlatformTransactionManager manager, Clock clock, long connectMs, long requestMs,
            long retryMs, int maxRetries, Fetch fetch) {
        if (connectMs < 1 || connectMs > requestMs || requestMs > 30000 ||
                retryMs < 60000 || retryMs > 86400000 || maxRetries < 0 || maxRetries > 5)
            throw new IllegalArgumentException("Invalid guidance collection configuration");
        this.db = db;
        this.resources = resources;
        this.tx = new TransactionTemplate(manager);
        this.clock = clock;
        this.timeout = Duration.ofMillis(requestMs);
        this.retry = Duration.ofMillis(retryMs);
        this.maxRetries = maxRetries;
        this.http = fetch == null ? new OfficialHttp(Duration.ofMillis(connectMs)) : null;
        this.fetch = fetch == null ? http::getWithHeaders : fetch;
    }

    @Bean(defaultCandidate = false)
    static ThreadPoolTaskScheduler guidanceCollectionScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setThreadNamePrefix("guidance-collection-");
        return scheduler;
    }

    @Scheduled(fixedDelayString = "${EODIISSEO_GUIDANCE_COLLECTION_INTERVAL_MS:60000}",
            initialDelayString = "${EODIISSEO_GUIDANCE_COLLECTION_INITIAL_DELAY_MS:0}",
            scheduler = "guidanceCollectionScheduler")
    public void poll() {
        for (int i = 0; i < 4; i++) {
            Claim claim;
            try {
                claim = claim();
            } catch (RuntimeException unavailable) {
                LOG.warn("Guidance source claim unavailable");
                return;
            }
            if (claim == null) return;
            try {
                collect(claim);
            } catch (RuntimeException failure) {
                String code = failure instanceof CollectionFailure safe ? safe.code() : "PROCESSING_FAILED";
                try {
                    failed(claim, code, null);
                } catch (RuntimeException unavailable) {
                    LOG.warn("Guidance source status unavailable source={}", claim.key());
                }
            }
        }
    }

    private record Claim(String key, UUID token, Map<String,Object> source) {}
    private static final String MOIS_SOURCE="MOIS_NATURAL_GUIDANCE_API";

    private Claim claim() {
        return tx.execute(status -> {
            Instant now = clock.instant();
            var source = db.one("""
                    select * from guidance_collection_source where enabled and next_attempt_at<=? and source_key<>?
                    order by next_attempt_at,source_key limit 1 for update skip locked
                    """, now,MOIS_SOURCE);
            if (source == null) return null;
            String key = (String) source.get("source_key");
            UUID token = UUID.randomUUID();
            db.update("""
                    update guidance_collection_source set attempt_token=?,last_attempt_at=?,last_status='RUNNING',
                        next_attempt_at=? where source_key=?
                    """, token, now, now.plus(timeout).plusSeconds(60), key);
            return new Claim(key, token, source);
        });
    }

    private void collect(Claim claim) {
        var source = claim.source();
        if ("MOIS_API".equals(source.get("method"))) {
            collectMois(claim);
            return;
        }
        if (!"HTML".equals(source.get("method"))) throw new CollectionFailure("API_CONTRACT_REQUIRED");
        var uri = OfficialGuidanceImporter.officialUri((String) source.get("source_url"));
        if (!OfficialGuidanceImporter.publisherMatches((String) source.get("agency_name"), uri))
            throw new CollectionFailure("PUBLISHER_MISMATCH");
        var response = fetch.get(uri, timeout, (String) source.get("etag"), (String) source.get("last_modified"));
        if (response.status() == 410) {
            tx.executeWithoutResult(status -> {
                if (fenced(claim) == null) return;
                db.rows("select pg_advisory_xact_lock(hashtextextended(?,0))", "guidance:" + uri);
                supersede(uri, null, clock.instant());
                db.update("""
                        update guidance_collection_source set enabled=false,attempt_token=null,
                            last_status='RETIRED',last_error='HTTP_GONE',current_resource_id=null,
                            body_sha256=null,etag=null,last_modified=null where source_key=?
                        """,claim.key());
                LOG.info("Guidance collection source={} status=RETIRED",claim.key());
            });
            return;
        }
        if (response.status() == 429 || response.status() == 503) {
            failed(claim, response.status() == 429 ? "RATE_LIMITED" : "UPSTREAM_UNAVAILABLE", retryAfter(response));
            return;
        }
        if (response.status() == 304 && source.get("current_resource_id") != null) {
            tx.executeWithoutResult(status -> {
                var current = fenced(claim);
                if (current != null) confirm(claim.key(), current, "NOT_MODIFIED", response);
            });
            return;
        }
        if (response.status() != 200 || response.contentTypes().stream()
                .noneMatch(type -> type.split(";", 2)[0].strip().equalsIgnoreCase("text/html")))
            throw new CollectionFailure("INVALID_RESPONSE");
        byte[] raw = response.body();
        String body;
        try {
            body = OfficialGuidanceImporter.extract(raw, (String) source.get("body_element_id"));
        } catch (IllegalArgumentException invalid) {
            throw new CollectionFailure("BODY_EXTRACTION_FAILED");
        }
        String rawHash = OfficialGuidanceImporter.sha(raw);
        String bodyHash = OfficialGuidanceImporter.sha(body.getBytes(StandardCharsets.UTF_8));
        tx.executeWithoutResult(status -> {
            var current = fenced(claim);
            if (current == null) return;
            Instant now = clock.instant();
            db.update("""
                    insert into guidance_collection_raw values(?,?,?,?) on conflict do nothing
                    """, claim.key(), rawHash, raw, now);
            db.update("update guidance_collection_source set last_raw_sha256=? where source_key=?", rawHash, claim.key());
            if (bodyHash.equals(current.get("body_sha256"))) {
                confirm(claim.key(), current, "UNCHANGED", response);
                return;
            }
            db.rows("select pg_advisory_xact_lock(hashtextextended(?,0))", "guidance:" + uri);
            UUID previous = (UUID) current.get("current_resource_id");
            String previousBody = previous == null ? "" : resources.findById(previous).orElseThrow().getContentText();
            int[] added = changedOrdinals(body, previousBody);
            int[] removed = changedOrdinals(previousBody, body);
            var doc = resources.append(OfficialGuidanceImporter.revision(uri, (String) current.get("title"), rawHash, body, now));
            db.update("""
                    insert into owned_resource_import(resource_id,source_url,content_sha256,raw_body,media_type,
                        fetched_at,expires_at,automatic) values(?,?,?,?,?,?,?,true)
                    """, doc.getResourceId(), uri.toString(), rawHash, raw, "text/html; charset=UTF-8", now, expiry(current, now));
            supersede(uri, doc.getResourceId(), now);
            db.update("""
                    insert into guidance_collection_revision values(?,?,?,?,?,?::jsonb,?::jsonb)
                    """, doc.getResourceId(), claim.key(), rawHash, bodyHash, previous,
                    JSON.writeValueAsString(added), JSON.writeValueAsString(removed));
            db.update("""
                    update guidance_collection_source set current_resource_id=?,body_sha256=?,
                        documents_collected=documents_collected+1,new_paragraphs=?,removed_paragraphs=? where source_key=?
                    """, doc.getResourceId(), bodyHash, added.length, removed.length, claim.key());
            confirm(claim.key(), current, "PENDING_REVIEW", response);
        });
    }

    private void collectMois(Claim claim) {
        if (!claim.key().startsWith(MOIS_SOURCE+"_")) throw new CollectionFailure("MOIS_SOURCE_INVALID");
        String category=claim.key().substring(MOIS_SOURCE.length()+1);
        String key=environment.getProperty("SAFETYDATA_NATURAL_GUIDANCE_KEY","");
        int limit=environment.getProperty("EODIISSEO_GUIDANCE_MOIS_DAILY_LIMIT",Integer.class,10);
        if(limit<1)throw new CollectionFailure("MOIS_QUOTA_DISABLED");
        Instant deadline=clock.instant().plus(timeout);
        var snapshot=MoisGuidanceSnapshot.collect(category,key,timeout,(uri,ignored,etag,modified)->{
            Duration remaining=Duration.between(clock.instant(),deadline);
            if(remaining.toMillis()<1)throw new CollectionFailure("MOIS_SNAPSHOT_TIMEOUT");
            return fetch.get(uri,remaining,null,null);
        },()->tx.executeWithoutResult(status->{
            var day=java.sql.Date.valueOf(LocalDate.now(clock.withZone(ZoneId.of("Asia/Seoul"))));
            if(db.update("""
                    insert into guidance_api_daily_usage values(?,?,1)
                    on conflict(source_key,korea_day) do update set calls=guidance_api_daily_usage.calls+1
                    where guidance_api_daily_usage.calls<?
                    """,MOIS_SOURCE,day,limit)!=1)throw new CollectionFailure("MOIS_DAILY_LIMIT");
        }));
        tx.executeWithoutResult(status->{
            var source=fenced(claim);
            if(source==null)return;
            Instant now=clock.instant();
            boolean inserted=db.update("insert into guidance_api_snapshot values(?,?,?,?) on conflict do nothing",
                    claim.key(),snapshot.hash(),snapshot.count(),now)==1;
            int page=0;
            for(byte[] raw:snapshot.pages()){
                String hash=OfficialGuidanceImporter.sha(raw);
                db.update("insert into guidance_collection_raw values(?,?,?,?) on conflict do nothing",claim.key(),hash,raw,now);
                if(inserted)
                    db.update("insert into guidance_api_snapshot_page values(?,?,?,?)",claim.key(),snapshot.hash(),++page,hash);
            }
            if(inserted){
                for(var row:snapshot.normalized()){
                    db.update("""
                            insert into guidance_api_normalized_row(source_key,snapshot_sha256,row_sha256,
                                 subcategory_code,subcategory_title,guidance_text,content_url) values(?,?,?,?,?,?,?)
                            """,claim.key(),snapshot.hash(),row.id(),row.subcategory(),row.title(),row.text(),row.url());
                }
            }
            db.update("""
                    update guidance_collection_source set body_sha256=?,last_raw_sha256=?,
                       documents_collected=documents_collected+? where source_key=?
                    """,snapshot.hash(),OfficialGuidanceImporter.sha(snapshot.pages().getFirst()),inserted?1:0,claim.key());
            confirm(claim.key(),source,"NORMALIZED_PENDING_RIGHTS",new OfficialHttp.HeadersReply(200,new byte[0],List.of()));
        });
    }

    private void supersede(URI uri, UUID current, Instant now) {
        var old = db.rows("""
                select resource_id from official_resource where source_url=? and resource_id is distinct from ?::uuid
                order by resource_id for update
                """,uri.toString(),current);
        for (var row : old) {
            var id = row.get("resource_id");
            db.update("update owned_resource_import set superseded_at=? where resource_id=? and superseded_at is null",now,id);
            db.update("update ai_resource_review set revoked_at=? where resource_id=? and revoked_at is null",now,id);
        }
    }

    private Map<String,Object> fenced(Claim claim) {
        var row = db.one("select * from guidance_collection_source where source_key=? for update", claim.key());
        if (row == null || !Boolean.TRUE.equals(row.get("enabled")) || !claim.token().equals(row.get("attempt_token"))
                || !OwnedDatabase.instant(row.get("next_attempt_at")).isAfter(clock.instant())) return null;
        for (String field : List.of("source_url", "agency_name", "title", "hazard", "method", "body_element_id")) {
            if (!Objects.equals(row.get(field), claim.source().get(field))) return null;
        }
        return row;
    }

    private void confirm(String key, Map<String,Object> source, String status, OfficialHttp.HeadersReply reply) {
        Instant now = clock.instant();
        if (!"PENDING_REVIEW".equals(status)) {
            db.update("update owned_resource_import set expires_at=? where resource_id=? and superseded_at is null",
                    expiry(source, now), source.get("current_resource_id"));
        }
        db.update("""
                update guidance_collection_source set attempt_token=null,last_success_at=?,next_attempt_at=?,
                    consecutive_failures=0,last_status=?,last_error=null,etag=?,last_modified=?,
                    new_paragraphs=case when ?='PENDING_REVIEW' then new_paragraphs else 0 end,
                    removed_paragraphs=case when ?='PENDING_REVIEW' then removed_paragraphs else 0 end
                where source_key=?
                """, now, now.plusSeconds(((Number) source.get("interval_seconds")).longValue()), status,
                validator(reply.etag(), source.get("etag"), reply.status(), 512),
                validator(reply.lastModified(), source.get("last_modified"), reply.status(), 128), status, status, key);
        LOG.info("Guidance collection source={} status={}", key, status);
    }

    private void failed(Claim claim, String code, Instant retryAfter) {
        tx.executeWithoutResult(status -> {
            var source = fenced(claim);
            if (source == null) return;
            Instant now = clock.instant();
            int failures = ((Number) source.get("consecutive_failures")).intValue();
            Duration interval = Duration.ofSeconds(((Number) source.get("interval_seconds")).longValue());
            Instant next = now.plus(failures < maxRetries ? retry : interval);
            if (Set.of("MOIS_DAILY_LIMIT","MOIS_RESULT_22","MOIS_HTTP_429").contains(code)) {
                ZoneId zone=ZoneId.of("Asia/Seoul");
                next=LocalDate.ofInstant(now,zone).plusDays(1).atStartOfDay(zone).toInstant();
            }
            if (retryAfter != null && retryAfter.isAfter(next)) next = retryAfter;
            db.update("""
                    update guidance_collection_source set attempt_token=null,last_status='FAILED',last_error=?,
                        consecutive_failures=?,next_attempt_at=? where source_key=?
                    """, code, Math.min(failures + 1, maxRetries + 1), next, claim.key());
            LOG.warn("Guidance collection source={} status=FAILED reason={}", claim.key(), code);
        });
    }

    private Instant retryAfter(OfficialHttp.HeadersReply reply) {
        if (reply.retryAfter().size() != 1) return null;
        String value = reply.retryAfter().getFirst();
        Instant now = clock.instant();
        try {
            if (value.matches("[0-9]{1,12}")) return now.plusSeconds(Long.parseLong(value));
            return ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
        } catch (DateTimeException invalid) {
            return null;
        }
    }

    private static Instant expiry(Map<String,Object> source, Instant now) {
        return now.plus(Duration.ofDays(((Number) source.get("retention_days")).longValue()));
    }

    private static String validator(String value, Object previous, int status, int limit) {
        if (value == null && status == 304) return (String) previous;
        return value != null && value.length() <= limit && value.chars().allMatch(c -> c >= 32 && c < 127) ? value : null;
    }

    static int[] changedOrdinals(String current, String previous) {
        var remaining = new HashMap<String,Integer>();
        if (!previous.isEmpty()) for (String text : RagChunkGroup.BOUNDARY.split(previous)) remaining.merge(text, 1, Integer::sum);
        var paragraphs = current.isEmpty() ? new String[0] : RagChunkGroup.BOUNDARY.split(current);
        return java.util.stream.IntStream.range(0, paragraphs.length)
                .filter(i -> remaining.merge(paragraphs[i], -1, Integer::sum) < 0).toArray();
    }

    @Override public void close() {
        if (http != null) http.close();
    }
}
