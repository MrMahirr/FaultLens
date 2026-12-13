package com.faultlens.api.workspace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.core.task.TaskExecutor;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

/** When and where the announcement is sent; Redis itself is covered by RealtimeIsolationIT. */
class MembershipChangePublisherTest {
    private final AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(TestApp.class);
    private final StringRedisTemplate redis = context.getBean(StringRedisTemplate.class);
    private final TransactionTemplate transaction =
            new TransactionTemplate(context.getBean(PlatformTransactionManager.class));

    @AfterEach
    void close() {
        context.close();
    }

    private void changeMembership(long userId, boolean rollBack) {
        transaction.executeWithoutResult(status -> {
            context.publishEvent(new MembershipChangedEvent(userId));
            if (rollBack) {
                status.setRollbackOnly();
            }
        });
    }

    @Test
    void aHangingRedisDoesNotHoldUpTheChange() throws Exception {
        CountDownLatch sending = new CountDownLatch(1);
        CountDownLatch redisAnswers = new CountDownLatch(1);
        when(redis.convertAndSend(anyString(), any())).thenAnswer(inv -> {
            sending.countDown();
            redisAnswers.await();
            return 1L;
        });
        try {
            assertTimeoutPreemptively(Duration.ofSeconds(5), () -> changeMembership(42L, false));
            assertThat(sending.await(5, TimeUnit.SECONDS)).as("announcement started").isTrue();
        } finally {
            redisAnswers.countDown();
        }
        verify(redis).convertAndSend("membership-changed", "42");
    }

    @Test
    void onlyCommittedChangesAreAnnouncedAndAFailureIsNotPassedOn() {
        when(redis.convertAndSend(anyString(), any())).thenThrow(new QueryTimeoutException("down"));

        changeMembership(41L, true);
        changeMembership(42L, false);
        changeMembership(43L, false);

        verify(redis, timeout(5_000)).convertAndSend("membership-changed", "42");
        verify(redis, timeout(5_000)).convertAndSend("membership-changed", "43");
        verify(redis, times(2)).convertAndSend(anyString(), any());
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAsync
    @EnableTransactionManagement
    @Import(MembershipChangePublisher.class)
    static class TestApp {
        @Bean
        StringRedisTemplate redisTemplate() {
            return mock(StringRedisTemplate.class);
        }

        @Bean
        TaskExecutor taskExecutor() {
            return new SimpleAsyncTaskExecutor("test-");
        }

        /** Commits nothing: only the transaction's callbacks matter here. */
        @Bean
        PlatformTransactionManager transactionManager() {
            return new AbstractPlatformTransactionManager() {
                @Override
                protected Object doGetTransaction() {
                    return new Object();
                }

                @Override
                protected void doBegin(Object transaction, TransactionDefinition definition) {
                }

                @Override
                protected void doCommit(DefaultTransactionStatus status) {
                }

                @Override
                protected void doRollback(DefaultTransactionStatus status) {
                }
            };
        }
    }
}
