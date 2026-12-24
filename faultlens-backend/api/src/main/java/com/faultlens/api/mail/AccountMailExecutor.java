package com.faultlens.api.mail;

import jakarta.annotation.PreDestroy;
import java.util.concurrent.ThreadPoolExecutor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;

/**
 * Dedicated bounded executor for asynchronous outbound account e-mails (P11 / 14).
 *
 * <p>Intentionally wraps {@link ThreadPoolTaskExecutor} instead of exposing an {@code Executor}
 * Spring bean directly, so Spring Boot's {@code TaskExecutionAutoConfiguration} still provides the
 * default {@code applicationTaskExecutor} (virtual threads + {@code TenantTaskDecorator}).
 *
 * <p>Uses {@link ThreadPoolExecutor.AbortPolicy} so queue overflow fails fast with
 * {@link TaskRejectedException}, which {@link AccountMailDispatcher} catches, counts via Micrometer,
 * and drops without ever blocking an HTTP request thread.
 */
@Component
public class AccountMailExecutor {
    private final TaskExecutor delegate;
    private final ThreadPoolTaskExecutor managed;

    @Autowired
    public AccountMailExecutor(
            @Value("${faultlens.mail.executor.core-pool-size:2}") int corePoolSize,
            @Value("${faultlens.mail.executor.max-pool-size:4}") int maxPoolSize,
            @Value("${faultlens.mail.executor.queue-capacity:128}") int queueCapacity) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(corePoolSize);
        executor.setMaxPoolSize(maxPoolSize);
        executor.setQueueCapacity(queueCapacity);
        executor.setThreadNamePrefix("account-mail-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(10);
        executor.initialize();
        this.managed = executor;
        this.delegate = executor;
    }

    /** Test-only constructor to inject synchronous or rejecting executors. */
    AccountMailExecutor(TaskExecutor delegate) {
        this.delegate = delegate;
        this.managed = null;
    }

    public void submit(Runnable task) throws TaskRejectedException {
        delegate.execute(task);
    }

    @PreDestroy
    void shutdown() {
        if (managed != null) {
            managed.shutdown();
        }
    }
}
