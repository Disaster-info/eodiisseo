package com.disasterinfo.eodiisseo.collection.domain;

import java.time.Duration;
import java.time.Instant;

/** Read-side freshness only. Publication windows and safety eligibility are separate checks. */
public final class CollectionFreshness {
    public static final String READ_GRACE = "${EODIISSEO_DISASTER_FRESHNESS_GRACE_SECONDS:120}";
    public static final long DEFAULT_GRACE_SECONDS = 120;

    private CollectionFreshness() {}

    public static boolean includes(Instant finished,Instant now,Duration limit) {
        return finished!=null && !finished.isAfter(now) && !finished.isBefore(now.minus(limit));
    }

    public static Duration limit(Object configured,Duration fallback,long graceSeconds) {
        if(graceSeconds<0 || graceSeconds>3600) throw new IllegalArgumentException("Invalid collection freshness grace");
        return configured instanceof Number minutes && minutes.longValue()>0
                ? Duration.ofMinutes(minutes.longValue()).plusSeconds(graceSeconds) : fallback;
    }
}
