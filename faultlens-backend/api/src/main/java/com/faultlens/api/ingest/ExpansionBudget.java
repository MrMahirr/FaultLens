package com.faultlens.api.ingest;

import org.springframework.http.HttpStatus;

/**
 * What one request may expand into in memory. Text that OTLP records share (resource attributes) is
 * copied per record, so a small body can become far larger than the heap; over the budget the whole
 * request is {@code 413 PAYLOAD_TOO_LARGE}. Decoder and service charge the same instance.
 */
final class ExpansionBudget {
    private final long maxBytes;
    private long used;

    ExpansionBudget(long maxBytes) {
        this.maxBytes = maxBytes;
    }

    /** Call before allocating; false once the budget is passed. */
    boolean tryCharge(long bytes) {
        used += bytes;
        return used <= maxBytes;
    }

    void charge(long bytes) {
        if (!tryCharge(bytes)) {
            throw exceeded();
        }
    }

    IngestRejectedException exceeded() {
        return new IngestRejectedException(HttpStatus.CONTENT_TOO_LARGE, "PAYLOAD_TOO_LARGE",
                "The records expand to more than " + maxBytes + " bytes; send a smaller batch");
    }
}
