package com.disasterinfo.eodiisseo.demo;

import com.disasterinfo.eodiisseo.area.repository.AreaRepository;
import com.disasterinfo.eodiisseo.auth.exception.ApiProblem;
import com.disasterinfo.eodiisseo.demo.DemoDisasterController.DemoDisaster;
import com.disasterinfo.eodiisseo.demo.DemoDisasterController.StartRequest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

@Service
@Profile("demo & !test & !prod & !production")
public class DemoDisasterService {
    private static final Duration LIFETIME = Duration.ofHours(1);
    private final AreaRepository areas;
    private final Clock clock;
    private DemoDisaster active;

    public DemoDisasterService(AreaRepository areas, Clock clock) {
        this.areas = areas;
        this.clock = clock;
    }

    public synchronized DemoDisaster snapshot() {
        return current(clock.instant());
    }

    public synchronized DemoDisaster start(StartRequest request) {
        if (current(clock.instant()) != null) {
            throw ApiProblem.conflict("DEMO_DISASTER_ALREADY_ACTIVE");
        }
        var region = areas.region(request.regionCode());
        if (region == null || !(region.get("name") instanceof String name) || name.isBlank()) {
            throw ApiProblem.bad("활성 시·군·구를 선택하세요.");
        }
        String title = switch (request.type()) {
            case EARTHQUAKE -> "[테스트] 모의 지진";
            case HEAVY_RAIN -> "[테스트] 모의 호우";
            case WILDFIRE -> "[테스트] 모의 산불";
        };
        Instant startedAt = clock.instant();
        active = new DemoDisaster(UUID.randomUUID(), request.type(), request.regionCode(), name,
            title, startedAt, startedAt.plus(LIFETIME), true);
        return active;
    }

    public synchronized void stop(UUID demoId) {
        DemoDisaster current = current(clock.instant());
        if (current != null && !current.demoId().equals(demoId)) {
            throw ApiProblem.missing("DEMO_DISASTER_NOT_FOUND");
        }
        active = null;
    }

    private DemoDisaster current(Instant now) {
        if (active != null && !now.isBefore(active.expiresAt())) {
            active = null;
        }
        return active;
    }
}
