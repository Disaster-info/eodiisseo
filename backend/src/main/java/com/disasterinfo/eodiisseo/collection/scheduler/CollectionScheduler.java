package com.disasterinfo.eodiisseo.collection.scheduler;

import com.disasterinfo.eodiisseo.collection.service.CollectionService;
import org.springframework.context.annotation.Profile;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Component @Profile("!test")
@ConditionalOnProperty(name="COLLECTION_WORKER_ENABLED",havingValue="true")
public class CollectionScheduler {
    private final CollectionService service;
    public CollectionScheduler(CollectionService service, Environment environment) {
        if (environment.getProperty("eodiisseo.disaster.collection.enabled", Boolean.class, false)) {
            throw new IllegalStateException("Select one collection scheduler");
        }
        this.service=service;
    }
    @Scheduled(fixedDelayString="${COLLECTION_POLL_INTERVAL_MS:1000}") public void poll(){service.workOneDisaster();}
    @Scheduled(fixedDelayString="${COLLECTION_SHELTER_POLL_INTERVAL_MS:1000}", scheduler="shelterCollectionScheduler")
    public void pollShelters(){service.workOneShelter();}

    @Bean(defaultCandidate=false)
    static ThreadPoolTaskScheduler shelterCollectionScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setThreadNamePrefix("shelter-collection-");
        return scheduler;
    }
    @Scheduled(fixedDelayString="${COLLECTION_SCHEDULE_INTERVAL_MS:60000}",initialDelayString="${COLLECTION_SCHEDULE_INTERVAL_MS:60000}")
    public void schedule(){service.enqueueDue();}
}
