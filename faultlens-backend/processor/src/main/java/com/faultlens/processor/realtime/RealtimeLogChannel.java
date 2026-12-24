package com.faultlens.processor.realtime;

import com.faultlens.common.tenant.TenantIds;
import java.util.OptionalLong;

/** The Redis channels of the live log, one per project; shared by publisher and subscriber. */
public final class RealtimeLogChannel {
    private static final String PREFIX = "log-realtime:";
    /** Subscription pattern that covers every project. */
    public static final String PATTERN = PREFIX + "*";

    private RealtimeLogChannel() {
    }

    public static String of(long projectId) {
        return PREFIX + projectId;
    }

    /** The project a channel belongs to; empty when the name is not one {@link #of} produces. */
    public static OptionalLong projectId(String channel) {
        return channel.startsWith(PREFIX)
                ? TenantIds.parse(channel.substring(PREFIX.length())) : OptionalLong.empty();
    }
}
