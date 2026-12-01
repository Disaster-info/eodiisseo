package com.disasterinfo.eodiisseo.ai.resource.adapter;

import com.disasterinfo.eodiisseo.auth.repository.OwnedDatabase;
import com.disasterinfo.eodiisseo.disaster.collection.OfficialHttp;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.scheduling.annotation.EnableScheduling;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="EODIISSEO_GUIDANCE_COLLECTION_DB_TEST",matches="true")
class GuidanceCollectionPostgresTest {
    private static final String LOCAL = "jdbc:postgresql://127.0.0.1:55433/";
    private static final String KEY = "SAFEKOREA_EARTHQUAKE";
    private JdbcTemplate admin;
    private String database;
    private OwnedDatabase db;
    private DriverManagerDataSource dataSource;
    private DataSourceTransactionManager manager;
    private JdbcOfficialResourceStore store;
    private final Clock clock = Clock.systemUTC();

    @Configuration(proxyBeanMethods=false)
    @EnableScheduling
    static class Scheduling {}

    @BeforeEach void migrate() {
        admin = new JdbcTemplate(new DriverManagerDataSource(LOCAL+"postgres","eodiisseo_audit",""));
        database = "guidance_test_"+UUID.randomUUID().toString().replace("-","");
        admin.execute("create database "+database);
        dataSource = new DriverManagerDataSource(LOCAL+database,"eodiisseo_audit","");
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration","classpath:db/owned-runtime").load().migrate();
        db = new OwnedDatabase(new JdbcTemplate(dataSource));
        manager = new DataSourceTransactionManager(dataSource);
        store = new JdbcOfficialResourceStore(Optional.of(dataSource));
        db.update("update guidance_collection_source set enabled=true where source_key=?",KEY);
    }

    @AfterEach void removeCreatedDatabase() {
        if (admin != null && database != null && database.matches("guidance_test_[0-9a-f]{32}"))
            admin.execute("drop database "+database+" with (force)");
    }

