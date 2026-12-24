package com.faultlens.api.alarm;

/** Published after commit for the project whose rule changed. */
public record AlarmRulesChangedEvent(long projectId) {
}
