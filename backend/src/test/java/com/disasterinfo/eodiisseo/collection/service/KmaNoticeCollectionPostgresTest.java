package com.disasterinfo.eodiisseo.collection.service;

import com.disasterinfo.eodiisseo.auth.exception.ApiProblem;
import com.disasterinfo.eodiisseo.ai.ollama.*;
import com.disasterinfo.eodiisseo.auth.repository.OwnedDatabase;
import com.disasterinfo.eodiisseo.collection.client.CollectionCallBudget;
import com.disasterinfo.eodiisseo.collection.client.PublicCollectionClient;
import com.disasterinfo.eodiisseo.collection.controller.OfficialNoticeController;
import com.disasterinfo.eodiisseo.collection.repository.CollectionRepository;
import com.disasterinfo.eodiisseo.collection.domain.CollectedRecord;
import com.disasterinfo.eodiisseo.disaster.service.*;
import java.time.*;
import java.net.URI;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

@EnabledIfEnvironmentVariable(named="EODIISSEO_KMA_NOTICE_DB_TEST",matches="true")
class KmaNoticeCollectionPostgresTest {
    @Test void completedEmptyAnnouncementWindowStaysFreshThrough420SecondsOnly() {
        var now=Instant.parse("2026-12-02T08:00:00Z");
        var clock=mock(Clock.class);
        when(clock.instant()).thenReturn(now);
        var notices=new OfficialNoticeController(db,json,clock);
        var incidents=new OfficialDisasterQueryService(db,clock,Duration.ofHours(24));
        UUID run=UUID.randomUUID();
        db.update("update data_source set active=true,collection_interval_minutes=5 where endpoint_key=?",EARTHQUAKE);
        db.update("""
                insert into collection_run(run_id,source_id,mode,started_at,finished_at,status,trigger_type)
                select ?,source_id,'LIVE',?,?,'SUCCESS','MANUAL' from data_source where endpoint_key=?
                """,run,now.minusSeconds(600),now,EARTHQUAKE);
        db.update("insert into collection_notice_window values(?,date '2026-12-01',date '2026-12-02')",run);
        for(int age:List.of(299,300,301,360,419,420,421,-1)){
            db.update("update collection_run set finished_at=? where run_id=?",now.minusSeconds(age),run);
            if(age>=0 && age<=420)assertEquals("LATEST",notices.list(EARTHQUAKE,0,20).get("dataStatus"),"age="+age);
            else assertEquals("OFFICIAL_NOTICE_STALE",assertThrows(ApiProblem.class,()->notices.list(EARTHQUAKE,0,20)).code());
            var reason=assertThrows(com.disasterinfo.eodiisseo.dashboard.DashboardException.class,
                    ()->incidents.verifiedList("EARTHQUAKE","OCCURRED",0,20)).reason().name();
            assertEquals(age>=0 && age<=420?"DISASTER_COVERAGE_UNVERIFIED":"DISASTER_COLLECTION_STALE",reason);
        }
        db.update("update collection_run set finished_at=? where run_id=?",now.minusSeconds(360),run);
        db.update("""
                insert into collection_run(run_id,source_id,mode,started_at,status,trigger_type)
                select ?,source_id,'LIVE',?,'RUNNING','SCHEDULED' from data_source where endpoint_key=?
                """,UUID.randomUUID(),now,EARTHQUAKE);
        assertEquals("LATEST",notices.list(EARTHQUAKE,0,20).get("dataStatus"));
        UUID broken=UUID.randomUUID();
        db.update("""
                insert into collection_raw_record
                select ?,source_id,'corrupt','{"tmFc":"202612021600"}'::jsonb,repeat('a',64),?,?
                from data_source where endpoint_key=?
                """,broken,now,now,EARTHQUAKE);
        assertEquals("OFFICIAL_NOTICE_COVERAGE_UNVERIFIED",
                assertThrows(ApiProblem.class,()->notices.list(EARTHQUAKE,0,20)).code());
        db.update("delete from collection_raw_record where record_id=?",broken);
        db.update("update collection_run set status='FAILED',finished_at=? where run_id=?",now,run);
        assertEquals("OFFICIAL_NOTICE_FAILED",assertThrows(ApiProblem.class,()->notices.list(EARTHQUAKE,0,20)).code());
        db.update("update collection_run set status='SUCCESS' where run_id=?",run);
        when(clock.instant()).thenReturn(Instant.parse("2026-12-02T15:00:00Z"));
        assertEquals("OFFICIAL_NOTICE_COVERAGE_UNVERIFIED",assertThrows(ApiProblem.class,()->notices.list(EARTHQUAKE,0,20)).code());
    }

