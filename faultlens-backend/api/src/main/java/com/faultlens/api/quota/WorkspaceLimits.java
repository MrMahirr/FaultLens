package com.faultlens.api.quota;

/** The limits of one workspace, those of its type (P11 / 22). */
public record WorkspaceLimits(long dailyLines, int projects, int members, int sources) {
}
