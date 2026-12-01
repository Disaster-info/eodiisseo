package com.disasterinfo.eodiisseo.collection.client;

import com.disasterinfo.eodiisseo.auth.exception.ApiProblem;
import com.disasterinfo.eodiisseo.auth.repository.OwnedDatabase;
import java.time.*;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component @Profile("!test")
public class CollectionCallBudget {
    private final OwnedDatabase db;
    private final Clock clock;
    private final Environment env;

    public CollectionCallBudget(OwnedDatabase db, Clock clock, Environment env) {
        this.db = db;
        this.clock = clock;
        this.env = env;
    }

    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public void reserve(String scope,String operation) {
        reserveCall(scope, operation, false);
    }

    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public void reservePriorityDetail(String scope,String operation) {
        reserveCall(scope, operation, true);
    }

    private void reserveCall(String scope,String operation,boolean priority) {
        var korea = ZonedDateTime.now(clock.withZone(ZoneId.of("Asia/Seoul")));
        int limit = env.getProperty("COLLECTION_"+scope+"_DAILY_LIMIT",Integer.class,
                PublicCollectionClient.FOREST.equals(scope) ? 0 : PublicCollectionClient.KMA_HUB_REGION.equals(scope) ? 1 : 1000);
        if ("KMA".equals(scope) && java.util.Set.of("getWthrWrnMsg","getPwnCd").contains(operation)) {
            int reserved=env.getProperty("COLLECTION_KMA_BASIC_RESERVE",Integer.class,20);
            if(reserved<1)throw new IllegalArgumentException("Invalid KMA basic call reserve");
            if(priority && env.getProperty("COLLECTION_KMA_PRIORITY_DETAIL_BUDGET_ENABLED",Boolean.class,false))
                reserved = remainingBasicReserve(korea, reserved, limit);
            if(limit<=reserved)throw exhausted();
            limit-=reserved;
        }
        if (limit <= 0) throw exhausted();
        var day = java.sql.Date.valueOf(korea.toLocalDate());
        int changed = db.update("""
                insert into collection_public_call_usage values(?,?,1,jsonb_build_object(?::text,1))
                on conflict(quota_scope,korea_day) do update set calls=collection_public_call_usage.calls+1,
                    operations=jsonb_set(collection_public_call_usage.operations,array[?::text],
                         to_jsonb(coalesce((collection_public_call_usage.operations->>?::text)::integer,0)+1))
                where collection_public_call_usage.calls<?
                """,scope,day,operation,operation,operation,limit);
        if (changed != 1) throw exhausted();
    }

    private int remainingBasicReserve(ZonedDateTime korea, int baseline, int limit) {
        long remaining = Duration.between(korea, korea.toLocalDate().plusDays(1).atStartOfDay(korea.getZone())).toSeconds();
        int pages = env.getProperty("COLLECTION_KMA_BASIC_PAGES_PER_RUN",Integer.class,1);
        if (pages < 1 || pages > 1000) throw new IllegalArgumentException("Invalid basic pages per run");
        long scheduled = 0;
        for (var source : db.rows("""
                select collection_interval_minutes from data_source
                where active and endpoint_key in ('KMA_EARTHQUAKE','KMA_WARNING')
                """)) {
            if (source.get("collection_interval_minutes") instanceof Number interval) {
                long seconds = interval.longValue() * 60;
                scheduled += (1 + (remaining + seconds - 1) / seconds) * pages;
            }
        }
        long baselineRemaining = ((long) baseline * remaining + 86_399) / 86_400;
        return (int) Math.min(limit, Math.max(scheduled, Math.max(1, baselineRemaining)));
    }

    private static ApiProblem exhausted() {
        return new ApiProblem(503,"COLLECTION_DAILY_QUOTA_EXHAUSTED","Daily collection limit reached.");
    }
}
