package com.king.esb.admin.config;

import com.king.esb.admin.service.RouteSyncService;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.nio.charset.StandardCharsets;

/**
 * Wiring for cross-replica route synchronisation (issue #1): a Redis pub/sub listener feeding
 * {@link RouteSyncService}, plus the scheduler driving the reconcile loop.
 *
 * <p>The listener is created after all singletons exist (not via {@code @ConditionalOnBean}, which
 * cannot reliably see the auto-configured {@link RedisConnectionFactory} from user configuration).
 * Deployments without Redis — dev/test profiles exclude the Redis auto-configuration — simply run
 * without the listener; notifications then degrade to no-ops and routing works single-instance.
 */
@Configuration
@EnableScheduling
public class RouteSyncConfiguration implements SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(RouteSyncConfiguration.class);

    private final ObjectProvider<RedisConnectionFactory> connectionFactoryProvider;
    private final RouteSyncService routeSyncService;
    private final boolean enabled;
    private final String channel;

    private RedisMessageListenerContainer container;

    public RouteSyncConfiguration(ObjectProvider<RedisConnectionFactory> connectionFactoryProvider,
                                  RouteSyncService routeSyncService,
                                  @Value("${esb.route-sync.enabled:true}") boolean enabled,
                                  @Value("${esb.route-sync.channel:esb:routes:sync}") String channel) {
        this.connectionFactoryProvider = connectionFactoryProvider;
        this.routeSyncService = routeSyncService;
        this.enabled = enabled;
        this.channel = channel;
    }

    /**
     * Subscribes to the route sync channel once every singleton is instantiated, so the listener
     * only starts when the application is actually assembled with Redis.
     */
    @Override
    public void afterSingletonsInstantiated() {
        RedisConnectionFactory connectionFactory = connectionFactoryProvider.getIfAvailable();
        if (!enabled || connectionFactory == null) {
            log.info("Route sync pub/sub listener not started (enabled={}, redis available={})",
                    enabled, connectionFactory != null);
            return;
        }
        try {
            container = new RedisMessageListenerContainer();
            container.setConnectionFactory(connectionFactory);
            container.addMessageListener((message, pattern) -> routeSyncService.onSyncMessage(
                            new String(message.getBody(), StandardCharsets.UTF_8)),
                    new ChannelTopic(channel));
            container.afterPropertiesSet();
            container.start();
            log.info("Route sync pub/sub listener started on channel '{}'", channel);
        } catch (Exception failure) {
            container = null;
            log.warn("Route sync pub/sub listener failed to start; the reconcile loop still heals "
                    + "replicas in the background", failure);
        }
    }

    @PreDestroy
    void stopRouteSyncListener() {
        if (container != null) {
            container.stop();
        }
    }
}
