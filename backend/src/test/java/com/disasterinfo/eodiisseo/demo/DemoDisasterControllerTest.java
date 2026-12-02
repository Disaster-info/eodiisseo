package com.disasterinfo.eodiisseo.demo;

import com.disasterinfo.eodiisseo.area.repository.AreaRepository;
import com.disasterinfo.eodiisseo.auth.exception.ApiProblem;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DemoDisasterControllerTest {
    private final AreaRepository areas = mock(AreaRepository.class);
    private final Clock clock = mock(Clock.class);
    private final DemoDisasterController controller = new DemoDisasterController(areas, clock);
    private final DemoDisasterController.StartRequest request =
        new DemoDisasterController.StartRequest(DemoDisasterController.Type.WILDFIRE, "11680");

    @Test
    void startsOneDemoAndIgnoresStopRetriesWithoutRemovingAnotherDemo() {
        when(clock.instant()).thenReturn(Instant.parse("2026-12-02T00:00:00Z"));
        when(areas.region("11680")).thenReturn(Map.of("name", "강남구"));

        var first = controller.start(request);
        assertTrue(first.test());
        assertEquals("강남구", first.regionName());
        assertEquals(first, controller.active().active());
        assertEquals(409, assertThrows(ApiProblem.class, () -> controller.start(request)).status());

        controller.stop(first.demoId());
        controller.stop(first.demoId());
        assertNull(controller.active().active());
        var second = controller.start(request);
        assertEquals(404, assertThrows(ApiProblem.class, () -> controller.stop(first.demoId())).status());
        assertEquals(second, controller.active().active());
    }

    @Test
    void requiresARegisteredRegionAndExpiresAtTheDeadline() {
        when(clock.instant()).thenReturn(Instant.parse("2026-12-02T00:00:00Z"));
        when(areas.region("11680")).thenReturn(null);
        assertEquals(400, assertThrows(ApiProblem.class, () -> controller.start(request)).status());
        assertNull(controller.active().active());

        when(areas.region("11680")).thenReturn(Map.of("name", "강남구"));
        var first = controller.start(request);
        when(clock.instant()).thenReturn(first.expiresAt());
        assertNull(controller.active().active());
        assertNotEquals(first.demoId(), controller.start(request).demoId());
    }
}