    @Test void schedulerRechecksDueTimeUnderLockAndRespectsCompletionAndRetryRules() {
        var now=Instant.parse("2026-12-02T08:00:00Z");
        var clock=mock(Clock.class);
        when(clock.instant()).thenReturn(now);
        var repo=new CollectionRepository(db);
        var writer=new CollectionRecordWriter(db,json,mock(VerifiedIncidentService.class));
        var client=mock(com.disasterinfo.eodiisseo.collection.client.CollectionClient.class);
        when(client.configuredSources()).thenReturn(Set.of(EARTHQUAKE,WARNING));
        db.update("update data_source set active=true,collection_interval_minutes=5 where endpoint_key=?",EARTHQUAKE);
        db.update("update data_source set active=true,collection_interval_minutes=10 where endpoint_key=?",WARNING);
        when(client.fetch(anyString(),any())).thenReturn(List.of());
        var worker=new CollectionService(repo,client,writer,manager,clock,true);
        var restarted=new CollectionService(repo,client,writer,manager,clock,true);
        worker.enqueueDue();
        restarted.enqueueDue();
        assertEquals(2,db.count("select count(*) from collection_run"));
        worker.workOneDisaster();worker.workOneDisaster();
        when(clock.instant()).thenReturn(now.plusSeconds(299));
        restarted.enqueueDue();
        assertEquals(2,db.count("select count(*) from collection_run"));
        when(clock.instant()).thenReturn(now.plusSeconds(300));
        worker.enqueueDue();restarted.enqueueDue();
        assertEquals(3,db.count("select count(*) from collection_run"));
        when(client.fetch(eq(EARTHQUAKE),any())).thenThrow(new ApiProblem(502,"COLLECTION_PROVIDER_RATE_LIMITED","fixture"));
        restarted.workOneDisaster();
        when(clock.instant()).thenReturn(now.plusSeconds(600));
        restarted.enqueueDue();
        assertEquals(4,db.count("select count(*) from collection_run"));
        when(clock.instant()).thenReturn(now.plusSeconds(3900));
        restarted.enqueueDue();
        assertEquals(5,db.count("select count(*) from collection_run"));
        verify(client,times(3)).fetch(anyString(),any());
    }
    @Configuration(proxyBeanMethods=false)
    @EnableScheduling
    static class Scheduling {}
    private static final String LOCAL="jdbc:postgresql://127.0.0.1:55433/";
    private static final String WARNING="KMA_WARNING";
    private static final String EARTHQUAKE="KMA_EARTHQUAKE";
    private JdbcTemplate admin;
    private String database;
    private OwnedDatabase db;
    private DataSourceTransactionManager manager;
    private final ObjectMapper json=new ObjectMapper();

    @BeforeEach void setup(){
        admin=new JdbcTemplate(new DriverManagerDataSource(LOCAL+"postgres","eodiisseo_audit",""));
        database="notice_test_"+UUID.randomUUID().toString().replace("-","");
        admin.execute("create database "+database);
        var ds=new DriverManagerDataSource(LOCAL+database,"eodiisseo_audit","");
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();
        db=new OwnedDatabase(new JdbcTemplate(ds));
        manager=new DataSourceTransactionManager(ds);
    }

    @AfterEach void close(){
        if(database!=null&&database.matches("notice_test_[a-f0-9]{32}"))admin.execute("drop database "+database+" with (force)");
    }

    @Test void messageReadModelPreservesRawAndStagesOnlyFirstFreshAnnouncements() throws Exception {
        String endpoint = "SAFETYDATA_DISASTER_MESSAGE";
        UUID source = (UUID) db.one("select source_id from data_source where endpoint_key=?", endpoint).get("source_id");
        Instant first = Instant.parse("2026-11-29T10:00:00Z");
        Instant next = first.plusSeconds(600);
        var clock = Clock.fixed(next, ZoneOffset.UTC);
        var writer = new CollectionRecordWriter(db, json, mock(VerifiedIncidentService.class));
        var intake = new AnnouncementAlertIntake(db);
        UUID baseline = UUID.randomUUID(), current = UUID.randomUUID();
        db.update("insert into collection_run(run_id,source_id,mode,started_at,status,trigger_type) values(?,?,'LIVE',?,'RUNNING','SCHEDULED')",baseline,source,first);
        var original = new CollectedRecord("9001", Map.of("SN","9001","CRT_DT","2026/11/29 18:59:00",
                "DST_SE_NM","산불","RCPTN_RGN_ID","11110, 11140","MSG_CN","첫 문장\n  원문  "));
        writer.save(source,endpoint,List.of(original),first);
        intake.stage(source,endpoint,baseline,first);
        assertEquals(0, db.count("select count(*) from collection_announcement_alert_candidate"));
        db.update("update collection_run set status='SUCCESS',finished_at=? where run_id=?",first,baseline);
        db.update("insert into collection_run(run_id,source_id,mode,started_at,status,trigger_type) values(?,?,'LIVE',?,'RUNNING','SCHEDULED')",current,source,next);
        var change = new LinkedHashMap<>(original.payload());
        change.put("MSG_CN", "수정 후\n  공백  ");
        var fresh = new CollectedRecord("9002", Map.of("SN","9002","CRT_DT","2026-11-29 19:05:00",
                "DST_SE_NM","산불","RCPTN_RGN_ID","11140","MSG_CN","신규"));
        var old = new CollectedRecord("9003", Map.of("SN","9003","CRT_DT","2026-11-29 18:55:00",
                "DST_SE_NM","산불","RCPTN_RGN_ID","11140","MSG_CN","과거"));
        writer.save(source,endpoint,List.of(new CollectedRecord(original.key(),change),fresh,old),next);
        intake.stage(source,endpoint,current,next);
        intake.stage(source,endpoint,current,next);
        assertEquals(1, db.count("select count(*) from collection_announcement_alert_candidate"));
        assertEquals(0, db.count("select count(*) from disaster"));
        var reader = new DisasterMessageReader(db,json,clock);
        var controller = new com.disasterinfo.eodiisseo.collection.controller.DisasterMessageController(reader);
        var http = MockMvcBuilders.standaloneSetup(controller).build();
        var result = http.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .get("/api/v1/disasters/disaster-messages").param("disasterType","산불").param("recipientRegionId","11140")
                .param("fromDay","2026-11-29").param("size","1")).andReturn().getResponse();
        assertEquals(200,result.getStatus());
        var page = json.readTree(result.getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
        assertTrue(page.path("hasNext").asBoolean());
        assertEquals("9002", page.path("messages").get(0).path("announcementKey").asText());
        UUID id=(UUID) db.one("select record_id from collection_raw_record where source_record_key='9001'").get("record_id");
        var detail = http.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .get("/api/v1/disasters/disaster-messages/{id}",id)).andReturn().getResponse();
        var decoded = json.readTree(detail.getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
        assertEquals(2,decoded.path("revision").asInt());
        assertEquals(change.get("MSG_CN"), decoded.path("officialPayload").path("MSG_CN").asText());
        assertEquals(2,db.count("select count(*) from collection_raw_revision where record_id=?",id));
        assertEquals("NOT_STARTED", ((Map<?,?>) new com.disasterinfo.eodiisseo.dashboard.OfficialDashboardFeeds(
                new OfficialNoticeController(db,json,clock),reader,new WildfireRiskReader(db,json,clock))
                .read().get("earthquakes")).get("dataStatus"));
    }

