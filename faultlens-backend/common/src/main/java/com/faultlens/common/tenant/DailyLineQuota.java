package com.faultlens.common.tenant;

import java.time.LocalDate;
import java.util.OptionalLong;
import java.util.Set;

/**
 * The log lines a workspace may take in per UTC day (P11 / 22). The collector does not know the
 * limits; the api module implements this, in Redis, so that all instances count together.
 *
 * <p>The quota never costs logs: when the counter or the limits cannot be read, lines are accepted,
 * nothing is reported as used up and the usage is unknown.
 */
public interface DailyLineQuota {
    String CODE = "QUOTA_EXCEEDED";

    /**
     * Counts {@code lines} for the workspace today, unless that would pass its limit; then nothing is
     * counted. A workspace without limits is counted too and never refused.
     */
    Reservation reserve(long workspaceId, long lines);

    /** Gives a reservation back, on the day it was counted on, never below 0. Does nothing for one that counted nothing. */
    void release(Reservation reservation);

    /**
     * Counts lines that are already delivered, without refusing. Throws when they could not be counted:
     * the caller keeps them and adds them again, so nothing is lost and nothing is counted twice.
     */
    void add(long workspaceId, long lines);

    /** The workspaces among {@code workspaceIds} that have used up their limit today; unlimited ones never. Empty when unknown. */
    Set<Long> exhausted(Set<Long> workspaceIds);

    /** The lines counted today; empty when the counter cannot be read. */
    OptionalLong used(long workspaceId);

    /**
     * The answer of {@link #reserve}.
     *
     * @param accepted          false when the lines would have passed the limit
     * @param day               the UTC day the lines were counted on; null when nothing was counted
     * @param retryAfterSeconds until the next UTC midnight, at least 1
     */
    record Reservation(boolean accepted, long workspaceId, long lines, LocalDate day, long retryAfterSeconds) {
    }
}
