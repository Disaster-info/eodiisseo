package com.disasterinfo.eodiisseo.collection.service;

import com.disasterinfo.eodiisseo.auth.repository.OwnedDatabase;
import com.disasterinfo.eodiisseo.auth.service.AuthService;
import com.disasterinfo.eodiisseo.collection.domain.CollectedRecord;
import com.disasterinfo.eodiisseo.disaster.collection.OfficialProviderClient.Provider;
import com.disasterinfo.eodiisseo.disaster.service.VerifiedIncidentService;
import java.time.Instant;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component @Profile("!test")
public class CollectionRecordWriter {
    private static final java.time.format.DateTimeFormatter LOCAL_TIMESTAMP =
            new java.time.format.DateTimeFormatterBuilder().appendPattern("uuuu-MM-dd HH:mm:ss")
                    .optionalStart().appendFraction(java.time.temporal.ChronoField.NANO_OF_SECOND,1,9,true)
                    .optionalEnd().toFormatter().withResolverStyle(java.time.format.ResolverStyle.STRICT);
    private static final java.time.format.DateTimeFormatter COMPACT_TIMESTAMP =
            java.time.format.DateTimeFormatter.ofPattern("uuuuMMddHHmmss")
                    .withResolverStyle(java.time.format.ResolverStyle.STRICT);
    private final OwnedDatabase db;private final ObjectMapper json;private final VerifiedIncidentService incidents;
    public CollectionRecordWriter(OwnedDatabase db,ObjectMapper json,VerifiedIncidentService incidents){this.db=db;this.json=json;this.incidents=incidents;}
    public int save(UUID source,String endpoint,List<CollectedRecord> records,Instant now){
        if (com.disasterinfo.eodiisseo.collection.client.PublicCollectionClient.shelterSource(endpoint)) {
            saveShelters(source, endpoint, records, now);
            return records.size();
        }
        for(var record:records){
            String raw=json.writeValueAsString(canonical(record.payload()));String hash=AuthService.hash(raw);
            var old=db.one("select record_id,content_hash from collection_raw_record where source_id=? and source_record_key=? for update",source,record.key());
            UUID id=old==null?UUID.randomUUID():(UUID)old.get("record_id");
            if(old==null)db.update("insert into collection_raw_record values(?,?,?,?::jsonb,?,?,?)",id,source,record.key(),raw,hash,now,now);
            else db.update("update collection_raw_record set payload=?::jsonb,content_hash=?,collected_at=? where record_id=?",raw,hash,now,id);
            if(old==null||!hash.equals(old.get("content_hash"))){
                int version=(int)db.count("select count(*) from collection_raw_revision where record_id=?",id)+1;
                db.update("insert into collection_raw_revision values(?,?,?::jsonb,?,?)",id,version,raw,hash,now);
            }
            if(endpoint.equals("KMA_EARTHQUAKE"))incidents.normalize(source,Provider.EARTHQUAKE,record.payload(),raw,now);

        }
        return records.size();
    }
    // The caller commits all chunks and the collection outcome in one transaction.
    private void saveShelters(UUID source, String endpoint, List<CollectedRecord> records, Instant now) {
        for (int start = 0; start < records.size(); start += 500) {
            var rows = new ArrayList<ShelterRow>();
            for (var record : records.subList(start, Math.min(start + 500, records.size()))) {
                Object payload = canonical(record.payload());
                rows.add(shelter(endpoint, record, payload, AuthService.hash(json.writeValueAsString(payload))));
            }
            String batch = json.writeValueAsString(rows);
            db.update("""
                    with input as (
                        select * from jsonb_to_recordset(?::jsonb) as i("rawId" uuid, key text, payload jsonb, hash text)
                    ), previous as materialized (
                        select r.record_id,r.source_record_key,r.content_hash
                        from collection_raw_record r join input i on i.key=r.source_record_key
                        where r.source_id=?
                    ), saved as (
                        insert into collection_raw_record
                        select i."rawId",?,i.key,i.payload,i.hash,?,? from input i
                        on conflict(source_id,source_record_key) do update
                        set payload=excluded.payload,content_hash=excluded.content_hash,collected_at=excluded.collected_at
                        returning record_id,source_record_key,payload,content_hash,collected_at
                    )
                    insert into collection_raw_revision
                    select s.record_id,coalesce((select max(v.revision_no) from collection_raw_revision v
                                                   where v.record_id=s.record_id),0)+1,
                           s.payload,s.content_hash,s.collected_at
                    from saved s left join previous p using(source_record_key)
                    where p.content_hash is distinct from s.content_hash
                    """,batch,source,source,now,now);
            db.update("""
                    with input as (
                        select * from jsonb_to_recordset(?::jsonb) as i(
                            "shelterId" uuid,"canonicalKey" text,name text,address text,lon double precision,
                            lat double precision,payload jsonb,type text,capacity integer,underground boolean,
                            eligible boolean,"updatedAt" text)
                    ), withheld as (
                        update shelter s set active=false,collected_at=?
                        from input i where not i.eligible and s.source_id=? and s.source_record_key=i."canonicalKey"
                    )
                    insert into shelter(shelter_id,source_id,source_record_key,name,address,point,source_updated_at,collected_at,
                                        additional_info,active,shelter_type,capacity,is_underground)
                    select i."shelterId",?,i."canonicalKey",i.name,i.address,
                           ST_SetSRID(ST_MakePoint(i.lon,i.lat),4326)::geography,i."updatedAt"::timestamptz,?,
                           i.payload,true,i.type,i.capacity,i.underground from input i where i.eligible
                    on conflict(source_id,source_record_key) do update set name=excluded.name,address=excluded.address,
                        point=excluded.point,source_updated_at=excluded.source_updated_at,
                        collected_at=excluded.collected_at,additional_info=excluded.additional_info,
                        active=true,shelter_type=excluded.shelter_type,capacity=excluded.capacity,is_underground=excluded.is_underground
                    """,batch,now,source,source,now);
        }
    }

