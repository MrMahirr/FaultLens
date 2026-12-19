package com.faultlens.collector.adapter;

import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * How far one run of a source has read. When an edit replaces the run, the next one gets its position
 * from here and continues there, so it neither misses nor repeats a line.
 *
 * <p>Only the two runs hold it, nothing keeps it by source id: the position of a source that was
 * disabled or deleted is gone with its run.
 */
public final class ReadPosition {
    /** What is read; {@code null} if unknown. A position means nothing in any other target. */
    private final String target;
    /** Where the replaced run ended; empty if there was none, or if it never got to a position. */
    private final CompletableFuture<OptionalLong> start;
    private final CompletableFuture<OptionalLong> end = new CompletableFuture<>();
    private final AtomicBoolean claimed = new AtomicBoolean();
    private volatile OptionalLong reached = OptionalLong.empty();

    /** The position of a run that continues no other one. */
    public ReadPosition(String target) {
        this(target, CompletableFuture.completedFuture(OptionalLong.empty()));
    }

    private ReadPosition(String target, CompletableFuture<OptionalLong> start) {
        this.target = target;
        this.start = start;
    }

    /**
     * The position for the run that replaces this one, which must have been told to stop. It continues
     * here only if it reads the same target.
     */
    public ReadPosition replacedBy(String nextTarget) {
        if (target == null || !target.equals(nextTarget)) {
            return new ReadPosition(nextTarget);
        }
        if (claim()) {
            end(); // stopped before it began, so nobody else will say that it ended
        }
        return new ReadPosition(nextTarget, end);
    }

    /** True for the first caller only: the run that begins, or the replacement of one that never did. */
    public boolean claim() {
        return claimed.compareAndSet(false, true);
    }

    /**
     * Where to start, once the replaced run can deliver nothing more. Waits for that: it may still be
     * busy with a line, and only then is it known whether that line counts as delivered.
     */
    OptionalLong awaitStart() throws InterruptedException {
        try {
            return start.get();
        } catch (ExecutionException ex) {
            throw new IllegalStateException(ex); // never completed exceptionally
        }
    }

    /** Everything before the offset is delivered. */
    void reached(long offset) {
        reached = OptionalLong.of(offset);
    }

    /** The run delivers nothing more. One that never got to a position passes on the one it was given. */
    public void end() {
        if (reached.isPresent()) {
            end.complete(reached);
        } else {
            start.thenAccept(end::complete);
        }
    }
}
