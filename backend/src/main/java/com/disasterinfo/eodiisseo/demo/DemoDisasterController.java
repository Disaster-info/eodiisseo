package com.disasterinfo.eodiisseo.demo;

import com.disasterinfo.eodiisseo.area.repository.AreaRepository;
import com.disasterinfo.eodiisseo.auth.exception.ApiProblem;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("demo & !test & !prod & !production")
public class DemoDisasterController {
    private static final Duration LIFETIME = Duration.ofHours(1);
    private final AreaRepository areas;
    private final Clock clock;
    private DemoDisaster active;

    public DemoDisasterController(AreaRepository areas, Clock clock) {
        this.areas = areas;
        this.clock = clock;
    }

    public enum Type {
        EARTHQUAKE, HEAVY_RAIN, WILDFIRE
    }

    public record StartRequest(
        @NotNull Type type,
        @NotBlank @Size(max = 20) String regionCode
    ) {}

    public record DemoDisaster(
        UUID demoId, Type type, String regionCode, String regionName,
        String title, Instant startedAt, Instant expiresAt, boolean test
    ) {}

    public record ActiveResponse(DemoDisaster active) {}

    public record RegionsResponse(List<Map<String, Object>> regions) {}

    @GetMapping("/api/v1/ops/demo-disasters/regions")
    public RegionsResponse regions() {
        return new RegionsResponse(areas.activeDistricts());
    }

    @GetMapping("/api/v1/demo-disasters/active")
    public synchronized ActiveResponse active() {
        return new ActiveResponse(current(clock.instant()));
    }

    @PostMapping("/api/v1/ops/demo-disasters")
    @ResponseStatus(HttpStatus.CREATED)
    public synchronized DemoDisaster start(@Valid @RequestBody StartRequest request) {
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

    @DeleteMapping("/api/v1/ops/demo-disasters/{demoId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public synchronized void stop(@PathVariable UUID demoId) {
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