    void requirePlausibleShelterSnapshot(UUID source,UUID run,int size) {
        long previous=db.count("""
                select coalesce((select records_received from collection_run
                  where source_id=? and run_id<>? and status='SUCCESS' and mode='LIVE' and records_received>0
                  order by finished_at desc,run_id desc limit 1),0)::bigint
                """,source,run);
        long active=db.count("select count(*) from shelter where source_id=? and active",source);
        if(size==0 || size*100L<Math.max(previous,active)*95L)
            throw new com.disasterinfo.eodiisseo.auth.exception.ApiProblem(502,"SHELTER_SNAPSHOT_REVIEW_REQUIRED",
                    "Shelter snapshot is empty or substantially smaller than the previous inventory.");
    }

    void deactivateMissingShelters(UUID source,String endpoint,List<CollectedRecord> records) {
        if(records.isEmpty()) throw new IllegalArgumentException("Empty snapshot cannot deactivate facilities");
        var keys=records.stream().map(r->shelterPrefix(endpoint)+r.key()).toList();
        db.update("""
                update shelter s set active=false where s.source_id=? and s.active
                  and not exists(select 1 from jsonb_array_elements_text(?::jsonb) as seen(key)
                                 where seen.key=s.source_record_key)
                """,source,json.writeValueAsString(keys));
    }

    private record ShelterRow(UUID rawId, String key, Object payload, String hash, UUID shelterId,
                              String canonicalKey, String name, String address, Double lon, Double lat,
                              String type, Integer capacity, Boolean underground, boolean eligible, String updatedAt) {}

