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
        when(provider.warningDetails(eq("getWthrWrnMsg"),any(),any(),eq("108"),any()))
                .thenReturn(List.of(new CollectedRecord("detail",Map.of("stnId","108","tmFc","202611291600","tmSeq",1,"t4","변경 상세"))));
        when(provider.warningDetails(eq("getPwnCd"),any(),any(),eq("108"),any())).thenReturn(List.of());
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
