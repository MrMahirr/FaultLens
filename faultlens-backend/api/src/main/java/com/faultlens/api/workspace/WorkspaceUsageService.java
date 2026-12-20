package com.faultlens.api.workspace;

import com.faultlens.api.dto.WorkspaceDtos.Usage;
import com.faultlens.api.dto.WorkspaceDtos.WorkspaceUsageResponse;
import com.faultlens.api.quota.QuotaService;
import com.faultlens.api.quota.WorkspaceLimits;
import com.faultlens.common.tenant.DailyLineQuota;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.OptionalLong;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * What a workspace holds against its limits (P11 / 22), for its owners and admins. The counts are those
 * the limits are held against ({@link QuotaService}), so the screen and the refusal never disagree.
 */
@Service
public class WorkspaceUsageService {
    private final WorkspaceAccessPolicy policy;
    private final QuotaService quota;
    private final DailyLineQuota lines;
    private final Clock clock;

    @Autowired
    public WorkspaceUsageService(WorkspaceAccessPolicy policy, QuotaService quota, DailyLineQuota lines) {
        this(policy, quota, lines, Clock.systemUTC());
    }

    WorkspaceUsageService(WorkspaceAccessPolicy policy, QuotaService quota, DailyLineQuota lines, Clock clock) {
        this.policy = policy;
        this.quota = quota;
        this.lines = lines;
        this.clock = clock;
    }

    public WorkspaceUsageResponse usageOf(long userId, long workspaceId) {
        policy.requireWorkspaceManager(userId, workspaceId);
        Optional<WorkspaceLimits> limits = quota.limitsOf(workspaceId);
        OptionalLong lineCount = lines.used(workspaceId);
        return new WorkspaceUsageResponse(limits.isEmpty(), nextMidnight(),
                new Usage(lineCount.isPresent() ? lineCount.getAsLong() : null,
                        limits.map(WorkspaceLimits::dailyLines).orElse(null)),
                new Usage(quota.projectsOf(workspaceId), limits.map(l -> (long) l.projects()).orElse(null)),
                new Usage(quota.membersAndInvitationsOf(workspaceId), limits.map(l -> (long) l.members()).orElse(null)),
                new Usage(quota.sourcesOf(workspaceId), limits.map(l -> (long) l.sources()).orElse(null)));
    }

    private Instant nextMidnight() {
        return LocalDate.now(clock.withZone(ZoneOffset.UTC)).plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();
    }
}