    private ShelterRow shelter(String endpoint, CollectedRecord record, Object payload, String hash){
        var p=record.payload();
        boolean civil="CIVIL_SHELTER".equals(endpoint);
        String name=Objects.toString(p.get(civil?"FCLT_NM":"VT_ACMDFCLTY_NM"),"");
        String prefix=shelterPrefix(endpoint);
        String type=switch(endpoint){
            case "SAFETYDATA_EARTHQUAKE_HOUSING" -> "EARTHQUAKE_TEMPORARY";
            case "SAFETYDATA_VICTIM_HOUSING" -> "TEMPORARY_HOUSING";
            case "CIVIL_SHELTER" -> "CIVIL_DEFENSE";
            default -> "EARTHQUAKE_OUTDOOR";
        };
        String canonicalKey=prefix+record.key();
        UUID canonicalId=com.disasterinfo.eodiisseo.common.util.UuidV5.of(canonicalKey);
        String use=Objects.toString(p.get("USE_SE_CD"),"");
        boolean listed=civil ? "사용중".equals(p.get("OPER_STTS")) && text(p,"RMV_YMD")==null
                : "1".equals(use) || (use.isEmpty() && "SAFETYDATA_VICTIM_HOUSING".equals(endpoint));
        Double lat=number(p.get(civil?"LAT_EPSG4326":"LA")),lon=number(p.get(civil?"LOT_EPST4326":"LO"));
        boolean eligible=listed && !name.isBlank() && name.length()<=200 && lat!=null && lon!=null
                && com.disasterinfo.eodiisseo.common.util.GeoUtils.isNearKorea(lat,lon);
        Integer capacity=null;Object value=p.get(civil?"MAX_ACTC_PERNE":"VT_ACMD_PSBL_NMPR");if(value!=null&&!value.toString().isBlank()){
            try{capacity=new java.math.BigDecimal(value.toString()).intValueExact();}catch(Exception e){capacity=null;}
            if(capacity!=null&&capacity<0)capacity=null;
        }
        String address=civil?text(p,"ROAD_NM_WHOL_ADDR","LCTN_WHOL_ADDR"):
                text(p,"RN_DTL_ADRES","EQK_ACMDFCLTY_ADRES","DTL_ADRES");
        Boolean underground="SAFETYDATA_VICTIM_HOUSING".equals(endpoint) ? null :
                switch(Objects.toString(p.get(civil?"FCLTLOC_GRND_UDGD":"UNDGRND_AT"),"")){
            case "지하","Y" -> true;
            case "지상","N" -> false;
            default -> null;
        };
        String updatedAt = switch (endpoint) {
            case "CIVIL_SHELTER" -> updatedAt(text(p,"LAST_MDFCN_PNT"),true);
            case "SAFETYDATA_EARTHQUAKE_HOUSING" -> updatedAt(text(p,"LAST_MODF_DT"),false);
            default -> null;
        };
        return new ShelterRow(UUID.randomUUID(),record.key(),payload,hash,canonicalId,canonicalKey,name,address,
                lon,lat,type,capacity,underground,eligible,updatedAt);
    }

    private static String updatedAt(String value, boolean allowCompact) {
        if (value == null) return null;
        try {
            var formatter = allowCompact && value.length() == 14 ? COMPACT_TIMESTAMP : LOCAL_TIMESTAMP;
            return java.time.LocalDateTime.parse(value,formatter)
                    .atZone(java.time.ZoneId.of("Asia/Seoul")).toInstant().toString();
        } catch (java.time.DateTimeException ignored) {
            return null;
        }
    }

    private static String text(Map<String,Object> row,String... keys){
        for(String key:keys){String value=Objects.toString(row.get(key),"");if(!value.isBlank())return value;}return null;
    }
    private static String shelterPrefix(String endpoint) {
        return switch(endpoint){
            case "SAFETYDATA_EARTHQUAKE_HOUSING" -> "SAFETYDATA:DSSP-IF-20661:";
            case "SAFETYDATA_VICTIM_HOUSING" -> "SAFETYDATA:DSSP-IF-10945:";
            case "CIVIL_SHELTER" -> "DATA_GO_KR:CIVIL_SHELTER:";
            case "SAFETYDATA_EARTHQUAKE_SHELTER" -> "SAFETYDATA:DSSP-IF-10943:";
            default -> throw new IllegalArgumentException("Unknown shelter source");
        };
    }
    private Double number(Object value){if(value==null)return null;try{double d=Double.parseDouble(value.toString());return Double.isFinite(d)?d:null;}catch(NumberFormatException e){return null;}}
    private Object canonical(Object value){if(value instanceof Map<?,?> map){var sorted=new TreeMap<String,Object>();map.forEach((k,v)->sorted.put(k.toString(),canonical(v)));return sorted;}if(value instanceof List<?> list)return list.stream().map(this::canonical).toList();return value;}
}
