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
        var snapshot=MoisGuidanceSnapshot.collect("test",Duration.ofSeconds(2),(uri,t,e,m)->{
            assertEquals("www.safetydata.go.kr",uri.getHost());
            boolean second=uri.getRawQuery().contains("pageNo=2");
            return page(second?2:1,101,second?"{\"x\":1}":String.join(",",java.util.Collections.nCopies(100,"{\"x\":2}")));
        },calls::incrementAndGet);
        assertEquals(2,calls.get());
        assertEquals(101,snapshot.count());
        assertEquals(2,snapshot.pages().size());
        assertTrue(snapshot.hash().matches("[a-f0-9]{64}"));
    }

    @Test void safeCodesRejectAccessDenialAndPageDrift(){
        var denied=assertThrows(CollectionFailure.class,()->MoisGuidanceSnapshot.collect("test",Duration.ofSeconds(2),
                (uri,t,e,m)->reply("{\"header\":{\"resultCode\":\"20\",\"resultMsg\":\"private\"}}"),()->{}));
        assertEquals("MOIS_RESULT_20",denied.code());
        assertEquals("MOIS_PAGING_INVALID",assertThrows(CollectionFailure.class,
                ()->MoisGuidanceSnapshot.collect("test",Duration.ofSeconds(2),(uri,t,e,m)->page(2,1,"{}"),()->{})).code());
    }

    private static OfficialHttp.HeadersReply page(int page,int count,String rows){
        return reply("{\"header\":{\"resultCode\":\"00\"},\"pageNo\":"+page+",\"totalCount\":"+count+",\"body\":["+rows+"]}");
    }
    private static OfficialHttp.HeadersReply reply(String body){
        return new OfficialHttp.HeadersReply(200,body.getBytes(StandardCharsets.UTF_8),List.of());
    }
}
