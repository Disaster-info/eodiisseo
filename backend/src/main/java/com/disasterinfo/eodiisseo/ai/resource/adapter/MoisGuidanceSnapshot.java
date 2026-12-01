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
record MoisGuidanceSnapshot(List<byte[]> pages,String hash,int count,List<Row> normalized) {
    static final Set<String> CATEGORIES=Set.of("01002","01003","01011");
    record Row(String id,String subcategory,String title,String text,String url) {}
    private static final String ENDPOINT="https://www.safetydata.go.kr/V2/api/DSSP-IF-20588";
    private static final JsonMapper JSON=JsonMapper.builder().build();

    static MoisGuidanceSnapshot collect(String category,String key,Duration timeout,GuidanceCollectionWorker.Fetch fetch,Runnable reserve){
        if(!CATEGORIES.contains(category))throw new CollectionFailure("MOIS_CATEGORY_INVALID");
        if(key==null||key.isBlank())throw new CollectionFailure("MOIS_API_KEY_REQUIRED");
        String encoded;
        try{
            encoded=URLEncoder.encode(java.net.URLDecoder.decode(key.replace("+","%2B"),StandardCharsets.UTF_8),StandardCharsets.UTF_8);
        }catch(IllegalArgumentException invalid){
            throw new CollectionFailure("MOIS_API_KEY_FORMAT");
        }
        var pages=new ArrayList<byte[]>();
        var rows=new ArrayList<String>();
        var normalized=new TreeMap<String,Row>();
        int total=-1;
        long bytes=0;
        for(int page=1;page<=20;page++){
            reserve.run();
            var reply=fetch.get(URI.create(ENDPOINT+"?serviceKey="+encoded+"&returnType=json&pageNo="+page+"&numOfRows=100&safety_cate="+category),timeout,null,null);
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
            int count=integer(document,"totalCount");
            if(count<=0||count>2000||(total>=0&&total!=count)||integer(document,"pageNo")!=page
                    || integer(document,"numOfRows")!=100)
                throw new CollectionFailure("MOIS_PAGING_INVALID");
            total=count;
            var body=document.path("body");
            if(!body.isArray()||body.size()!=Math.min(100,total-rows.size()))throw new CollectionFailure("MOIS_PAGING_INVALID");
            for(var row:body){
                if(!row.isObject()||!"01".equals(row.path("safety_cate1").asText())
                        || !category.equals(row.path("safety_cate2").asText()))throw new CollectionFailure("MOIS_CATEGORY_MISMATCH");
                String canonical=JSON.writeValueAsString(canonical(row));
                rows.add(canonical);
                String id=OfficialGuidanceImporter.sha(canonical.getBytes(StandardCharsets.UTF_8));
                normalized.putIfAbsent(id,new Row(id,value(row,"safety_cate3"),value(row,"safety_cate_nm3"),
                        value(row,"actRmks"),sourceUrl(value(row,"contentsUrl"))));
            }
            pages.add(raw);
            if(rows.size()==total){
                rows.sort(Comparator.naturalOrder());
                return new MoisGuidanceSnapshot(List.copyOf(pages),OfficialGuidanceImporter.sha(
                        JSON.writeValueAsBytes(rows)),total,List.copyOf(normalized.values()));
            }
        }
        throw new CollectionFailure("MOIS_PAGING_INVALID");
    }

    private static int integer(tools.jackson.databind.JsonNode node,String key){
        var value=node.path(key);
        if(!value.isIntegralNumber()&&!value.isTextual())return -1;
        try{return Integer.parseInt(value.asText());}catch(NumberFormatException invalid){return -1;}
    }

    private static String value(tools.jackson.databind.JsonNode node,String key){
        var value=node.path(key);
        return value.isTextual()&&!value.asText().isBlank()?value.asText().strip():null;
    }

    private static String sourceUrl(String url){
        if(url==null)return null;
        try{return OfficialGuidanceImporter.officialUri(url).toString();}
        catch(IllegalArgumentException invalid){return null;}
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
