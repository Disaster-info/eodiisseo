package com.disasterinfo.eodiisseo.collection.service;

import com.disasterinfo.eodiisseo.auth.repository.OwnedDatabase;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.UUID;

@Component @Profile("!test")
@ConditionalOnProperty(name="COLLECTION_ANNOUNCEMENT_ALERT_INTAKE_ENABLED", havingValue="true")
class AnnouncementAlertIntake {
    private final OwnedDatabase db;

    AnnouncementAlertIntake(OwnedDatabase db) { this.db = db; }

    void stage(UUID source, String endpoint, UUID run, Instant observed) {
        if (!java.util.Set.of("SAFETYDATA_DISASTER_MESSAGE","KMA_WARNING","KMA_EARTHQUAKE").contains(endpoint)) return;
        if (db.update("""
                insert into collection_announcement_alert_baseline(source_id,initialized_at) values (?,?)
                on conflict(source_id) do nothing
                """, source, observed) == 1) return;
        db.update("""
                with baseline as (
                    select initialized_at, greatest(initialized_at, (
                        select max(finished_at) from collection_run r
                        where r.source_id=b.source_id and mode='LIVE' and status='SUCCESS'
                    )) as last_success
                    from collection_announcement_alert_baseline b where source_id=?
                ), timed as (
                    select r.record_id,v.revision_no,
                        case when ?='SAFETYDATA_DISASTER_MESSAGE'
                             then replace(v.payload->>'REG_YMD','/','-') end as registered,
                        case when ?='SAFETYDATA_DISASTER_MESSAGE' then replace(v.payload->>'CRT_DT','/','-')
                             when v.payload->>'tmFc' ~ '^[0-9]{12}$'
                             then concat(substr(v.payload->>'tmFc',1,4),'-',substr(v.payload->>'tmFc',5,2),'-',
                                         substr(v.payload->>'tmFc',7,2),' ',substr(v.payload->>'tmFc',9,2),':',
                                         substr(v.payload->>'tmFc',11,2))
                        end as issued
                    from collection_raw_record r join collection_raw_revision v using(record_id)
                    where r.source_id=? and r.first_collected_at=? and v.revision_no=1
                ), published as (
                    select record_id,revision_no,
                        case when issued ~ '^[0-9]{4}-[0-9]{2}-[0-9]{2} [0-9]{2}:[0-9]{2}(:[0-9]{2})?$'
                             and pg_input_is_valid(issued,'timestamp')
                        then issued::timestamp at time zone 'Asia/Seoul' end as published_at,
                        case when registered ~ '^[0-9]{4}-[0-9]{2}-[0-9]{2} [0-9]{2}:[0-9]{2}:[0-9]{2}([.][0-9]{1,9})?$'
                             and pg_input_is_valid(registered,'timestamp')
                        then registered::timestamp at time zone 'Asia/Seoul' end as registered_at
                    from timed
                )
                insert into collection_announcement_alert_candidate
                select record_id,revision_no,?,published_at,?,'RECIPIENT_MAPPING_UNVERIFIED'
                from published cross join baseline
                where published_at > initialized_at and published_at <= ?
                  and published_at >= cast(? as timestamptz) - interval '30 minutes'
                  and (published_at > last_success or
                      (registered_at > last_success and registered_at >= published_at and registered_at <= ?))
                on conflict(record_id) do nothing
                """, source, endpoint, endpoint, source, observed, run, observed, observed, observed, observed);
    }
}
