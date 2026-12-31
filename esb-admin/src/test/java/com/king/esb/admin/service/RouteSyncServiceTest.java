package com.king.esb.admin.service;

import com.king.esb.admin.persistence.entity.RouteRecord;
import com.king.esb.admin.persistence.mapper.RouteConfigMapper;
import com.king.esb.admin.persistence.repository.RouteRepository;
import com.king.esb.core.registry.RouteRegistry;
import com.king.esb.core.route.RouteDefinition;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit tests for cross-replica route synchronisation (issue #1): pub/sub messages reload the
 * advertised route from the database (idempotent, order-independent), notifications mark the
 * dirty set for reconcile, and deployments without Redis degrade to no-ops.
 */
@ExtendWith(MockitoExtension.class)
class RouteSyncServiceTest {

    private static final String DIRTY_KEY = "esb:routes:sync-dirty";
    private static final String CHANNEL = "esb:routes:sync";

    @Mock
    private RouteRepository repository;

    @Mock
    private RouteConfigMapper mapper;

    @Mock
    private RouteRegistry registry;

    @Mock
    private ObjectProvider<StringRedisTemplate> redisProvider;

    @Mock
    private StringRedisTemplate redis;

    @Mock
    private SetOperations<String, String> setOperations;

    @Test
    void syncMessageReloadsEnabledRouteFromDatabase() {
        RouteRecord record = enabledRecord("r1");
        RouteDefinition definition = definition("r1");
        when(repository.findById("r1")).thenReturn(Optional.of(record));
        when(mapper.toDefinition(record)).thenReturn(definition);

        service(true).onSyncMessage("r1");

        verify(registry).publish(definition);
        verify(registry, never()).remove(anyString());
    }

    @Test
    void syncMessageRemovesDeletedOrDisabledRoutes() {
        when(repository.findById("gone")).thenReturn(Optional.empty());
        service(true).onSyncMessage("gone");
        verify(registry).remove("gone");

        RouteRecord disabled = new RouteRecord();
        disabled.setId("r2");
        disabled.setEnabled(false);
        when(repository.findById("r2")).thenReturn(Optional.of(disabled));
        service(true).onSyncMessage("r2");
        verify(registry).remove("r2");
    }

    @Test
    void blankSyncMessageIsIgnored() {
        service(true).onSyncMessage("  ");

        verifyNoInteractions(repository, registry);
    }

    @Test
    void notifyChangedMarksRouteDirtyAndBroadcasts() {
        when(redisProvider.getIfAvailable()).thenReturn(redis);
        when(redis.opsForSet()).thenReturn(setOperations);

        service(true).notifyChanged("r1");

        verify(setOperations).add(DIRTY_KEY, "r1");
        verify(redis).expire(eq(DIRTY_KEY), any(Duration.class));
        verify(redis).convertAndSend(CHANNEL, "r1");
    }

    @Test
    void notifyChangedWithoutRedisIsANoOp() {
        when(redisProvider.getIfAvailable()).thenReturn(null);

        service(true).notifyChanged("r1");

        verifyNoInteractions(registry);
    }

    @Test
    void disabledSyncSkipsNotificationsAndReconcile() {
        service(false).notifyChanged("r1");
        service(false).reconcileMissedChanges();

        verifyNoInteractions(redisProvider, registry);
    }

    @Test
    void reconcileReloadsEveryDirtyRoute() {
        when(redisProvider.getIfAvailable()).thenReturn(redis);
        when(redis.opsForSet()).thenReturn(setOperations);
        when(setOperations.members(DIRTY_KEY)).thenReturn(Set.of("a", "b"));
        RouteRecord a = enabledRecord("a");
        RouteRecord b = enabledRecord("b");
        when(repository.findById("a")).thenReturn(Optional.of(a));
        when(repository.findById("b")).thenReturn(Optional.of(b));
        when(mapper.toDefinition(a)).thenReturn(definition("a"));
        when(mapper.toDefinition(b)).thenReturn(definition("b"));

        service(true).reconcileMissedChanges();

        verify(registry).publish(definition("a"));
        verify(registry).publish(definition("b"));
    }

    // ---------------------------------------------------------------- helpers

    private RouteSyncService service(boolean enabled) {
        return new RouteSyncService(repository, mapper, registry, redisProvider, enabled, CHANNEL);
    }

    private RouteRecord enabledRecord(String id) {
        RouteRecord record = new RouteRecord();
        record.setId(id);
        record.setEnabled(true);
        return record;
    }

    private RouteDefinition definition(String id) {
        return new RouteDefinition(id, "route-" + id, null, "/api/" + id, "GET", 100, true,
                null, null, List.of(), null);
    }
}