    @Test void firstRunRestartUnchangedChangedAndTransientFailure() {
        var reply = new AtomicReference<>(html("stable","old paragraph","first"));
        var validator = new AtomicReference<String>();
        GuidanceCollectionWorker.Fetch fetch = (uri, timeout, etag, modified) -> {
            validator.set(etag);
            return reply.get();
        };

        try (var worker = worker(fetch)) { worker.poll(); }
        UUID first = (UUID) state().get("current_resource_id");
        assertNotNull(first);
        assertEquals("PENDING_REVIEW",state().get("last_status"));
        assertEquals(2,state().get("new_paragraphs"));
        assertEquals(0,db.count("select count(*) from ai_resource_review where resource_id=?",first));

        try (var restarted = worker(fetch)) {
            restarted.poll();
            assertNull(validator.get());
            due();
            reply.set(new OfficialHttp.HeadersReply(304,new byte[0],List.of(),List.of(),null,null));
            restarted.poll();
            assertEquals("\"first\"",validator.get());
            assertEquals("NOT_MODIFIED",state().get("last_status"));

            due();
            reply.set(html("stable","old paragraph","chrome-only"));
            restarted.poll();
            assertEquals(first,state().get("current_resource_id"));
            assertEquals(1,db.count("select count(*) from guidance_collection_revision"));
            assertEquals(2,db.count("select count(*) from guidance_collection_raw"));

            due();
            reply.set(html("stable","new paragraph","second"));
            restarted.poll();
            UUID second = (UUID) state().get("current_resource_id");
            assertNotEquals(first,second);
            assertEquals(1,state().get("new_paragraphs"));
            assertEquals(1,state().get("removed_paragraphs"));
            assertEquals(2,db.count("select count(*) from guidance_collection_revision"));
            assertNotNull(db.one("select superseded_at from owned_resource_import where resource_id=?",first).get("superseded_at"));

            due();
            var before = state().get("last_success_at");
            reply.set(new OfficialHttp.HeadersReply(429,new byte[0],List.of("3600")));
            restarted.poll();
            assertEquals("RATE_LIMITED",state().get("last_error"));
            assertEquals(before,state().get("last_success_at"));
            assertEquals(second,state().get("current_resource_id"));
            assertTrue(OwnedDatabase.instant(state().get("next_attempt_at")).isAfter(clock.instant().plusSeconds(3500)));

            due();
            reply.set(new OfficialHttp.HeadersReply(410,new byte[0],List.of()));
            restarted.poll();
            assertEquals("RETIRED",state().get("last_status"));
            assertEquals(false,state().get("enabled"));
            assertNotNull(db.one("select superseded_at from owned_resource_import where resource_id=?",second).get("superseded_at"));
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named="EODIISSEO_GUIDANCE_COLLECTION_LIVE_TEST",matches="true")
    void collectsActualOfficialPagesIntoReviewQueue() throws InterruptedException {
        db.update("update guidance_collection_source set enabled=true where method='HTML'");
        try (var spring = new AnnotationConfigApplicationContext()) {
            spring.getEnvironment().getPropertySources().addFirst(new org.springframework.core.env.MapPropertySource(
                    "test", Map.of("EODIISSEO_GUIDANCE_COLLECTION_ENABLED","true")));
            spring.register(Scheduling.class);
            spring.registerBean(GuidanceCollectionWorker.class, () -> worker(null));
            spring.refresh();
            long deadline = System.nanoTime() + Duration.ofSeconds(55).toNanos();
            while (db.count("""
                    select count(*) from guidance_collection_source where enabled and
                        last_status in ('PENDING_REVIEW','FAILED','RETIRED')
                    """) < 3 && System.nanoTime() < deadline) {
                Thread.sleep(200);
            }
        }
        var rows = db.rows("""
                select source_key,last_status,last_error from guidance_collection_source where enabled order by source_key
                """);
        assertEquals(3,rows.size());
        rows.forEach(row -> assertEquals("PENDING_REVIEW",row.get("last_status"),row.toString()));
        assertEquals(3,db.count("select count(*) from guidance_collection_raw"));
        assertEquals(3,db.count("select count(*) from guidance_collection_revision"));
        assertEquals(0,db.count("select count(*) from ai_resource_review"));
    }

    private GuidanceCollectionWorker worker(GuidanceCollectionWorker.Fetch fetch) {
        return new GuidanceCollectionWorker(db,store,manager,clock,5000,15000,60000,2,fetch);
    }

    @Test void archiveSnapshotIsIdempotentAndQuotaSurvivesNewWorker(){
        String source="MOIS_NATURAL_GUIDANCE_API_01011";
        db.update("update guidance_collection_source set enabled=(source_key=?)",source);
        GuidanceCollectionWorker.Fetch response=(uri,t,e,m)->new OfficialHttp.HeadersReply(200,
                "{\"header\":{\"resultCode\":\"00\"},\"pageNo\":1,\"numOfRows\":100,\"totalCount\":1,\"body\":[{\"safety_cate1\":\"01\",\"safety_cate2\":\"01011\",\"actRmks\":\"fixture\"}]}"
                        .getBytes(StandardCharsets.UTF_8),List.of());
        for(int i=0;i<3;i++){
            db.update("update guidance_collection_source set next_attempt_at=now() where source_key=?",source);
            try(var worker=worker(response)){
                org.springframework.test.util.ReflectionTestUtils.setField(worker,"environment",
                        new org.springframework.mock.env.MockEnvironment()
                                .withProperty("SAFETYDATA_NATURAL_GUIDANCE_KEY","test")
                                .withProperty("EODIISSEO_GUIDANCE_MOIS_DAILY_LIMIT","2"));
                worker.poll();
            }
        }
        assertEquals(1,db.count("select count(*) from guidance_api_snapshot"));
        assertEquals(1,db.count("select count(*) from guidance_api_snapshot_page"));
        assertEquals(1,db.count("select count(*) from guidance_api_normalized_row where review_status='RIGHTS_REVIEW_PENDING'"));
        assertEquals(2,db.count("select calls from guidance_api_daily_usage where source_key='MOIS_NATURAL_GUIDANCE_API'"));
        assertEquals(0,db.count("select count(*) from guidance_collection_revision where source_key=?",source));
        assertEquals("MOIS_DAILY_LIMIT",db.one("select last_error from guidance_collection_source where source_key=?",source).get("last_error"));
    }

    @Test void categoryFailureDoesNotReplaceItsLastSnapshotOrBlockOtherCategories(){
        db.update("update guidance_collection_source set enabled=source_key like 'MOIS_NATURAL_GUIDANCE_API_01%'");
        var failed=new java.util.concurrent.atomic.AtomicBoolean();
        GuidanceCollectionWorker.Fetch reply=(uri,t,e,m)->{
            String actual=uri.getQuery().replaceFirst(".*safety_cate=","");
            String responseCategory=failed.get()&&actual.equals("01002")?"01003":actual;
            String body="""
                    {"header":{"resultCode":"00"},"pageNo":1,"numOfRows":100,"totalCount":1,
                     "body":[{"safety_cate1":"01","safety_cate2":"%s","actRmks":"fixture"}]}
                    """.formatted(responseCategory);
            return new OfficialHttp.HeadersReply(200,body.getBytes(StandardCharsets.UTF_8),List.of());
        };
        try(var worker=worker(reply)){
            org.springframework.test.util.ReflectionTestUtils.setField(worker,"environment",
                    new org.springframework.mock.env.MockEnvironment().withProperty("SAFETYDATA_NATURAL_GUIDANCE_KEY","fixture"));
            worker.poll();
            assertEquals(3,db.count("select count(*) from guidance_api_snapshot"));
            var before=db.one("select body_sha256 from guidance_collection_source where source_key='MOIS_NATURAL_GUIDANCE_API_01002'");
            failed.set(true);
            db.update("update guidance_collection_source set next_attempt_at=now() where enabled");
            worker.poll();
            var after=db.one("select body_sha256,last_error from guidance_collection_source where source_key='MOIS_NATURAL_GUIDANCE_API_01002'");
            assertEquals(before.get("body_sha256"),after.get("body_sha256"));
            assertEquals("MOIS_CATEGORY_MISMATCH",after.get("last_error"));
            assertEquals(3,db.count("select count(*) from guidance_api_snapshot"));
            assertEquals(2,db.count("select count(*) from guidance_collection_source where last_status='NORMALIZED_PENDING_RIGHTS'"));
        }
    }

    private Map<String,Object> state() {
        return db.one("select * from guidance_collection_source where source_key=?",KEY);
    }

    private void due() {
        db.update("update guidance_collection_source set next_attempt_at=now() where source_key=?",KEY);
    }

    private static OfficialHttp.HeadersReply html(String first, String second, String revision) {
        byte[] raw = ("<html><body><div>"+revision+"</div><div id=\"content_area\"><p>"+first
                +"</p><p>"+second+"</p></div></body></html>").getBytes(StandardCharsets.UTF_8);
        return new OfficialHttp.HeadersReply(200,raw,List.of(),List.of("text/html; charset=UTF-8"),"\""+revision+"\"",null);
    }
}
