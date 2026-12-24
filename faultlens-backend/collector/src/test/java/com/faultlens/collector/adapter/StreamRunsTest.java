package com.faultlens.collector.adapter;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class StreamRunsTest {
    private final StreamRuns runs = new StreamRuns();
    private final AtomicInteger oldClosed = new AtomicInteger();
    private final AtomicInteger newClosed = new AtomicInteger();

    /** The order of an edit: stop, start, and only then the old run gets to its cleanup. */
    @Test
    void anOldRunThatEndsLateLeavesTheNewOneAlone() {
        StreamRuns.Run old = runs.begin("1");
        old.attach(oldClosed::incrementAndGet);
        runs.stop("1");
        StreamRuns.Run next = runs.begin("1");
        next.attach(newClosed::incrementAndGet);

        assertThat(old.isActive()).as("a new start does not revive it").isFalse();
        old.close();

        assertThat(next.isActive()).isTrue();
        assertThat(newClosed).hasValue(0);
        runs.stop("1");
        assertThat(next.isActive()).as("still the one that a stop finds").isFalse();
        assertThat(newClosed).hasValue(1);
        assertThat(oldClosed).as("closed once").hasValue(1);
    }

    @Test
    void aSecondStartReplacesTheRunThatIsStillThere() {
        StreamRuns.Run old = runs.begin("1");
        old.attach(oldClosed::incrementAndGet);

        StreamRuns.Run next = runs.begin("1");

        assertThat(old.isActive()).isFalse();
        assertThat(oldClosed).hasValue(1);
        assertThat(next.isActive()).isTrue();
    }

    @Test
    void aConnectionOpenedAfterTheStopIsClosedAtOnce() {
        StreamRuns.Run run = runs.begin("1");
        runs.stop("1");

        run.attach(oldClosed::incrementAndGet);

        assertThat(oldClosed).hasValue(1);
    }

    /** Start, stop, start: the first task gets here last, and by then its cancellation interrupted it. */
    @Test
    void aCancelledTaskThatBeginsLateLeavesTheNewRunAlone() {
        StreamRuns.Run next = runs.begin("1");
        next.attach(newClosed::incrementAndGet);

        Thread.currentThread().interrupt();
        StreamRuns.Run late = runs.begin("1");
        assertThat(Thread.interrupted()).as("the interrupt stays for the adapter to see").isTrue();

        assertThat(late.isActive()).isFalse();
        late.close();
        assertThat(next.isActive()).isTrue();
        assertThat(newClosed).hasValue(0);
        runs.stop("1");
        assertThat(next.isActive()).as("still the one that a stop finds").isFalse();
    }

    @Test
    void sourcesDoNotAffectEachOther() {
        StreamRuns.Run one = runs.begin("1");
        StreamRuns.Run two = runs.begin("2");

        runs.stop("1");
        runs.stop("unknown");

        assertThat(one.isActive()).isFalse();
        assertThat(two.isActive()).isTrue();
    }
}
