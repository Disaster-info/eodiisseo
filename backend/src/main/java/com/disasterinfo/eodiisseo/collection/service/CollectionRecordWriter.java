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
    private final OwnedDatabase db;private final ObjectMapper json;private final VerifiedIncidentService incidents;
    public CollectionRecordWriter(OwnedDatabase db,ObjectMapper json,VerifiedIncidentService incidents){this.db=db;this.json=json;this.incidents=incidents;}
    public int save(UUID source,String endpoint,List<CollectedRecord> records,Instant now){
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
            if(com.disasterinfo.eodiisseo.collection.client.PublicCollectionClient.shelterSource(endpoint))
                shelter(source,endpoint,record,raw,now);
        }
        return records.size();
    }
    private void shelter(UUID source,String endpoint,CollectedRecord record,String raw,Instant now){
        var p=record.payload();
        boolean civil="CIVIL_SHELTER".equals(endpoint);
        String name=Objects.toString(p.get(civil?"FCLT_NM":"VT_ACMDFCLTY_NM"),"");
        String prefix=switch(endpoint){
            case "SAFETYDATA_EARTHQUAKE_HOUSING" -> "SAFETYDATA:DSSP-IF-20661:";
            case "SAFETYDATA_VICTIM_HOUSING" -> "SAFETYDATA:DSSP-IF-10945:";
            case "CIVIL_SHELTER" -> "DATA_GO_KR:CIVIL_SHELTER:";
            default -> "SAFETYDATA:DSSP-IF-10943:";
        };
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
                : use.isEmpty() || "1".equals(use);
        if(!listed){db.update("update shelter set active=false where source_id=? and source_record_key=?",source,canonicalKey);return;}
        if(name.isBlank()||name.length()>200)return; // Keep the original, withhold invalid geographic projections.
        Double lat=number(p.get(civil?"LAT_EPSG4326":"LA")),lon=number(p.get(civil?"LOT_EPST4326":"LO"));
        if(lat==null||lon==null||!com.disasterinfo.eodiisseo.common.util.GeoUtils.isNearKorea(lat,lon))return;
        Integer capacity=null;Object value=p.get(civil?"MAX_ACTC_PERNE":"VT_ACMD_PSBL_NMPR");if(value!=null&&!value.toString().isBlank()){
            try{capacity=new java.math.BigDecimal(value.toString()).intValueExact();}catch(Exception e){capacity=null;}
            if(capacity!=null&&capacity<0)capacity=null;
        }
        String address=civil?text(p,"ROAD_NM_WHOL_ADDR","LCTN_WHOL_ADDR"):
                text(p,"RN_DTL_ADRES","EQK_ACMDFCLTY_ADRES","DTL_ADRES");
        Boolean underground=switch(Objects.toString(p.get(civil?"FCLTLOC_GRND_UDGD":"UNDGRND_AT"),"")){
            case "지하","Y" -> true;
            case "지상","N" -> false;
            default -> null;
        };
        db.update("""
                insert into shelter(shelter_id,source_id,source_record_key,name,address,point,collected_at,
                                    additional_info,active,shelter_type,capacity,is_underground)
                values(?,?,?,?,?,ST_SetSRID(ST_MakePoint(?,?),4326)::geography,?,?::jsonb,true,?,?,?)
                on conflict(source_id,source_record_key) do update set name=excluded.name,address=excluded.address,
                    point=excluded.point,collected_at=excluded.collected_at,additional_info=excluded.additional_info,
                    active=true,shelter_type=excluded.shelter_type,capacity=excluded.capacity,is_underground=excluded.is_underground
                """,canonicalId,source,canonicalKey,name,address,lon,lat,now,raw,type,capacity,underground);
        // Partial or empty snapshots never delete/deactivate existing facilities.
    }
    private static String text(Map<String,Object> row,String... keys){
        for(String key:keys){String value=Objects.toString(row.get(key),"");if(!value.isBlank())return value;}return null;
    }
    private Double number(Object value){if(value==null)return null;try{double d=Double.parseDouble(value.toString());return Double.isFinite(d)?d:null;}catch(NumberFormatException e){return null;}}
    private Object canonical(Object value){if(value instanceof Map<?,?> map){var sorted=new TreeMap<String,Object>();map.forEach((k,v)->sorted.put(k.toString(),canonical(v)));return sorted;}if(value instanceof List<?> list)return list.stream().map(this::canonical).toList();return value;}
}
