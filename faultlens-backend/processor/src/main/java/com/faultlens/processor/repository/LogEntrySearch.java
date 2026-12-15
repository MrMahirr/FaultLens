package com.faultlens.processor.repository;

import com.faultlens.processor.model.LogEntry;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.jpa.domain.Specification;

/**
 * The log list with its optional filters. A fragment of its own instead of JpaSpecificationExecutor,
 * whose methods would search the entries of all projects when a caller forgets the project.
 */
public interface LogEntrySearch {
    Page<LogEntry> search(long projectId, Specification<LogEntry> filter, Pageable pageable);

    /**
     * Fetches {@code size + 1} rows without running a {@code COUNT(*)} query, so text searches
     * avoid scanning every match in large projects.
     */
    Slice<LogEntry> searchSlice(long projectId, Specification<LogEntry> filter, Pageable pageable);
}
