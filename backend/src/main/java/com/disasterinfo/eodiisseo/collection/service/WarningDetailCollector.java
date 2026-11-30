package com.disasterinfo.eodiisseo.collection.service;

import com.disasterinfo.eodiisseo.auth.exception.ApiProblem;
import com.disasterinfo.eodiisseo.auth.repository.OwnedDatabase;
import com.disasterinfo.eodiisseo.collection.client.PublicCollectionClient;
import com.disasterinfo.eodiisseo.collection.domain.CollectedRecord;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** Provider announcement identity is station + issue time + monthly sequence. */
@Component @Profile("!test")
class WarningDetailCollector {
    private static final org.slf4j.Logger LOG = LoggerFactory.getLogger(WarningDetailCollector.class);
    private final OwnedDatabase db;
    private final PublicCollectionClient client;
    private final ObjectMapper json;

    WarningDetailCollector(OwnedDatabase db,PublicCollectionClient client,ObjectMapper json) {
        this.db=db;
        this.client=client;
        this.json=json;
    }

    private record Identity(String station,String time,String sequence) {
        static Identity from(CollectedRecord record) {
            var row=record.payload();
            return new Identity(Objects.toString(row.get("stnId"),""),Objects.toString(row.get("tmFc"),""),
                    Objects.toString(row.get("tmSeq"),""));
        }
    }
    private record Window(String station,LocalDate day) {}
    private record Candidate(Window window,CollectedRecord record,Instant fetchedAt) {}
    record Detail(String key,Map<String,Object> listPayload,Map<String,Object> bulletin,List<Map<String,Object>> codes) {}

    List<Detail> fetch(UUID source,List<CollectedRecord> list,Runnable heartbeat,Instant now) {
        if(!client.warningDetailsEnabled())return List.of();
        var candidates=new ArrayList<Candidate>();
        Instant refreshBefore=now.minus(client.warningDetailRefresh());
        for(var record:list) {
            var id=Identity.from(record);
            if(!id.time().matches("[0-9]{12}") || !id.station().matches("[0-9]{1,5}"))continue;
            LocalDate day;
            try {day=LocalDate.parse(id.time().substring(0,8),DateTimeFormatter.BASIC_ISO_DATE);}
            catch(DateTimeException invalid){continue;}
            var stored=db.one("""
                    select d.fetched_at from collection_raw_record r
                    join lateral (select revision_no from collection_raw_revision where record_id=r.record_id
                                  order by revision_no desc limit 1) latest on true
                    join collection_warning_detail d on d.record_id=r.record_id and d.revision_no=latest.revision_no
                    where r.source_id=? and r.source_record_key=? and r.payload=?::jsonb
                    """,source,record.key(),json.writeValueAsString(record.payload()));
            Instant fetched=stored==null?null:OwnedDatabase.instant(stored.get("fetched_at"));
            if(fetched==null||!fetched.isAfter(refreshBefore))candidates.add(new Candidate(new Window(id.station(),day),record,fetched));
        }
        var pending=new LinkedHashMap<Window,List<CollectedRecord>>();
        var priorityWindows=new HashSet<Window>();
        candidates.sort(Comparator.comparing(Candidate::fetchedAt,Comparator.nullsFirst(Comparator.naturalOrder()))
                .thenComparing(c->Identity.from(c.record()).time(),Comparator.reverseOrder()));
        for(var candidate:candidates){
            if(pending.size()>=2&&!pending.containsKey(candidate.window()))continue;
            pending.computeIfAbsent(candidate.window(),ignored->new ArrayList<>()).add(candidate.record());
            if(candidate.fetchedAt()==null)priorityWindows.add(candidate.window());
        }
        var output=new ArrayList<Detail>();
        for(var entry:pending.entrySet()) {
            var window=entry.getKey();
            try {
                boolean priority=priorityWindows.contains(window);
                var bulletins=client.warningDetails("getWthrWrnMsg",window.day(),window.day(),window.station(),priority,heartbeat);
                var codes=client.warningDetails("getPwnCd",window.day(),window.day(),window.station(),priority,heartbeat);
                for(var notice:entry.getValue()) {
                    var id=Identity.from(notice);
                    var matching=bulletins.stream().filter(row->id.equals(Identity.from(row))).toList();
                    if(matching.size()>1)continue;
                    output.add(new Detail(notice.key(),notice.payload(),matching.isEmpty()?null:matching.getFirst().payload(),
                            codes.stream().filter(row->id.equals(Identity.from(row))).map(CollectedRecord::payload)
                                    .distinct().sorted(Comparator.comparing(row->json.writeValueAsString(new TreeMap<>(row)))).toList()));
                }
            } catch(ApiProblem failure) {
                LOG.warn("Warning detail fetch incomplete code={}",failure.code());
                if(Set.of("COLLECTION_DAILY_QUOTA_EXHAUSTED","COLLECTION_PROVIDER_RATE_LIMITED").contains(failure.code()))break;
            }
        }
        return List.copyOf(output);
    }

    void save(UUID source,List<Detail> details,Instant now) {
        for(var detail:details) {
            db.update("""
                    insert into collection_warning_detail
                    select r.record_id,v.revision_no,?::jsonb,?::jsonb,?
                    from collection_raw_record r
                    join lateral (select revision_no from collection_raw_revision where record_id=r.record_id
                                  order by revision_no desc limit 1) v on true
                    where r.source_id=? and r.source_record_key=? and r.payload=?::jsonb
                    on conflict(record_id,revision_no) do update set bulletin=excluded.bulletin,
                        warning_codes=excluded.warning_codes,fetched_at=excluded.fetched_at
                    where collection_warning_detail.fetched_at<=excluded.fetched_at
                    """,detail.bulletin()==null?null:json.writeValueAsString(detail.bulletin()),
                    json.writeValueAsString(detail.codes()),now,source,detail.key(),json.writeValueAsString(detail.listPayload()));
        }
    }
}
