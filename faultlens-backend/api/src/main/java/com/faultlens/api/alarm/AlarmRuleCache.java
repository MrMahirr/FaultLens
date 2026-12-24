package com.faultlens.api.alarm;

import com.faultlens.api.model.AlarmRule;
import com.faultlens.api.model.AlarmRuleType;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import com.google.re2j.Pattern;
import com.google.re2j.PatternSyntaxException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Bounded project-specific rule cache. A project refreshes on its next event after a rule change;
 * other application instances discover changes through the 30-second TTL.
 */
@Slf4j
@Component
public class AlarmRuleCache {
    static final long TTL_NANOS = Duration.ofSeconds(30).toNanos();
    static final int MAX_PROJECTS = 1_000;
    static final long FAILED_RELOAD_BACKOFF_NANOS = Duration.ofSeconds(1).toNanos();

    private final AlarmRuleLoader loader;
    private final LongSupplier nanoClock;
    private final Object entriesLock = new Object();
    private final LinkedHashMap<Long, Entry> entries = new LinkedHashMap<>(16, 0.75f, true);

    @Autowired
    public AlarmRuleCache(AlarmRuleLoader loader) {
        this(loader, System::nanoTime);
    }

    AlarmRuleCache(AlarmRuleLoader loader, LongSupplier nanoClock) {
        this.loader = loader;
        this.nanoClock = nanoClock;
    }

    /** Returns this project's cached rules, loading stale entries under only that project's lock. */
    public List<CompiledRule> rulesFor(long projectId) {
        Entry entry = entryFor(projectId);
        synchronized (entry.lock) {
            long now = nanoClock.getAsLong();
            long generation = entry.generation.get();
            if (entry.loaded && entry.loadedGeneration == generation && now - entry.loadedAtNanos < TTL_NANOS) {
                return entry.rules;
            }
            if (entry.failedLoad && entry.failedGeneration == generation
                    && now - entry.failedAtNanos < FAILED_RELOAD_BACKOFF_NANOS) {
                return entry.rules;
            }
            try {
                Map<Long, String> previousWarned = entry.warnedUnsupportedPatterns;
                Map<Long, String> currentWarned = new HashMap<>();
                List<CompiledRule> loaded = loader.loadForProject(projectId).stream()
                        .map(rule -> compile(projectId, rule, previousWarned, currentWarned))
                        .toList();
                entry.rules = loaded;
                entry.warnedUnsupportedPatterns = currentWarned.isEmpty() ? Map.of() : currentWarned;
                entry.loaded = true;
                entry.loadedGeneration = generation;
                entry.loadedAtNanos = nanoClock.getAsLong();
                entry.failedLoad = false;
                return loaded;
            } catch (RuntimeException ex) {
                log.warn("Could not reload alarm rules for project {}; keeping the previous rules", projectId, ex);
                entry.failedLoad = entry.generation.get() == generation;
                entry.failedGeneration = generation;
                entry.failedAtNanos = nanoClock.getAsLong();
                return entry.rules;
            }
        }
    }

    /** Marks one project's cached rules stale; the next event performs the read. */
    public void markStale(long projectId) {
        Entry entry;
        synchronized (entriesLock) {
            entry = entries.get(projectId);
        }
        if (entry != null) {
            entry.generation.incrementAndGet();
            entry.failedLoad = false;
        }
    }

    int cachedProjects() {
        synchronized (entriesLock) {
            return entries.size();
        }
    }

    private Entry entryFor(long projectId) {
        synchronized (entriesLock) {
            Entry entry = entries.get(projectId);
            if (entry == null) {
                entry = new Entry();
                entries.put(projectId, entry);
                evictOverflow();
            }
            return entry;
        }
    }

    private void evictOverflow() {
        while (entries.size() > MAX_PROJECTS) {
            Long eldest = entries.keySet().iterator().next();
            entries.remove(eldest);
        }
    }

    private static CompiledRule compile(long projectId, AlarmRule rule,
                                        Map<Long, String> previousWarned,
                                        Map<Long, String> currentWarned) {
        if (rule.getType() != AlarmRuleType.PATTERN) {
            return new CompiledRule(rule, null);
        }
        String pattern = rule.getPattern();
        Long ruleId = rule.getId();
        if (pattern == null || pattern.isBlank()) {
            String key = pattern == null ? "" : pattern;
            if (shouldWarn(ruleId, key, previousWarned, currentWarned)) {
                log.warn("Skipping alarm rule {} in project {}: empty pattern", ruleId, projectId);
            }
            return new CompiledRule(rule, null);
        }
        try {
            return new CompiledRule(rule, AlarmPatterns.compile(pattern));
        } catch (PatternSyntaxException ex) {
            if (shouldWarn(ruleId, pattern, previousWarned, currentWarned)) {
                log.warn("Skipping alarm rule {} in project {}: unsupported or invalid pattern ({})",
                        ruleId, projectId, ex.getDescription());
            }
            return new CompiledRule(rule, null);
        }
    }

    private static boolean shouldWarn(Long ruleId, String patternKey,
                                      Map<Long, String> previousWarned,
                                      Map<Long, String> currentWarned) {
        if (ruleId == null) {
            return true;
        }
        currentWarned.put(ruleId, patternKey);
        return !previousWarned.containsKey(ruleId) || !Objects.equals(previousWarned.get(ruleId), patternKey);
    }

    record CompiledRule(AlarmRule rule, Pattern pattern) {
    }

    private static final class Entry {
        private final Object lock = new Object();
        private final AtomicLong generation = new AtomicLong();
        private volatile List<CompiledRule> rules = List.of();
        private Map<Long, String> warnedUnsupportedPatterns = Map.of();
        private volatile boolean loaded;
        private volatile long loadedGeneration;
        private volatile long loadedAtNanos;
        private volatile boolean failedLoad;
        private volatile long failedGeneration;
        private volatile long failedAtNanos;
    }
}
