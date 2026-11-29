package com.disasterinfo.eodiisseo.collection.controller;

import com.disasterinfo.eodiisseo.auth.exception.ApiProblem;
import com.disasterinfo.eodiisseo.auth.repository.OwnedDatabase;
import com.disasterinfo.eodiisseo.collection.domain.KmaEarthquakeNotice;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.ObjectMapper;

/** Official KMA publications are a separate read model from verified disaster incidents. */
@RestController @Profile("!test")
@RequestMapping("/api/v1/disasters/official-notices")
@Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
public class OfficialNoticeController {
    private static final Set<String> SOURCES=Set.of("KMA_EARTHQUAKE","KMA_WARNING");
    private static final ZoneId KOREA=ZoneId.of("Asia/Seoul");
    private final OwnedDatabase db;
    private final ObjectMapper json;
    private final Clock clock;

    public OfficialNoticeController(OwnedDatabase db,ObjectMapper json,Clock clock){
        this.db=db;this.json=json;this.clock=clock;
    }

    private static final String SELECT="""
            select r.record_id,s.endpoint_key,s.name,r.source_record_key,r.collected_at,r.payload::text payload,
                   v.revision_no,d.bulletin::text bulletin,d.warning_codes::text warning_codes
            from collection_raw_record r join data_source s using(source_id)
            join lateral (select revision_no,content_hash from collection_raw_revision where record_id=r.record_id
                          order by revision_no desc limit 1) v on v.content_hash=r.content_hash
            left join collection_warning_detail d on d.record_id=r.record_id and d.revision_no=v.revision_no
            where s.endpoint_key in ('KMA_EARTHQUAKE','KMA_WARNING')
            """;

    @GetMapping
    public Map<String,Object> list(@RequestParam String source,@RequestParam(defaultValue="0") int page,
                                   @RequestParam(defaultValue="20") int size){
        if(!SOURCES.contains(source)||page<0||size<1||size>100)throw ApiProblem.bad("Invalid official notice query.");
        Instant now=clock.instant();
        LocalDate day=LocalDate.ofInstant(now,KOREA);
        String from=day.minusDays(1).format(DateTimeFormatter.BASIC_ISO_DATE);
        String to=day.plusDays(1).format(DateTimeFormatter.BASIC_ISO_DATE);
        var notices=db.rows(SELECT+"""
                 and s.endpoint_key=? and (r.payload->>'tmFc')>=? and (r.payload->>'tmFc')<?
                 order by (r.payload->>'tmFc') desc,r.record_id desc limit ? offset ?
                """,source,from,to,size,(long)page*size);
        var run=db.one("""
                select r.status,r.finished_at,s.active,s.collection_interval_minutes,w.from_day,w.to_day
                from data_source s join collection_run r using(source_id)
                left join collection_notice_window w using(run_id)
                where s.endpoint_key=? and r.mode='LIVE' order by r.started_at desc,r.run_id desc limit 1
                """,source);
        String state=state(run,day,now);
        if(notices.isEmpty()&&!"LATEST".equals(state))
            throw new ApiProblem(503,"OFFICIAL_NOTICE_"+state,"Official notice coverage is unavailable.");
        return Map.of("notices",notices.stream().map(this::notice).toList(),"dataStatus",state,
                "fromDay",day.minusDays(1),"toDay",day);
    }

    private static String state(Map<String,Object> run,LocalDate day,Instant now){
        if(run==null)return "NOT_STARTED";
        if("FAILED".equals(run.get("status")))return "FAILED";
        if(!"SUCCESS".equals(run.get("status"))||!Boolean.TRUE.equals(run.get("active"))
                ||!java.sql.Date.valueOf(day.minusDays(1)).equals(run.get("from_day"))
                ||!java.sql.Date.valueOf(day).equals(run.get("to_day")))return "COVERAGE_UNVERIFIED";
        Instant finished=OwnedDatabase.instant(run.get("finished_at"));
        var interval=(Number)run.get("collection_interval_minutes");
        if(finished==null||finished.isAfter(now)||finished.isBefore(now.minus(Duration.ofMinutes(interval==null?15:interval.longValue()))))
            return "STALE";
        return "LATEST";
    }

