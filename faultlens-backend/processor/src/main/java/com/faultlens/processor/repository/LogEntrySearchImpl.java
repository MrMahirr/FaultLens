package com.faultlens.processor.repository;

import com.faultlens.processor.model.LogEntry;
import jakarta.persistence.EntityManager;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.support.SimpleJpaRepository;

/** Found by Spring Data through its name ({@code Impl}). */
class LogEntrySearchImpl implements LogEntrySearch {
    private final SimpleJpaRepository<LogEntry, Long> entries;

    LogEntrySearchImpl(EntityManager entityManager) {
        this.entries = new SimpleJpaRepository<>(LogEntry.class, entityManager);
    }

    @Override
    public Page<LogEntry> search(long projectId, Specification<LogEntry> filter, Pageable pageable) {
        Specification<LogEntry> inProject = (root, query, cb) -> cb.equal(root.get("projectId"), projectId);
        return entries.findAll(inProject.and(filter), pageable);
    }
}
