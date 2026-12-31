package com.king.esb.admin.service;

import com.king.esb.admin.persistence.entity.RouteRecord;
import com.king.esb.admin.persistence.mapper.RouteConfigMapper;
import com.king.esb.admin.persistence.repository.RouteRepository;
import com.king.esb.core.registry.RouteRegistry;
import com.king.esb.core.route.RouteDefinition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.util.Set;

/**
 * Keeps every replica's {@link RouteRegistry} converged with the route store. Publishing a route
 * used to swap the registry of the node handling the admin call only, so replicas drifted apart
 * (issue #1). This service broadcasts changes in two layers:
 *
 * <ul>
 *   <li><b>Fast path</b> — Redis pub/sub on the sync channel; every replica (including the
 *       sender) reloads the advertised route from the database.</li>
 *   <li><b>Reconcile</b> — a scheduled job replays the "dirty route" set, healing replicas that
 *       missed the pub/sub message (brief Redis outage, rolling restart).</li>
 * </ul>
 *
 * The database stays the single source of truth: a notification carries only a route id, and
 * receivers always reload from the store, so messages are idempotent and order-independent.
 * Reloads are triggered by publish/disable/delete events only — an update without a publish
 * keeps the previous definition live everywhere, exactly as on a single node. Deployments
 * without Redis (dev/test profiles) simply run single-instance: notifications degrade to no-ops.
 */
@Service
public class RouteSyncService {

    /** Default pub/sub channel for route change notifications. */
    public static final String DEFAULT_CHANNEL = "esb:routes:sync";

    private static final Logger log = LoggerFactory.getLogger(RouteSyncService.class);
    private static final String DIRTY_ROUTES_KEY = "esb:routes:sync-dirty";
    private static final Duration DIRTY_SET_TTL = Duration.ofMinutes(10);

    private final RouteRepository repository;
    private final RouteConfigMapper mapper;
    private final RouteRegistry registry;
    private final ObjectProvider<StringRedisTemplate> redisProvider;
    private final boolean enabled;
    private final String channel;

    public RouteSyncService(RouteRepository repository, RouteConfigMapper mapper, RouteRegistry registry,
                            ObjectProvider<StringRedisTemplate> redisProvider,
                            @Value("${esb.route-sync.enabled:true}") boolean enabled,
                            @Value("${esb.route-sync.channel:esb:routes:sync}") String channel) {
        this.repository = repository;
        this.mapper = mapper;
        this.registry = registry;
        this.redisProvider = redisProvider;
        this.enabled = enabled;
        this.channel = channel;
    }

    /**
     * Notifies other replicas that a route changed. If a transaction is active the broadcast is
     * deferred until after commit, so receivers always observe the persisted state; a rollback
     * sends nothing.
     */
    public void notifyChanged(String routeId) {
        if (!enabled) {
            return;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    broadcast(routeId);
                }
            });
        } else {
            broadcast(routeId);
        }
    }

    /** Pub/sub callback: reload the advertised route from the database. */
    public void onSyncMessage(String routeId) {
        if (routeId == null || routeId.isBlank()) {
            return;
        }
        log.debug("Route sync message received for {}", routeId);
        reload(routeId);
    }

    /**
     * Replays the dirty-route set, healing replicas that missed the pub/sub notification. Never
     * throws: a failed heal is retried on the next tick while the key's TTL keeps the set alive.
     */
    @Scheduled(fixedDelayString = "${esb.route-sync.reconcile-interval-ms:30000}")
    public void reconcileMissedChanges() {
        StringRedisTemplate redis = redis();
        if (redis == null) {
            return;
        }
        try {
            Set<String> dirty = redis.opsForSet().members(DIRTY_ROUTES_KEY);
            if (dirty == null || dirty.isEmpty()) {
                return;
            }
            log.info("Route sync reconcile: reloading {} dirty route(s): {}", dirty.size(), dirty);
            dirty.forEach(this::reload);
        } catch (Exception failure) {
            log.warn("Route sync reconcile failed; will retry on the next tick", failure);
        }
    }

    private void broadcast(String routeId) {
        StringRedisTemplate redis = redis();
        if (redis == null) {
            log.debug("Route sync: no Redis available, skipping broadcast for {} (single-instance?)", routeId);
            return;
        }
        try {
            // Dirty-set first: a replica that misses the pub/sub message still heals via reconcile.
            redis.opsForSet().add(DIRTY_ROUTES_KEY, routeId);
            redis.expire(DIRTY_ROUTES_KEY, DIRTY_SET_TTL);
            redis.convertAndSend(channel, routeId);
            log.debug("Broadcast route change for {} on channel {}", routeId, channel);
        } catch (Exception failure) {
            log.warn("Failed to broadcast route change for {}; this node's registry is updated, other "
                    + "replicas catch up via reconcile or restart", routeId, failure);
        }
    }

    private void reload(String routeId) {
        try {
            RouteRecord record = repository.findById(routeId).orElse(null);
            if (record == null || !record.isEnabled()) {
                registry.remove(routeId);
                return;
            }
            RouteDefinition definition = mapper.toDefinition(record);
            registry.publish(definition);
            log.info("Route {} reloaded into the runtime registry", routeId);
        } catch (Exception failure) {
            log.warn("Failed to reload route {} into the runtime registry", routeId, failure);
        }
    }

    private StringRedisTemplate redis() {
        return enabled ? redisProvider.getIfAvailable() : null;
    }
}
