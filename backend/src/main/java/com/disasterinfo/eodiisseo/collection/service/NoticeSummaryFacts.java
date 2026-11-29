package com.disasterinfo.eodiisseo.collection.service;

import com.disasterinfo.eodiisseo.collection.domain.KmaEarthquakeNotice;
import java.util.*;
import tools.jackson.databind.JsonNode;

/** Only server-rendered source facts can be returned, even if the model emits malicious text. */
public final class NoticeSummaryFacts {
    private NoticeSummaryFacts(){}

    public static List<String> from(String source,JsonNode payload,JsonNode bulletin,JsonNode codes){
        var facts=new LinkedHashSet<String>();
        add(facts,"발표시각(KST)",payload,"tmFc");
        if("KMA_EARTHQUAKE".equals(source)){
            add(facts,"발생시각(KST)",payload,"tmEqk");
            add(facts,"규모",payload,"mt");
            add(facts,"깊이(km)",payload,"dep");
            add(facts,"발생지역",payload,"loc");
            add(facts,"진앙 위도",payload,"lat");
            add(facts,"진앙 경도",payload,"lon");
            String impact=KmaEarthquakeNotice.impact(payload.path("rem").asText(""));
            facts.add("국내 영향: "+switch(impact){
                case "EXPLICITLY_NONE"->"없음(공식 발표)";
                case "EXPLICITLY_REPORTED"->"있음(공식 발표)";
                default->"공식 발표에서 확인되지 않음";
            });
            add(facts,"참고사항",payload,"rem");
            add(facts,"수정사항",payload,"cor");
        }else{
            add(facts,"발표 제목",payload,"title");
            for(var code:codes){
                var line=new LinkedHashSet<String>();
                add(line,"공식 특보구역",code,"areaName");
                add(line,"특보구역코드",code,"areaCode");
                label(line,"특보 종류",code,"warnVar",Map.ofEntries(Map.entry("1","강풍"),Map.entry("2","호우"),
                        Map.entry("3","한파"),Map.entry("4","건조"),Map.entry("5","폭풍해일"),Map.entry("6","풍랑"),
                        Map.entry("7","태풍"),Map.entry("8","대설"),Map.entry("9","황사"),Map.entry("12","폭염")));
                label(line,"강도",code,"warnStress",Map.of("0","주의보","1","경보"));
                label(line,"발표 상태",code,"command",Map.of("1","발표","2","해제","3","연장","6","정정","7","변경발표","8","변경해제"));
                label(line,"취소 상태",code,"cancel",Map.of("0","정상","1","취소"));
                time(line,"발효시각(KST)",code,"startTime");
                time(line,"해제시각(KST)",code,"endTime");
                time(line,"전체 해제시각(KST)",code,"allEndTime");
                if(!line.isEmpty())facts.add(String.join(" | ",line));
            }
            add(facts,"통보문 해당구역",bulletin,"t2");
            add(facts,"통보문 발효시각",bulletin,"t3");
            add(facts,"통보문 내용",bulletin,"t4");
            add(facts,"통보문 참고사항",bulletin,"other");
        }
        if(facts.isEmpty())facts.add("요약할 수 있는 공식 발표 필드가 없습니다.");
        return List.copyOf(facts);
    }

    static String render(List<String> facts,JsonNode indices){
        if(!indices.isArray()||indices.size()!=facts.size())throw new IllegalArgumentException("Invalid fact selection");
        var ordered=new ArrayList<String>();
        var used=new HashSet<Integer>();
        for(var item:indices){
            int i=item.asInt(-1);
            if(!item.isIntegralNumber()||!item.canConvertToInt()||i<0||i>=facts.size()||!used.add(i))
                throw new IllegalArgumentException("Invalid fact selection");
            ordered.add(facts.get(i));
        }
        return String.join("\n",ordered);
    }

    private static void add(Set<String> target,String label,JsonNode row,String field){
        String text=row.path(field).asText("");
        if(!text.isBlank())target.add(label+": "+text);
    }
    private static void time(Set<String> target,String label,JsonNode row,String field){
        if(!"0".equals(row.path(field).asText()))add(target,label,row,field);
    }
    private static void label(Set<String> target,String label,JsonNode row,String field,Map<String,String> labels){
        String code=row.path(field).asText("");
        if(!code.isBlank())target.add(label+": "+labels.getOrDefault(code,"공식 코드 "+code));
    }
}
