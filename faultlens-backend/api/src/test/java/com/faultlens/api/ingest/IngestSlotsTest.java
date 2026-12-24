package com.faultlens.api.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.faultlens.common.tenant.TenantContext;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import tools.jackson.databind.ObjectMapper;

class IngestSlotsTest {
    private static final Duration SHORT = Duration.ofMillis(50);
    private static final Duration LONG = Duration.ofSeconds(30);

    private static void assertBusy(IngestSlots slots, long workspaceId) {
        assertThatThrownBy(() -> slots.acquire(workspaceId))
                .isInstanceOfSatisfying(IngestRejectedException.class, ex -> {
                    assertThat(ex.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
                    assertThat(ex.getErrorCode()).isEqualTo("INGEST_BUSY");
                    assertThat(ex.getRetryAfterSeconds()).isEqualTo(1L);
                });
    }

    @Test
    void boundsAWorkspaceWithoutAffectingOthersAndForgetsIdleOnes() {
        IngestSlots slots = new IngestSlots(4, 2, SHORT);
        IngestSlots.Slot first = slots.acquire(1L);
        IngestSlots.Slot second = slots.acquire(1L);

        assertBusy(slots, 1L);
        slots.acquire(2L).close();
        assertThat(slots.trackedWorkspaces()).isEqualTo(1);

        first.close();
        slots.acquire(1L).close();
        second.close();
        assertThat(slots.trackedWorkspaces()).isZero();
    }

    @Test
    void boundsTheInstance() {
        IngestSlots slots = new IngestSlots(2, 2, SHORT);
        IngestSlots.Slot first = slots.acquire(1L);
        IngestSlots.Slot second = slots.acquire(2L);

        assertBusy(slots, 3L);
        assertThat(slots.trackedWorkspaces()).isEqualTo(2);

        first.close();
        slots.acquire(3L).close();
        second.close();
        assertThat(slots.trackedWorkspaces()).isZero();
    }

    @Test
    void holdsNoInstanceSlotWhileWaitingForAWorkspaceSlot() throws Exception {
        IngestSlots slots = new IngestSlots(2, 1, LONG);
        AtomicInteger served = new AtomicInteger();
        IngestSlots.Slot held = slots.acquire(1L);
        Thread waiter = waiter(slots, 1L, served);

        slots.acquire(2L).close(); // the second instance slot is still free

        held.close();
        assertThat(waiter.join(Duration.ofSeconds(5))).isTrue();
        assertThat(served.get()).isEqualTo(1);
        assertThat(slots.trackedWorkspaces()).isZero();
    }

    @Test
    void refusesAtOnceWhenTooManyWaitForAWorkspaceOrTheInstance() throws Exception {
        IngestSlots slots = new IngestSlots(1, 1, LONG);
        AtomicInteger served = new AtomicInteger();
        IngestSlots.Slot held = slots.acquire(1L);
        List<Thread> waiters = new ArrayList<>();
        for (int i = 0; i < IngestSlots.MAX_WAITING_PER_WORKSPACE; i++) {
            waiters.add(waiter(slots, 1L, served));
        }

        long before = System.nanoTime();
        assertBusy(slots, 1L);
        for (int i = waiters.size(); i < IngestSlots.MAX_WAITING; i++) {
            waiters.add(waiter(slots, 2L + i / IngestSlots.MAX_WAITING_PER_WORKSPACE, served));
        }
        assertBusy(slots, 99L);
        assertThat(Duration.ofNanos(System.nanoTime() - before)).isLessThan(Duration.ofSeconds(10));

        held.close();
        for (Thread waiter : waiters) {
            assertThat(waiter.join(Duration.ofSeconds(5))).isTrue();
        }
        assertThat(served.get()).isEqualTo(IngestSlots.MAX_WAITING);
        assertThat(slots.trackedWorkspaces()).isZero();
    }

    @Test
    void theControllerReleasesItsSlotWhenTheRequestFails() {
        IngestService service = mock(IngestService.class);
        when(service.ingest(any(), any(), any(), any())).thenThrow(new IllegalStateException("boom")).thenReturn(1);
        IngestSlots slots = new IngestSlots(1, 1, SHORT);
        ObjectMapper mapper = new ObjectMapper();
        IngestController controller = new IngestController(service, new JsonLogDecoder(mapper, 10),
                new OtlpLogDecoder(mapper, 10), slots, new IngestBodyReader(1_000), 1_000_000);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setContent("{\"message\":\"x\"}".getBytes());

        assertThatThrownBy(() -> TenantContext.runAs(1L, 2L, () -> post(controller, request)))
                .isInstanceOf(IllegalStateException.class);

        assertThat(slots.trackedWorkspaces()).isZero();
        slots.acquire(1L).close();
    }

    private static Object post(IngestController controller, MockHttpServletRequest request) {
        try {
            return controller.ingestJson(request);
        } catch (java.io.IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    /** A thread that is parked waiting for a slot when this returns. */
    private static Thread waiter(IngestSlots slots, long workspaceId, AtomicInteger served) {
        Thread thread = Thread.startVirtualThread(() -> {
            slots.acquire(workspaceId).close();
            served.incrementAndGet();
        });
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (thread.getState() != Thread.State.TIMED_WAITING) {
            if (!thread.isAlive() || System.nanoTime() >= deadline) {
                throw new AssertionError("Expected a waiting thread, state=" + thread.getState());
            }
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
        }
        return thread;
    }
}