    @Test void aLateRegisteredMessageCanBecomeAnAlertCandidateAfterActivation() {
        String endpoint="SAFETYDATA_DISASTER_MESSAGE";
        UUID source=(UUID)db.one("select source_id from data_source where endpoint_key=?",endpoint).get("source_id");
        Instant start=Instant.parse("2026-11-29T10:00:00Z");
        UUID run=UUID.randomUUID();
        db.update("insert into collection_run(run_id,source_id,mode,started_at,finished_at,status,trigger_type) values(?,?,'LIVE',?,?,'SUCCESS','SCHEDULED')",
                run,source,start,start.plusSeconds(600));
        var intake=new AnnouncementAlertIntake(db);
        intake.stage(source,endpoint,run,start);
        Instant detected=start.plusSeconds(900);
        var writer=new CollectionRecordWriter(db,json,mock(VerifiedIncidentService.class));
        var row=new CollectedRecord("delayed",Map.of("SN","delayed","CRT_DT","2026/11/29 19:02:00",
                "REG_YMD","2026/11/29 19:12:01.123456789","MSG_CN","SYNTHETIC delayed notice"));
        writer.save(source,endpoint,List.of(row),detected);
        intake.stage(source,endpoint,run,detected);
        intake.stage(source,endpoint,run,detected);
        assertEquals(1,db.count("select count(*) from collection_announcement_alert_candidate"));
    }

    @Test void allShelterProvidersKeepDistinctIdsAndRejectUnconfirmedCivilOperation() {
        var writer=new CollectionRecordWriter(db,json,mock(VerifiedIncidentService.class));
        var now=Instant.parse("2026-12-01T06:00:00Z");
        var record=new CollectedRecord("11110:7",Map.of("VT_ACMDFCLTY_NM","SYNTHETIC shelter","LA","37.5","LO","127.0",
                "USE_SE_CD","1","LAST_MODF_DT","2023-05-02 14:09:26.000"));
        for(String name:List.of("SAFETYDATA_EARTHQUAKE_SHELTER","SAFETYDATA_EARTHQUAKE_HOUSING","SAFETYDATA_VICTIM_HOUSING")) {
            UUID id=(UUID)db.one("select source_id from data_source where endpoint_key=?",name).get("source_id");
            writer.save(id,name,List.of(record),now);
        }
        UUID civil=(UUID)db.one("select source_id from data_source where endpoint_key='CIVIL_SHELTER'").get("source_id");
        var civilPayload=Map.<String,Object>of("FCLT_NM","SYNTHETIC civil","LAT_EPSG4326",37.5,
                "LOT_EPST4326",127.0,"FCLTLOC_GRND_UDGD","지하","OPER_STTS","사용중","RMV_YMD","",
                "LAST_MDFCN_PNT","20261201140000","DAT_UPDT_PNT","20261202140000");
        writer.save(civil,"CIVIL_SHELTER",List.of(new CollectedRecord(record.key(),civilPayload)),now);
        assertEquals(4,db.count("select count(distinct shelter_id) from shelter where active"));
        assertEquals(4,db.count("select count(distinct shelter_type) from shelter where active"));
        assertEquals(1,db.count("select count(*) from shelter where shelter_type='CIVIL_DEFENSE' and is_underground"));
        UUID original=com.disasterinfo.eodiisseo.common.util.UuidV5.of("SAFETYDATA:DSSP-IF-10943:"+record.key());
        assertEquals(1,db.count("select count(*) from shelter where shelter_id=?",original));
        assertEquals(Instant.parse("2023-05-02T05:09:26Z"),OwnedDatabase.instant(db.one("""
                select source_updated_at from shelter where shelter_type='EARTHQUAKE_TEMPORARY'
                """).get("source_updated_at")));
        assertEquals(Instant.parse("2026-12-01T05:00:00Z"),
                OwnedDatabase.instant(db.one("select source_updated_at from shelter where source_id=?",civil).get("source_updated_at")));
        assertEquals(2,db.count("select count(*) from shelter where source_updated_at is null"));
        var unknown=new HashMap<>(civilPayload);
        unknown.put("OPER_STTS","UNRECOGNIZED");
        writer.save(civil,"CIVIL_SHELTER",List.of(new CollectedRecord(record.key(),unknown)),now.plusSeconds(1));
        assertEquals(0,db.count("select count(*) from shelter where source_id=? and active",civil));
    }

