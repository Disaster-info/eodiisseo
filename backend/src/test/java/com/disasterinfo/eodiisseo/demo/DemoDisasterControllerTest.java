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
    private final DemoDisasterController controller = new DemoDisasterController(areas, new DemoDisasterService(areas, clock));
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

    @Test void concurrentStartsCreateExactlyOneDemo() throws Exception {
        when(clock.instant()).thenReturn(Instant.parse("2026-12-02T00:00:00Z"));
        when(areas.region("11680")).thenReturn(Map.of("name", "fixture"));
        var start = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.Callable<Integer> create = () -> {
            start.await();
            try {
                controller.start(request);
                return 201;
            } catch (ApiProblem conflict) {
                return conflict.status();
            }
        };
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var first = pool.submit(create);
            var second = pool.submit(create);
            start.countDown();
            assertEquals(java.util.Set.of(201,409), java.util.Set.of(
                    first.get(5,java.util.concurrent.TimeUnit.SECONDS), second.get(5,java.util.concurrent.TimeUnit.SECONDS)));
        }
        verify(areas,times(1)).region("11680");
    }
}
