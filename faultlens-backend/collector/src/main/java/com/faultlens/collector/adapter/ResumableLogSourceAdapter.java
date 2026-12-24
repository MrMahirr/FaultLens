package com.faultlens.collector.adapter;

import com.faultlens.collector.model.LogSource;

/**
 * An adapter that knows how far it has read, so that the run after an edit continues where the one
 * before it ended.
 */
public interface ResumableLogSourceAdapter extends LogSourceAdapter {
    /**
     * What the source reads, the same for two configurations exactly if a position in one is valid in
     * the other; {@code null} if the configuration cannot be read.
     */
    String readTarget(LogSource source);

    /**
     * Like {@link #startStreaming(LogSource, SourceSink)}, starting at the given position and keeping
     * it up to date. The caller {@linkplain ReadPosition#end() ends} it.
     */
    void startStreaming(LogSource source, SourceSink onEvent, ReadPosition position);
}