    @Test void victimHousingWithoutUndergroundFieldIsVisibleAsFloodLimitationOnly() {
        String endpoint="SAFETYDATA_VICTIM_HOUSING";
        UUID source=(UUID)db.one("select source_id from data_source where endpoint_key=?",endpoint).get("source_id");
        UUID outdoor=(UUID)db.one("select source_id from data_source where endpoint_key='SAFETYDATA_EARTHQUAKE_SHELTER'").get("source_id");
        var writer=new CollectionRecordWriter(db,json,mock(VerifiedIncidentService.class));
        var tx=new org.springframework.transaction.support.TransactionTemplate(manager);
        Instant now=Instant.parse("2026-12-01T06:00:00Z");
        var victim=Map.<String,Object>of("ACMDFCLTY_SN",7,"ARCD","11110","LO",127.0,"LA",37.5,
                "VT_ACMDFCLTY_NM","시험 임시주거시설","DTL_ADRES","시험 주소","VT_ACMD_PSBL_NMPR",30);
        var outdoorRecord=new HashMap<>(victim);
        outdoorRecord.put("USE_SE_CD","1");
        tx.executeWithoutResult(status->{
            writer.save(source,endpoint,List.of(new CollectedRecord("11110:7",victim)),now);
            writer.save(outdoor,"SAFETYDATA_EARTHQUAKE_SHELTER",List.of(new CollectedRecord("11110:8",outdoorRecord)),now);
        });
        var repository=new com.disasterinfo.eodiisseo.shelter.repository.JdbcShelterRepository(new JdbcTemplate(manager.getDataSource()));
        var shelters=new com.disasterinfo.eodiisseo.shelter.ShelterService(mock(com.disasterinfo.eodiisseo.integration.safetydata.SafetydataClient.class),
                repository,new com.disasterinfo.eodiisseo.shelter.ShelterSearchProperties(1,1,5));
        var flood=shelters.findNearby(new com.disasterinfo.eodiisseo.shelter.dto.NearbyShelterRequest(37.5,127.0,null,
                com.disasterinfo.eodiisseo.shelter.dto.NearbyShelterRequest.Purpose.FLOOD));
        assertTrue(flood.shelters().isEmpty());
        assertTrue(flood.recommendationLimit().hasUnverifiedFacilities());
        assertEquals("UNDERGROUND_STATUS_UNVERIFIED",flood.recommendationLimit().reason());
        var legacy=shelters.findNearby(new com.disasterinfo.eodiisseo.shelter.dto.NearbyShelterRequest(37.5,127.0,null));
        assertEquals(1,legacy.shelters().size());
        assertEquals("EARTHQUAKE_OUTDOOR",legacy.shelters().getFirst().shelterType().name());
        assertEquals(now,legacy.shelters().getFirst().collectedAt());

        var invalid=new HashMap<>(victim);
        invalid.put("LA","invalid");
        tx.executeWithoutResult(status->writer.save(source,endpoint,List.of(new CollectedRecord("11110:7",invalid)),now.plusSeconds(1)));
        assertTrue(repository.findWithin(37.5,127,100).stream().noneMatch(s->s.type().name().equals("TEMPORARY_HOUSING")));
        assertEquals(2,db.count("""
                select count(*) from collection_raw_revision join collection_raw_record using(record_id)
                where source_id=?
                """,source));
    }

    @Test void sharedShelterBudgetKeepsMessageCapacityAndStopsOversizeSnapshot() {
        String shelter="SAFETYDATA_VICTIM_HOUSING", message="SAFETYDATA_DISASTER_MESSAGE";
        var env=new MockEnvironment().withProperty("COLLECTION_SAFETYDATA_DAILY_LIMIT","6")
                .withProperty("COLLECTION_SAFETYDATA_MESSAGE_RESERVE","3")
                .withProperty("COLLECTION_"+shelter+"_DAILY_LIMIT","3");
        var day=Instant.parse("2026-12-01T00:00:00Z");
        var budget=new CollectionCallBudget(db,Clock.fixed(day,ZoneOffset.UTC),env);
        budget.reserve("SAFETYDATA",shelter);
        assertEquals("COLLECTION_SHELTER_SNAPSHOT_EXCEEDS_DAILY_LIMIT",
                assertThrows(ApiProblem.class,()->budget.checkShelterSnapshot("SAFETYDATA",shelter,4)).code());
        assertEquals(1,db.count("select calls from collection_public_call_usage where quota_scope='SAFETYDATA'"));
        budget.checkShelterSnapshot("SAFETYDATA",shelter,3);
        budget.reserve("SAFETYDATA",shelter);
        budget.reserve("SAFETYDATA",shelter);
        assertThrows(ApiProblem.class,()->budget.reserve("SAFETYDATA",shelter));
        for(int i=0;i<3;i++) budget.reserve("SAFETYDATA",message);
        assertThrows(ApiProblem.class,()->budget.reserve("SAFETYDATA",message));
        var tomorrow=new CollectionCallBudget(db,Clock.fixed(day.plusSeconds(86400),ZoneOffset.UTC),env);
        tomorrow.reserve("SAFETYDATA",shelter);
        assertEquals("COLLECTION_SHELTER_SNAPSHOT_EXCEEDS_DAILY_LIMIT",
                assertThrows(ApiProblem.class,()->tomorrow.checkShelterSnapshot("SAFETYDATA",shelter,4)).code());
        assertEquals(7,db.count("select sum(calls) from collection_public_call_usage where quota_scope='SAFETYDATA'"));
    }

