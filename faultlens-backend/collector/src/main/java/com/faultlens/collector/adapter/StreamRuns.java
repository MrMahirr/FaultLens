package com.faultlens.collector.adapter;

import java.io.Closeable;
import java.io.IOException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import lombok.extern.slf4j.Slf4j;

/**
 * The current run of each source in one adapter.
 *
 * <p>An edited source is stopped and started at once, so for a moment its old run is still on its way
 * out while the new one already works. State kept by source id alone mixes the two up: the old run
 * believes it is still wanted and reads every line a second time, or its cleanup ends the new one.
 * Here each run has its own flag and its own connection, and ends only itself.
 */
@Slf4j
final class StreamRuns {
    private final ConcurrentMap<String, Run> current = new ConcurrentHashMap<>();

    /**
     * Starts a run of the source; one that is still there stops. On an interrupted thread the run is
     * stopped from the beginning and the one that is there goes on: its task was cancelled on the way
     * here, so whatever runs now was started after it.
     */
    Run begin(String sourceId) {
        Run run = new Run(sourceId);
        if (Thread.currentThread().isInterrupted()) {
            run.stop();
            return run;
        }
        Run previous = current.put(sourceId, run);
        if (previous != null) {
            previous.stop();
        }
        return run;
    }

    /** Stops the current run of the source, if there is one. */
    void stop(String sourceId) {
        Run run = current.remove(sourceId);
        if (run != null) {
            run.stop();
        }
    }

    /** One call of {@code startStreaming}. Close it when that call ends. */
    final class Run implements AutoCloseable {
        private final String sourceId;
        private boolean stopped;
        private Closeable connection;

        private Run(String sourceId) {
            this.sourceId = sourceId;
        }

        /** False once this run was stopped or replaced: it must not deliver or report anything more. */
        synchronized boolean isActive() {
            return !stopped;
        }

        /** The connection to close when the run is stopped (at once if it already is); replaces the last one. */
        void attach(Closeable opened) {
            synchronized (this) {
                if (!stopped) {
                    connection = opened;
                    return;
                }
            }
            closeQuietly(opened);
        }

        /** Ends this run and no other one of the source. */
        @Override
        public void close() {
            current.remove(sourceId, this);
            stop();
        }

        private void stop() {
            Closeable open;
            synchronized (this) {
                stopped = true;
                open = connection;
                connection = null;
            }
            closeQuietly(open);
        }

        private void closeQuietly(Closeable open) {
            if (open == null) {
                return;
            }
            try {
                open.close();
            } catch (IOException ex) {
                log.warn("Failed to close the log stream of source {}", sourceId, ex);
            }
        }
    }
}
