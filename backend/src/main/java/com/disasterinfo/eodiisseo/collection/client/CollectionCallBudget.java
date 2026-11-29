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
        int limit = env.getProperty("COLLECTION_"+scope+"_DAILY_LIMIT",Integer.class,1000);
        if ("KMA".equals(scope) && java.util.Set.of("getWthrWrnMsg","getPwnCd").contains(operation)) {
            int reserved=env.getProperty("COLLECTION_KMA_BASIC_RESERVE",Integer.class,20);
            if(reserved<1)throw new IllegalArgumentException("Invalid KMA basic call reserve");
            if(limit<=reserved)throw exhausted();
            limit-=reserved;
        }
        if (limit <= 0) throw exhausted();
        var day = java.sql.Date.valueOf(LocalDate.now(clock.withZone(ZoneId.of("Asia/Seoul"))));
        int changed = db.update("""
                insert into collection_public_call_usage values(?,?,1,jsonb_build_object(?::text,1))
                on conflict(quota_scope,korea_day) do update set calls=collection_public_call_usage.calls+1,
                    operations=jsonb_set(collection_public_call_usage.operations,array[?::text],
                         to_jsonb(coalesce((collection_public_call_usage.operations->>?::text)::integer,0)+1))
                where collection_public_call_usage.calls<?
                """,scope,day,operation,operation,operation,limit);
        if (changed != 1) throw exhausted();
    }

    private static ApiProblem exhausted() {
        return new ApiProblem(503,"COLLECTION_DAILY_QUOTA_EXHAUSTED","Daily collection limit reached.");
    }
}
