package com.disasterinfo.eodiisseo.ai.resource.adapter;

import com.disasterinfo.eodiisseo.disaster.collection.CollectionFailure;
import com.disasterinfo.eodiisseo.disaster.collection.OfficialHttp;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import tools.jackson.databind.json.JsonMapper;

/** Archive transport and envelope validation. No guidance rows are promoted by this parser. */
record MoisGuidanceSnapshot(List<byte[]> pages,String hash,int count) {
    private static final String ENDPOINT="https://www.safetydata.go.kr/V2/api/DSSP-IF-20588";
    private static final JsonMapper JSON=JsonMapper.builder().build();

    static MoisGuidanceSnapshot collect(String key,Duration timeout,GuidanceCollectionWorker.Fetch fetch,Runnable reserve){
        if(key==null||key.isBlank())throw new CollectionFailure("MOIS_API_KEY_REQUIRED");
        String encoded;
        try{
            encoded=URLEncoder.encode(java.net.URLDecoder.decode(key.replace("+","%2B"),StandardCharsets.UTF_8),StandardCharsets.UTF_8);
        }catch(IllegalArgumentException invalid){
            throw new CollectionFailure("MOIS_API_KEY_FORMAT");
        }
        var pages=new ArrayList<byte[]>();
        var rows=new ArrayList<String>();
        int total=-1;
        long bytes=0;
        for(int page=1;page<=20;page++){
            reserve.run();
            var reply=fetch.get(URI.create(ENDPOINT+"?serviceKey="+encoded+"&returnType=json&pageNo="+page+"&numOfRows=100"),timeout,null,null);
            if(reply.status()!=200)throw new CollectionFailure("MOIS_HTTP_"+reply.status());
            byte[] raw=reply.body();
            bytes+=raw.length;
            if(bytes>8_388_608)throw new CollectionFailure("MOIS_SNAPSHOT_SIZE_LIMIT");
            tools.jackson.databind.JsonNode document;
            try{document=JSON.readTree(raw);}
            catch(RuntimeException notJson){
                // Gateway can report a two-digit error in XML. Never include its text or URI.
                var match=java.util.regex.Pattern.compile("<returnReasonCode>([0-9]{2})</returnReasonCode>")
                        .matcher(new String(raw,StandardCharsets.UTF_8));
                throw new CollectionFailure(match.find()?"MOIS_RESULT_"+match.group(1):"MOIS_INVALID_ENVELOPE");
            }
            if(document==null)throw new CollectionFailure("MOIS_INVALID_ENVELOPE");
            String code=document.path("header").path("resultCode").asText();
            if(!"00".equals(code))throw new CollectionFailure(code.matches("[0-9]{2}")?"MOIS_RESULT_"+code:"MOIS_INVALID_ENVELOPE");
            int count=document.path("totalCount").asInt(-1);
            if(count<0||count>2000||(total>=0&&total!=count)||document.path("pageNo").asInt(-1)!=page)
                throw new CollectionFailure("MOIS_PAGING_INVALID");
            total=count;
            var body=document.path("body");
            if(!body.isArray()||body.size()!=Math.min(100,total-rows.size()))throw new CollectionFailure("MOIS_PAGING_INVALID");
            for(var row:body){
                if(!row.isObject())throw new CollectionFailure("MOIS_INVALID_ROW");
                rows.add(JSON.writeValueAsString(canonical(row)));
            }
            pages.add(raw);
            if(rows.size()==total){
                rows.sort(Comparator.naturalOrder());
                return new MoisGuidanceSnapshot(List.copyOf(pages),OfficialGuidanceImporter.sha(
                        JSON.writeValueAsBytes(rows)),total);
            }
        }
        throw new CollectionFailure("MOIS_PAGING_INVALID");
    }

    private static Object canonical(tools.jackson.databind.JsonNode node){
        if(node.isArray()){
            var array=new ArrayList<Object>();
            node.forEach(item->array.add(canonical(item)));
            return array;
        }
        if(!node.isObject())return node;
        var sorted=new TreeMap<String,Object>();
        node.properties().forEach(entry->sorted.put(entry.getKey(),canonical(entry.getValue())));
        return sorted;
    }
}
