package com.disasterinfo.eodiisseo.ai.resource.adapter;

import com.disasterinfo.eodiisseo.disaster.collection.CollectionFailure;
import com.disasterinfo.eodiisseo.disaster.collection.OfficialHttp;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MoisGuidanceSnapshotTest {
    @Test void preservesPagesAndDeduplicatesSnapshotsByContents(){
        var calls=new AtomicInteger();
        var snapshot=MoisGuidanceSnapshot.collect("01011","test",Duration.ofSeconds(2),(uri,t,e,m)->{
            assertEquals("www.safetydata.go.kr",uri.getHost());
            assertTrue(uri.getRawQuery().contains("safety_cate=01011"));
            boolean second=uri.getRawQuery().contains("pageNo=2");
            String empty="{\"safety_cate1\":\"01\",\"safety_cate2\":\"01011\",\"contentsUrl\":\"https://example.invalid/x\"}";
            String guidance="{\"safety_cate1\":\"01\",\"safety_cate2\":\"01011\",\"actRmks\":\"  fixture  \"}";
            return page(second?2:1,101,second?empty:String.join(",",java.util.Collections.nCopies(100,guidance)));
        },calls::incrementAndGet);
        assertEquals(2,calls.get());
        assertEquals(101,snapshot.count());
        assertEquals(2,snapshot.pages().size());
        assertTrue(snapshot.hash().matches("[a-f0-9]{64}"));
        assertEquals(2,snapshot.normalized().size());
        assertEquals(1,snapshot.normalized().stream().filter(r->"fixture".equals(r.text())).count());
        assertTrue(snapshot.normalized().stream().allMatch(r->r.url()==null));
    }

    @Test void safeCodesRejectAccessDenialAndPageDrift(){
        var denied=assertThrows(CollectionFailure.class,()->MoisGuidanceSnapshot.collect("01002","test",Duration.ofSeconds(2),
                (uri,t,e,m)->reply("{\"header\":{\"resultCode\":\"20\",\"resultMsg\":\"private\"}}"),()->{}));
        assertEquals("MOIS_RESULT_20",denied.code());
        assertEquals("MOIS_PAGING_INVALID",assertThrows(CollectionFailure.class,
                ()->MoisGuidanceSnapshot.collect("01002","test",Duration.ofSeconds(2),(uri,t,e,m)->page(2,1,"{}"),()->{})).code());
        assertEquals("MOIS_CATEGORY_MISMATCH",assertThrows(CollectionFailure.class,
                ()->MoisGuidanceSnapshot.collect("01002","test",Duration.ofSeconds(2),
                        (uri,t,e,m)->page(1,1,"{\"safety_cate1\":\"01\",\"safety_cate2\":\"01003\"}"),()->{})).code());
    }

    private static OfficialHttp.HeadersReply page(int page,int count,String rows){
        return reply("{\"header\":{\"resultCode\":\"00\"},\"pageNo\":"+page+",\"numOfRows\":100,\"totalCount\":"+count+",\"body\":["+rows+"]}");
    }
    private static OfficialHttp.HeadersReply reply(String body){
        return new OfficialHttp.HeadersReply(200,body.getBytes(StandardCharsets.UTF_8),List.of());
    }
}
