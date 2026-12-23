package com.faultlens.api.ingest;

import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Bounds the ingest requests processed at once. A request's parsed body and events stay in memory
 * until Kafka answers, so parallel pushes could exhaust the heap; the per-workspace bound keeps one
 * workspace from taking all slots. Waiting is short and bounded too: a waiting request holds its body.
 */
@Component
class IngestSlots {
    static final Duration MAX_WAIT = Duration.ofSeconds(2);
    static final int MAX_WAITING = 16;
    static final int MAX_WAITING_PER_WORKSPACE = 4;

    private final Semaphore slots;
    private final Semaphore queue = new Semaphore(MAX_WAITING);
    private final ConcurrentHashMap<Long, Workspace> workspaces = new ConcurrentHashMap<>();
    private final int perWorkspace;
    private final long maxWaitNanos;

    @Autowired
    IngestSlots(@Value("${faultlens.ingest.max-concurrent-requests:4}") int perInstance,
                @Value("${faultlens.ingest.max-concurrent-requests-per-workspace:2}") int perWorkspace) {
        this(perInstance, perWorkspace, MAX_WAIT);
    }

    IngestSlots(int perInstance, int perWorkspace, Duration maxWait) {
        this.slots = new Semaphore(Math.max(1, perInstance), true);
        this.perWorkspace = Math.max(1, perWorkspace);
        this.maxWaitNanos = maxWait.toNanos();
    }

    /** A held slot; close it when the request is done. */
    interface Slot extends AutoCloseable {
        @Override
        void close();
    }

    /** Takes a slot of the workspace and of the instance, or refuses with {@code 429 INGEST_BUSY}. */
    Slot acquire(long workspaceId) {
        Workspace workspace = enter(workspaceId);
        boolean admitted = false;
        try {
            admitted = admit(workspace);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } finally {
            if (!admitted) {
                leave(workspaceId);
            }
        }
        if (!admitted) {
            throw new IngestRejectedException(HttpStatus.TOO_MANY_REQUESTS, "INGEST_BUSY",
                    "Too many ingest requests are being processed; retry shortly", 1L, null);
        }
        return () -> {
            slots.release();
            workspace.slots.release();
            leave(workspaceId);
        };
    }

    /** Workspaces with a request running or waiting. */
    int trackedWorkspaces() {
        return workspaces.size();
    }

    private boolean admit(Workspace workspace) throws InterruptedException {
        if (take(workspace, 0)) {
            return true;
        }
        if (!workspace.queue.tryAcquire()) {
            return false;
        }
        try {
            if (!queue.tryAcquire()) {
                return false;
            }
            try {
                return take(workspace, maxWaitNanos);
            } finally {
                queue.release();
            }
        } finally {
            workspace.queue.release();
        }
    }

    /** The workspace's slot first: no instance slot is held while waiting for it. */
    private boolean take(Workspace workspace, long waitNanos) throws InterruptedException {
        long deadline = System.nanoTime() + waitNanos;
        if (!workspace.slots.tryAcquire(waitNanos, TimeUnit.NANOSECONDS)) {
            return false;
        }
        boolean taken = false;
        try {
            taken = slots.tryAcquire(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
            return taken;
        } finally {
            if (!taken) {
                workspace.slots.release();
            }
        }
    }

    private Workspace enter(long workspaceId) {
        return workspaces.compute(workspaceId, (id, known) -> {
            Workspace workspace = known == null ? new Workspace(perWorkspace) : known;
            workspace.users++;
            return workspace;
        });
    }

    private void leave(long workspaceId) {
        workspaces.computeIfPresent(workspaceId, (id, workspace) -> --workspace.users == 0 ? null : workspace);
    }

    private static final class Workspace {
        private final Semaphore slots;
        private final Semaphore queue = new Semaphore(MAX_WAITING_PER_WORKSPACE);
        /** Requests inside {@link #acquire} or holding a slot; only changed within the map's compute. */
        private int users;

        private Workspace(int perWorkspace) {
            this.slots = new Semaphore(perWorkspace, true);
        }
    }
}