    @Test void completePlausibleShelterSnapshotWithholdsOnlyMissingFacilitiesOfSameSource() {
        String endpoint="SAFETYDATA_EARTHQUAKE_SHELTER";
        UUID source=(UUID)db.one("select source_id from data_source where endpoint_key=?",endpoint).get("source_id");
        UUID other=(UUID)db.one("select source_id from data_source where endpoint_key='SAFETYDATA_VICTIM_HOUSING'").get("source_id");
        var writer=new CollectionRecordWriter(db,json,mock(VerifiedIncidentService.class));
        var now=Instant.parse("2026-12-01T06:00:00Z");
        var fields=Map.<String,Object>of("VT_ACMDFCLTY_NM","fixture","LA",37.5,"LO",127.0,"USE_SE_CD","1");
        var rows=java.util.stream.IntStream.range(0,20).mapToObj(i->new CollectedRecord("11:"+i,fields)).toList();
        var tx=new org.springframework.transaction.support.TransactionTemplate(manager);
        tx.executeWithoutResult(status->{
            writer.save(source,endpoint,rows,now);
            writer.save(other,"SAFETYDATA_VICTIM_HOUSING",rows.subList(19,20),now);
        });
        assertThrows(ApiProblem.class,()->writer.requirePlausibleShelterSnapshot(source,UUID.randomUUID(),0));
        assertThrows(ApiProblem.class,()->writer.requirePlausibleShelterSnapshot(source,UUID.randomUUID(),18));
        tx.executeWithoutResult(status->{
            writer.requirePlausibleShelterSnapshot(source,UUID.randomUUID(),19);
            writer.save(source,endpoint,rows.subList(0,19),now.plusSeconds(1));
            writer.deactivateMissingShelters(source,endpoint,rows.subList(0,19));
        });
        assertEquals(19,db.count("select count(*) from shelter where source_id=? and active",source));
        assertEquals(1,db.count("select count(*) from shelter where source_id=? and active",other));
        assertEquals(21,db.count("select count(*) from collection_raw_revision"));
    }

    @Test void wildfireWithoutRowsRequiresAnExplicitRegionalReceipt() {
        UUID run=UUID.randomUUID();
        var now=Instant.parse("2026-12-01T06:00:00Z");
        db.update("update data_source set active=true where endpoint_key='FOREST_WILDFIRE_RISK'");
        db.update("""
                insert into collection_run(run_id,source_id,mode,started_at,finished_at,status,trigger_type)
                select ?,source_id,'LIVE',?,?,'SUCCESS','MANUAL' from data_source
                where endpoint_key='FOREST_WILDFIRE_RISK'
                """,run,now,now);
        db.update("insert into collection_wildfire_region_receipt values(?,?)",run,"41150");
        var reader=new WildfireRiskReader(db,json,Clock.fixed(now,ZoneOffset.UTC));
        assertEquals("NO_VALID_FORECAST",reader.latest("41150").get("dataStatus"));
        assertEquals("NOT_COLLECTED",reader.latest("51150").get("dataStatus"));
        db.update("update collection_run set status='FAILED' where run_id=?",run);
        assertEquals("FAILED",reader.latest("41150").get("dataStatus"));
    }

    @Test void urgentFeedsCommitWhileShelterCommitIsStillOpen() throws Exception {
        String shelter="SAFETYDATA_VICTIM_HOUSING";
        var urgent=List.of("KMA_EARTHQUAKE","KMA_WARNING","SAFETYDATA_DISASTER_MESSAGE");
        db.update("update data_source set active=true where endpoint_key in (?,?,?,?)",
                shelter,urgent.get(0),urgent.get(1),urgent.get(2));
        var client=mock(com.disasterinfo.eodiisseo.collection.client.CollectionClient.class);
        when(client.configuredSources()).thenReturn(Set.of(shelter,urgent.get(0),urgent.get(1),urgent.get(2)));
        when(client.fetch(anyString(),any())).thenReturn(List.of());
        var entered=new java.util.concurrent.CountDownLatch(1);
        var release=new java.util.concurrent.CountDownLatch(1);
        var writer=spy(new CollectionRecordWriter(db,json,mock(VerifiedIncidentService.class)));
        doAnswer(call->{
            int size=(Integer)call.callRealMethod();
            entered.countDown();
            assertTrue(release.await(15,java.util.concurrent.TimeUnit.SECONDS));
            return size;
        }).when(writer).save(any(),eq(shelter),anyList(),any());
        when(client.fetch(eq(shelter),any())).thenReturn(List.of(new CollectedRecord("11110:7",
                Map.of("VT_ACMDFCLTY_NM","합성 시설","LA",37.5,"LO",127.0))));
        var service=new CollectionService(new CollectionRepository(db),client,writer,manager,Clock.systemUTC(),true);
        var shelterRun=service.request(null,shelter,"LIVE",false).refreshRequestId();
        var pending=urgent.stream().map(endpoint->service.request(null,endpoint,"LIVE",false).refreshRequestId()).toList();
        try(var executor=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()){
            var isolated=executor.submit(service::workOneShelter);
            try {
                assertTrue(entered.await(10,java.util.concurrent.TimeUnit.SECONDS));
                var fast=executor.submit(()->pending.forEach(run->service.workOneDisaster()));
                long start=System.nanoTime();
                fast.get(8,java.util.concurrent.TimeUnit.SECONDS);
                System.out.printf("URGENT_FEEDS_WHILE_SHELTER_TX elapsed_ms=%.2f%n",(System.nanoTime()-start)/1e6);
                for (var run:pending) assertEquals("SUCCESS",db.one("select status from collection_run where run_id=?",run).get("status"));
                assertEquals("RUNNING",db.one("select status from collection_run where run_id=?",shelterRun).get("status"));
                assertEquals(0,db.count("select count(*) from shelter"));
            } finally {
                release.countDown();
            }
            isolated.get(5,java.util.concurrent.TimeUnit.SECONDS);
        }
        assertEquals("SUCCESS",db.one("select status from collection_run where run_id=?",shelterRun).get("status"));
        assertEquals(1,db.count("select count(*) from shelter where active"));
    }

