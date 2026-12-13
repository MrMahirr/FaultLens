package com.faultlens.api.workspace;

/** A user and the project they want to use. */
public record UserProject(long userId, long projectId) {
}