    @GetMapping("/{noticeId}")
    public Map<String,Object> detail(@PathVariable UUID noticeId){
        var row=db.one(SELECT+" and r.record_id=?",noticeId);
        if(row==null)throw new ApiProblem(404,"OFFICIAL_NOTICE_NOT_FOUND","Official notice not found.");
        return notice(row);
    }

    @GetMapping("/{noticeId}/summary")
    public Map<String,Object> summary(@PathVariable UUID noticeId){
        var row=db.one("""
                select i.record_id,i.revision_no,i.endpoint_key,i.organization,i.detail_status,i.detail_hash,
                       q.state,q.summary_text,q.answer_type,q.model_name,q.generated_at
                from collection_notice_summary_input i
                left join collection_notice_summary q using(record_id,revision_no,detail_hash)
                where i.record_id=?
                """,noticeId);
        if(row==null)throw new ApiProblem(404,"OFFICIAL_NOTICE_NOT_FOUND","Official notice not found.");
        return OwnedDatabase.object("noticeId",row.get("record_id"),"revision",row.get("revision_no"),
                "detailContentHash","".equals(row.get("detail_hash"))?null:row.get("detail_hash"),
                "status",Objects.toString(row.get("state"),"PENDING"),"summary",row.get("summary_text"),
                "answerType",row.get("answer_type"),"modelName",row.get("model_name"),
                "generatedAt",OwnedDatabase.instant(row.get("generated_at")),
                "organization",row.get("organization"),"sourceUrl",sourceUrl(row.get("endpoint_key")),
                "detailStatus",row.get("detail_status"));
    }

    private Map<String,Object> notice(Map<String,Object> row){
        var payload=json.readTree((String)row.get("payload"));
        boolean earthquake="KMA_EARTHQUAKE".equals(row.get("endpoint_key"));
        var result=OwnedDatabase.object("noticeId",row.get("record_id"),"source",row.get("endpoint_key"),
                "organization",row.get("name"),"announcementKey",row.get("source_record_key"),
                "revision",row.get("revision_no"),"issuedAtKst",payload.path("tmFc").asText(),
                "collectedAt",OwnedDatabase.instant(row.get("collected_at")),"officialPayload",payload,
                "classification","OFFICIAL_ANNOUNCEMENT",
                "sourceUrl",sourceUrl(row.get("endpoint_key")));
        if(earthquake){
            result.put("earthquakeScope",KmaEarthquakeNotice.scope(payload.path("fcTp").asText()));
            result.put("domesticImpact",KmaEarthquakeNotice.impact(payload.path("rem").asText("")));
        }else{
            var bulletin=(String)row.get("bulletin");
            var codes=(String)row.get("warning_codes");
            result.put("bulletin",bulletin==null?null:json.readTree(bulletin));
            var structured=new ArrayList<Map<String,Object>>();
            if(codes!=null)for(var code:json.readTree(codes)){
                String hazard=switch(code.path("warnVar").asText()){
                    case "1"->"STRONG_WIND";case "2"->"HEAVY_RAIN";case "6"->"HIGH_SEAS";default->"OTHER";};
                String level=switch(code.path("warnStress").asText()){case "0"->"ADVISORY";case "1"->"WARNING";default->"UNKNOWN";};
                String action=switch(code.path("command").asText()){
                    case "1"->"ISSUE";case "2"->"LIFT";case "3"->"EXTEND";case "6"->"CORRECT";
                    case "7"->"CHANGE_ISSUE";case "8"->"CHANGE_LIFT";default->"UNKNOWN";};
                structured.add(Map.of("hazard",hazard,"level",level,"action",action,"officialCode",code));
            }
            result.put("warningDetails",structured);
            result.put("administrativeAreaStatus","UNVERIFIED");
            result.put("detailStatus",codes==null?"PENDING":(bulletin==null&&structured.isEmpty()?"NO_EXACT_MATCH":"AVAILABLE"));
        }
        return result;
    }

    private static String sourceUrl(Object endpoint){
        return "KMA_EARTHQUAKE".equals(endpoint)?"https://www.data.go.kr/data/15000420/openapi.do"
                :"https://www.data.go.kr/data/15000415/openapi.do";
    }
}
