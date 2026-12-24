package com.faultlens.common.tenant;

/**
 * Whether a project still exists. Deleting a project (P11 / 11) only marks it, so what writes
 * project data in the same moment must not add to a project that is gone: a source switched on, a
 * key or a rule created after the delete would otherwise live on in a project nobody can see.
 */
public interface ProjectLiveness {
    /**
     * Fails with {@code PROJECT_NOT_FOUND} when the project is deleted, and holds the project row
     * against deletion until the caller's transaction ends: a delete that races with the caller
     * waits for it, then switches off what the caller added.
     */
    void requireLive(long projectId);
}
