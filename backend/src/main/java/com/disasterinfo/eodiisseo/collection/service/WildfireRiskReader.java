package com.disasterinfo.eodiisseo.collection.service;

import com.disasterinfo.eodiisseo.auth.exception.ApiProblem;
import com.disasterinfo.eodiisseo.auth.repository.OwnedDatabase;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.time.*;
import java.util.*;

@Service @Profile("!test")
public class WildfireRiskReader {
    private static final ZoneId KOREA = ZoneId.of("Asia/Seoul");
    private final OwnedDatabase db;
    private final ObjectMapper json;
    private final Clock clock;

    public WildfireRiskReader(OwnedDatabase db, ObjectMapper json, Clock clock) {
        this.db=db; this.json=json; this.clock=clock;
    }

    public Map<String,Object> latest(String regionCode) {
        if(regionCode!=null&&!regionCode.matches("[0-9]{5}")) throw ApiProblem.bad("Invalid forecast region code.");
        var now=clock.instant();
        var local=LocalDateTime.ofInstant(now,KOREA);
        var rows=db.rows("""
                with observations as (
                    select r.record_id,r.collected_at,v.revision_no,v.payload::text as payload,
                           v.payload->>'sigucode' as region,
                           case when (v.payload->>'analdate') ~ '^[0-9]{4}-[0-9]{2}-[0-9]{2} [0-9]{2}$'
                                and pg_input_is_valid((v.payload->>'analdate')||':00:00','timestamp')
                                then ((v.payload->>'analdate')||':00:00')::timestamp end as analysis_time
                    from collection_raw_record r join data_source s using(source_id)
                    join lateral (select revision_no,payload,content_hash from collection_raw_revision
                          where record_id=r.record_id order by revision_no desc limit 1) v on v.content_hash=r.content_hash
                    where s.endpoint_key='FOREST_WILDFIRE_RISK'
                    and (?::text is null or v.payload->>'sigucode'=?)
                )
                select distinct on(region) * from observations where analysis_time is not null
                order by region,
                    case when analysis_time<=? and analysis_time>? then 0 when analysis_time>? then 1 else 2 end,
                    case when analysis_time>? then analysis_time end asc,
                    analysis_time desc,record_id desc limit 30
                """,regionCode,regionCode,local,local.minusHours(3),local,local);
        var source=db.one("""
                select s.active,r.run_id,r.status,r.finished_at from data_source s left join lateral (
                    select run_id,status,finished_at from collection_run where source_id=s.source_id and mode='LIVE'
                    order by started_at desc,run_id desc limit 1
                ) r on true where s.endpoint_key='FOREST_WILDFIRE_RISK'
                """);
        var status=source==null || !Boolean.TRUE.equals(source.get("active")) ? "INACTIVE"
                : Objects.toString(source.get("status"),"NOT_STARTED");
        var forecasts=rows.stream().map(row->{
            var time=((java.sql.Timestamp)row.get("analysis_time")).toLocalDateTime().atZone(KOREA).toInstant();
            var expires=time.plus(Duration.ofHours(3));
            return OwnedDatabase.object("regionCode",row.get("region"),"revision",row.get("revision_no"),
                    "analysisAt",time,"validUntil",expires,"collectedAt",OwnedDatabase.instant(row.get("collected_at")),
                    "phase",time.isAfter(now)?"UPCOMING":expires.isAfter(now)?"CURRENT":"EXPIRED",
                    "stale",!expires.isAfter(now),"officialPayload",json.readTree((String)row.get("payload")));
        }).toList();
        boolean searched=source!=null && source.get("run_id")!=null && "SUCCESS".equals(status)
                && db.count("""
                        select count(*) from collection_wildfire_region_receipt
                        where run_id=? and (cast(? as text) is null or region_code=?)
                        """,source.get("run_id"),regionCode,regionCode)>0;
        boolean valid=forecasts.stream().anyMatch(f->!Boolean.TRUE.equals(f.get("stale")));
        String dataStatus=switch(status){
            case "FAILED","RUNNING","INACTIVE","NOT_STARTED" -> status;
            default -> valid?"AVAILABLE":!forecasts.isEmpty()?"EXPIRED":searched?"NO_VALID_FORECAST":"NOT_COLLECTED";
        };
        return OwnedDatabase.object("classification","WILDFIRE_RISK_FORECAST","collectionStatus",status,
                "lastRunFinishedAt",source==null?null:OwnedDatabase.instant(source.get("finished_at")),
                "organization","산림청 국립산림과학원","sourceUrl","https://www.data.go.kr/data/15084817/openapi.do",
                "forecasts",forecasts,"dataStatus",dataStatus);
    }
}
