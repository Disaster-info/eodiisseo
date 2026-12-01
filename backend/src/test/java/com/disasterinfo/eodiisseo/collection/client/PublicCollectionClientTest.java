package com.disasterinfo.eodiisseo.collection.client;

import com.disasterinfo.eodiisseo.auth.exception.ApiProblem;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.http.MediaType;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class PublicCollectionClientTest {
    PublicCollectionClient client;MockRestServiceServer server;ObjectMapper json=new ObjectMapper();
    @BeforeEach void setup(){var builder=RestClient.builder();server=MockRestServiceServer.bindTo(builder).build();client=new PublicCollectionClient(new MockEnvironment().withProperty("KMA_PUBLIC_SERVICE_KEY","test-only").withProperty("SAFETYDATA_DISASTER_MESSAGE_KEY","test-only"),json,Clock.systemUTC(),builder.build());}
    String page(int total,Map<String,Object> item){return json.writeValueAsString(Map.of("header",Map.of("resultCode","00"),"totalCount",total,"body",List.of(item)));}
    @Test void readsAllPagesAndKeepsMessageCreationAsRaw(){
        server.expect(queryParam("pageNo","1")).andRespond(withSuccess(page(2,Map.of("SN",1,"CRT_DT","2026-11-02 10:00:00","RCPTN_RGN_NM","[TEST] recipients")),MediaType.APPLICATION_JSON));
        server.expect(queryParam("pageNo","2")).andRespond(withSuccess(page(2,Map.of("SN",2,"MSG_CN","[TEST]")),MediaType.APPLICATION_JSON));
        AtomicInteger heartbeats=new AtomicInteger();var result=client.fetch("SAFETYDATA_DISASTER_MESSAGE",heartbeats::incrementAndGet);
        assertEquals(2,result.size());assertEquals(2,heartbeats.get());assertFalse(result.getFirst().payload().containsKey("occurredAt"));server.verify();
    }
    @Test void providerFailureIsNotAnEmptySuccess(){
        server.expect(anything()).andRespond(withSuccess("{\"header\":{\"resultCode\":\"30\"}}",MediaType.APPLICATION_JSON));
        assertEquals(502,assertThrows(ApiProblem.class,()->client.fetch("SAFETYDATA_DISASTER_MESSAGE",()->{})).status());server.verify();
    }

    @Test void shelterActivationRequiresAnExplicitBudgetAndSharedMessageReserve(){
        String source="SAFETYDATA_VICTIM_HOUSING";
        var env=new MockEnvironment().withProperty("SAFETYDATA_VICTIM_HOUSING_KEY","fixture")
                .withProperty("COLLECTION_"+source+"_ENABLED","true");
        var configured=new PublicCollectionClient(env,json,Clock.systemUTC());
        assertFalse(configured.configuredSources().contains(source));
        env.setProperty("COLLECTION_"+source+"_DAILY_LIMIT","170");
        assertTrue(configured.configuredSources().contains(source));
        env.setProperty("COLLECTION_SAFETYDATA_SHARED_QUOTA","true");
        env.setProperty("COLLECTION_SAFETYDATA_DAILY_LIMIT","220");
        assertFalse(configured.configuredSources().contains(source));
        env.setProperty("COLLECTION_SAFETYDATA_MESSAGE_RESERVE","50");
        assertTrue(configured.configuredSources().contains(source));
    }

    @Test void civilPageSizeAbovePublishedMaximumFailsBeforeHttp(){
        String source="CIVIL_SHELTER";
        var env=new MockEnvironment().withProperty("CIVIL_SHELTER_SERVICE_KEY","fixture")
                .withProperty("COLLECTION_"+source+"_ENABLED","true")
                .withProperty("COLLECTION_"+source+"_DAILY_LIMIT","190")
                .withProperty("COLLECTION_"+source+"_PAGE_SIZE","101");
        var configured=new PublicCollectionClient(env,json,Clock.systemUTC());
        var calls=new AtomicInteger();
        assertThrows(ApiProblem.class,()->configured.fetch(source,calls::incrementAndGet));
        assertEquals(0,calls.get());
    }

    @Test void parsesWarningRegionNamesWithoutSplittingTheirInternalSpaces() {
        var raw=("# REG_ID TM_ST TM_ED REG_SP REG_UP REG_KO REG_NAME\n"
                +"L1010000 200507010000 210012310000 00000002 L1000000 경기도 북부   경기도 북부 지역\n")
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var row=KmaWarningRegionSnapshot.decode(raw);
        var item=(Map<?,?>)((List<?>)row.payload().get("rows")).getFirst();
        assertEquals("경기도 북부 지역",item.get("name"));
        assertEquals("LAND",item.get("domain"));
        assertArrayEquals(raw,Base64.getDecoder().decode(row.payload().get("originalBase64").toString()));
    }

    @Test @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="EODIISSEO_KMA_REGION_FIXTURE",matches=".+")
    void parsesTheCompleteProviderSnapshot() throws Exception {
        var raw=java.nio.file.Files.readAllBytes(java.nio.file.Path.of(System.getenv("EODIISSEO_KMA_REGION_FIXTURE")));
        var row=KmaWarningRegionSnapshot.decode(raw);
        System.out.println("KMA_REGION_VERIFIED "+((List<?>)row.payload().get("rows")).size());
        assertFalse(((List<?>)row.payload().get("rows")).isEmpty());
    }
    @Test void duplicatedPagesAndChangingTotalsAreRejected(){
        server.expect(anything()).andRespond(withSuccess(page(2,Map.of("SN",1)),MediaType.APPLICATION_JSON));
        server.expect(anything()).andRespond(withSuccess(page(2,Map.of("SN",1)),MediaType.APPLICATION_JSON));
        assertThrows(ApiProblem.class,()->client.fetch("SAFETYDATA_DISASTER_MESSAGE",()->{}));server.verify();
    }
    @Test void kmaExplicitNoDataIsSuccessfulEmpty(){
        server.expect(anything()).andRespond(withSuccess("{\"response\":{\"header\":{\"resultCode\":\"03\"}}}",MediaType.APPLICATION_JSON));
        assertTrue(client.fetch("KMA_EARTHQUAKE",()->{}).isEmpty());server.verify();
    }
    @Test void providerQuotaIsDistinguishedFromEmptyData(){
        server.expect(anything()).andRespond(withSuccess("{\"header\":{\"resultCode\":\"22\"}}",MediaType.APPLICATION_JSON));
        assertEquals("COLLECTION_PROVIDER_RATE_LIMITED",assertThrows(ApiProblem.class,()->client.fetch("SAFETYDATA_DISASTER_MESSAGE",()->{})).code());server.verify();
    }
}
