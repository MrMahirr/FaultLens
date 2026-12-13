package com.faultlens.api.alarm;

import com.faultlens.api.model.AlarmRule;
import com.faultlens.api.repository.AlarmRuleRepository;
import java.util.List;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Loads committed project rules in a fresh transaction from after-commit callbacks. */
@Component
public class AlarmRuleLoader {
    private final AlarmRuleRepository repository;

    public AlarmRuleLoader(AlarmRuleRepository repository) {
        this.repository = repository;
    }

    /**
     * AFTER_COMMIT listeners can still have the processor transaction bound to the thread.
     * REQUIRES_NEW suspends it so this read observes committed rule rows reliably.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    public List<AlarmRule> loadForProject(long projectId) {
        return repository.findByProjectIdAndEnabledTrue(projectId);
    }
}