    @Test @EnabledIfEnvironmentVariable(named="EODIISSEO_FOREST_RISK_LIVE_TEST", matches="true")
    void actualForestCountyDataIsPersistedAsForecastWithBudget() {
        var env=new MockEnvironment()
                .withProperty("FOREST_SERVICE_KEY",System.getenv("FOREST_SERVICE_KEY"))
                .withProperty("COLLECTION_FOREST_WILDFIRE_RISK_ENABLED","true")
                .withProperty("COLLECTION_FOREST_REGION_CODES","11110")
                .withProperty("COLLECTION_FOREST_WILDFIRE_RISK_DAILY_LIMIT","2");
        var clock=Clock.systemUTC();
        var client=new PublicCollectionClient(env,json,clock,new CollectionCallBudget(db,clock,env));
        String source="FOREST_WILDFIRE_RISK";
        var sourceId=(UUID)db.one("select source_id from data_source where endpoint_key=?",source).get("source_id");
        db.update("update data_source set active=true where source_id=?",sourceId);
        var writer=new CollectionRecordWriter(db,json,mock(VerifiedIncidentService.class));
        var collector=new CollectionService(new CollectionRepository(db),client,writer,manager,clock,true);
        var run=collector.request(null,source,"LIVE",false);
        collector.workOne();
        var result=db.one("select status,error_code,records_saved from collection_run where run_id=?",run.refreshRequestId());
        assertEquals("SUCCESS",result.get("status"),result.toString());
        assertTrue(((Number)result.get("records_saved")).intValue()>0);
        var risk=new WildfireRiskReader(db,json,clock).latest("11110");
        assertEquals("WILDFIRE_RISK_FORECAST",risk.get("classification"));
        assertEquals(1,((List<?>)risk.get("forecasts")).size());
        assertEquals(0,db.count("select count(*) from disaster"));
        System.out.println("FOREST_AUDIT saved="+result.get("records_saved")+" budget="
                +db.one("select calls from collection_public_call_usage where quota_scope=?",source).get("calls"));
    }

    @Test @EnabledIfEnvironmentVariable(named="EODIISSEO_DISASTER_MESSAGE_LIVE_TEST", matches="true")
    void actualMessageSnapshotUsesTheExistingWorkerAndReadModel() {
        String source="SAFETYDATA_DISASTER_MESSAGE";
        var env=new MockEnvironment()
                .withProperty("SAFETYDATA_DISASTER_MESSAGE_KEY",System.getenv("SAFETYDATA_DISASTER_MESSAGE_KEY"))
                .withProperty("COLLECTION_SAFETYDATA_DISASTER_MESSAGE_DAILY_LIMIT","2");
        var clock=Clock.systemUTC();
        var client=new PublicCollectionClient(env,json,clock,new CollectionCallBudget(db,clock,env));
        var writer=new CollectionRecordWriter(db,json,mock(VerifiedIncidentService.class));
        var collector=new CollectionService(new CollectionRepository(db),client,writer,manager,clock,true);
        var run=collector.request(null,source,"LIVE",false);
        collector.workOne();
        var result=db.one("select status,error_code,records_saved from collection_run where run_id=?",run.refreshRequestId());
        assertEquals("SUCCESS",result.get("status"),result.toString());
        var reader=new DisasterMessageReader(db,json,clock);
        var listing=reader.list(0,20,null,null,null,null);
        var messages=(List<?>) listing.get("messages");
        if(!messages.isEmpty() && messages.getFirst() instanceof Map<?,?> row)
            assertEquals(row,reader.detail((UUID)row.get("messageId")));
        assertEquals(0,db.count("select count(*) from disaster"));
        System.out.println("MESSAGE_AUDIT saved="+result.get("records_saved")+" listed="+messages.size());
    }

    @Test void latePriorityCapacityKeepsTheBasicReserveAndStaleRefreshUsesTheOldCap() {
        var env=new MockEnvironment().withProperty("COLLECTION_KMA_DAILY_LIMIT","1000")
                .withProperty("COLLECTION_KMA_BASIC_RESERVE","600")
                .withProperty("COLLECTION_KMA_PRIORITY_DETAIL_BUDGET_ENABLED","true");
        var clock=Clock.fixed(Instant.parse("2026-11-29T13:00:00Z"),ZoneOffset.UTC);
        db.update("insert into collection_public_call_usage values('KMA','2026-11-29',400,'{}')");
        var budget = new CollectionCallBudget(db,clock,env);
        assertThrows(ApiProblem.class, () -> budget.reserve("KMA","getPwnCd"));
        budget.reservePriorityDetail("KMA","getPwnCd");
        assertEquals(401, ((Number)db.one("select calls from collection_public_call_usage where quota_scope='KMA'").get("calls")).intValue());
    }

    @Test void persistedBudgetAndExplicitEmptyCoverage(){
        var env=new MockEnvironment().withProperty("COLLECTION_KMA_DAILY_LIMIT","1");
        var clock=Clock.fixed(Instant.parse("2026-11-29T13:00:00Z"),ZoneOffset.UTC);
        new CollectionCallBudget(db,clock,env).reserve("KMA",EARTHQUAKE);
        assertEquals("COLLECTION_DAILY_QUOTA_EXHAUSTED",
                assertThrows(ApiProblem.class,()->new CollectionCallBudget(db,clock,env).reserve("KMA",WARNING)).code());
        new CollectionCallBudget(db,Clock.offset(clock,Duration.ofDays(1)),env).reserve("KMA",WARNING);
        assertEquals(2,db.count("select count(*) from collection_public_call_usage"));

        var notices=new OfficialNoticeController(db,json,clock);
        assertEquals("OFFICIAL_NOTICE_NOT_STARTED",assertThrows(ApiProblem.class,()->notices.list(EARTHQUAKE,0,10)).code());
        UUID run=UUID.randomUUID();
        db.update("""
                insert into collection_run(run_id,source_id,mode,started_at,finished_at,status,trigger_type,records_received,records_saved)
                select ?,source_id,'LIVE',?,?,'SUCCESS','SCHEDULED',0,0 from data_source where endpoint_key=?
                """,run,clock.instant(),clock.instant(),EARTHQUAKE);
        assertEquals("OFFICIAL_NOTICE_COVERAGE_UNVERIFIED",
                assertThrows(ApiProblem.class,()->notices.list(EARTHQUAKE,0,10)).code());
        db.update("insert into collection_notice_window values(?,'2026-11-28','2026-11-29')",run);
        assertEquals(List.of(),notices.list(EARTHQUAKE,0,10).get("notices"));
        db.update("update collection_run set status='FAILED' where run_id=?",run);
        assertEquals("OFFICIAL_NOTICE_FAILED",assertThrows(ApiProblem.class,()->notices.list(EARTHQUAKE,0,10)).code());
    }

