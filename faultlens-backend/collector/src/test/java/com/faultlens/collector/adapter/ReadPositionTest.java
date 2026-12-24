package com.faultlens.collector.adapter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.OptionalLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class ReadPositionTest {
    @AfterEach
    void clearInterrupt() {
        Thread.interrupted();
    }

    @Test
    void theNextRunStartsWhereTheReplacedOneEnded() throws Exception {
        ReadPosition old = running("/logs/a.log", 10);
        ReadPosition next = old.replacedBy("/logs/a.log");

        old.reached(25); // the line it was busy with when it was replaced
        old.end();

        assertThat(next.awaitStart()).isEqualTo(OptionalLong.of(25));
    }

    @Test
    void waitsUntilTheReplacedRunHasEnded() {
        ReadPosition next = running("/logs/a.log", 10).replacedBy("/logs/a.log");

        Thread.currentThread().interrupt(); // ends the wait, so it shows that there is one

        assertThatThrownBy(next::awaitStart).isInstanceOf(InterruptedException.class);
    }

    @Test
    void aRunThatGotNowherePassesOnWhatItWasGiven() throws Exception {
        ReadPosition first = running("/logs/a.log", 10);
        ReadPosition interruptedWhileWaiting = first.replacedBy("/logs/a.log");
        assertThat(interruptedWhileWaiting.claim()).isTrue();
        interruptedWhileWaiting.end();
        ReadPosition cancelledBeforeItBegan = interruptedWhileWaiting.replacedBy("/logs/a.log");
        ReadPosition last = cancelledBeforeItBegan.replacedBy("/logs/a.log");

        first.end();

        assertThat(last.awaitStart()).isEqualTo(OptionalLong.of(10));
        assertThat(cancelledBeforeItBegan.claim()).as("it must not begin any more").isFalse();
    }

    @Test
    void isNotPassedOnToAnotherTargetNorThroughOne() throws Exception {
        ReadPosition old = running("/logs/a.log", 10);
        ReadPosition other = old.replacedBy("/logs/b.log");
        ReadPosition back = other.replacedBy("/logs/a.log");
        old.end();

        assertThat(other.awaitStart()).isEmpty();
        assertThat(back.awaitStart()).isEmpty();
        assertThat(running(null, 10).replacedBy(null).awaitStart()).as("unknown is not the same").isEmpty();
    }

    private static ReadPosition running(String target, long offset) {
        ReadPosition position = new ReadPosition(target);
        position.claim();
        position.reached(offset);
        return position;
    }
}
