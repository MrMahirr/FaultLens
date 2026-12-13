package com.faultlens.api.config;

import com.faultlens.api.redis.MembershipChangeListener;
import com.faultlens.api.redis.RealtimeLogListener;
import com.faultlens.api.workspace.MembershipChangePublisher;
import com.faultlens.processor.realtime.RealtimeLogChannel;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.PatternTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

@Configuration
public class RedisConfig {
    /**
     * Subscribes to the live logs of every project and to membership changes.
     */
    @Bean
    public RedisMessageListenerContainer redisMessageListenerContainer(
            RedisConnectionFactory connectionFactory,
            RealtimeLogListener realtimeLogs,
            MembershipChangeListener membershipChanges) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        container.addMessageListener(realtimeLogs, new PatternTopic(RealtimeLogChannel.PATTERN));
        container.addMessageListener(membershipChanges, new ChannelTopic(MembershipChangePublisher.CHANNEL));
        return container;
    }
}