    @Test @EnabledIfEnvironmentVariable(named="EODIISSEO_KMA_NOTICE_LIVE_TEST",matches="true")
    void actualKmaListDetailAndCodePagesAreStoredWithoutCreatingDisasters() throws Exception {
        Clock clock=Clock.systemUTC();
        var env=new MockEnvironment();
        System.getenv().forEach(env::setProperty);
        env.setProperty("COLLECTION_KMA_WARNING_DETAILS_ENABLED","true");
        var client=new PublicCollectionClient(env,json,clock,new CollectionCallBudget(db,clock,env));
        var disasters=new DisasterService(db);
        var writer=new CollectionRecordWriter(db,json,new VerifiedIncidentService(db,disasters,
                new DisasterRuntimeEvents(db),Optional.empty()));
        var service=new CollectionService(new CollectionRepository(db),client,writer,manager,clock,true);
        ReflectionTestUtils.setField(service,"warningDetails",new WarningDetailCollector(db,client,json));
        var notices=new OfficialNoticeController(db,json,clock);
        for(String endpoint:List.of(EARTHQUAKE,WARNING)){
            var run=service.request(null,endpoint,"LIVE",false);
            service.workOne();
            var result=db.one("select status,records_saved,error_code from collection_run where run_id=?",run.refreshRequestId());
            assertEquals("SUCCESS",result.get("status"),result.toString());
            assertEquals("LATEST",notices.list(endpoint,0,100).get("dataStatus"));
            System.out.println(endpoint+" stored="+result.get("records_saved"));
            if(EARTHQUAKE.equals(endpoint)&&"true".equals(System.getenv("EODIISSEO_KMA_NOTICE_OLLAMA_TEST"))){
                var row=db.one("""
                        select record_id from collection_notice_summary_input where endpoint_key='KMA_EARTHQUAKE'
                        order by collected_at desc limit 1
                        """);
                assertNotNull(row,"Live Qwen test needs a recent official earthquake notice");
                UUID notice=(UUID)row.get("record_id");
                var settings=new OllamaSettings(URI.create("http://127.0.0.1:11434"),"qwen3-vl:4b-instruct",
                        Duration.ofSeconds(60),Duration.ofSeconds(5),Set.of("127.0.0.1"));
                try(var ollama=new OllamaChatClient(settings);var spring=new AnnotationConfigApplicationContext()){
                    assertEquals("PENDING",notices.summary(notice).get("status"));
                    spring.getEnvironment().getPropertySources().addFirst(new MapPropertySource("notice-test",
                            Map.of("COLLECTION_NOTICE_SUMMARY_ENABLED","true","COLLECTION_NOTICE_SUMMARY_POLL_MS","200")));
                    spring.register(Scheduling.class);
                    spring.registerBean(NoticeSummaryWorker.class,()->worker(clock,Optional.of(ollama)));
                    spring.refresh();
                    long deadline=System.nanoTime()+Duration.ofSeconds(65).toNanos();
                    while(notices.summary(notice).get("answerType")==null&&System.nanoTime()<deadline)Thread.sleep(150);
                    var summary=notices.summary(notice);
                    assertEquals("AI",summary.get("answerType"));
                    assertEquals("qwen3-vl:4b-instruct",summary.get("modelName"));
                    assertNotNull(summary.get("generatedAt"));
                    var response=MockMvcBuilders.standaloneSetup(notices).build()
                            .perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                                    .get("/api/v1/disasters/official-notices/{noticeId}/summary",notice))
                            .andReturn().getResponse();
                    assertEquals(200,response.getStatus());
                    assertEquals("AI",json.readTree(response.getContentAsString()).path("answerType").asText());
                    System.out.println("Official Qwen summary persisted revision="+summary.get("revision"));
                }
            }
        }
        assertEquals(0,db.count("select count(*) from disaster"));
        assertTrue(db.count("select count(*) from collection_warning_detail where bulletin is not null")>0);
        assertTrue(db.count("select count(*) from collection_warning_detail where jsonb_array_length(warning_codes)>0")>0);
        System.out.println("Warning detail rows="+db.count("select count(*) from collection_warning_detail")
                +" bulletin="+db.count("select count(*) from collection_warning_detail where bulletin is not null")
                +" with codes="+db.count("select count(*) from collection_warning_detail where jsonb_array_length(warning_codes)>0")
                +" calls="+db.one("select sum(calls) total from collection_public_call_usage").get("total"));
    }

    @Test void revisionDetailRefreshRetryAndLeaseRecovery(){
        Clock clock=Clock.systemUTC();
        UUID source=(UUID)db.one("select source_id from data_source where endpoint_key=?",WARNING).get("source_id");
        var provider=mock(PublicCollectionClient.class);
        when(provider.warningDetailsEnabled()).thenReturn(true);
        when(provider.warningDetailRefresh()).thenReturn(Duration.ofHours(6));
        var base=new CollectedRecord("202611:108:1",Map.of("stnId","108","tmFc","202611291600","tmSeq",1,"title","합성 특보 발표"));
        var writer=new CollectionRecordWriter(db,json,new VerifiedIncidentService(db,new DisasterService(db),
                new DisasterRuntimeEvents(db),Optional.empty()));
        writer.save(source,WARNING,List.of(base),clock.instant());
        UUID notice=(UUID)db.one("select record_id from collection_notice_summary_input").get("record_id");
        var controller=new OfficialNoticeController(db,json,clock);
        var ollama=mock(OllamaChatClient.class);
        when(ollama.isConfigured()).thenReturn(true);
        when(ollama.modelName()).thenReturn("qwen3-vl:4b-instruct");
        when(ollama.chatInBackground(anyString(),anyString(),anyMap(),any())).thenAnswer(call->{
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            var input=json.readTree(call.getArgument(1,String.class));
            var order=java.util.stream.IntStream.range(0,input.size()).boxed().toList();
            return new OllamaChatClient.Response(json.writeValueAsString(Map.of("order",order)),"qwen3-vl:4b-instruct",Duration.ZERO);
        });
        var worker=worker(clock,Optional.of(ollama));
        worker.poll();
        worker.poll();
        verify(ollama,times(1)).chatInBackground(anyString(),anyString(),anyMap(),any());
        assertEquals("AI",controller.summary(notice).get("answerType"));

        var collector=new WarningDetailCollector(db,provider,json);
        collector.save(source,List.of(new WarningDetailCollector.Detail(base.key(),base.payload(),Map.of("t4","첫 상세"),
                List.of())),clock.instant().minus(Duration.ofHours(7)));
        assertEquals("PENDING",controller.summary(notice).get("status"));
        worker.poll();
        String firstHash=(String)controller.summary(notice).get("detailContentHash");
        assertTrue(controller.summary(notice).get("summary").toString().contains("첫 상세"));
        when(provider.warningDetails(eq("getWthrWrnMsg"),any(),any(),eq("108"),anyBoolean(),any()))
                .thenReturn(List.of(new CollectedRecord("detail",Map.of("stnId","108","tmFc","202611291600","tmSeq",1,"t4","변경 상세"))));
        when(provider.warningDetails(eq("getPwnCd"),any(),any(),eq("108"),anyBoolean(),any())).thenReturn(List.of());
        collector.save(source,collector.fetch(source,List.of(base),()->{},clock.instant()),clock.instant());
        assertNotEquals(firstHash,controller.summary(notice).get("detailContentHash"));
        assertEquals("PENDING",controller.summary(notice).get("status"));
        worker(clock,Optional.empty()).poll();
        assertEquals("FALLBACK",controller.summary(notice).get("answerType"));
        assertEquals("RETRY",controller.summary(notice).get("status"));
        assertTrue(controller.summary(notice).get("summary").toString().contains("변경 상세"));

        db.update("""
                update collection_notice_summary set state='RUNNING',lease_token=?,lease_until=now()-interval '1 second'
                where state='RETRY'
                """,UUID.randomUUID());
        worker(clock,Optional.of(ollama)).poll();
        assertEquals("AI",controller.summary(notice).get("answerType"));
        assertEquals("COMPLETED",controller.summary(notice).get("status"));

        var change=new LinkedHashMap<>(base.payload());
        change.put("title","합성 변경 발표");
        writer.save(source,WARNING,List.of(new CollectedRecord(base.key(),change)),clock.instant());
        assertEquals(2,controller.summary(notice).get("revision"));
        assertEquals("PENDING",controller.summary(notice).get("status"));
        worker.poll();
        assertTrue(controller.summary(notice).get("summary").toString().contains("합성 변경 발표"));
        assertEquals(4,db.count("select count(*) from collection_notice_summary"));

        change.put("title","합성 최종 발표");
        writer.save(source,WARNING,List.of(new CollectedRecord(base.key(),change)),clock.instant());
        doReturn(new OllamaChatClient.Response("{\"order\":[0,0]}","qwen3-vl:4b-instruct",Duration.ZERO))
                .when(ollama).chatInBackground(anyString(),anyString(),anyMap(),any());
        new NoticeSummaryWorker(db,manager,json,clock,Optional.of(ollama),60000,1000,1).poll();
        assertEquals("FAILED",controller.summary(notice).get("status"));
        assertEquals("FALLBACK",controller.summary(notice).get("answerType"));
        assertTrue(controller.summary(notice).get("summary").toString().contains("합성 최종 발표"));
    }

    @Test void detailBudgetLeavesCapacityForBasicPages(){
        var env=new MockEnvironment().withProperty("COLLECTION_KMA_DAILY_LIMIT","3")
                .withProperty("COLLECTION_KMA_BASIC_RESERVE","2");
        var budget=new CollectionCallBudget(db,Clock.systemUTC(),env);
        budget.reserve("KMA","getWthrWrnMsg");
        assertThrows(ApiProblem.class,()->budget.reserve("KMA","getPwnCd"));
        budget.reserve("KMA",WARNING);
        budget.reserve("KMA",EARTHQUAKE);
        assertThrows(ApiProblem.class,()->budget.reserve("KMA",WARNING));
    }

    private NoticeSummaryWorker worker(Clock clock,Optional<OllamaChatClient> ollama){
        return new NoticeSummaryWorker(db,manager,json,clock,ollama,60000,1000,3);
    }
}
