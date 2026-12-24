package com.faultlens.api.service;

import com.faultlens.analyzer.repository.AnalysisRepository;
import com.faultlens.api.dto.LogDetailDto;
import com.faultlens.api.mapper.ApiDtoMapper;
import com.faultlens.api.model.UserAccount;
import com.faultlens.api.redis.CacheService;
import com.faultlens.api.repository.UserAccountRepository;
import com.faultlens.common.dto.AnalysisResultDto;
import com.faultlens.common.dto.LogEntryDto;
import com.faultlens.common.dto.LogGroupDto;
import com.faultlens.common.dto.PagedResponse;
import com.faultlens.common.enums.GroupStatus;
import com.faultlens.common.enums.Severity;
import java.util.Collection;
import java.util.EnumSet;
import java.util.Set;
import com.faultlens.common.exception.ResourceNotFoundException;
import com.faultlens.common.tenant.TenantContext;
import com.faultlens.processor.model.LogEntry;
import com.faultlens.processor.repository.LogEntryRepository;
import com.faultlens.processor.repository.LogGroupRepository;
import jakarta.persistence.criteria.Predicate;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Slice;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class LogQueryService {
    private final LogEntryRepository entryRepository;
    private final LogGroupRepository groupRepository;
    private final AnalysisRepository analysisRepository;
    private final CacheService cacheService;
    private final ApiDtoMapper mapper;
    private final LogGroupPresenter groupPresenter;
    private final UserAccountRepository users;

    /** Window used when a log query names neither {@code from} nor {@code to} (P08). */
    static final java.time.Duration DEFAULT_WINDOW = java.time.Duration.ofHours(24);

    /**
     * Lists logs with optional filters. Always bounded in time: without {@code from}/{@code to}
     * only the last 24 hours are searched (pass an explicit, even very old, {@code from} for more),
     * so a search or count never walks the whole table by accident.
     *
     * <p>When {@code search} is non-blank, exact totals are skipped (slice semantics: fetch
     * {@code size + 1} rows and set {@code has_next}) so frequent substring matches do not pay for
     * counting every matching row.
     */
    public PagedResponse<LogEntryDto> list(Severity severity, Long sourceId, Instant from, Instant to, String search, int page, int size) {
        if (from == null && to == null) {
            from = Instant.now().minus(DEFAULT_WINDOW);
        }
        long projectId = TenantContext.requireProjectId();
        Specification<LogEntry> spec = filter(severity, sourceId, from, to, search);
        PageRequest pageable = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "timestamp"));
        if (search != null && !search.isBlank()) {
            Slice<LogEntry> result = entryRepository.searchSlice(projectId, spec, pageable);
            return slice(result.map(mapper::toLogEntryDto));
        }
        Page<LogEntry> result = entryRepository.search(projectId, spec, pageable);
        return page(result.map(mapper::toLogEntryDto));
    }

    /**
     * Returns a log detail with related analyses.
     */
    public LogDetailDto detail(Long id) {
        long projectId = TenantContext.requireProjectId();
        LogEntry entry = entryRepository.findByIdAndProjectId(id, projectId)
                .orElseThrow(() -> new ResourceNotFoundException("Log not found: " + id));
        List<AnalysisResultDto> analyses = entry.getGroupId() == null ? List.of()
                : analysisRepository.findByProjectIdAndLogGroupIdOrderByAnalyzedAtDesc(projectId, entry.getGroupId())
                        .stream().map(mapper::toAnalysisDto).toList();
        return LogDetailDto.builder()
                .log(mapper.toLogEntryDto(entry))
                .analyses(analyses)
                .build();
    }

    /** Statuses listed when the client asks for none: everything except muted groups. */
    static final Set<GroupStatus> DEFAULT_GROUP_STATUSES = EnumSet.of(GroupStatus.UNRESOLVED, GroupStatus.RESOLVED);

    /**
     * Lists log groups, most recently seen first. Without {@code statuses}, IGNORED groups are
     * left out (P10 / 2.1). {@code assignee} is a username; it finds the groups of the account with
     * this name, also those assigned before the account was renamed to it.
     */
    public PagedResponse<LogGroupDto> groups(Severity severity, Collection<GroupStatus> statuses, String assignee,
                                             int page, int size) {
        PageRequest pageable = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "lastSeenAt").and(Sort.by("id")));
        Collection<GroupStatus> wanted = statuses == null || statuses.isEmpty() ? DEFAULT_GROUP_STATUSES : statuses;
        String assigneeName = assignee == null || assignee.isBlank() ? null : assignee;
        Long assigneeId = assigneeName == null ? null
                : users.findByUsername(assigneeName).map(UserAccount::getId).orElse(null);
        return page(groupPresenter.present(groupRepository.search(TenantContext.requireProjectId(), wanted, severity,
                assigneeName, assigneeId, pageable)));
    }

    /**
     * Lists entries for a group.
     */
    public PagedResponse<LogEntryDto> groupEntries(Long groupId, int page, int size) {
        PageRequest pageable = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "timestamp"));
        return page(entryRepository.findByProjectIdAndGroupId(TenantContext.requireProjectId(), groupId, pageable)
                .map(mapper::toLogEntryDto));
    }

    /**
     * Returns severity counts for the requested window.
     */
    public Map<String, Long> stats(int windowMinutes) {
        long projectId = TenantContext.requireProjectId();
        int normalizedWindow = Math.max(1, windowMinutes);
        return cacheService.getStats(normalizedWindow, () -> {
            Instant after = Instant.now().minus(normalizedWindow, ChronoUnit.MINUTES);
            Map<String, Long> stats = new java.util.LinkedHashMap<>();
            for (Severity severity : Severity.values()) {
                stats.put(severity.name(), 0L);
            }
            for (Object[] row : entryRepository.countBySeverityGroupSince(projectId, after)) {
                String severity = String.valueOf(row[0]);
                Number count = (Number) row[1];
                stats.put(severity, count.longValue());
            }
            long total = stats.values().stream().mapToLong(Long::longValue).sum();
            stats.put("total", total);
            return stats;
        });
    }

    /**
     * Clears all log entries of a source of the current project.
     */
    @Transactional
    public void clearLogsBySource(Long sourceId) {
        if (sourceId != null) {
            entryRepository.deleteByProjectIdAndSourceId(TenantContext.requireProjectId(), sourceId);
        }
    }

    private Specification<LogEntry> filter(Severity severity, Long sourceId, Instant from, Instant to, String search) {
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (severity != null) {
                predicates.add(cb.equal(root.get("severity"), severity));
            }
            if (sourceId != null) {
                predicates.add(cb.equal(root.get("sourceId"), sourceId));
            }
            if (from != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("timestamp"), from));
            }
            if (to != null) {
                predicates.add(cb.lessThanOrEqualTo(root.get("timestamp"), to));
            }
            if (search != null && !search.isBlank()) {
                String pattern = "%" + search.toLowerCase() + "%";
                predicates.add(cb.or(
                        cb.like(cb.lower(root.get("message")), pattern),
                        cb.like(cb.lower(root.get("rawLine")), pattern)
                ));
            }
            return cb.and(predicates.toArray(Predicate[]::new));
        };
    }

    private <T> PagedResponse<T> page(Page<T> page) {
        return PagedResponse.<T>builder()
                .content(page.getContent())
                .page(page.getNumber())
                .size(page.getSize())
                .totalElements(page.getTotalElements())
                .totalPages(page.getTotalPages())
                .hasNext(page.hasNext())
                .build();
    }

    private <T> PagedResponse<T> slice(Slice<T> slice) {
        return PagedResponse.<T>builder()
                .content(slice.getContent())
                .page(slice.getNumber())
                .size(slice.getSize())
                .totalElements(null)
                .totalPages(null)
                .hasNext(slice.hasNext())
                .build();
    }
}
