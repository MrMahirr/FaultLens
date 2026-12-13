package com.faultlens.api.notification;

import java.util.List;

/**
 * Who is told about an alarm of a project personally, and how the project is called in the message:
 * a recipient may belong to several projects.
 *
 * @param projectName "workspace / project"; null when there are no recipients
 */
public record ProjectAudience(String projectName, List<Recipient> recipients) {
}
