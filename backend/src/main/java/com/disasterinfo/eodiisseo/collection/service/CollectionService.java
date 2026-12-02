package com.disasterinfo.eodiisseo.collection.service;

import org.springframework.stereotype.Service;
import org.springframework.context.annotation.Profile;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import com.disasterinfo.eodiisseo.auth.exception.ApiProblem;
import com.disasterinfo.eodiisseo.collection.client.CollectionClient;
import com.disasterinfo.eodiisseo.collection.repository.CollectionRepository;
import com.disasterinfo.eodiisseo.ops.dto.OpsDto.Accepted;
import java.time.*;
import java.util.*;

@Service @Profile("!test")
public class CollectionService {
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(CollectionService.class);
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private WarningDetailCollector warningDetails;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private AnnouncementAlertIntake alertIntake;
    private final CollectionRepository repository;private final CollectionClient client;private final CollectionRecordWriter writer;
    private final TransactionTemplate tx;private final Clock clock;private final boolean enabled;
    @Value("${COLLECTION_FAILURE_RETRY_SECONDS:60}") private long failureRetrySeconds=60;
    @Value("${COLLECTION_RATE_LIMIT_RETRY_SECONDS:3600}") private long rateLimitRetrySeconds=3600;
    @Value("${COLLECTION_SHELTER_SNAPSHOT_SYNC_ENABLED:false}") private boolean shelterSnapshotSync;
    public CollectionService(CollectionRepository repository,CollectionClient client,CollectionRecordWriter writer,
            PlatformTransactionManager manager,Clock clock,@Value("${COLLECTION_WORKER_ENABLED:false}") boolean enabled){
        this.repository=repository;this.client=client;this.writer=writer;this.tx=new TransactionTemplate(manager);this.clock=clock;this.enabled=enabled;
    }
    public Accepted request(UUID member,String source,String mode,boolean shelters){
        if(!enabled)throw new ApiProblem(503,"COLLECTION_WORKER_NOT_CONNECTED","수집 worker를 활성화하세요.");
        if(!"LIVE".equals(mode))throw ApiProblem.bad("실제 수집은 LIVE 모드만 지원합니다.");
        return tx.execute(status->{
            repository.gate();repository.expire(clock.instant());repository.finishBatches(clock.instant());
            if(member!=null)repository.database().lockMember(member);
            var configured=client.configuredSources();
            var sources=repository.sources(source,shelters);
            if(source==null&&!shelters) {
                sources=sources.stream().filter(row->!(com.disasterinfo.eodiisseo.collection.client.PublicCollectionClient
                        .shelterSource((String)row.get("endpoint_key")) || Set.of("FOREST_WILDFIRE_RISK","KMA_HUB_REGION").contains(row.get("endpoint_key")))
                        ||configured.contains(row.get("endpoint_key"))).toList();
            }
            if(sources.isEmpty())throw ApiProblem.bad("수집 제공처를 확인하세요.");
            for(var row:sources){
                if(!configured.contains(row.get("endpoint_key")))throw new ApiProblem(503,"COLLECTION_SOURCE_NOT_CONFIGURED","제공처 키 또는 수집 구현을 확인하세요.");
                if(repository.locked((UUID)row.get("source_id"),mode))throw ApiProblem.conflict("COLLECTION_ALREADY_RUNNING");
            }
            UUID batch=source==null?UUID.randomUUID():null;var now=clock.instant();
            if(batch!=null)repository.database().update("insert into collection_batch values(?,?,?,'RUNNING',?,null)",batch,mode,member,now);
            UUID first=null;
            for(var row:sources){UUID run=UUID.randomUUID();if(first==null)first=run;repository.enqueue(run,(UUID)row.get("source_id"),mode,member,batch,now,member==null?"SCHEDULED":"MANUAL");}
            return new Accepted(batch==null?first:batch,batch==null?"RUN":"BATCH","ACCEPTED");
        });
    }
    public List<Map<String,Object>> sources(){
        var configured=client.configuredSources();return repository.sources(null,false).stream().map(row->{
            var result=new LinkedHashMap<String,Object>();result.put("source",row.get("endpoint_key"));result.put("name",row.get("name"));result.put("configured",configured.contains(row.get("endpoint_key")));
            result.put("workerEnabled",enabled);
            result.put("latestRun",repository.database().one("select run_id as \"runId\",status,started_at as \"startedAt\",finished_at as \"finishedAt\",records_received as \"recordsReceived\",records_saved as \"recordsSaved\",error_code as \"errorCode\" from collection_run where source_id=? and mode='LIVE' order by started_at desc,run_id desc limit 1",row.get("source_id")));
            result.put("lastSuccessAt",repository.database().one("select max(finished_at) as \"finishedAt\" from collection_run where source_id=? and mode='LIVE' and status='SUCCESS'",row.get("source_id")).get("finishedAt"));
            return (Map<String,Object>)result;
        }).toList();
    }
    public void workOne(){
        workOne(null);
    }
    public void workOneDisaster(){
        workOne(false);
    }
    public void workOneShelter(){
        workOne(true);
    }
    private void workOne(Boolean shelterLane){
        if(!enabled)return;
        var job=tx.execute(status->{repository.gate();repository.expire(clock.instant());repository.finishBatches(clock.instant());var row=repository.pending(shelterLane);if(row!=null&&!repository.heartbeat((UUID)row.get("run_id"),clock.instant()))throw new IllegalStateException("Lease lost");return row;});
        if(job==null)return;
        UUID run=(UUID)job.get("run_id"),source=(UUID)job.get("source_id");String endpoint=(String)job.get("endpoint_key");
        boolean shelter=com.disasterinfo.eodiisseo.collection.client.PublicCollectionClient.shelterSource(endpoint);
        int received=0;
        try{
            var zone=ZoneId.of("Asia/Seoul");
            LocalDate day=LocalDate.ofInstant(clock.instant(),zone);
            Runnable heartbeat=()->tx.executeWithoutResult(status->{if(!repository.heartbeat(run,clock.instant()))throw new IllegalStateException("Lease lost");});
            var records=client.fetch(endpoint,heartbeat);
            var forestScope="FOREST_WILDFIRE_RISK".equals(endpoint)
                    && client instanceof com.disasterinfo.eodiisseo.collection.client.PublicCollectionClient publicClient
                    ? publicClient.forestRegions():List.<String>of();
            boolean completeNoticeWindow=client instanceof com.disasterinfo.eodiisseo.collection.client.PublicCollectionClient
                    && Set.of("KMA_EARTHQUAKE","KMA_WARNING").contains(endpoint)
                    && day.equals(LocalDate.ofInstant(clock.instant(),zone));
            received=records.size();
            var details=fetchWarningDetails(endpoint,source,records,heartbeat);
            Instant detailObserved=clock.instant();
            tx.executeWithoutResult(status->{
                if (!shelter) repository.gate();
                if(!repository.heartbeat(run,clock.instant()))throw new IllegalStateException("Lease lost");
                var savedAt=clock.instant();
                boolean sync=shelter && shelterSnapshotSync
                        && client instanceof com.disasterinfo.eodiisseo.collection.client.PublicCollectionClient;
                if(sync) writer.requirePlausibleShelterSnapshot(source,run,records.size());
                int saved=writer.save(source,endpoint,records,savedAt);
                if(sync) writer.deactivateMissingShelters(source,endpoint,records);
                for(String region:forestScope)
                    repository.database().update("insert into collection_wildfire_region_receipt values(?,?)",run,region);
                if(alertIntake!=null)alertIntake.stage(source,endpoint,run,savedAt);
                repository.finish(run,true,records.size(),saved,clock.instant());repository.finishBatches(clock.instant());
                if(completeNoticeWindow)
                    repository.database().update("insert into collection_notice_window values(?,?,?)",run,
                            java.sql.Date.valueOf(day.minusDays(1)),java.sql.Date.valueOf(day));
            });
            if(!details.isEmpty()){
                try{
                    tx.executeWithoutResult(status->{
                        repository.gate();
                        warningDetails.save(source,details,detailObserved);
                    });
                }catch(RuntimeException unavailable){
                    LOG.warn("Warning detail persistence failed run={} type={}",run,unavailable.getClass().getSimpleName());
                }
            }
        }catch(RuntimeException failure){
            int count=received;
            tx.executeWithoutResult(status->{repository.gate();
                // An expired worker must never finish a successor's run or write late provider data.
                if(repository.heartbeat(run,clock.instant())){
                    repository.finish(run,false,count,0,clock.instant());
                    String code=failure instanceof ApiProblem p?p.code():failure instanceof org.springframework.dao.DataAccessException?"COLLECTION_PERSISTENCE_FAILED":failure instanceof IllegalArgumentException?"COLLECTION_INVALID_RECORD":"COLLECTION_FAILED";
                    repository.database().update("update collection_run set error_code=? where run_id=?",code,run);
                    repository.database().update("insert into service_error_log values(?,?,'COLLECTION',?,'외부 자료 수집에 실패했습니다.',?)",UUID.randomUUID(),run,code,clock.instant());
                }
                repository.finishBatches(clock.instant());
            });
        }
    }
    private List<WarningDetailCollector.Detail> fetchWarningDetails(String endpoint,UUID source,
            List<com.disasterinfo.eodiisseo.collection.domain.CollectedRecord> records,Runnable heartbeat){
        if(!"KMA_WARNING".equals(endpoint)||warningDetails==null)return List.of();
        try{return warningDetails.fetch(source,records,heartbeat,clock.instant());}
        catch(RuntimeException unavailable){
            LOG.warn("Warning detail preparation failed type={}",unavailable.getClass().getSimpleName());
            return List.of();
        }
    }
    public void enqueueDue(){
        if(!enabled)return;
        var configured=client.configuredSources();
        if(configured.isEmpty())return;
        var checkedAt=clock.instant();
        if(repository.scheduledSources().stream().noneMatch(row->due(row,configured,checkedAt)))return;
        tx.executeWithoutResult(status->{
            repository.gate();
            var now=clock.instant();
            repository.expire(now);
            for(var row:repository.scheduledSources()){
                if(!due(row,configured,now))continue;
                UUID source=(UUID)row.get("source_id");
                if(!repository.locked(source,"LIVE"))
                    repository.enqueue(UUID.randomUUID(),source,"LIVE",null,null,now,"SCHEDULED");
            }
        });
    }

    private boolean due(Map<String,Object> row,Set<String> configured,Instant now){
        if(!configured.contains(row.get("endpoint_key")) || "RUNNING".equals(row.get("status")))return false;
        var previous=com.disasterinfo.eodiisseo.auth.repository.OwnedDatabase.instant(row.get("retry_at"));
        if(previous==null)return true;
        long delay=((Number)row.get("collection_interval_minutes")).longValue()*60;
        if("FAILED".equals(row.get("status"))){
            String code=Objects.toString(row.get("error_code"),"");
            if(Set.of("COLLECTION_DAILY_QUOTA_EXHAUSTED","COLLECTION_SHELTER_SNAPSHOT_EXCEEDS_DAILY_LIMIT").contains(code)){
                var zone=ZoneId.of("Asia/Seoul");
                if(LocalDate.ofInstant(previous,zone).equals(LocalDate.ofInstant(now,zone)))return false;
            }else delay="COLLECTION_PROVIDER_RATE_LIMITED".equals(code)?Math.max(60,rateLimitRetrySeconds):Math.max(1,failureRetrySeconds);
        }
        return !previous.plusSeconds(delay).isAfter(now);
    }
}
