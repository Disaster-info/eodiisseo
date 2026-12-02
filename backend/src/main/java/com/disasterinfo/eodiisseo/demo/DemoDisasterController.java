package com.disasterinfo.eodiisseo.demo;

import com.disasterinfo.eodiisseo.area.repository.AreaRepository;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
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
    private final AreaRepository areas;
    private final DemoDisasterService demos;

    public DemoDisasterController(AreaRepository areas, DemoDisasterService demos) {
        this.areas = areas;
        this.demos = demos;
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
    public ActiveResponse active() {
        return new ActiveResponse(demos.snapshot());
    }

    @PostMapping("/api/v1/ops/demo-disasters")
    @ResponseStatus(HttpStatus.CREATED)
    public DemoDisaster start(@Valid @RequestBody StartRequest request) {
        return demos.start(request);
    }

    @DeleteMapping("/api/v1/ops/demo-disasters/{demoId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void stop(@PathVariable UUID demoId) {
        demos.stop(demoId);
    }
}